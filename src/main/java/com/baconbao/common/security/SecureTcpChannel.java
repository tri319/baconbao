package com.baconbao.common.security;

import com.baconbao.common.protocol.PacketType;
import com.baconbao.common.protocol.TcpCodec;
import com.baconbao.common.protocol.TcpPacket;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import javax.crypto.SecretKey;

/**
 * End-to-End Encrypted (AES-256-GCM) framing layer wrapping {@link TcpCodec}.
 * Encrypts sensitive control, clipboard, and file-transfer payloads while keeping
 * Relay signaling, RTT probes, stream control, and {@code EXIT} packets unencrypted
 * so the Relay server can route sessions without possessing {@code sessionKey}.
 */
public class SecureTcpChannel {

    private static final String SESSION_SALT_PREFIX = "NETPULSE-SESSION-";

    private static final Set<PacketType> ENCRYPTED_TYPES = EnumSet.of(
            PacketType.MOUSE_MOVE,
            PacketType.MOUSE_BUTTON,
            PacketType.MOUSE_WHEEL,
            PacketType.KEY_EVENT,
            PacketType.CLIPBOARD_SYNC,
            PacketType.FILE_OFFER,
            PacketType.FILE_CHUNK,
            PacketType.FILE_ACK);

    private volatile SecretKey sessionKey;

    /**
     * Derives the shared per-session AES-256 key from {@code pin} and {@code sessionId}.
     */
    public static SecretKey deriveSessionKey(String pin, int sessionId) throws GeneralSecurityException {
        Objects.requireNonNull(pin, "pin must not be null");
        byte[] salt = (SESSION_SALT_PREFIX + sessionId).getBytes(StandardCharsets.UTF_8);
        return AesGcmCipher.deriveKey(pin, salt);
    }

    /**
     * Returns {@code true} if {@code type} carries sensitive user data requiring AES-GCM encryption.
     */
    public static boolean isEncryptedType(PacketType type) {
        return type != null && ENCRYPTED_TYPES.contains(type);
    }

    public void enableEncryption(SecretKey sessionKey) {
        this.sessionKey = Objects.requireNonNull(sessionKey, "sessionKey must not be null");
    }

    public void disableEncryption() {
        this.sessionKey = null;
    }

    public boolean isEncryptionEnabled() {
        return sessionKey != null;
    }

    /**
     * Encrypts the packet payload if encryption is enabled and {@link #isEncryptedType} is {@code true}.
     */
    public TcpPacket protectOutgoing(TcpPacket packet) throws IOException {
        Objects.requireNonNull(packet, "packet must not be null");
        SecretKey key = this.sessionKey;
        if (key == null || !isEncryptedType(packet.getType())) {
            return packet;
        }
        try {
            byte[] encryptedPayload = AesGcmCipher.encrypt(packet.getPayload(), key);
            return new TcpPacket(packet.getType(), encryptedPayload);
        } catch (GeneralSecurityException ex) {
            throw new IOException("E2EE encryption failed for " + packet.getType(), ex);
        }
    }

    /**
     * Decrypts the packet payload if encryption is enabled and {@link #isEncryptedType} is {@code true}.
     */
    public TcpPacket unprotectIncoming(TcpPacket packet) throws IOException {
        Objects.requireNonNull(packet, "packet must not be null");
        SecretKey key = this.sessionKey;
        if (key == null || !isEncryptedType(packet.getType())) {
            return packet;
        }
        try {
            byte[] plaintext = AesGcmCipher.decrypt(packet.getPayload(), key);
            return new TcpPacket(packet.getType(), plaintext);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IOException("E2EE decryption/authentication failed for " + packet.getType(), ex);
        }
    }

    /**
     * Encrypts (if required) and writes {@code packet} via {@link TcpCodec#write}.
     */
    public void write(DataOutputStream out, TcpPacket packet) throws IOException {
        TcpCodec.write(out, protectOutgoing(packet));
    }

    /**
     * Reads a frame via {@link TcpCodec#read} and decrypts (if required).
     */
    public TcpPacket read(DataInputStream in) throws IOException {
        return unprotectIncoming(TcpCodec.read(in));
    }
}
