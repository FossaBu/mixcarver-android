package mixcarver;

import mixcarver.Model.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** The first seconds of a song behind a link, in low quality, to hear quickly whether it is the right one. */
public final class Taste {
    private Taste() { }

    static final int SECONDS = 30;
    private static Path dir;

    private static synchronized Path dir() throws IOException {
        if (dir == null || !Files.isDirectory(dir)) { dir = Files.createTempDirectory("mixcarver-start-"); dir.toFile().deleteOnExit(); }
        return dir;
    }

    /** What to play: the song itself if it is here already, or else its first seconds, which are downloaded once. */
    static Path get(Item it, BooleanSupplier stop) throws IOException, InterruptedException {
        if (it.file != null) return it.file;
        if (it.heard(false)) return it.audio;
        Path had = it.start;
        if (had != null && Files.exists(had)) return had;
        long end = System.nanoTime() + 60_000_000_000L;
        BooleanSupplier cancel = () -> stop.getAsBoolean() || System.nanoTime() > end;
        Path work = Files.createTempDirectory(dir(), "part");
        try {
            Path out = dir().resolve(work.getFileName() + ".mka");
            out.toFile().deleteOnExit();
            Path json = YouTube.known(it);
            if (json != null) try { fetch(it, new String(Files.readAllBytes(json), StandardCharsets.UTF_8), json, work, out, cancel); } catch (IOException e) { json = null; } // what was read earlier no longer works, so ask again
            // YouTube sometimes refuses a perfectly good link; asking again gets a fresh one
            for (int left = it.page == null ? 2 : 1; json == null; left--) {
                String s = YouTube.raw(List.of("-j", "--no-playlist", "--", it.link()), cancel);
                try { fetch(it, s, json = Files.write(work.resolve("song.json"), s.getBytes(StandardCharsets.UTF_8)), work, out, cancel); }
                catch (IOException e) { if (left <= 1) throw e; json = null; }
            }
            it.start = out;
            return out;
        } catch (InterruptedException e) {
            if (stop.getAsBoolean()) throw e;
            throw new IOException(Trouble.SLOW);
        } finally { Exporter.deleteTree(work); }
    }

    private static void fetch(Item it, String answer, Path json, Path work, Path out, BooleanSupplier cancel) throws IOException, InterruptedException {
        Object o;
        try { o = Json.parse(answer); } catch (RuntimeException e) { throw new IOException("Couldn't understand the site's answer."); }
        Object f = lowest(o);
        // The beginning of the file is all it takes, where a site has the song as one file
        if (f != null) try {
            double rate = rate(o, f);
            Path part = work.resolve("part");
            part(Json.str(f, "url"), f, part, enough(rate), YouTube.num(o, "duration"), cancel);
            if (trim(part, out, cancel)) return;
        } catch (IOException e) { if (it.page == null) throw e; /* elsewhere the other way, then; YouTube makes that one crawl */ }
        List<String> cmd = YouTube.base();
        cmd.addAll(List.of("--ffmpeg-location", Tools.need("ffmpeg").toString(), "-f", "worstaudio[abr>=40]/worstaudio/worst", "--no-playlist", "--no-mtime", "--fixup", "never",
                "--download-sections", "*0-" + SECONDS, "-P", work.toString(), "-o", "audio.%(ext)s", "--load-info-json", json.toString()));
        Tools.run(cmd, l -> { }, cancel);
        try (var st = Files.newDirectoryStream(work, "audio.*")) { for (Path p : st) if (trim(p, out, cancel)) return; }
        throw new IOException("The start of this song couldn't be played.");
    }

    /** The smallest sound that is still good enough to judge a song by, from those that are one plain file. */
    private static Object lowest(Object o) {
        Object best = null;
        double least = Double.MAX_VALUE;
        List<Object> all = YouTube.list(o, "formats");
        if (all != null) for (Object f : all) {
            String how = String.valueOf(Json.str(f, "protocol")), url = Json.str(f, "url");
            if (url == null || !how.matches("https?") || "none".equals(Json.str(f, "acodec")) || Json.bool(f, "has_drm")) continue;
            double r = rate(o, f);
            if (r < 40) r += 1000; // worse than it needs to be
            String pic = Json.str(f, "vcodec");
            if (pic != null && !pic.equals("none")) r += 5000;
            if (r < least) { least = r; best = f; }
        }
        return best;
    }

    /** How much of the file to get, with room for what comes before the sound. */
    private static int enough(double rate) { return (int) Math.min(4_000_000, rate * 125 * (SECONDS + 2) + 200_000); }

    /** The same, from what the answer says about the size of the whole file: "bytes 0-999/123456". */
    private static int enough(int most, String range, double seconds) {
        if (range == null || seconds <= 0 || !range.matches(".*/\\d{1,15}")) return most;
        return Math.min(most, enough(Long.parseLong(range.substring(range.lastIndexOf('/') + 1)) / seconds / 125));
    }

    /** In kilobits a second. */
    private static double rate(Object o, Object f) {
        double r = YouTube.num(f, "tbr"), size = YouTube.num(f, "filesize"), long_ = YouTube.num(o, "duration");
        if (r <= 0) r = YouTube.num(f, "abr");
        if (r <= 0 && size > 0 && long_ > 0) r = size / long_ / 125;
        return r > 0 ? r : 320;
    }

    /** Whether there was sound in it. */
    private static boolean trim(Path from, Path out, BooleanSupplier cancel) throws IOException, InterruptedException {
        try { Tools.run(List.of(Tools.need("ffmpeg").toString(), "-loglevel", "error", "-nostdin", "-y", "-i", from.toString(), "-map", "0:a:0", "-t", String.valueOf(SECONDS), "-c", "copy", out.toString()), l -> { }, cancel); }
        catch (IOException e) { /* the end is missing, which some kinds complain about */ }
        return Files.exists(out) && Files.size(out) > 20_000;
    }

    private static void part(String url, Object f, Path to, int most, double seconds, BooleanSupplier cancel) throws IOException, InterruptedException {
        Map<String, String> head = new LinkedHashMap<>();
        if (f instanceof Map<?, ?> m && m.get("http_headers") instanceof Map<?, ?> h) h.forEach((k, v) -> head.put(String.valueOf(k), String.valueOf(v)));
        head.put("Range", "bytes=0-" + (most - 1));
        HttpURLConnection c = Net.open(url, 15);
        head.forEach(c::setRequestProperty);
        try (InputStream in = c.getInputStream()) {
            if (c.getResponseCode() / 100 != 2) throw new IOException("The site answered " + c.getResponseCode() + ".");
            copy(in, to, enough(most, c.getHeaderField("Content-Range"), seconds), cancel);
        } finally { c.disconnect(); }
    }

    private static void copy(InputStream in, Path to, int most, BooleanSupplier cancel) throws IOException, InterruptedException {
        try (OutputStream out = Files.newOutputStream(to)) {
            byte[] b = new byte[16384];
            for (int n, left = most; left > 0 && (n = in.read(b, 0, Math.min(b.length, left))) > 0; left -= n) {
                if (cancel.getAsBoolean()) throw new InterruptedException("Cancelled");
                out.write(b, 0, n);
            }
        }
    }
}
