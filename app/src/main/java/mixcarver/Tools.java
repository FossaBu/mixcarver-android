package mixcarver;

import android.content.Context;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.*;

/**
 * Finds, unpacks and runs the helper programs: yt-dlp, ffmpeg and QuickJS (which yt-dlp needs for YouTube). They come with the app.
 * Only yt-dlp is ever replaced, because sites change often.
 */
public final class Tools {
    private Tools() { }

    static final List<String> NAMES = List.of("yt-dlp", "ffmpeg", "qjs");
    static volatile Path HOME, OWN;
    /** What a copy goes in while it is being made. */
    static volatile Path TMP;
    private static volatile Path programs, unpacked;
    private static volatile boolean ready;

    /** Where everything lives. Quick, so it can be called at the start. */
    static void home(Context c) {
        HOME = c.getFilesDir().toPath();
        OWN = c.getNoBackupFilesDir().toPath().resolve("engine");
        TMP = c.getCacheDir().toPath();
        programs = Paths.get(c.getApplicationInfo().nativeLibraryDir);
        unpacked = OWN.resolve("unpacked");
        System.setProperty("java.io.tmpdir", TMP.toString());
    }

    /** Unpacks what the programs need, once after each installation. Takes a few seconds, so never call it from the screen's own thread. */
    static synchronized void prepare(Context c) throws IOException {
        if (ready) return;
        String now;
        try { now = String.valueOf(c.getPackageManager().getPackageInfo(c.getPackageName(), 0).lastUpdateTime); } catch (android.content.pm.PackageManager.NameNotFoundException e) { throw new IOException(e); }
        Path stamp = OWN.resolve("unpacked.txt");
        if (!Files.exists(stamp) || !text(stamp).equals(now)) {
            Files.deleteIfExists(stamp);
            Exporter.deleteTree(unpacked);
            for (String z : List.of("python", "ffmpeg")) unzip(programs.resolve("lib" + z + ".zip.so"), unpacked.resolve(z));
            // The one that came with the app, unless the user already has a newer one
            String mine; try (InputStream in = c.getAssets().open("yt-dlp.version")) { mine = new String(Net.all(in), StandardCharsets.UTF_8).trim(); }
            if (version().compareTo(mine) < 0 || !Files.exists(code(version()).resolve("yt-dlp"))) {
                byte[] b; try (InputStream in = c.getAssets().open("yt-dlp.bin")) { b = Net.all(in); }
                starter(c); put(b, mine);
            } else { starter(c); write(code(version()).resolve("yt-dlp"), start); }
            write(stamp, now);
        }
        starter(c);
        ready = true;
    }

    private static String start;
    private static void starter(Context c) throws IOException { if (start == null) try (InputStream in = c.getAssets().open("run.py")) { start = new String(Net.all(in), StandardCharsets.UTF_8); } }

    /** Each version has a folder of its own, so one can be put in place while another is still running. */
    private static Path code(String version) { return OWN.resolve("yt-dlp-" + version); }

    static boolean ready() { return ready; }

    /** Unpacks a yt-dlp and makes it the one in use. The file is a zip with a line of text in front. */
    private static void put(byte[] b, String version) throws IOException {
        int at = 0;
        while (at + 4 <= b.length && !(b[at] == 'P' && b[at + 1] == 'K' && b[at + 2] == 3 && b[at + 3] == 4)) at++;
        Path to = code(version), part = OWN.resolve("unpacking");
        Exporter.deleteTree(part);
        try (var z = new java.util.zip.ZipInputStream(new ByteArrayInputStream(b, at, b.length - at))) {
            for (java.util.zip.ZipEntry e; (e = z.getNextEntry()) != null; ) {
                Path p = part.resolve(e.getName()).normalize();
                if (!p.startsWith(part)) throw new IOException("The engine is damaged.");
                if (e.isDirectory()) continue;
                Files.createDirectories(p.getParent());
                Files.copy(z, p);
            }
        }
        if (!Files.isDirectory(part.resolve("yt_dlp"))) throw new IOException("The engine is damaged.");
        write(part.resolve("yt-dlp"), start);
        Exporter.deleteTree(to);
        Files.move(part, to);
        write(OWN.resolve("yt-dlp.txt"), version);
    }
    /** The date of the yt-dlp in use, such as 2026.12.12. */
    static String version() { try { return text(OWN.resolve("yt-dlp.txt")).trim(); } catch (IOException e) { return ""; } }

    static String text(Path p) throws IOException { return new String(Files.readAllBytes(p), StandardCharsets.UTF_8); }
    static void write(Path p, String s) throws IOException { Files.write(p, s.getBytes(StandardCharsets.UTF_8)); }

    static Path find(String name) {
        Path p = name.equals("yt-dlp") ? code(version()).resolve(name) : programs.resolve("lib" + name + ".so");
        return ready && Files.isRegularFile(p) ? p : null;
    }
    static List<String> missing(List<String> names) { return names.stream().filter(n -> find(n) == null).collect(java.util.stream.Collectors.toList()); }
    static Path need(String name) throws IOException {
        Path p = find(name);
        if (p == null) throw new IOException(ready ? name + " is missing. Install Mixcarver again." : "Mixcarver is still getting ready. Try again in a moment.");
        return p;
    }

    /** Java's own zip reader doesn't tell which entries are links, and Python needs them. */
    private static void unzip(Path zip, Path to) throws IOException {
        Files.createDirectories(to);
        Set<String> links = new HashSet<>();
        try (RandomAccessFile f = new RandomAccessFile(zip.toFile(), "r")) {
            int tail = (int) Math.min(f.length(), 65557);
            byte[] b = new byte[tail];
            f.seek(f.length() - tail); f.readFully(b);
            int e = tail - 22;
            while (e >= 0 && num(b, e, 4) != 0x06054b50L) e--;
            if (e < 0) throw new IOException("The engine is damaged. Install Mixcarver again.");
            byte[] d = new byte[(int) num(b, e + 12, 4)];
            f.seek(num(b, e + 16, 4)); f.readFully(d);
            for (int i = 0; i + 46 <= d.length && num(d, i, 4) == 0x02014b50L; ) {
                int n = (int) num(d, i + 28, 2);
                if ((num(d, i + 38, 4) >> 16 & 0xF000) == 0xA000) links.add(new String(d, i + 46, n, StandardCharsets.UTF_8));
                i += 46 + n + (int) num(d, i + 30, 2) + (int) num(d, i + 32, 2);
            }
        }
        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(zip.toFile())) {
            for (var all = z.entries(); all.hasMoreElements(); ) {
                var e = all.nextElement();
                Path p = to.resolve(e.getName()).normalize();
                if (!p.startsWith(to)) throw new IOException("The engine is damaged.");
                if (e.isDirectory()) { Files.createDirectories(p); continue; }
                Files.createDirectories(p.getParent());
                try (InputStream in = z.getInputStream(e)) {
                    if (links.contains(e.getName())) Files.createSymbolicLink(p, Paths.get(new String(Net.all(in), StandardCharsets.UTF_8)));
                    else Files.copy(in, p);
                }
            }
        }
    }
    private static long num(byte[] b, int at, int n) { long v = 0; for (int i = n - 1; i >= 0; i--) v = v << 8 | b[at + i] & 255; return v; }

    // ------------------------------------------------------------------ running

    /** Runs a program, feeding stdout lines to onLine. Throws with the program's own error text if it fails. */
    static void run(List<String> cmd, Consumer<String> onLine, BooleanSupplier cancel) throws IOException, InterruptedException { run(cmd, Map.of(), onLine, l -> { }, cancel); }

    /** A program ready to start: yt-dlp needs Python in front of it, and all of them need to know where their libraries are. */
    static ProcessBuilder program(List<String> cmd) {
        boolean python = cmd.get(0).endsWith("/yt-dlp");
        List<String> c = new ArrayList<>(cmd);
        if (python) c.add(0, programs.resolve("libpython.so").toString());
        ProcessBuilder pb = new ProcessBuilder(c);
        Map<String, String> e = pb.environment();
        String py = unpacked.resolve("python/usr").toString(), ff = unpacked.resolve("ffmpeg/usr/lib").toString();
        e.put("LD_LIBRARY_PATH", python ? py + "/lib:" + ff : ff + ":" + py + "/lib");
        e.put("PYTHONHOME", py);
        e.put("SSL_CERT_FILE", py + "/etc/tls/cert.pem");
        e.put("PATH", System.getenv("PATH") + ":" + programs);
        e.put("HOME", OWN.toString());
        e.put("TMPDIR", TMP.toString());
        e.put("PYTHONUTF8", "1");
        return pb;
    }

    static void run(List<String> cmd, Map<String, String> env, Consumer<String> onLine, Consumer<String> onErr, BooleanSupplier cancel) throws IOException, InterruptedException {
        ProcessBuilder pb = program(cmd);
        pb.environment().putAll(env);
        Process p = pb.start();
        p.getOutputStream().close();
        StringBuffer err = new StringBuffer();
        Thread out = reader(p.getInputStream(), onLine);
        Thread er = reader(p.getErrorStream(), l -> { onErr.accept(l); if (err.length() < 20000) err.append(l).append('\n'); });
        try {
            while (!p.waitFor(100, TimeUnit.MILLISECONDS))
                if (cancel.getAsBoolean()) throw new InterruptedException("Cancelled");
            out.join(5000); er.join(1000);
        } finally {
            if (p.isAlive()) { kill(p); p.waitFor(5, TimeUnit.SECONDS); }
        }
        if (p.exitValue() != 0) throw new IOException(message(err.toString(), p.exitValue()));
    }

    /** Stops a program and what it started itself, such as the ffmpeg that yt-dlp uses for some sites. */
    static void kill(Process p) {
        var m = java.util.regex.Pattern.compile("pid=(\\d+)").matcher(p.toString());
        if (m.find()) for (int c : children(Integer.parseInt(m.group(1)))) android.os.Process.killProcess(c);
        p.destroyForcibly();
    }

    private static List<Integer> children(int pid) {
        Map<Integer, List<Integer>> all = new HashMap<>();
        File[] d = new File("/proc").listFiles((x, n) -> n.matches("\\d+"));
        if (d != null) for (File f : d) try { // only our own programs can be read here
            String s = text(f.toPath().resolve("stat"));
            all.computeIfAbsent(Integer.parseInt(s.substring(s.lastIndexOf(')') + 4).split(" ")[0]), k -> new ArrayList<>()).add(Integer.parseInt(f.getName()));
        } catch (IOException | RuntimeException ignored) { }
        List<Integer> out = new ArrayList<>(all.getOrDefault(pid, List.of()));
        for (int i = 0; i < out.size(); i++) out.addAll(all.getOrDefault(out.get(i), List.of()));
        return out;
    }

    private static Thread reader(InputStream in, Consumer<String> f) {
        Thread t = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                for (String l; (l = r.readLine()) != null; ) f.accept(l);
            } catch (IOException ignored) { }
        }, "tool-output");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static String message(String err, int code) {
        String last = null, before = null;
        for (String l : err.split("\n")) {
            if (l.startsWith("ERROR:")) return l.substring(6).trim();
            if (!l.trim().isEmpty() && !l.startsWith("WARNING")) { before = last; last = l.trim(); }
        }
        return last == null ? "The program stopped with code " + code : last.startsWith("Caused by") && before != null ? before + " " + last : last;
    }

    /** Clears what an earlier run left behind because it was ended suddenly. */
    static void sweep() {
        for (String k : List.of("mixcarver-*", "stems-*", "tags-*"))
            try (var st = Files.newDirectoryStream(TMP, k)) { for (Path p : st) Exporter.deleteTree(p); } catch (IOException | DirectoryIteratorException ignored) { }
        String now = "yt-dlp-" + version();
        try (var st = Files.newDirectoryStream(OWN, "yt-dlp-*")) { for (Path p : st) if (!p.getFileName().toString().equals(now)) Exporter.deleteTree(p); } catch (IOException | DirectoryIteratorException ignored) { }
        // Solved YouTube players: a new one comes out every few days, and only the latest are of use.
        File[] old = OWN.resolve(".cache/yt-dlp/challenge-solver").toFile().listFiles();
        if (old == null) return;
        Arrays.sort(old, Comparator.comparingLong(File::lastModified).reversed());
        for (int i = 4; i < old.length; i++) old[i].delete();
    }

    // ------------------------------------------------------------------ a newer yt-dlp

    private static final String LATEST = "https://github.com/yt-dlp/yt-dlp/releases/latest";

    /** Gets the newest official yt-dlp and checks it against its published SHA-256. Returns what to tell the user. */
    static String update(BiConsumer<String, Double> status, BooleanSupplier cancel) throws IOException, InterruptedException {
        status.accept("Looking for a newer yt-dlp…", -1.0);
        String at = Net.redirect(LATEST), v = at.substring(at.lastIndexOf('/') + 1);
        if (!v.matches("\\d{4}\\.\\d\\d\\.\\d\\d.*")) throw new IOException("GitHub gave an answer the app can't read.");
        if (v.equals(version())) return "The engine is up to date (yt-dlp " + v + ").";
        String base = LATEST.replace("/latest", "/download/") + v + "/", want = checksum(new String(Net.get(base + "SHA2-256SUMS", 30), StandardCharsets.UTF_8), "yt-dlp");
        if (want == null) throw new IOException("No published checksum found for yt-dlp, so it was not installed.");
        Path part = OWN.resolve("yt-dlp.new");
        Files.deleteIfExists(part);
        Net.file(base + "yt-dlp", part, want, (n, all) -> status.accept(String.format("Getting yt-dlp · %.1f MB", n / 1e6), all > 0 ? (double) n / all : -1), cancel);
        put(Files.readAllBytes(part), v);
        Files.deleteIfExists(part);
        return "The engine is now up to date (yt-dlp " + v + ").";
    }

    static String checksum(String body, String file) {
        for (String l : body.split("\\R")) {
            String[] p = l.trim().split("\\s+");
            if (p.length == 2 && p[0].matches("[0-9a-fA-F]{64}") && p[1].replaceFirst("^\\*", "").equals(file)) return p[0];
        }
        return null;
    }
}
