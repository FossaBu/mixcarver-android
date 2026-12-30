package mixcarver;

import mixcarver.Model.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;

/** Turns one song into tagged files: whole, or a mix cut into tracks. It comes from a link or from a file on this phone, which is never changed. */
public final class Exporter {
    public enum Format {
        SAME("Same as the file (no quality loss)"), MP3_320("MP3 320 kbps"), MP3_V0("MP3 V0 (smaller)"), FLAC("FLAC (lossless)");
        final String label;
        Format(String l) { label = l; }
        @Override public String toString() { return label; }

        String label(boolean link) { return !link ? label : this == SAME ? "M4A (original AAC audio)" : label; }
        /** Uncompressed files become FLAC, which sounds identical and can hold tags. source is null for a link. */
        String ext(Path source) {
            if (this == FLAC) return "flac";
            if (this != SAME) return "mp3";
            if (source == null) return "m4a"; // a link: most sites offer it, and it can hold tags and a cover
            return switch (Media.ext(source)) { case "mp3" -> "mp3"; case "m4a", "aac" -> "m4a"; case "ogg" -> "ogg"; case "opus" -> "opus"; default -> "flac"; };
        }

        List<String> codec(String ext, Path source) {
            return switch (this) {
                case MP3_320 -> List.of("-c:a", "libmp3lame", "-b:a", "320k");
                case MP3_V0 -> List.of("-c:a", "libmp3lame", "-q:a", "0");
                case FLAC -> List.of("-c:a", "flac");
                case SAME -> ext.equals("flac") ? List.of("-c:a", "flac") : ext.equals("m4a") && !Set.of("m4a", "aac").contains(Media.ext(source)) ? List.of("-c:a", "aac", "-b:a", "256k") : List.of("-c:a", "copy");
            };
        }
    }

    public static final class Options {
        Path outDir;
        Format format = Format.SAME;
        Cover.Mode art = Cover.Mode.OWN;
        boolean square = false;
        boolean split = true, full = false, skip = true;
        String pattern = "{nn} - {artist} - {title}";
        double shift = 0;
        int written; // counts the files really written
        Path last;   // the folder of the latest file or mix
    }

    /** One output track. end is null when it runs to the end of the file. */
    public record Seg(int number, double start, Double end, String artist, String title, boolean on, Mark mark) {
        String display() { return artist == null || artist.isBlank() ? title : artist + " - " + title; }
    }

    static List<Seg> segments(Item it, double shift) {
        List<Mark> ms = new ArrayList<>(it.marks());
        ms.sort(Comparator.comparingDouble(m -> m.start));
        List<Double> starts = new ArrayList<>();
        List<Mark> kept = new ArrayList<>();
        for (Mark m : ms) {
            double s = Math.max(0, m.start + shift);
            if (starts.isEmpty() && s <= 5) s = 0; // the first track takes in any few seconds before it
            if (!starts.isEmpty() && s <= starts.get(starts.size() - 1)) s = starts.get(starts.size() - 1) + 1;
            if (it.duration > 0 && s >= it.duration - 1) break;
            starts.add(s); kept.add(m);
        }
        List<Seg> out = new ArrayList<>();
        if (!starts.isEmpty() && starts.get(0) > 0)
            out.add(new Seg(0, 0, starts.get(0), it.by(), "Intro", kept.stream().allMatch(m -> m.on), null));
        for (int i = 0; i < kept.size(); i++) {
            Mark m = kept.get(i);
            out.add(new Seg(i + 1, starts.get(i), i + 1 < kept.size() ? starts.get(i + 1) : null, m.artist, m.title, m.on, m));
        }
        return out;
    }

    /** How long the fades of a track of this length really are. Longer than the track together, they are shortened to fit. */
    static double[] fades(double in, double out, double length) {
        double fit = in + out > length ? Math.max(0, length) / (in + out) : 1;
        return new double[]{in * fit, out * fit};
    }

    /** How many files this will give, counting an intro and the uncut mix. */
    static int count(Item it, Options o) {
        return !o.split || !it.cut() ? 1 : (int) segments(it, o.shift).stream().filter(Seg::on).count() + (o.full ? 1 : 0);
    }

    static Path folder(Options o, Source s) { return s.local ? o.outDir : o.outDir.resolve(s.playlist ? safe(s.title, 90) : "Singles"); }

    /**
     * Writes one item's results, after downloading it if it is behind a link. used holds the names taken in this run (and every original, so none is ever overwritten).
     * Returns the files in listening order, including any that were already there.
     */
    static List<Saved> export(Source src, Item it, Ahead ahead, Options o, Set<Path> used, Consumer<String> log, BiConsumer<String, Double> status, BooleanSupplier cancel)
            throws IOException, InterruptedException {
        status.accept("Reading details…", -1.0);
        boolean link = it.file == null;
        if (link) {
            if (ahead != null) ahead.await(it);
            YouTube.ensureDetails(it, cancel);
        } else if (!Files.isRegularFile(it.file)) throw new IOException("The file is no longer there.");
        Map<String, String> tags = link ? Map.of("comment", it.link()) : it.tags;
        String type = o.format.ext(it.file), ext = "." + type;
        boolean cut = o.split && it.cut();
        it.moveStems(cut);
        List<Seg> segs = cut ? segments(it, o.shift) : List.of();
        List<Job> jobs = new ArrayList<>();
        Path dir = folder(o, src);
        String mix = it.mix();

        if (cut) {
            dir = dir.resolve(safe(mix, 90));
            int last = segs.isEmpty() ? 0 : segs.get(segs.size() - 1).number(), digits = Math.max(2, String.valueOf(last).length());
            if (o.full) jobs.add(new Job(unique(dir.resolve(safe(mix, 120) + ext), used), 0, null, meta(mix, it.by(), mix, it.by(), it.year, "", tags, true, segs, it.duration), true, null));
            Path td = o.full ? dir.resolve("Tracks") : dir;
            for (Seg s : segs) {
                if (!s.on()) continue;
                String name = name(o.pattern, String.format("%0" + digits + "d", s.number()), s.artist(), s.title(), mix);
                jobs.add(new Job(unique(td.resolve(name + ext), used), s.start(), s.end(),
                        meta(s.title(), s.artist(), mix, it.by(), it.year, s.number() + "/" + last, tags, link, List.of(), 0), false, s.mark()));
            }
            if (jobs.stream().allMatch(Job::full)) throw new IOException("Every track in this mix is unticked.");
        } else if (link) {
            int width = src.items == null ? 2 : Math.max(2, String.valueOf(src.items.size()).length());
            String nn = src.playlist ? String.format("%0" + width + "d", it.index) : "", album = !it.album.isBlank() ? it.album : src.album ? src.title : "";
            List<Seg> ch = it.duration >= Model.LONG ? segments(it, o.shift) : List.of(); // not cutting, but still useful as chapters in long ones
            jobs.add(new Job(unique(dir.resolve(name(o.pattern, nn, it.artist, it.title, src.title) + ext), used), 0, null,
                    meta(it.title, it.artist, album, "", it.year, src.album ? it.index + "/" + src.items.size() : "", tags, true, ch, it.duration), false, null));
        } else {
            String no = it.track.replaceFirst("/.*", "").trim();
            String nn = no.matches("\\d{1,4}") ? String.format("%02d", Integer.parseInt(no)) : "";
            List<Seg> ch = it.marks().isEmpty() ? List.of() : segments(it, o.shift); // not cutting, but still useful as chapters
            jobs.add(new Job(unique(dir.resolve(name(o.pattern, nn, it.artist, it.title, it.album) + ext), used), 0, null,
                    meta(it.title, it.artist, it.album, it.tags.getOrDefault("album_artist", ""), it.year, it.track, it.tags, true, ch, it.duration), false, null));
        }

        List<Job> todo = jobs.stream().filter(j -> !(o.skip && !it.edited && Files.exists(j.out))).collect(java.util.stream.Collectors.toList());
        if (todo.isEmpty()) log.accept("  Already saved, skipped.");
        else {
            Path tmp = Files.createTempDirectory("mixcarver-");
            try {
                Path audio = !link ? it.file : it.heard(o.format == Format.SAME) ? it.audio : YouTube.download(it, tmp, o.format == Format.SAME, status, cancel);
                status.accept(cut ? "Cutting into tracks…" : "Writing file…", -1.0);
                Map<Job, Path> covers = type.equals("ogg") || type.equals("opus") ? Map.of() : covers(it, todo, o, tmp, status, cancel);
                write(todo, audio, covers, o.format, type, it.onlyLook, tmp, status, cancel);
                o.written += todo.size();
                log.accept("  Saved " + (todo.size() == 1 ? todo.get(0).out.getFileName() : todo.size() + " files")
                        + (todo.size() < jobs.size() ? " (" + (jobs.size() - todo.size()) + " already there)" : ""));
            } finally { deleteTree(tmp); }
        }
        o.last = dir;
        if (cut) {
            if (o.full) {
                String f = jobs.get(0).out.getFileName().toString();
                Tools.write(dir.resolve(f.substring(0, f.length() - ext.length()) + ".cue"), cue(f, it, segs));
            }
            List<Path> tracks = jobs.stream().filter(j -> !j.full).map(Job::out).collect(java.util.stream.Collectors.toList());
            // Picking a few tracks out must not replace the playlist file of a complete earlier run.
            if (segs.stream().allMatch(Seg::on)) m3u(tracks.get(0).resolveSibling(safe(mix, 120) + ".m3u8"), tracks);
        }
        return jobs.stream().filter(j -> !j.full).map(j -> new Saved(j.out, j.mark)).collect(java.util.stream.Collectors.toList());
    }

    /** A finished file. mark is the track it was cut from, or null for a whole file or an intro. */
    public record Saved(Path file, Mark mark) { }

    /** The picture for each file, written once even if many tracks share it. */
    private static Map<Job, Path> covers(Item it, List<Job> jobs, Options o, Path tmp, BiConsumer<String, Double> status, BooleanSupplier cancel) throws IOException, InterruptedException {
        if (jobs.stream().anyMatch(j -> j.cover(it).missing(it, j.mark, o.art))) status.accept("Looking up pictures on Deezer…", -1.0);
        jobs.parallelStream().forEach(j -> { if (!cancel.getAsBoolean()) j.cover(it).find(it, j.mark, o.art); });
        if (cancel.getAsBoolean()) throw new InterruptedException("Cancelled");
        if (it.file == null && o.art != Cover.Mode.NONE) YouTube.art(it);
        Map<Job, Path> out = new HashMap<>();
        Map<byte[], Path> files = new IdentityHashMap<>();
        for (Job j : jobs) {
            byte[] b = j.cover(it).image(it, j.mark, o.art, true);
            if (b == null) continue;
            Path p = files.get(b);
            if (p == null) {
                byte[] x = o.square && crops(it, b) ? jpeg(b, true, it.file == null) : b;
                files.put(b, p = tmp.resolve("cover" + files.size() + ".jpg"));
                Files.write(p, x == null ? b : x);
            }
            out.put(j, p);
        }
        return out;
    }

    private record Job(Path out, double start, Double end, String meta, boolean full, Mark mark) {
        Cover cover(Item it) { return mark == null ? it.cover : mark.cover; }
        /** The filter for its fades, or null. */
        String fade(double total) {
            if (mark == null || mark.fadeIn <= 0 && mark.fadeOut <= 0) return null;
            double length = (end != null ? end : total > start ? total : Double.MAX_VALUE) - start;
            double[] x = fades(mark.fadeIn, mark.fadeOut, length);
            List<String> l = new ArrayList<>();
            if (x[0] > 0) l.add("afade=t=in:st=0:d=" + sec(x[0]));
            if (x[1] > 0 && length < 1e9) l.add("afade=t=out:st=" + sec(length - x[1]) + ":d=" + sec(x[1]));
            return l.isEmpty() ? null : String.join(",", l);
        }
    }

    /** Sound that is changed can't be copied as it is, so it is written again in the same kind, at high quality. */
    private static List<String> again(String ext) {
        return switch (ext) {
            case "mp3" -> List.of("-c:a", "libmp3lame", "-b:a", "320k");
            case "m4a" -> List.of("-c:a", "aac", "-b:a", "256k");
            case "ogg" -> List.of("-c:a", "libvorbis", "-q:a", "8");
            case "opus" -> List.of("-c:a", "libopus", "-b:a", "192k");
            default -> List.of("-c:a", "flac");
        };
    }

    /** Runs a few ffmpeg processes side by side; each writes to a temporary name first, so no half files are left. */
    private static void write(List<Job> jobs, Path source, Map<Job, Path> covers, Format f, String ext, boolean sameAudio, Path tmp, BiConsumer<String, Double> status, BooleanSupplier cancel)
            throws IOException, InterruptedException {
        String ffmpeg = Tools.need("ffmpeg").toString();
        // Cuts in these files would land up to a second off, so their audio is first moved, untouched, into a container with exact times.
        boolean ogg = Set.of("ogg", "opus").contains(Media.ext(source)) && jobs.stream().anyMatch(j -> j.start > 0 || j.end != null);
        Path audio = ogg ? tmp.resolve("exact.mka") : source;
        if (ogg) Tools.run(List.of(ffmpeg, "-loglevel", "error", "-nostdin", "-y", "-i", source.toString(), "-map", "0:a:0", "-c", "copy", audio.toString()), l -> { }, cancel);
        double whole = 0; // exactly, since a fade out of the last track has to end with the sound
        if (jobs.stream().anyMatch(j -> j.end == null && j.mark != null && j.mark.fadeOut > 0)) whole = Media.length(audio, cancel);
        double total = whole;
        ExecutorService ex = Executors.newFixedThreadPool(Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)));
        AtomicBoolean failed = new AtomicBoolean();
        BooleanSupplier stop = () -> cancel.getAsBoolean() || failed.get();
        try {
            List<Future<?>> fs = new ArrayList<>();
            AtomicInteger done = new AtomicInteger();
            status.accept("Writing files…", 0.0);
            for (int i = 0; i < jobs.size(); i++) {
                Job j = jobs.get(i);
                Path cover = covers.get(j);
                Path mf = tmp.resolve("meta" + i + ".txt"), part = tmp.resolve("out" + i + "." + ext);
                fs.add(ex.submit(() -> {
                    if (stop.getAsBoolean()) throw new InterruptedException();
                    Tools.write(mf, Set.of("flac", "ogg", "opus").contains(ext) ? chapterTags(j.meta) : j.meta);
                    List<String> c = new ArrayList<>(List.of(ffmpeg, "-hide_banner", "-loglevel", "error", "-nostdin", "-y"));
                    List<String> range = new ArrayList<>();
                    if (j.start > 0) range.addAll(List.of("-ss", sec(j.start)));
                    if (j.end != null) range.addAll(List.of("-t", sec(j.end - j.start)));
                    c.addAll(range);
                    c.addAll(List.of("-i", audio.toString(), "-f", "ffmetadata", "-i", mf.toString()));
                    if (cover != null) c.addAll(List.of("-i", cover.toString()));
                    c.addAll(List.of("-map", "0:a:0", "-map_metadata", "1", "-map_metadata:s:a", ext.equals("ogg") || ext.equals("opus") ? "1:g" : "-1", "-map_chapters", "1"));
                    if (cover != null) c.addAll(List.of("-map", "2:v:0", "-c:v", "copy", "-disposition:v:0", "attached_pic",
                            "-metadata:s:v", "title=Album cover", "-metadata:s:v", "comment=Cover (front)"));
                    String fade = j.fade(total);
                    if (fade != null) c.addAll(List.of("-af", fade));
                    c.addAll(fade != null && f == Format.SAME ? again(ext) : f.codec(ext, source));
                    if (ext.equals("mp3")) c.addAll(List.of("-id3v2_version", "3"));
                    if (ext.equals("m4a")) c.addAll(List.of("-movflags", "+faststart"));
                    c.add(part.toString());
                    try {
                        Tools.run(c, l -> { }, stop);
                        Files.createDirectories(j.out.getParent());
                        var before = sameAudio && Files.exists(j.out) ? Files.getLastModifiedTime(j.out) : null; // so its stems still count as up to date
                        Files.move(part, j.out, StandardCopyOption.REPLACE_EXISTING);
                        if (before != null) Files.setLastModifiedTime(j.out, before);
                    } catch (IOException e) { failed.set(true); throw e; }
                    int k = done.incrementAndGet();
                    status.accept("Writing files… " + k + "/" + jobs.size(), (double) k / jobs.size());
                    return null;
                }));
            }
            IOException err = null;
            boolean stopped = false;
            for (Future<?> x : fs) {
                try { x.get(); } catch (ExecutionException e) {
                    if (e.getCause() instanceof IOException io) { if (err == null) err = io; }
                    else if (e.getCause() instanceof InterruptedException) stopped = true;
                    else throw new IOException(e.getCause());
                }
            }
            if (err != null) throw err;
            if (stopped) throw new InterruptedException("Cancelled");
        } finally {
            failed.set(true);
            ex.shutdown();
            ex.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    // ------------------------------------------------------------------ tags, art, lists

    /** Set by the app, or about the old file rather than the music. */
    private static final Set<String> OURS = Set.of("title", "artist", "album", "album_artist", "date", "year", "track", "encoder", "encoded_by", "major_brand",
            "minor_version", "compatible_brands", "creation_time", "cuesheet", "handler_name", "vendor_id", "language", "duration");

    /** all = keep every other tag the file had; a cut track only keeps the genre. */
    static String meta(String title, String artist, String album, String albumArtist, String year, String track, Map<String, String> old, boolean all, List<Seg> chapters, double total) {
        StringBuilder b = new StringBuilder(";FFMETADATA1\n");
        String[][] kv = {{"title", title}, {"artist", artist}, {"album", album}, {"album_artist", albumArtist}, {"date", year}, {"track", track}};
        for (String[] p : kv) if (p[1] != null && !p[1].isBlank()) b.append(p[0]).append('=').append(esc(p[1])).append('\n');
        old.forEach((k, v) -> { if (!v.isBlank() && (all ? !OURS.contains(k) : k.equals("genre"))) b.append(esc(k)).append('=').append(esc(v)).append('\n'); });
        for (Seg s : chapters) {
            double end = s.end() != null ? s.end() : Math.max(total, s.start() + 1);
            b.append("[CHAPTER]\nTIMEBASE=1/1000\nSTART=").append(Math.round(s.start() * 1000)).append("\nEND=").append(Math.round(end * 1000))
                    .append("\ntitle=").append(esc(s.display())).append('\n');
        }
        return b.toString();
    }

    /** ffmpeg can't store chapters in FLAC and OGG, and rounds their times wrongly in OPUS, so they go in as CHAPTER001 tags, which many players understand. */
    static String chapterTags(String meta) {
        Map<String, String> tags = new LinkedHashMap<>();
        List<Mark> ch = new ArrayList<>();
        Media.metadata(List.of(meta.split("\n")), tags, ch);
        if (ch.isEmpty()) return meta;
        StringBuilder b = new StringBuilder(meta.substring(0, meta.indexOf("[CHAPTER]")));
        for (int i = 0; i < ch.size(); i++) {
            long ms = Math.round(ch.get(i).start * 1000);
            b.append(String.format("CHAPTER%03d=%02d:%02d:%02d.%03d\nCHAPTER%03dNAME=%s\n", i + 1, ms / 3600000, ms / 60000 % 60, ms / 1000 % 60, ms % 1000, i + 1, esc(ch.get(i).title)));
        }
        return b.toString();
    }

    private static String esc(String s) { return s.replaceAll("([=;#\\\\])", "\\\\$1").replaceAll("\\R", "\\\\\n"); }

    /** Whether "Square" is about this picture. For links that is only the site's own one, which has bars or background at the sides. */
    static boolean crops(Item it, byte[] b) { return it.file != null || b == it.art || b == it.thumb; }

    static byte[] jpeg(byte[] raw, boolean square) { return jpeg(raw, square, false); }

    /** Re-saves an image as JPEG, optionally removing YouTube's letterbox bars and cropping to the middle square. */
    static byte[] jpeg(byte[] raw, boolean square, boolean bars) {
        android.graphics.Bitmap b = Pics.read(raw);
        if (b == null) return null;
        int x = 0, y = 0, w = b.getWidth(), h = b.getHeight();
        if (bars && w * 3 == h * 4) { int nh = w * 9 / 16; y = (h - nh) / 2; h = nh; }
        if (square) { int s = Math.min(w, h); x += (w - s) / 2; y += (h - s) / 2; w = h = s; }
        try { return Pics.jpeg(b, x, y, w, h, 3000, 92); } finally { b.recycle(); }
    }

    static void m3u(Path file, List<Path> tracks) throws IOException {
        StringBuilder b = new StringBuilder("#EXTM3U\n");
        for (Path t : tracks) b.append(file.getParent().relativize(t)).append('\n');
        Files.createDirectories(file.getParent());
        Tools.write(file, b.toString());
    }

    static String cue(String file, Item it, List<Seg> segs) {
        StringBuilder b = new StringBuilder();
        b.append("PERFORMER \"").append(q(it.by())).append("\"\nTITLE \"").append(q(it.mix())).append("\"\nFILE \"").append(q(file))
                .append(file.endsWith(".mp3") ? "\" MP3\n" : "\" WAVE\n");
        int i = 1;
        for (Seg s : segs) {
            long f = Math.round(s.start() * 75);
            b.append(String.format("  TRACK %02d AUDIO\n    TITLE \"%s\"\n    PERFORMER \"%s\"\n    INDEX 01 %02d:%02d:%02d\n",
                    i++, q(s.title()), q(s.artist()), f / 75 / 60, f / 75 % 60, f % 75));
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ names

    static String name(String pattern, String nn, String artist, String title, String album) {
        // Drop the tokens that have no value together with the separator after them.
        String p = pattern;
        if (nn.isEmpty()) p = p.replaceAll("\\{nn\\}[\\s.\\-_]*", "");
        if (artist == null || artist.isBlank()) p = p.replaceAll("\\{artist\\}[\\s.\\-_]*", "");
        Map<String, String> v = Map.of("nn", nn, "artist", artist == null ? "" : artist, "title", title == null || title.isBlank() ? "Untitled" : title, "album", album == null ? "" : album);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\{(nn|artist|title|album)\\}").matcher(p);
        StringBuffer r = new StringBuffer();
        while (m.find()) m.appendReplacement(r, java.util.regex.Matcher.quoteReplacement(v.get(m.group(1))));
        m.appendTail(r);
        return safe(r.toString(), 140);
    }

    private static Path unique(Path p, Set<Path> used) {
        String f = p.getFileName().toString();
        int dot = f.lastIndexOf('.');
        Path r = p;
        for (int i = 2; !used.add(Paths.get(r.toString().toLowerCase(Locale.ROOT))); i++)
            r = p.resolveSibling(f.substring(0, dot) + " (" + i + ")" + f.substring(dot));
        return r;
    }

    static String safe(String name, int max) {
        String s = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").replaceAll("\\s+", " ").trim();
        if (s.length() > max) s = s.substring(0, Character.isHighSurrogate(s.charAt(max - 1)) ? max - 1 : max);
        s = s.replaceAll("[. ]+$", "");
        if (s.matches("(?i)(con|prn|aux|nul|com\\d|lpt\\d)(\\..*)?")) s = "_" + s;
        return s.isEmpty() ? "untitled" : s;
    }

    static String hms(double sec) {
        long s = Math.round(sec);
        return s >= 3600 ? String.format("%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String.format("%d:%02d", s / 60, s % 60);
    }

    private static String sec(double s) { return String.format(Locale.ROOT, "%.3f", s); }
    static String q(String s) { return s == null ? "" : s.replace('"', '\''); }

    static void deleteTree(Path dir) {
        try (var st = Files.walk(dir)) {
            st.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.delete(p); } catch (IOException ignored) { } });
        } catch (IOException ignored) { }
    }
}
