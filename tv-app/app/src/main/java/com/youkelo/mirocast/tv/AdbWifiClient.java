package com.youkelo.mirocast.tv;

import android.content.Context;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;

/**
 * Lightweight pure-Java ADB over TCP/IP client for pushing and launching scrcpy-server.
 */
public class AdbWifiClient {

    private static final int A_CNXN = 0x4e584e43;
    private static final int A_AUTH = 0x48545541;
    private static final int A_OPEN = 0x4e45504f;
    private static final int A_OKAY = 0x59414b4f;
    private static final int A_CLSE = 0x45534c43;
    private static final int A_WRTE = 0x45545257;

    private static final int ADB_AUTH_TOKEN = 1;
    private static final int ADB_AUTH_SIGNATURE = 2;
    private static final int ADB_AUTH_RSAPUBLICKEY = 3;

    private static final int ADB_VERSION = 0x01000001;
    private static final int MAX_PAYLOAD = 256 * 1024;

    private final Context context;
    private Socket socket;
    private DataInputStream in;
    private DataOutputStream out;
    private int nextLocalId = 1;

    public AdbWifiClient(Context context) {
        this.context = context.getApplicationContext();
    }

    public void connect(String host, int port) throws IOException {
        socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), 8000);
        socket.setTcpNoDelay(true);
        in = new DataInputStream(socket.getInputStream());
        out = new DataOutputStream(socket.getOutputStream());

        KeyPair kp = loadOrCreateKeyPair();
        sendPacket(A_CNXN, ADB_VERSION, MAX_PAYLOAD, "host::mirocast-tv\0".getBytes(StandardCharsets.UTF_8));

        boolean sentSig = false;
        while (true) {
            AdbPacket pkt = readPacket();
            if (pkt.command == A_CNXN) {
                return;
            }
            if (pkt.command == A_AUTH && pkt.arg0 == ADB_AUTH_TOKEN) {
                if (!sentSig) {
                    sentSig = true;
                    byte[] sig = signToken(kp.getPrivate(), pkt.payload);
                    sendPacket(A_AUTH, ADB_AUTH_SIGNATURE, 0, sig);
                } else {
                    byte[] pub = encodeAdbPublicKey((RSAPublicKey) kp.getPublic());
                    sendPacket(A_AUTH, ADB_AUTH_RSAPUBLICKEY, 0, pub);
                }
            } else {
                throw new IOException("ADB handshake failed: cmd=0x" + Integer.toHexString(pkt.command));
            }
        }
    }

    public void pushAsset(String assetName, String remotePath) throws IOException {
        int localId = nextLocalId++;
        int remoteId = openStream(localId, "sync:");

        byte[] pathBytes = (remotePath + ",0755").getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream sendHeader = new ByteArrayOutputStream();
        sendHeader.write("SEND".getBytes(StandardCharsets.US_ASCII));
        sendHeader.write(intLe(pathBytes.length));
        sendHeader.write(pathBytes);
        writeStream(localId, remoteId, sendHeader.toByteArray());

        try (InputStream assetIn = context.getAssets().open(assetName)) {
            byte[] buf = new byte[32 * 1024];
            int read;
            while ((read = assetIn.read(buf)) != -1) {
                ByteArrayOutputStream chunk = new ByteArrayOutputStream(8 + read);
                chunk.write("DATA".getBytes(StandardCharsets.US_ASCII));
                chunk.write(intLe(read));
                chunk.write(buf, 0, read);
                writeStream(localId, remoteId, chunk.toByteArray());
            }
        }

        int mtime = (int) (System.currentTimeMillis() / 1000L);
        ByteArrayOutputStream done = new ByteArrayOutputStream(8);
        done.write("DONE".getBytes(StandardCharsets.US_ASCII));
        done.write(intLe(mtime));
        writeStream(localId, remoteId, done.toByteArray());

        // Wait for OKAY/CLSE
        while (true) {
            AdbPacket pkt = readPacket();
            if (pkt.command == A_WRTE && pkt.arg1 == localId) {
                sendPacket(A_OKAY, localId, pkt.arg0, new byte[0]);
                break;
            }
            if (pkt.command == A_CLSE && pkt.arg1 == localId) {
                break;
            }
        }
        sendPacket(A_CLSE, localId, remoteId, new byte[0]);
    }

    public int openShellAsync(String command) throws IOException {
        int localId = nextLocalId++;
        openStream(localId, "shell:" + command);
        return localId;
    }

    public int[] openLocalAbstract(String name) throws IOException {
        int localId = nextLocalId++;
        int remoteId = openStream(localId, "localabstract:" + name);
        return new int[]{localId, remoteId};
    }

    public byte[] readStreamChunk(int expectedLocalId, int remoteId) throws IOException {
        while (true) {
            AdbPacket pkt = readPacket();
            if (pkt.command == A_WRTE && pkt.arg1 == expectedLocalId) {
                sendPacket(A_OKAY, expectedLocalId, pkt.arg0, new byte[0]);
                return pkt.payload;
            }
            if (pkt.command == A_CLSE && pkt.arg1 == expectedLocalId) {
                return null;
            }
        }
    }

    public void close() {
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {
        }
    }

    private int openStream(int localId, String destination) throws IOException {
        byte[] dest = (destination + "\0").getBytes(StandardCharsets.UTF_8);
        sendPacket(A_OPEN, localId, 0, dest);
        while (true) {
            AdbPacket pkt = readPacket();
            if (pkt.command == A_OKAY && pkt.arg1 == localId) {
                return pkt.arg0;
            }
            if (pkt.command == A_CLSE && pkt.arg1 == localId) {
                throw new IOException("Remote rejected stream: " + destination);
            }
        }
    }

    private void writeStream(int localId, int remoteId, byte[] data) throws IOException {
        sendPacket(A_WRTE, localId, remoteId, data);
        while (true) {
            AdbPacket pkt = readPacket();
            if (pkt.command == A_OKAY && pkt.arg1 == localId) {
                return;
            }
        }
    }

    private synchronized void sendPacket(int cmd, int arg0, int arg1, byte[] payload) throws IOException {
        int crc = 0;
        for (byte b : payload) crc += (b & 0xFF);
        ByteBuffer hdr = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putInt(cmd);
        hdr.putInt(arg0);
        hdr.putInt(arg1);
        hdr.putInt(payload.length);
        hdr.putInt(crc);
        hdr.putInt(cmd ^ 0xffffffff);
        out.write(hdr.array());
        if (payload.length > 0) {
            out.write(payload);
        }
        out.flush();
    }

    private AdbPacket readPacket() throws IOException {
        byte[] hdrBytes = new byte[24];
        in.readFully(hdrBytes);
        ByteBuffer hdr = ByteBuffer.wrap(hdrBytes).order(ByteOrder.LITTLE_ENDIAN);
        int cmd = hdr.getInt();
        int arg0 = hdr.getInt();
        int arg1 = hdr.getInt();
        int len = hdr.getInt();
        hdr.getInt(); // crc
        hdr.getInt(); // magic
        byte[] payload = new byte[len];
        if (len > 0) {
            in.readFully(payload);
        }
        return new AdbPacket(cmd, arg0, arg1, payload);
    }

    private static byte[] intLe(int val) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(val).array();
    }

    private KeyPair loadOrCreateKeyPair() throws IOException {
        File privFile = new File(context.getFilesDir(), "adb_priv.key");
        File pubFile = new File(context.getFilesDir(), "adb_pub.key");
        try {
            if (privFile.exists() && pubFile.exists()) {
                byte[] privBytes = readAll(privFile);
                byte[] pubBytes = readAll(pubFile);
                KeyFactory kf = KeyFactory.getInstance("RSA");
                return new KeyPair(
                        kf.generatePublic(new X509EncodedKeySpec(pubBytes)),
                        kf.generatePrivate(new PKCS8EncodedKeySpec(privBytes))
                );
            }
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
            kpg.initialize(2048);
            KeyPair kp = kpg.generateKeyPair();
            writeAll(privFile, kp.getPrivate().getEncoded());
            writeAll(pubFile, kp.getPublic().getEncoded());
            return kp;
        } catch (Exception e) {
            throw new IOException("RSA key error", e);
        }
    }

    private static byte[] signToken(PrivateKey priv, byte[] token) throws IOException {
        try {
            Signature sig = Signature.getInstance("NONEwithRSA");
            sig.initSign(priv);
            // DigestInfo prefix for SHA-1 (standard ADB RSA auth)
            byte[] sha1Prefix = new byte[]{
                    0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
                    0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
            };
            byte[] padded = new byte[sha1Prefix.length + token.length];
            System.arraycopy(sha1Prefix, 0, padded, 0, sha1Prefix.length);
            System.arraycopy(token, 0, padded, sha1Prefix.length, token.length);
            sig.update(padded);
            return sig.sign();
        } catch (Exception e) {
            throw new IOException("Failed to sign ADB auth token", e);
        }
    }

    private static byte[] encodeAdbPublicKey(RSAPublicKey pub) {
        // Android ADB RSA public key struct (524 bytes) encoded as Base64 + " mirocast@tv\0"
        int modWords = 64; // 2048 / 32
        BigInteger n = pub.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = n.mod(r32).modInverse(r32).negate().mod(r32);
        BigInteger r = BigInteger.ONE.shiftLeft(2048);
        BigInteger rr = r.multiply(r).mod(n);

        ByteBuffer buf = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        buf.putInt(modWords);
        buf.putInt(n0inv.intValue());
        putBigIntWords(buf, n, modWords);
        putBigIntWords(buf, rr, modWords);
        buf.putInt(pub.getPublicExponent().intValue());

        String b64 = Base64.encodeToString(buf.array(), Base64.NO_WRAP) + " mirocast@tv\0";
        return b64.getBytes(StandardCharsets.UTF_8);
    }

    private static void putBigIntWords(ByteBuffer buf, BigInteger val, int words) {
        BigInteger mask = BigInteger.ONE.shiftLeft(32).subtract(BigInteger.ONE);
        BigInteger cur = val;
        for (int i = 0; i < words; i++) {
            buf.putInt(cur.and(mask).intValue());
            cur = cur.shiftRight(32);
        }
    }

    private static byte[] readAll(File f) throws IOException {
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int r = fis.read(b, off, b.length - off);
                if (r < 0) break;
                off += r;
            }
            return b;
        }
    }

    private static void writeAll(File f, byte[] data) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(data);
        }
    }

    private static class AdbPacket {
        final int command;
        final int arg0;
        final int arg1;
        final byte[] payload;

        AdbPacket(int command, int arg0, int arg1, byte[] payload) {
            this.command = command;
            this.arg0 = arg0;
            this.arg1 = arg1;
            this.payload = payload;
        }
    }
}
