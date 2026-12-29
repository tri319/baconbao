using System.Net;
using System.Net.WebSockets;
using DieuKhienTuXa.RelayServer;

var builder = WebApplication.CreateBuilder(args);

var relayOptions = builder.Configuration.GetSection("Relay").Get<RelayOptions>() ?? new RelayOptions();
builder.Services.AddSingleton(relayOptions);
builder.Services.AddSingleton<RelayHub>();

var app = builder.Build();

app.Use(async (ctx, next) =>
{
    ctx.Response.Headers["X-Content-Type-Options"] = "nosniff";
    ctx.Response.Headers["X-Frame-Options"] = "DENY";
    ctx.Response.Headers["Referrer-Policy"] = "no-referrer";
    await next();
});

app.UseWebSockets(new WebSocketOptions
{
    KeepAliveInterval = TimeSpan.FromSeconds(Math.Clamp(relayOptions.KeepAliveSeconds, 10, 60))
});

static string ResolveClientIp(HttpContext ctx)
{
    string? cfIp = ctx.Request.Headers["CF-Connecting-IP"].FirstOrDefault();
    if (!string.IsNullOrWhiteSpace(cfIp))
    {
        return cfIp.Trim();
    }
    string? xff = ctx.Request.Headers["X-Forwarded-For"].FirstOrDefault();
    if (!string.IsNullOrWhiteSpace(xff))
    {
        string first = xff.Split(',')[0].Trim();
        if (!string.IsNullOrEmpty(first))
        {
            return first;
        }
    }
    return ctx.Connection.RemoteIpAddress?.ToString() ?? "unknown";
}

static string ResolvePublicBaseUrl(HttpContext ctx)
{
    string proto = ctx.Request.Headers["X-Forwarded-Proto"].FirstOrDefault() ?? ctx.Request.Scheme;
    if (proto.Contains(','))
    {
        proto = proto.Split(',')[0].Trim();
    }
    return $"{proto}://{ctx.Request.Host}";
}

app.MapGet("/api/health", (RelayHub hub) =>
{
    var stats = hub.GetStats();
    return Results.Ok(new
    {
        ok = true,
        service = "DieuKhienTuXa.RelayServer",
        activeRooms = stats.ActiveRooms,
        activePairs = stats.ActivePairs,
        totalSessions = stats.TotalSessions,
        bytesRelayed = stats.BytesRelayed,
        uptimeSeconds = stats.UptimeSeconds
    });
});

app.MapGet("/", (HttpContext ctx, RelayHub hub) =>
{
    var stats = hub.GetStats();
    string baseUrl = WebUtility.HtmlEncode(ResolvePublicBaseUrl(ctx));
    string html = $$"""
        <!doctype html>
        <html lang="vi">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1" />
          <title>Điều Khiển Từ Xa — Máy chủ Trung gian Relay</title>
          <style>
            :root { color-scheme: light; font-family: "Segoe UI", system-ui, sans-serif; }
            body { margin: 0; background: #f4f6fb; color: #162032; padding: 32px 16px; }
            .card { max-width: 680px; margin: 0 auto; background: #fff; border: 1px solid #dde3f0; border-radius: 16px; padding: 28px; box-shadow: 0 8px 24px rgba(22,32,50,.06); }
            .badge { display: inline-block; background: #e7f7ee; color: #0f6f3c; border: 1px solid #b6e6ca; font-weight: 600; font-size: 13px; padding: 5px 12px; border-radius: 999px; }
            h1 { margin: 14px 0 6px; font-size: 24px; }
            p { color: #4b5a73; line-height: 1.55; margin: 8px 0; }
            .grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px; margin: 22px 0; }
            .stat { background: #f8faff; border: 1px solid #e3e8f4; border-radius: 12px; padding: 14px; }
            .stat .val { font-size: 24px; font-weight: 700; color: #1d4ed8; font-variant-numeric: tabular-nums; }
            .stat .lbl { font-size: 12px; color: #64748b; margin-top: 4px; }
            code { background: #eef2ff; color: #1e3a8a; padding: 3px 7px; border-radius: 6px; font-size: 13px; word-break: break-all; }
            .box { background: #f8faff; border: 1px solid #e3e8f4; border-radius: 12px; padding: 14px 16px; font-size: 14px; }
          </style>
        </head>
        <body>
          <main class="card">
            <span class="badge">Đang hoạt động</span>
            <h1>Máy chủ Trung gian Relay</h1>
            <p>Cầu nối WebSocket TLS (<code>wss://</code>) tự chủ cho ứng dụng <strong>Điều Khiển Từ Xa</strong>. Mọi luồng màn hình, điều khiển chuột/phím và tệp đều giữ mã hóa đầu cuối <strong>ECDH + AES-256-GCM</strong> — máy chủ không thể đọc nội dung phiên.</p>
            <div class="grid">
              <div class="stat"><div class="val" id="rooms">{{stats.ActiveRooms}}</div><div class="lbl">Phòng Host đang mở</div></div>
              <div class="stat"><div class="val" id="pairs">{{stats.ActivePairs}}</div><div class="lbl">Phiên đang ghép nối</div></div>
              <div class="stat"><div class="val" id="sessions">{{stats.TotalSessions}}</div><div class="lbl">Tổng phiên đã chuyển tiếp</div></div>
            </div>
            <div class="box">
              <strong>Cấu hình trên ứng dụng (<code>cauhinh-csdl.properties</code>):</strong><br/>
              <code>relay.url={{baseUrl}}</code>
            </div>
          </main>
          <script>
            setInterval(async () => {
              try {
                const r = await fetch('/api/health');
                if (!r.ok) return;
                const d = await r.json();
                document.getElementById('rooms').textContent = d.activeRooms;
                document.getElementById('pairs').textContent = d.activePairs;
                document.getElementById('sessions').textContent = d.totalSessions;
              } catch (_) {}
            }, 5000);
          </script>
        </body>
        </html>
        """;
    return Results.Content(html, "text/html; charset=utf-8");
});

app.MapGet("/r/{roomId}", (string roomId, HttpContext ctx, RelayHub hub) =>
{
    var state = hub.GetRoomState(roomId);
    string safeRoom = WebUtility.HtmlEncode(roomId.Trim().ToUpperInvariant());
    string fullUrl = $"{ResolvePublicBaseUrl(ctx)}/r/{roomId.Trim().ToUpperInvariant()}";
    string safeUrl = WebUtility.HtmlEncode(fullUrl);
    (string badgeText, string badgeBg, string badgeColor, string desc) = state switch
    {
        RoomLookupState.OnlineWaiting => ("Máy chủ đang sẵn sàng", "#e7f7ee", "#0f6f3c",
            "Sao chép đường link bên dưới và dán vào ô Địa chỉ trong ứng dụng Điều Khiển Từ Xa trên máy tính, sau đó nhập mã PIN để kết nối."),
        RoomLookupState.Busy => ("Phòng đang có phiên điều khiển", "#fff7e6", "#9a5b00",
            "Máy chủ chỉ cho phép 1 thiết bị điều khiển tại một thời điểm. Vui lòng thử lại sau khi phiên hiện tại kết thúc."),
        _ => ("Phòng không hoạt động", "#fef2f2", "#991b1b",
            "Mã phòng không tồn tại hoặc máy chủ đã tắt chế độ xuyên mạng.")
    };
    string html = $$"""
        <!doctype html>
        <html lang="vi">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1" />
          <title>Phòng {{safeRoom}} — Điều Khiển Từ Xa</title>
          <style>
            body { margin: 0; font-family: "Segoe UI", system-ui, sans-serif; background: #f4f6fb; color: #162032; padding: 32px 16px; }
            .card { max-width: 520px; margin: 0 auto; background: #fff; border: 1px solid #dde3f0; border-radius: 16px; padding: 26px; }
            .badge { display: inline-block; background: {{badgeBg}}; color: {{badgeColor}}; font-weight: 600; font-size: 13px; padding: 5px 12px; border-radius: 999px; }
            h1 { margin: 14px 0 8px; font-size: 22px; }
            p { color: #4b5a73; line-height: 1.55; }
            input { width: 100%; box-sizing: border-box; font-family: ui-monospace, Consolas, monospace; font-size: 14px; padding: 10px 12px; border: 1px solid #cbd5e1; border-radius: 10px; margin: 10px 0 12px; }
            button { background: #2563eb; color: #fff; border: 0; border-radius: 10px; padding: 10px 16px; font-weight: 600; cursor: pointer; }
          </style>
        </head>
        <body>
          <main class="card">
            <span class="badge">{{badgeText}}</span>
            <h1>Phòng xuyên mạng: {{safeRoom}}</h1>
            <p>{{desc}}</p>
            <input id="link" readonly value="{{safeUrl}}" />
            <button onclick="navigator.clipboard?.writeText(document.getElementById('link').value);this.textContent='Đã sao chép';">Sao chép link phòng</button>
          </main>
        </body>
        </html>
        """;
    return Results.Content(html, "text/html; charset=utf-8");
});

app.Map("/relay/host", async (HttpContext ctx, RelayHub hub) =>
{
    if (!ctx.WebSockets.IsWebSocketRequest)
    {
        ctx.Response.StatusCode = StatusCodes.Status400BadRequest;
        await ctx.Response.WriteAsync("WebSocket connection required.");
        return;
    }
    string clientIp = ResolveClientIp(ctx);
    if (!hub.TryAcquireIpSlot(clientIp))
    {
        ctx.Response.StatusCode = StatusCodes.Status429TooManyRequests;
        await ctx.Response.WriteAsync("Too many active connections from this IP.");
        return;
    }
    try
    {
        using WebSocket ws = await ctx.WebSockets.AcceptWebSocketAsync();
        string? requestedRoom = ctx.Request.Query["room"].FirstOrDefault();
        string? hostKey = ctx.Request.Query["hostKey"].FirstOrDefault();
        await hub.HandleHostAsync(ws, requestedRoom, hostKey, ResolvePublicBaseUrl(ctx), ctx.RequestAborted);
    }
    finally
    {
        hub.ReleaseIpSlot(clientIp);
    }
});

app.Map("/relay/client", async (HttpContext ctx, RelayHub hub) =>
{
    if (!ctx.WebSockets.IsWebSocketRequest)
    {
        ctx.Response.StatusCode = StatusCodes.Status400BadRequest;
        await ctx.Response.WriteAsync("WebSocket connection required.");
        return;
    }
    string clientIp = ResolveClientIp(ctx);
    if (!hub.TryAcquireIpSlot(clientIp))
    {
        ctx.Response.StatusCode = StatusCodes.Status429TooManyRequests;
        await ctx.Response.WriteAsync("Too many active connections from this IP.");
        return;
    }
    try
    {
        using WebSocket ws = await ctx.WebSockets.AcceptWebSocketAsync();
        string? roomId = ctx.Request.Query["room"].FirstOrDefault();
        await hub.HandleClientAsync(ws, roomId, clientIp, ctx.RequestAborted);
    }
    finally
    {
        hub.ReleaseIpSlot(clientIp);
    }
});

app.Run();
