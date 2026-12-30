package mixcarver;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.util.function.*;

/** Fetches pages, pictures and files. */
public final class Net {
    private Net() { }

    static final class Status extends IOException { final int code; Status(int c, String host) { super(host + " answered " + c); code = c; } }

    static HttpURLConnection open(String url, int seconds) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000); c.setReadTimeout(seconds * 1000);
        c.setRequestProperty("User-Agent", "Mixcarver");
        return c;
    }

    static byte[] get(String url, int seconds) throws IOException {
        HttpURLConnection c = open(url, seconds);
        try {
            if (c.getResponseCode() != 200) throw new Status(c.getResponseCode(), c.getURL().getHost());
            try (InputStream in = c.getInputStream()) { return all(in); }
        } finally { c.disconnect(); }
    }

    static byte[] all(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[1 << 14];
        for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
        return o.toByteArray();
    }

    /** Fills as much of b as there is. */
    static int fill(InputStream in, byte[] b, int len) throws IOException { int k = 0; for (int n; k < len && (n = in.read(b, k, len - k)) > 0; ) k += n; return k; }

    /** Where an address leads. */
    static String redirect(String url) throws IOException {
        HttpURLConnection c = open(url, 20);
        try {
            c.setInstanceFollowRedirects(false);
            String l = c.getHeaderField("Location");
            if (l == null) throw new Status(c.getResponseCode(), c.getURL().getHost());
            return l;
        } finally { c.disconnect(); }
    }

    /** Downloads a file and checks it. One that was cut short goes on from where it was, because phones lose their connection often. */
    static void file(String url, Path to, String sha256, BiConsumer<Long, Long> status, BooleanSupplier cancel) throws IOException, InterruptedException {
        Path part = to.resolveSibling(to.getFileName() + ".part");
        for (int tries = 1; ; tries++) {
            long have = Files.exists(part) ? Files.size(part) : 0;
            HttpURLConnection c = null;
            try {
                c = open(url, 30);
                c.setRequestProperty("Accept-Encoding", "identity");
                if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
                int code = c.getResponseCode();
                if (code == 416) { Files.delete(part); continue; }
                if (code != 200 && code != 206) throw new Status(code, c.getURL().getHost());
                if (code == 200) have = 0;
                long all = c.getContentLengthLong() < 0 ? -1 : have + c.getContentLengthLong();
                try (InputStream in = c.getInputStream(); OutputStream o = Files.newOutputStream(part, StandardOpenOption.CREATE, have > 0 ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                    byte[] b = new byte[1 << 16];
                    long said = 0;
                    for (int n; (n = in.read(b)) > 0; ) {
                        if (cancel.getAsBoolean()) throw new InterruptedException("Cancelled");
                        o.write(b, 0, n); have += n;
                        if (System.nanoTime() - said > 200_000_000L) { said = System.nanoTime(); status.accept(have, all); }
                    }
                }
                if (all > 0 && have < all) throw new IOException("The connection was lost.");
                break;
            } catch (IOException e) {
                if (tries >= 4 || e instanceof Status s && s.code < 500) throw e;
                for (int i = 0; i < 20 * tries; i++) { if (cancel.getAsBoolean()) throw new InterruptedException("Cancelled"); Thread.sleep(100); }
            } finally { if (c != null) c.disconnect(); }
        }
        if (!hash(part).equalsIgnoreCase(sha256)) { Files.delete(part); throw new IOException("The download does not match its published checksum, so it was not installed. Try again."); }
        Files.move(part, to, StandardCopyOption.REPLACE_EXISTING);
    }

    private static String hash(Path p) throws IOException {
        try (InputStream in = Files.newInputStream(p)) {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] b = new byte[1 << 16];
            for (int n; (n = in.read(b)) > 0; ) d.update(b, 0, n);
            return hex(d.digest());
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x : b) s.append(String.format(java.util.Locale.ROOT, "%02x", x & 255)); return s.toString(); }
}
