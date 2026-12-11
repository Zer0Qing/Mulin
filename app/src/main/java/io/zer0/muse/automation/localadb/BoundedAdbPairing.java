package io.github.muntashirakon.adb;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.Arrays;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import org.conscrypt.Conscrypt;

/** Runs the pairing exchange on a caller-owned socket, which can be closed during TLS I/O. */
public final class BoundedAdbPairing {
    private static final int VERSION = 1;
    private static final int SPAKE_MESSAGE = 0;
    private static final int PEER_INFO = 1;
    private static final int PEER_INFO_BYTES = 8192;
    private static final int MAX_PAYLOAD = 2 * PEER_INFO_BYTES;

    public enum Reason { REJECTED, INVALID_PROTOCOL, CRYPTO_UNAVAILABLE }

    public static final class Failure extends IOException {
        public final Reason reason;

        Failure(Reason reason) {
            super(reason.name());
            this.reason = reason;
        }
    }

    public static void pair(Socket transport, int port, byte[] code, PrivateKey privateKey,
                            Certificate certificate, String deviceName, int timeoutMs) throws Exception {
        KeyPair keys = new KeyPair(privateKey, certificate);
        byte[] publicKey = AndroidPubkey.encodeWithName((RSAPublicKey) keys.getPublicKey(), deviceName);
        byte[] peerInfo = new byte[PEER_INFO_BYTES];
        System.arraycopy(publicKey, 0, peerInfo, 1, publicKey.length);
        String loopback = "127.0.0.1";
        transport.connect(new InetSocketAddress(InetAddress.getByName(loopback), port), timeoutMs);
        transport.setTcpNoDelay(true);
        transport.setSoTimeout(timeoutMs);
        try (SSLSocket tls = (SSLSocket) SslUtils.getSslContext(keys).getSocketFactory()
                .createSocket(transport, loopback, port, true)) {
            tls.setSoTimeout(timeoutMs);
            tls.startHandshake();
            byte[] exporter = Conscrypt.exportKeyingMaterial(
                    tls, PairingConnectionCtx.EXPORTED_KEY_LABEL, null, PairingConnectionCtx.EXPORT_KEY_SIZE);
            if (exporter == null) throw new SSLException("Pairing TLS key material unavailable");
            byte[] password = Arrays.copyOf(code, code.length + exporter.length);
            System.arraycopy(exporter, 0, password, code.length, exporter.length);
            PairingAuthCtx auth;
            try {
                auth = PairingAuthCtx.createAlice(password);
            } finally {
                Arrays.fill(password, (byte) 0);
                Arrays.fill(exporter, (byte) 0);
            }
            if (auth == null) throw new Failure(Reason.CRYPTO_UNAVAILABLE);
            try {
                exchange(tls, auth, peerInfo);
            } finally {
                auth.destroy();
            }
        }
    }

    private static void exchange(SSLSocket tls, PairingAuthCtx auth, byte[] peerInfo) throws IOException {
        DataInputStream input = new DataInputStream(tls.getInputStream());
        DataOutputStream output = new DataOutputStream(tls.getOutputStream());
        writePacket(output, SPAKE_MESSAGE, auth.getMsg());
        byte[] peerMessage = readPacket(input, SPAKE_MESSAGE);
        try {
            if (!auth.initCipher(peerMessage)) throw new Failure(Reason.INVALID_PROTOCOL);
        } catch (IllegalArgumentException e) {
            Failure failure = new Failure(Reason.INVALID_PROTOCOL);
            failure.initCause(e);
            throw failure;
        }
        byte[] encrypted = auth.encrypt(peerInfo);
        if (encrypted == null) throw new Failure(Reason.CRYPTO_UNAVAILABLE);
        writePacket(output, PEER_INFO, encrypted);
        byte[] peer;
        try {
            peer = auth.decrypt(readPacket(input, PEER_INFO));
        } catch (EOFException e) {
            Failure failure = new Failure(Reason.REJECTED);
            failure.initCause(e);
            throw failure;
        }
        if (peer == null) throw new Failure(Reason.REJECTED);
        if (peer.length != PEER_INFO_BYTES) throw new Failure(Reason.INVALID_PROTOCOL);
    }

    private static void writePacket(DataOutputStream output, int type, byte[] bytes) throws IOException {
        output.writeByte(VERSION);
        output.writeByte(type);
        output.writeInt(bytes.length);
        output.write(bytes);
        output.flush();
    }

    private static byte[] readPacket(DataInputStream input, int type) throws IOException {
        int version = input.readUnsignedByte();
        int actualType = input.readUnsignedByte();
        int size = input.readInt();
        if (version != VERSION || actualType != type || size < 1 || size > MAX_PAYLOAD) {
            throw new Failure(Reason.INVALID_PROTOCOL);
        }
        byte[] packet = new byte[size];
        input.readFully(packet);
        return packet;
    }

    private BoundedAdbPairing() {}
}
