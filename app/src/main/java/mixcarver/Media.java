package mixcarver;

import mixcarver.Model.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.regex.*;
import java.util.stream.Stream;

/** Reads audio files on this phone: length, tags, chapters, cover, and any tracklist lying next to them. */
public final class Media {
    private Media() { }

    static final List<String> AUDIO = List.of("mp3", "m4a", "flac", "wav", "aiff", "aif", "ogg", "opus", "aac");
    private static final Pattern DURATION = Pattern.compile("Duration: (\\d+):(\\d\\d):(\\d\\d(?:\\.\\d+)?)"), STREAM = Pattern.compile("Stream #0:\\d+.*?: Audio: (\\w+)");

    static String ext(Path p) { String f = p.getFileName().toString(); return f.substring(f.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT); }
    static boolean audio(Path p) { return AUDIO.contains(ext(p)); }

    /** Files, folders (searched through) and cue sheets -> the audio files behind them. */
    static List<Path> collect(List<Path> in, int limit) {
        Set<Path> out = new LinkedHashSet<>();
        for (Path p : in) {
            p = p.toAbsolutePath().normalize();
            if (Files.isDirectory(p)) {
                try (Stream<Path> st = Files.walk(p)) { st.filter(f -> audio(f) && Files.isRegularFile(f)).sorted().limit(limit).forEach(out::add); }
                catch (IOException | java.io.UncheckedIOException ignored) { }
            } else if (ext(p).equals("cue")) {
                try { for (String f : cue(text(p)).keySet()) { Path a = beside(p, f); if (a != null) out.add(a); } } catch (IOException ignored) { }
            } else if (audio(p) && Files.isRegularFile(p)) out.add(p);
        }
        return out.stream().limit(limit).collect(java.util.stream.Collectors.toList());
    }

    /** The file a cue sheet names. Many people convert the audio later, so another extension is accepted. */
    private static Path beside(Path cue, String name) {
        try {
            Path a = cue.resolveSibling(Paths.get(name).getFileName());
            if (audio(a) && Files.isRegularFile(a)) return a;
            for (String base : List.of(stem(a), stem(cue)))
                for (String e : AUDIO) { Path b = cue.resolveSibling(base + "." + e); if (Files.isRegularFile(b)) return b; }
        } catch (InvalidPathException ignored) { }
        return null;
    }

    private static String stem(Path p) { String f = p.getFileName().toString(); int d = f.lastIndexOf('.'); return d > 0 ? f.substring(0, d) : f; }

    /** The exact length in seconds. What a file says about itself can be off. 0 if it can't be told. */
    static double length(Path file, BooleanSupplier cancel) throws IOException, InterruptedException {
        double[] at = {0};
        Tools.run(List.of(Tools.need("ffmpeg").toString(), "-loglevel", "error", "-nostdin", "-i", file.toString(), "-map", "0:a:0", "-c", "copy", "-f", "null", "-progress", "pipe:1", "-"),
                l -> { if (l.matches("out_time_us=\\d+")) at[0] = Long.parseLong(l.substring(12)) / 1e6; }, cancel);
        return at[0];
    }

    static void read(Item it, BooleanSupplier cancel) throws IOException, InterruptedException {
        String ff = Tools.need("ffmpeg").toString();
        List<String> out = new ArrayList<>(), err = Collections.synchronizedList(new ArrayList<>());
        Tools.run(List.of(ff, "-hide_banner", "-nostdin", "-i", it.file.toString(), "-f", "ffmetadata", "-"), Map.of(), out::add, err::add, cancel);
        for (String l : err) {
            Matcher d = DURATION.matcher(l), s = STREAM.matcher(l);
            if (d.find() && it.duration == 0) it.duration = Integer.parseInt(d.group(1)) * 3600 + Integer.parseInt(d.group(2)) * 60 + Double.parseDouble(d.group(3));
            if (s.find() && it.codec.isEmpty()) it.codec = s.group(1);
        }
        if (it.codec.isEmpty()) throw new IOException("There is no audio in this file.");
        List<Mark> chapters = new ArrayList<>();
        metadata(out, it.tags, chapters);
        if (Set.of("ogg", "opus").contains(ext(it.file))) { // these keep their tags on the audio stream
            List<String> more = new ArrayList<>();
            Tools.run(List.of(ff, "-hide_banner", "-loglevel", "error", "-nostdin", "-i", it.file.toString(), "-map_metadata", "0:s:a:0", "-f", "ffmetadata", "-"), more::add, cancel);
            metadata(more, it.tags, new ArrayList<>());
        }
        if (chapters.isEmpty()) chapters.addAll(tagged(it.tags));
        it.tags.keySet().removeIf(k -> k.matches("chapter\\d+(name|url)?"));
        String t = tag(it, "title"), a = tag(it, "artist");
        if (t.isEmpty()) {
            String[] at = Timestamps.splitArtist(it.name.replaceFirst("^\\d{1,3}\\s*[-.]\\s+", ""));
            it.title = at == null ? it.name : at[1];
            it.artist = !a.isEmpty() ? a : at == null ? "" : at[0];
        } else { it.title = t; it.artist = a; }
        if (it.artist.isEmpty()) it.artist = tag(it, "album_artist");
        it.album = tag(it, "album");
        String y = tag(it, "date").isEmpty() ? tag(it, "year") : tag(it, "date");
        it.year = y.length() >= 4 ? y.substring(0, 4) : y;
        it.track = tag(it, "track");
        it.art = cover(it, ff, cancel);

        for (Mark m : chapters) { Mark k = Timestamps.mark(m.start, m.title, it.artist, 1); m.artist = k.artist; m.title = k.title.equals("Track 1") ? m.title : k.title; }
        if (chapters.size() >= 2) it.lists.put("Chapters", chapters);
        for (Path c : near(it.file, "cue")) {
            List<Mark> m = cueFor(it.file, c, it);
            if (m.size() >= 2) { it.lists.put("Cue sheet", m); break; }
        }
        for (Path c : near(it.file, "txt")) {
            if (!stem(c).equalsIgnoreCase(it.name)) continue;
            List<Mark> m = Timestamps.parse(text(c), it.duration, it.artist);
            if (m.size() >= 2) it.lists.put("Text file", m);
        }
        it.use = it.lists.isEmpty() ? null : Collections.max(it.lists.entrySet(), Comparator.comparingInt(e -> e.getValue().size() * 10 + (e.getKey().equals("Cue sheet") ? 1 : 0))).getKey();
        it.detailed = true;
    }

    private static String tag(Item it, String k) { return it.tags.getOrDefault(k, "").trim(); }

    /** Files of one type in the same folder, best match by name first. */
    private static List<Path> near(Path audio, String ext) {
        try (Stream<Path> st = Files.list(audio.getParent())) {
            return st.filter(p -> ext(p).equals(ext)).limit(200).sorted(Comparator.comparing((Path p) -> !stem(p).equalsIgnoreCase(stem(audio))).thenComparing(p -> p)).collect(java.util.stream.Collectors.toList());
        } catch (IOException e) { return List.of(); }
    }

    private static List<Mark> cueFor(Path audio, Path cue, Item it) {
        try {
            for (var e : cue(text(cue)).entrySet()) if (audio.equals(beside(cue, e.getKey()))) return fill(e.getValue(), it);
        } catch (IOException ignored) { }
        return List.of();
    }

    /** Gives tracks without an artist the artist of the mix. */
    static List<Mark> fill(List<Mark> ms, Item it) {
        ms.removeIf(m -> it.duration > 0 && m.start >= it.duration - 1);
        for (Mark m : ms) if (m.artist == null || m.artist.isBlank()) m.artist = it.artist;
        return ms;
    }

    private static byte[] cover(Item it, String ff, BooleanSupplier cancel) throws InterruptedException {
        Path tmp = null;
        try {
            tmp = Files.createTempFile("mixcarver-", ".png");
            Tools.run(List.of(ff, "-hide_banner", "-loglevel", "error", "-nostdin", "-y", "-i", it.file.toString(), "-map", "0:v:0", "-frames:v", "1", tmp.toString()), l -> { }, cancel);
            if (Files.size(tmp) > 0) return Exporter.jpeg(Files.readAllBytes(tmp), false);
        } catch (IOException ignored) { /* no cover inside */ } finally {
            if (tmp != null) try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
        }
        for (String n : List.of("cover.jpg", "folder.jpg", "front.jpg", "cover.png", "folder.png")) {
            Path p = it.file.resolveSibling(n);
            try { if (Files.isRegularFile(p) && Files.size(p) < 30_000_000) return Exporter.jpeg(Files.readAllBytes(p), false); } catch (IOException ignored) { }
        }
        return null;
    }

    // ------------------------------------------------------------------ formats

    /** Reads ffmpeg's own metadata text: tags first, then one [CHAPTER] section per chapter. */
    static void metadata(List<String> lines, Map<String, String> tags, List<Mark> chapters) {
        String section = "";
        double base = 1e-9;
        for (int i = 0; i < lines.size(); i++) {
            StringBuilder b = new StringBuilder(lines.get(i));
            while (odd(b) && i + 1 < lines.size()) { b.setCharAt(b.length() - 1, '\n'); b.append(lines.get(++i)); } // a line break inside a value
            String l = b.toString();
            if (l.startsWith(";") || l.isEmpty()) continue;
            if (l.startsWith("[")) { section = l; if (l.equals("[CHAPTER]")) { base = 1e-9; chapters.add(new Mark(0, "", "")); } continue; }
            Matcher m = Pattern.compile("(?s)((?:[^=\\\\]|\\\\.)*)=(.*)").matcher(l);
            if (!m.matches()) continue;
            String k = plain(m.group(1)).toLowerCase(Locale.ROOT), v = plain(m.group(2));
            if (section.isEmpty()) { tags.put(k, v); continue; }
            if (!section.equals("[CHAPTER]")) continue;
            Mark c = chapters.get(chapters.size() - 1);
            try {
                if (k.equals("timebase")) { String[] p = v.split("/"); base = Double.parseDouble(p[0]) / Double.parseDouble(p[1]); }
                else if (k.equals("start")) c.start = Double.parseDouble(v) * base;
                else if (k.equals("title")) c.title = v;
            } catch (RuntimeException ignored) { }
        }
    }

    /** Chapters kept as CHAPTER001=00:03:20.000 and CHAPTER001NAME=... tags. */
    static List<Mark> tagged(Map<String, String> tags) {
        List<Mark> out = new ArrayList<>();
        tags.forEach((k, v) -> {
            Matcher m = Pattern.compile("(\\d+):(\\d\\d):(\\d\\d(?:\\.\\d+)?)").matcher(v.trim());
            if (k.matches("chapter\\d+") && m.matches())
                out.add(new Mark(Integer.parseInt(m.group(1)) * 3600 + Integer.parseInt(m.group(2)) * 60 + Double.parseDouble(m.group(3)), "", tags.getOrDefault(k + "name", "")));
        });
        out.sort(Comparator.comparingDouble(x -> x.start));
        return out;
    }

    private static boolean odd(CharSequence s) { int n = 0; for (int i = s.length() - 1; i >= 0 && s.charAt(i) == '\\'; i--) n++; return n % 2 == 1; }
    private static String plain(String s) { return s.replaceAll("(?s)\\\\(.)", "$1"); }

    /** Cue sheet -> tracks per audio file it names. */
    static Map<String, List<Mark>> cue(String text) {
        Map<String, List<Mark>> out = new LinkedHashMap<>();
        List<Mark> cur = null;
        Mark track = null;
        String performer = "";
        for (String raw : text.split("\\R")) {
            String l = raw.replace("\uFEFF", "").trim();
            String[] w = l.split("\\s+", 2);
            String v = w.length < 2 ? "" : w[1].trim();
            switch (w[0].toUpperCase(Locale.ROOT)) {
                case "FILE" -> { cur = out.computeIfAbsent(v.startsWith("\"") && v.indexOf('"', 1) > 0 ? v.substring(1, v.indexOf('"', 1)) : v.replaceFirst("\\s+\\S+$", ""), k -> new ArrayList<>()); track = null; }
                case "TRACK" -> { if (cur != null) cur.add(track = new Mark(0, performer, "Track " + (cur.size() + 1))); }
                case "TITLE" -> { if (track != null) track.title = unquote(v); }
                case "PERFORMER" -> { if (track != null) track.artist = unquote(v); else if (out.isEmpty() || performer.isEmpty()) performer = unquote(v); }
                case "INDEX" -> {
                    Matcher m = Pattern.compile("0*1\\s+(\\d+):(\\d+):(\\d+)").matcher(v);
                    if (track != null && m.matches()) track.start = Integer.parseInt(m.group(1)) * 60 + Integer.parseInt(m.group(2)) + Integer.parseInt(m.group(3)) / 75.0;
                }
                default -> { }
            }
        }
        out.values().forEach(l -> l.sort(Comparator.comparingDouble(m -> m.start)));
        return out;
    }

    private static String unquote(String s) { return s.length() > 1 && s.startsWith("\"") && s.endsWith("\"") ? s.substring(1, s.length() - 1) : s; }

    /** Old cue sheets are often in the Windows character set rather than UTF-8. */
    static String text(Path p) throws IOException {
        if (Files.size(p) > 5_000_000) throw new IOException("That file is too big to be a tracklist.");
        byte[] b = Files.readAllBytes(p);
        if (b.length > 1 && (b[0] == (byte) 0xFF && b[1] == (byte) 0xFE || b[0] == (byte) 0xFE && b[1] == (byte) 0xFF)) return new String(b, StandardCharsets.UTF_16);
        try { return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString(); }
        catch (CharacterCodingException e) { return new String(b, Charset.forName("windows-1252")); }
    }
}
