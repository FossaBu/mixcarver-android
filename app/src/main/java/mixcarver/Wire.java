package mixcarver;

import javax.crypto.*;
import javax.crypto.spec.*;
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.spec.*;
import java.util.*;
import java.util.function.*;

/**
 * The connection between Mixcarver on a phone and on a computer. THE SAME FILE IS IN BOTH APPS: change both.
 *
 * The computer calls out on the local network every now and then, a phone that has something to do answers, and the computer connects to it. That way round no firewall has to be opened.
 * Pairing: a key exchange where the first side commits to its key before it sees the other one, so the six digits on both screens only match if nobody sits in between.
 * Later connections prove on both sides that they know the key from pairing, and use new keys each time. Everything after that is encrypted with AES-GCM.
 */
public final class Wire {
    private Wire() { }

    static final int PORT = 47620, NONCE = 16, CHUNK = 1 << 18;
    private static final int BIGGEST = CHUNK + 64;
    private static final byte[] CALL = ascii("MXB1"), ANSWER = ascii("MXA1");
    private static final SecureRandom RANDOM = new SecureRandom();

    /** The other device. key is 32 bytes that only the two know. id stays the same when a phone is paired again; computers have none. */
    public record Peer(String name, byte[] key, String id) { }

    static byte[] ascii(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    static byte[] random(int n) { byte[] b = new byte[n]; RANDOM.nextBytes(b); return b; }
    static byte[] join(byte[]... all) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] b : all) { o.write(b.length >> 8); o.write(b.length); o.write(b, 0, b.length); } // with lengths, so no two lists give the same bytes
        return o.toByteArray();
    }
    static byte[] mac(byte[] key, String use, byte[]... data) {
        try { Mac m = Mac.getInstance("HmacSHA256"); m.init(new SecretKeySpec(key, "HmacSHA256")); m.update(ascii(use)); m.update((byte) 0); return m.doFinal(join(data)); }
        catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    // ------------------------------------------------------------------ finding each other

    static byte[] call(byte[] nonce) { return ByteBuffer.allocate(20).put(CALL).put(nonce).array(); }
    /** The number in a call, or null if it is something else. */
    static byte[] called(byte[] b, int n) { return n == 20 && Arrays.equals(Arrays.copyOf(b, 4), CALL) ? Arrays.copyOfRange(b, 4, 20) : null; }

    /** With a key it is for one computer only. Without one the phone is waiting to be paired. */
    static byte[] answer(byte[] nonce, int port, byte[] key) {
        byte[] p = {(byte) (port >> 8), (byte) port};
        return ByteBuffer.allocate(39).put(ANSWER).put((byte) (key == null ? 'P' : 'W')).put(p).put(key == null ? new byte[32] : mac(key, "answer", nonce, p)).array();
    }
    /** The port, or 0 if this isn't an answer to that call from that phone. */
    static int answered(byte[] b, int n, byte[] nonce, byte[] key) {
        if (n != 39 || !Arrays.equals(Arrays.copyOf(b, 4), ANSWER) || b[4] != (key == null ? 'P' : 'W')) return 0;
        byte[] p = {b[5], b[6]};
        if (key != null && !MessageDigest.isEqual(Arrays.copyOfRange(b, 7, 39), mac(key, "answer", nonce, p))) return 0;
        return (b[5] & 255) << 8 | b[6] & 255;
    }

    /** The networks this device shares with others nearby. Mobile data isn't one. */
    static List<InterfaceAddress> networks() {
        List<InterfaceAddress> l = new ArrayList<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) try {
                if (!n.isUp() || n.isLoopback() || n.isPointToPoint() || n.getName().startsWith("rmnet")) continue;
                for (InterfaceAddress a : n.getInterfaceAddresses()) if (a.getAddress() instanceof Inet4Address && a.getBroadcast() != null && a.getNetworkPrefixLength() < 32) l.add(a);
            } catch (SocketException ignored) { /* it has just gone */ }
        } catch (SocketException ignored) { /* none */ }
        return l;
    }
    /** Only devices on the same Wi-Fi or cable are ever spoken to. */
    static boolean near(InetAddress a) {
        if (Boolean.getBoolean("wire.local") && a.isLoopbackAddress()) return true; // for the tests
        if (!(a instanceof Inet4Address)) return false;
        int x = ByteBuffer.wrap(a.getAddress()).getInt();
        for (InterfaceAddress n : networks()) { int bits = -1 << 32 - n.getNetworkPrefixLength(); if ((x & bits) == (ByteBuffer.wrap(n.getAddress().getAddress()).getInt() & bits)) return true; }
        return false;
    }

    // ------------------------------------------------------------------ keys

    private static KeyPair pair() throws GeneralSecurityException { KeyPairGenerator g = KeyPairGenerator.getInstance("EC"); g.initialize(new ECGenParameterSpec("secp256r1")); return g.generateKeyPair(); }
    private static byte[] agree(KeyPair mine, byte[] theirs) throws GeneralSecurityException {
        KeyAgreement a = KeyAgreement.getInstance("ECDH");
        a.init(mine.getPrivate());
        a.doPhase(KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(theirs)), true);
        return a.generateSecret();
    }
    private static void put(OutputStream o, byte[]... all) throws IOException { o.write(join(all)); o.flush(); }
    private static byte[] get(InputStream in) throws IOException {
        int n = in.read() << 8 | in.read();
        if (n < 0 || n > 1000) throw new IOException("The other device didn't answer as expected.");
        byte[] b = in.readNBytes(n);
        if (b.length < n) throw new EOFException("The connection was closed.");
        return b;
    }
    private static IOException wrong(Exception e) { return new IOException("The connection couldn't be secured.", e); }
    private static void check(byte[] a, byte[] b) throws IOException { if (!MessageDigest.isEqual(a, b)) throw new IOException("The other device isn't the one that was paired."); }

    /** A connection to a device that was paired before. Throws if it isn't that one. */
    static Line open(Socket s, byte[] key, boolean phone) throws IOException {
        s.setSoTimeout(8000); s.setTcpNoDelay(true);
        InputStream in = new BufferedInputStream(s.getInputStream(), 1 << 16); OutputStream out = s.getOutputStream();
        try {
            KeyPair mine = pair();
            byte[] me = mine.getPublic().getEncoded(), pc, ph;
            if (phone) { pc = get(in); ph = me; } else { put(out, me); pc = me; ph = get(in); }
            byte[] root = mac(key, "session", agree(mine, phone ? pc : ph), pc, ph);
            if (phone) { put(out, ph, mac(root, "phone")); check(get(in), mac(root, "computer")); }
            else { check(get(in), mac(root, "phone")); put(out, mac(root, "computer")); }
            return new Line(s, in, out, root, phone);
        } catch (GeneralSecurityException | RuntimeException e) { throw wrong(e); }
    }

    /** A connection between two devices that don't know each other yet. The key only counts once people have compared the code. */
    static Meeting meet(Socket s, boolean phone) throws IOException {
        s.setSoTimeout(8000); s.setTcpNoDelay(true);
        InputStream in = new BufferedInputStream(s.getInputStream(), 1 << 16); OutputStream out = s.getOutputStream();
        try {
            KeyPair mine = pair();
            byte[] me = mine.getPublic().getEncoded(), my = random(32), pc, ph, pcN, phN;
            if (phone) {
                byte[] promise = get(in);
                ph = me; phN = my;
                put(out, ph, phN);
                pc = get(in); pcN = get(in);
                check(promise, mac(pcN, "promise", pc));
            } else {
                pc = me; pcN = my;
                put(out, mac(pcN, "promise", pc));
                ph = get(in); phN = get(in);
                put(out, pc, pcN);
            }
            byte[] root = mac(agree(mine, phone ? pc : ph), "pair", pc, ph, pcN, phN);
            long n = ByteBuffer.wrap(mac(root, "code")).getLong() >>> 1;
            return new Meeting(new Line(s, in, out, mac(root, "talk"), phone), mac(root, "key"), String.format(Locale.ROOT, "%06d", n % 1_000_000));
        } catch (GeneralSecurityException | RuntimeException e) { throw wrong(e); }
    }
    record Meeting(Line line, byte[] key, String code) { }

    // ------------------------------------------------------------------ talking

    /** An encrypted connection. Messages are small JSON objects; files follow in pieces. */
    static final class Line implements Closeable {
        private final Socket socket;
        private final DataInputStream in;
        private final OutputStream out;
        private final SecretKeySpec mine, theirs;
        private long sent, got;

        private Line(Socket s, InputStream in, OutputStream out, byte[] root, boolean phone) {
            socket = s; this.in = new DataInputStream(in); this.out = out;
            SecretKeySpec p = new SecretKeySpec(mac(root, "from phone"), "AES"), c = new SecretKeySpec(mac(root, "from computer"), "AES");
            mine = phone ? p : c; theirs = phone ? c : p;
        }

        private static Cipher cipher(int mode, SecretKeySpec key, long n) throws GeneralSecurityException {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(mode, key, new GCMParameterSpec(128, ByteBuffer.allocate(12).putLong(4, n).array())); // each number is used once per key
            return c;
        }
        private synchronized void frame(char type, byte[] b, int n) throws IOException {
            try {
                Cipher c = cipher(Cipher.ENCRYPT_MODE, mine, sent++);
                byte[] o = new byte[4 + n + 1 + 16];
                int k = c.update(new byte[]{(byte) type}, 0, 1, o, 4);
                k += c.doFinal(b, 0, n, o, 4 + k);
                ByteBuffer.wrap(o).putInt(k);
                out.write(o, 0, 4 + k); out.flush();
            } catch (GeneralSecurityException e) { throw wrong(e); }
        }
        private byte[] frame() throws IOException {
            int n = in.readInt();
            if (n < 17 || n > BIGGEST) throw new IOException("The other device sent something unexpected.");
            byte[] b = new byte[n];
            in.readFully(b);
            try { return cipher(Cipher.DECRYPT_MODE, theirs, got++).doFinal(b); } catch (GeneralSecurityException e) { throw wrong(e); }
        }

        void wait(int seconds) throws IOException { socket.setSoTimeout(seconds * 1000); }

        void say(Object... keysAndValues) throws IOException {
            Map<String, Object> m = new LinkedHashMap<>();
            for (int i = 0; i < keysAndValues.length; i += 2) m.put((String) keysAndValues[i], keysAndValues[i + 1]);
            byte[] b = ascii(Json.write(m));
            if (b.length > CHUNK) throw new IOException("That message is too long.");
            frame('J', b, b.length);
        }
        Object hear() throws IOException {
            byte[] b = frame();
            if (b[0] != 'J') throw new IOException("The other device sent something unexpected.");
            try { return Json.parse(new String(b, 1, b.length - 1, StandardCharsets.UTF_8)); } catch (RuntimeException e) { throw new IOException("The other device sent something unexpected.", e); }
        }

        void send(Path f, long size, DoubleConsumer progress, BooleanSupplier cancel) throws IOException, InterruptedException {
            byte[] b = new byte[CHUNK];
            long done = 0;
            try (InputStream i = Files.newInputStream(f)) {
                for (int n; done < size && (n = i.readNBytes(b, 0, (int) Math.min(CHUNK, size - done))) > 0; ) {
                    if (cancel.getAsBoolean()) throw new InterruptedException("Cancelled");
                    frame('D', b, n); done += n; progress.accept(done / (double) size);
                }
            }
            if (done != size) throw new IOException("The file changed while it was being sent.");
        }
        void receive(Path f, long size, DoubleConsumer progress, BooleanSupplier cancel) throws IOException, InterruptedException {
            long done = 0;
            try (OutputStream o = Files.newOutputStream(f)) {
                while (done < size) {
                    if (cancel.getAsBoolean()) throw new InterruptedException("Cancelled");
                    byte[] b = frame();
                    if (b[0] != 'D' || done + b.length - 1 > size) throw new IOException("The other device sent something unexpected.");
                    o.write(b, 1, b.length - 1); done += b.length - 1; progress.accept(done / (double) size);
                }
            }
        }
        @Override public void close() { try { socket.close(); } catch (IOException ignored) { } }
    }
}
