package local.tv.hjem;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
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
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

import javax.crypto.Cipher;

/**
 * Tiny adb client to the TV's own adbd (127.0.0.1:5555, network debugging is on: persist.adb.tcp.port=5555).
 * Lets Hjem do what only the laptop could: enable/disable packages, set the home app ("Gammel menu" / "Ny menu").
 * First use: the TV asks "Tillad fejlfinding?" once; tick "Tillad altid" and the key is remembered.
 */
final class LocalAdb {
    static final String TAG = "HjemAdb";
    private static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f, OKAY = 0x59414b4f,
            CLSE = 0x45534c43, WRTE = 0x45545257;
    private static final byte[] SHA1_PREFIX = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};

    private final Socket sock;
    private final DataInputStream in;
    private final OutputStream out;

    private LocalAdb(Socket s) throws IOException {
        sock = s;
        in = new DataInputStream(s.getInputStream());
        out = s.getOutputStream();
    }

    /** Runs one shell command line on the TV (as the shell user) and returns its output. waitAuthMs: how long to
     *  wait for someone to accept the "allow debugging" prompt on first use. */
    static String shell(Context c, String cmd, int waitAuthMs) throws Exception {
        KeyPair kp = key(c);
        Socket s = new Socket();
        s.connect(new InetSocketAddress("127.0.0.1", 5555), 3000);
        try {
            LocalAdb a = new LocalAdb(s);
            a.connect(kp, waitAuthMs);
            return a.run(cmd);
        } finally { try { s.close(); } catch (IOException ignored) { } }
    }

    private void connect(KeyPair kp, int waitAuthMs) throws Exception {
        sock.setSoTimeout(5000);
        send(CNXN, 0x01000000, 256 * 1024, "host::hjem\0".getBytes(StandardCharsets.UTF_8));
        boolean signed = false;
        while (true) {
            int[] h = new int[6];
            byte[] d = read(h);
            if (h[0] == CNXN) { sock.setSoTimeout(120_000); return; } // per read: long commands report as they go (Switcher)
            if (h[0] != AUTH || h[1] != 1) throw new IOException("unexpected " + Integer.toHexString(h[0]));
            if (!signed) {
                signed = true;
                send(AUTH, 2, 0, sign(kp.getPrivate(), d));
            } else {
                Log.i(TAG, "key not known yet: asking on screen");
                send(AUTH, 3, 0, (pubKey((RSAPublicKey) kp.getPublic()) + " hjem@tv\0").getBytes(StandardCharsets.UTF_8));
                sock.setSoTimeout(waitAuthMs); // someone must press "Tillad" on the TV
            }
        }
    }

    private String run(String cmd) throws Exception {
        send(OPEN, 1, 0, ("shell:" + cmd + "\0").getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream res = new ByteArrayOutputStream();
        int remote = 0;
        while (true) {
            int[] h = new int[6];
            byte[] d = read(h);
            if (h[0] == OKAY) remote = h[1];
            else if (h[0] == WRTE) { res.write(d); send(OKAY, 1, h[1], new byte[0]); }
            else if (h[0] == CLSE) { send(CLSE, 1, remote, new byte[0]); break; }
        }
        return res.toString("UTF-8");
    }

    private void send(int cmd, int a0, int a1, byte[] data) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(24 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        int sum = 0;
        for (byte x : data) sum += x & 0xff;
        b.putInt(cmd).putInt(a0).putInt(a1).putInt(data.length).putInt(sum).putInt(~cmd).put(data);
        out.write(b.array());
        out.flush();
    }

    private byte[] read(int[] h) throws IOException {
        byte[] hb = new byte[24];
        in.readFully(hb);
        ByteBuffer b = ByteBuffer.wrap(hb).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 6; i++) h[i] = b.getInt();
        byte[] d = new byte[h[3]];
        in.readFully(d);
        return d;
    }

    private static byte[] sign(PrivateKey k, byte[] token) throws Exception {
        Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        c.init(Cipher.ENCRYPT_MODE, k);
        byte[] m = new byte[SHA1_PREFIX.length + token.length];
        System.arraycopy(SHA1_PREFIX, 0, m, 0, SHA1_PREFIX.length);
        System.arraycopy(token, 0, m, SHA1_PREFIX.length, token.length);
        return c.doFinal(m);
    }

    /** adb's own public key format (android_pubkey): words, n0inv, modulus LE, R^2 mod n LE, exponent; base64. */
    private static String pubKey(RSAPublicKey k) {
        BigInteger n = k.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = n.mod(r32).modInverse(r32).negate().mod(r32);
        BigInteger rr = BigInteger.ONE.shiftLeft(4096).mod(n);
        ByteBuffer b = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(64).putInt(n0inv.intValue()).put(le(n)).put(le(rr)).putInt(k.getPublicExponent().intValue());
        return Base64.encodeToString(b.array(), Base64.NO_WRAP);
    }

    private static byte[] le(BigInteger v) {
        byte[] be = v.toByteArray(), o = new byte[256];
        for (int i = 0; i < 256 && i < be.length; i++) o[i] = be[be.length - 1 - i];
        return o;
    }

    private static synchronized KeyPair key(Context c) throws Exception {
        File pri = new File(c.getFilesDir(), "adbkey"), pub = new File(c.getFilesDir(), "adbkey.pub");
        KeyFactory f = KeyFactory.getInstance("RSA");
        if (pri.exists() && pub.exists())
            return new KeyPair(f.generatePublic(new X509EncodedKeySpec(readAll(pub))),
                    f.generatePrivate(new PKCS8EncodedKeySpec(readAll(pri))));
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        KeyPair kp = g.generateKeyPair();
        try (FileOutputStream o = new FileOutputStream(pri)) { o.write(kp.getPrivate().getEncoded()); }
        try (FileOutputStream o = new FileOutputStream(pub)) { o.write(kp.getPublic().getEncoded()); }
        return kp;
    }

    private static byte[] readAll(File f) throws IOException {
        try (InputStream i = new FileInputStream(f)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = i.read(buf)) > 0; ) o.write(buf, 0, n);
            return o.toByteArray();
        }
    }
}
