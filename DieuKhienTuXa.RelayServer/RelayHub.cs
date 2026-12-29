using System.Buffers;
using System.Collections.Concurrent;
using System.Net.WebSockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace DieuKhienTuXa.RelayServer;

public sealed class RelayOptions
{
    public int MaxRooms { get; set; } = 100;
    public int MaxConnectionsPerIp { get; set; } = 20;
    public int MaxMessageBytes { get; set; } = 4 * 1024 * 1024;
    public int KeepAliveSeconds { get; set; } = 20;
}

public sealed record RelayStats(
    int ActiveRooms,
    int ActivePairs,
    long TotalSessions,
    long BytesRelayed,
    long UptimeSeconds);

public enum RoomLookupState
{
    NotFound,
    OnlineWaiting,
    Busy
}

public sealed class RelayHub
{
    private const string RoomAlphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static readonly Regex ValidRoomRegex = new("^[A-Za-z0-9]{6,24}$", RegexOptions.Compiled);

    private readonly RelayOptions _options;
    private readonly ConcurrentDictionary<string, RelayRoom> _rooms = new(StringComparer.OrdinalIgnoreCase);
    private readonly ConcurrentDictionary<string, int> _ipConnections = new(StringComparer.Ordinal);
    private readonly DateTimeOffset _startedAt = DateTimeOffset.UtcNow;
    private long _totalSessions;
    private long _bytesRelayed;

    public RelayHub(RelayOptions options)
    {
        _options = options;
    }

    public static bool IsValidRoomId(string? roomId) =>
        !string.IsNullOrWhiteSpace(roomId) && ValidRoomRegex.IsMatch(roomId.Trim());

    public RelayStats GetStats()
    {
        int rooms = _rooms.Count;
        int pairs = 0;
        foreach (var room in _rooms.Values)
        {
            if (room.HasActiveClient())
            {
                pairs++;
            }
        }
        long uptime = Math.Max(0, (long)(DateTimeOffset.UtcNow - _startedAt).TotalSeconds);
        return new RelayStats(
            rooms,
            pairs,
            Interlocked.Read(ref _totalSessions),
            Interlocked.Read(ref _bytesRelayed),
            uptime);
    }

    public RoomLookupState GetRoomState(string? roomId)
    {
        if (!IsValidRoomId(roomId))
        {
            return RoomLookupState.NotFound;
        }
        if (!_rooms.TryGetValue(roomId!.Trim().ToUpperInvariant(), out var room))
        {
            return RoomLookupState.NotFound;
        }
        return room.HasActiveClient() ? RoomLookupState.Busy : RoomLookupState.OnlineWaiting;
    }

    public bool TryAcquireIpSlot(string clientIp)
    {
        int limit = Math.Max(2, _options.MaxConnectionsPerIp);
        while (true)
        {
            int cur = _ipConnections.GetOrAdd(clientIp, 0);
            if (cur >= limit)
            {
                return false;
            }
            if (_ipConnections.TryUpdate(clientIp, cur + 1, cur))
            {
                return true;
            }
        }
    }

    public void ReleaseIpSlot(string clientIp)
    {
        while (_ipConnections.TryGetValue(clientIp, out int cur))
        {
            if (cur <= 1)
            {
                if (_ipConnections.TryRemove(new KeyValuePair<string, int>(clientIp, cur)))
                {
                    return;
                }
            }
            else if (_ipConnections.TryUpdate(clientIp, cur - 1, cur))
            {
                return;
            }
        }
    }

    public async Task HandleHostAsync(
        WebSocket hostWs,
        string? requestedRoomId,
        string? providedHostKey,
        string publicBaseUrl,
        CancellationToken ct)
    {
        RelayRoom? room = null;
        string roomId;
        string hostKey;

        if (!string.IsNullOrWhiteSpace(requestedRoomId) && !string.IsNullOrWhiteSpace(providedHostKey))
        {
            if (!IsValidRoomId(requestedRoomId))
            {
                await SafeCloseAsync(hostWs, (WebSocketCloseStatus)4000, "Invalid room ID");
                return;
            }
            roomId = requestedRoomId.Trim().ToUpperInvariant();
            hostKey = providedHostKey.Trim();
            byte[] providedBytes = Encoding.UTF8.GetBytes(hostKey);

            if (_rooms.TryGetValue(roomId, out var existing))
            {
                if (!existing.MatchesHostKey(providedBytes))
                {
                    await SafeCloseAsync(hostWs, (WebSocketCloseStatus)4003, "Invalid host key");
                    return;
                }
                existing.ReplaceHostSocket(hostWs);
                room = existing;
            }
            else
            {
                if (_rooms.Count >= _options.MaxRooms)
                {
                    await SafeCloseAsync(hostWs, (WebSocketCloseStatus)4013, "Relay server full");
                    return;
                }
                room = new RelayRoom(roomId, providedBytes, hostWs);
                if (!_rooms.TryAdd(roomId, room))
                {
                    await SafeCloseAsync(hostWs, (WebSocketCloseStatus)4009, "Room already exists");
                    return;
                }
            }
        }
        else
        {
            if (_rooms.Count >= _options.MaxRooms)
            {
                await SafeCloseAsync(hostWs, (WebSocketCloseStatus)4013, "Relay server full");
                return;
            }
            (roomId, hostKey) = AllocateNewRoom(hostWs, out room);
        }

        try
        {
            string shareUrl = $"{publicBaseUrl.TrimEnd('/')}/r/{roomId}";
            string regJson = JsonSerializer.Serialize(new
            {
                type = "registered",
                roomId,
                hostKey,
                shareUrl
            });
            await room.SendTextToHostAsync(regJson, ct);

            await ReadHostLoopAsync(room, hostWs, ct);
        }
        finally
        {
            if (room.ClearHostIfMatches(hostWs))
            {
                _rooms.TryRemove(new KeyValuePair<string, RelayRoom>(roomId, room));
                await room.CloseActiveClientAsync("Máy chủ đã tắt xuyên mạng");
            }
            await SafeCloseAsync(hostWs, WebSocketCloseStatus.NormalClosure, "Closed");
        }
    }

    public async Task HandleClientAsync(
        WebSocket clientWs,
        string? roomIdRaw,
        string clientIp,
        CancellationToken ct)
    {
        if (!IsValidRoomId(roomIdRaw))
        {
            await SafeCloseAsync(clientWs, (WebSocketCloseStatus)4000, "Mã phòng không hợp lệ");
            return;
        }
        string roomId = roomIdRaw!.Trim().ToUpperInvariant();
        if (!_rooms.TryGetValue(roomId, out var room))
        {
            await SafeCloseAsync(clientWs, (WebSocketCloseStatus)4004, "Phòng không tồn tại hoặc máy chủ đã tắt xuyên mạng");
            return;
        }

        if (!room.TryAttachClient(clientWs))
        {
            await SafeCloseAsync(clientWs, (WebSocketCloseStatus)4009, "Máy chủ đang được điều khiển bởi thiết bị khác");
            return;
        }

        Interlocked.Increment(ref _totalSessions);
        try
        {
            string connectedJson = JsonSerializer.Serialize(new
            {
                type = "peer_connected",
                ip = clientIp
            });
            await room.SendTextToHostAsync(connectedJson, ct);

            await ReadClientLoopAsync(room, clientWs, ct);
        }
        catch (OperationCanceledException)
        {
        }
        catch (WebSocketException)
        {
        }
        finally
        {
            bool detached = room.DetachClientIfMatches(clientWs);
            if (detached)
            {
                try
                {
                    await room.SendTextToHostAsync("{\"type\":\"peer_disconnected\"}", CancellationToken.None);
                }
                catch
                {
                }
            }
            await SafeCloseAsync(clientWs, WebSocketCloseStatus.NormalClosure, "Closed");
        }
    }

    private (string roomId, string hostKey) AllocateNewRoom(WebSocket hostWs, out RelayRoom room)
    {
        for (int attempt = 0; attempt < 24; attempt++)
        {
            string id = GenerateRoomId(8);
            string key = Convert.ToHexStringLower(RandomNumberGenerator.GetBytes(24));
            var candidate = new RelayRoom(id, Encoding.UTF8.GetBytes(key), hostWs);
            if (_rooms.TryAdd(id, candidate))
            {
                room = candidate;
                return (id, key);
            }
        }
        throw new InvalidOperationException("Unable to allocate unique room ID");
    }

    private static string GenerateRoomId(int length)
    {
        Span<char> chars = stackalloc char[length];
        Span<byte> bytes = stackalloc byte[length];
        RandomNumberGenerator.Fill(bytes);
        for (int i = 0; i < length; i++)
        {
            chars[i] = RoomAlphabet[bytes[i] % RoomAlphabet.Length];
        }
        return new string(chars);
    }

    private async Task ReadHostLoopAsync(RelayRoom room, WebSocket hostWs, CancellationToken ct)
    {
        byte[] buffer = ArrayPool<byte>.Shared.Rent(65536);
        using var msgStream = new MemoryStream(65536);
        try
        {
            while (hostWs.State == WebSocketState.Open && !ct.IsCancellationRequested)
            {
                msgStream.SetLength(0);
                WebSocketReceiveResult result;
                do
                {
                    result = await hostWs.ReceiveAsync(buffer, ct);
                    if (result.MessageType == WebSocketMessageType.Close)
                    {
                        return;
                    }
                    if (msgStream.Length + result.Count > _options.MaxMessageBytes)
                    {
                        await SafeCloseAsync(hostWs, WebSocketCloseStatus.MessageTooBig, "Message too large");
                        return;
                    }
                    if (result.Count > 0)
                    {
                        msgStream.Write(buffer, 0, result.Count);
                    }
                }
                while (!result.EndOfMessage);

                if (result.MessageType == WebSocketMessageType.Text)
                {
                    string text = Encoding.UTF8.GetString(msgStream.GetBuffer(), 0, (int)msgStream.Length);
                    await HandleHostControlTextAsync(room, text, ct);
                }
                else if (result.MessageType == WebSocketMessageType.Binary && msgStream.Length > 0)
                {
                    int len = (int)msgStream.Length;
                    bool forwarded = await room.SendBinaryToClientAsync(new ReadOnlyMemory<byte>(msgStream.GetBuffer(), 0, len), ct);
                    if (forwarded)
                    {
                        Interlocked.Add(ref _bytesRelayed, len);
                    }
                }
            }
        }
        catch (OperationCanceledException)
        {
        }
        catch (WebSocketException)
        {
        }
        finally
        {
            ArrayPool<byte>.Shared.Return(buffer);
        }
    }

    private static async Task HandleHostControlTextAsync(RelayRoom room, string text, CancellationToken ct)
    {
        try
        {
            using var doc = JsonDocument.Parse(text);
            if (!doc.RootElement.TryGetProperty("type", out var typeProp))
            {
                return;
            }
            string? msgType = typeProp.GetString();
            if ("ping".Equals(msgType, StringComparison.OrdinalIgnoreCase))
            {
                await room.SendTextToHostAsync("{\"type\":\"pong\"}", ct);
            }
            else if ("kick_client".Equals(msgType, StringComparison.OrdinalIgnoreCase))
            {
                await room.CloseActiveClientAsync("Máy chủ đã kết thúc phiên");
            }
        }
        catch (JsonException)
        {
        }
    }

    private async Task ReadClientLoopAsync(RelayRoom room, WebSocket clientWs, CancellationToken ct)
    {
        byte[] buffer = ArrayPool<byte>.Shared.Rent(65536);
        using var msgStream = new MemoryStream(65536);
        try
        {
            while (clientWs.State == WebSocketState.Open && !ct.IsCancellationRequested)
            {
                msgStream.SetLength(0);
                WebSocketReceiveResult result;
                do
                {
                    result = await clientWs.ReceiveAsync(buffer, ct);
                    if (result.MessageType == WebSocketMessageType.Close)
                    {
                        return;
                    }
                    if (msgStream.Length + result.Count > _options.MaxMessageBytes)
                    {
                        await SafeCloseAsync(clientWs, WebSocketCloseStatus.MessageTooBig, "Message too large");
                        return;
                    }
                    if (result.Count > 0)
                    {
                        msgStream.Write(buffer, 0, result.Count);
                    }
                }
                while (!result.EndOfMessage);

                if (result.MessageType == WebSocketMessageType.Text)
                {
                    string text = Encoding.UTF8.GetString(msgStream.GetBuffer(), 0, (int)msgStream.Length);
                    if (text.Contains("\"ping\"", StringComparison.OrdinalIgnoreCase))
                    {
                        await room.SendTextToClientAsync("{\"type\":\"pong\"}", ct);
                    }
                }
                else if (result.MessageType == WebSocketMessageType.Binary && msgStream.Length > 0)
                {
                    int len = (int)msgStream.Length;
                    bool forwarded = await room.SendBinaryToHostAsync(new ReadOnlyMemory<byte>(msgStream.GetBuffer(), 0, len), ct);
                    if (forwarded)
                    {
                        Interlocked.Add(ref _bytesRelayed, len);
                    }
                    else
                    {
                        return;
                    }
                }
            }
        }
        finally
        {
            ArrayPool<byte>.Shared.Return(buffer);
        }
    }

    internal static async Task SafeCloseAsync(WebSocket? ws, WebSocketCloseStatus status, string desc)
    {
        if (ws == null)
        {
            return;
        }
        try
        {
            if (ws.State == WebSocketState.Open || ws.State == WebSocketState.CloseReceived)
            {
                using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(2));
                await ws.CloseAsync(status, desc, cts.Token);
            }
        }
        catch
        {
            try
            {
                ws.Abort();
            }
            catch
            {
            }
        }
    }

    private sealed class RelayRoom
    {
        private readonly byte[] _hostKeyBytes;
        private readonly SemaphoreSlim _hostSendLock = new(1, 1);
        private readonly SemaphoreSlim _clientSendLock = new(1, 1);
        private readonly object _stateLock = new();
        private WebSocket? _hostSocket;
        private WebSocket? _clientSocket;

        public string RoomId { get; }

        public RelayRoom(string roomId, byte[] hostKeyBytes, WebSocket hostSocket)
        {
            RoomId = roomId;
            _hostKeyBytes = hostKeyBytes;
            _hostSocket = hostSocket;
        }

        public bool MatchesHostKey(byte[] candidate) =>
            candidate.Length == _hostKeyBytes.Length
            && CryptographicOperations.FixedTimeEquals(candidate, _hostKeyBytes);

        public void ReplaceHostSocket(WebSocket nextHost)
        {
            WebSocket? old;
            lock (_stateLock)
            {
                old = _hostSocket;
                _hostSocket = nextHost;
            }
            if (old != null && !ReferenceEquals(old, nextHost))
            {
                _ = SafeCloseAsync(old, WebSocketCloseStatus.NormalClosure, "Replaced by host reconnect");
            }
        }

        public bool ClearHostIfMatches(WebSocket expected)
        {
            lock (_stateLock)
            {
                if (ReferenceEquals(_hostSocket, expected))
                {
                    _hostSocket = null;
                    return true;
                }
                return false;
            }
        }

        public bool HasActiveClient()
        {
            lock (_stateLock)
            {
                return _clientSocket != null && _clientSocket.State == WebSocketState.Open;
            }
        }

        public bool TryAttachClient(WebSocket clientWs)
        {
            lock (_stateLock)
            {
                if (_hostSocket == null || _hostSocket.State != WebSocketState.Open)
                {
                    return false;
                }
                if (_clientSocket != null && _clientSocket.State == WebSocketState.Open)
                {
                    return false;
                }
                _clientSocket = clientWs;
                return true;
            }
        }

        public bool DetachClientIfMatches(WebSocket expected)
        {
            lock (_stateLock)
            {
                if (ReferenceEquals(_clientSocket, expected))
                {
                    _clientSocket = null;
                    return true;
                }
                return false;
            }
        }

        public async Task CloseActiveClientAsync(string reason)
        {
            WebSocket? client;
            lock (_stateLock)
            {
                client = _clientSocket;
                _clientSocket = null;
            }
            if (client != null)
            {
                await SafeCloseAsync(client, WebSocketCloseStatus.NormalClosure, reason);
            }
        }

        public Task SendTextToHostAsync(string text, CancellationToken ct) =>
            SendToSocketAsync(isHost: true, Encoding.UTF8.GetBytes(text), WebSocketMessageType.Text, ct);

        public Task<bool> SendBinaryToHostAsync(ReadOnlyMemory<byte> data, CancellationToken ct) =>
            SendToSocketAsync(isHost: true, data, WebSocketMessageType.Binary, ct);

        public Task SendTextToClientAsync(string text, CancellationToken ct) =>
            SendToSocketAsync(isHost: false, Encoding.UTF8.GetBytes(text), WebSocketMessageType.Text, ct);

        public Task<bool> SendBinaryToClientAsync(ReadOnlyMemory<byte> data, CancellationToken ct) =>
            SendToSocketAsync(isHost: false, data, WebSocketMessageType.Binary, ct);

        private async Task<bool> SendToSocketAsync(
            bool isHost,
            ReadOnlyMemory<byte> data,
            WebSocketMessageType messageType,
            CancellationToken ct)
        {
            WebSocket? ws;
            lock (_stateLock)
            {
                ws = isHost ? _hostSocket : _clientSocket;
            }
            if (ws == null || ws.State != WebSocketState.Open)
            {
                return false;
            }

            SemaphoreSlim gate = isHost ? _hostSendLock : _clientSendLock;
            await gate.WaitAsync(ct);
            try
            {
                if (ws.State != WebSocketState.Open)
                {
                    return false;
                }
                await ws.SendAsync(data, messageType, endOfMessage: true, ct);
                return true;
            }
            catch
            {
                return false;
            }
            finally
            {
                gate.Release();
            }
        }
    }
}
