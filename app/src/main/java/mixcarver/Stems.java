package mixcarver;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.*;
import java.util.stream.Collectors;

/** Optional add-on: splits songs into stems with Demucs or Spleeter, on the phone itself. The models are downloaded once. */
public final class Stems {
    private Stems() { }

    static Path dir() { return Tools.HOME.resolve("stems"); }

    // ------------------------------------------------------------------ engines and their models

    public enum Engine {
        DEMUCS("Demucs", "Cleaner stems, slow and hot"), SPLEETER("Spleeter", "Quick and light, duller sound"),
        PC("Your computer", "Demucs in Mixcarver on your computer. Fast, and the phone stays cool");
        final String label, about;
        Engine(String l, String a) { label = l; about = a; }
        List<Kind> kinds() { return this == SPLEETER ? List.of(Kind.VOCALS, Kind.FOUR) : List.of(Kind.values()); }
    }

    /** One file of a model, always the same version of it. part is the stem it makes, or null for all of them. */
    public record ModelFile(String name, String url, long size, String sha256, String part) {
        Path path() { return dir().resolve(name); }
        /** The same model with its weights unpacked, see Weights. It replaces the download the first time it is used. */
        Path wide() { return dir().resolve(name + ".wide"); }
        boolean here() { try { return Files.exists(wide()) || Files.size(path()) == size; } catch (IOException e) { return false; } }
        long room() { try { return Files.size(Files.exists(wide()) ? wide() : path()); } catch (IOException e) { return 0; } }
    }

    private static final String HF = "https://huggingface.co/";
    private static ModelFile demucs(String repo, String file, long size, String sha, String part) { return new ModelFile(file, HF + "StemSplitio/" + repo + "/" + file, size, sha, part); }
    private static ModelFile ft(String part, String sha) { return demucs("htdemucs-ft-onnx/resolve/8616370ed541bc183dbe15fb0d54d5f49918f47e", "htdemucs_ft_" + part + "_fp16weights.onnx", 165612636, sha, part); }
    private static ModelFile four(String part, long size, String sha) { return new ModelFile("spleeter4-" + part + ".onnx", HF + "Best-Practice/spleeter-4stems-onnx/resolve/486643021f18a4d057d282fff1d11b89a30e9887/" + part + ".wide.fp16.onnx", size, sha, part); }
    private static ModelFile two(String file, long size, String sha, String part) { return new ModelFile("spleeter2-" + part + ".onnx", HF + "csukuangfj/sherpa-onnx-spleeter-2stems-fp16/resolve/93ba771920ade509f8cbd6825b1a90856c797e08/" + file + ".fp16.onnx", size, sha, part); }

    private static final List<ModelFile> HT = List.of(demucs("htdemucs-onnx/resolve/d54ed9eb60e258ea82131c6ee14578628816456a", "htdemucs_fp16weights.onnx", 165612636, "d05c269d0178d2a72ad484b10b11dd370193fc923201c3b27a99f848745db70a", null)),
            SIX = List.of(demucs("htdemucs-6s-onnx/resolve/49df9b6989cf2150840ea65b0bef77a2e471b678", "htdemucs_6s_fp16weights.onnx", 136428532, "7ce55792e2231c93fbf92de95f5fd5b3a5e6c89f7db690dfd693e8f1dce56869", null)),
            FT = List.of(ft("vocals", "0cbe651f535415c9d26a7bb614f7d322dd5a080fa0298f2e50f478030a994dce"), ft("drums", "047764dff888cfb87da917013377d4ec7a134f7419cbe486d9c339aa17975ddd"),
                    ft("bass", "b533037176b14b2df31c92a5d5b3d5660d0811b9b360d3db761964768b079961"), ft("other", "b739171a7057b3107bb0711c6222d4a619b41b13a8f04026431d30f32ad2bd71")),
            TWO = List.of(two("vocals", 19681017, "24cef84aedcd1fe87c0b743ef3370ad34dc1fabf6c9014d6128a75a538c7b668", "vocals"), two("accompaniment", 19681024, "d14cea55793cc531a5875f5f4da08207d1c5ab9292e8e0099a104eecb014fcc0", "instrumental")),
            ALL4 = List.of(four("vocals", 19681064, "13c7cd7a17d63ee8121dcb0f890ae7ff883b4e6235723a1e993fa5775924723e"), four("drums", 19681063, "6249b765acde30520e9a5c0124aa0ffdae5c8615fa91da59b32653a3a5674764"),
                    four("bass", 19681062, "fa1c4ed68a97167c79908ee574ecf0bf97d667a9904a629a6103e5a63d8d4740"), four("other", 19681063, "3dcf5740d23f1c3c7ea925865dc5f08bc823a107b7b6257d39bbb00b4997f6c4"));

    /** What these options need. The best model is four models, and only the ones for the parts that are kept. */
    static List<ModelFile> models(Recipe r) {
        if (r.engine == Engine.PC) return List.of(); // the computer has them
        if (r.engine == Engine.SPLEETER) return r.kind == Kind.VOCALS ? TWO : ALL4;
        return switch (r.kind) {
            case SIX -> SIX;
            case BEST -> FT.stream().filter(f -> r.parts.stream().anyMatch(p -> p.equalsIgnoreCase(f.part))).collect(Collectors.toList());
            default -> HT;
        };
    }

    static List<ModelFile> missing(Collection<Recipe> all) { return all.stream().flatMap(r -> models(r).stream()).distinct().filter(f -> !f.here()).collect(Collectors.toList()); }
    static long size(List<ModelFile> l) { return l.stream().mapToLong(f -> f.size).sum(); }

    /** Everything on the phone now, for the settings. */
    static List<ModelFile> installed(Engine e) { return (e == Engine.PC ? List.<List<ModelFile>>of() : e == Engine.DEMUCS ? List.of(HT, SIX, FT) : List.of(TWO, ALL4)).stream().flatMap(List::stream).filter(ModelFile::here).collect(Collectors.toList()); }
    static void delete(Engine e) throws IOException { for (ModelFile f : installed(e)) { Files.deleteIfExists(f.path()); Files.deleteIfExists(f.wide()); } Files.deleteIfExists(note(e)); }

    static void install(List<ModelFile> files, BiConsumer<String, Double> status, BooleanSupplier cancel) throws IOException, InterruptedException {
        Files.createDirectories(dir());
        double all = size(files), before = 0;
        for (ModelFile f : files) {
            double from = before;
            Net.file(f.url, f.path(), f.sha256, (n, total) -> status.accept(String.format("Getting the model · %.0f of %.0f MB", (from + n) / 1e6, all / 1e6), (from + n) / all), cancel);
            before += f.size;
        }
    }

    // ------------------------------------------------------------------ how long it takes here

    /** Seconds this phone needs for one piece of sound (7.8 seconds with Demucs, 12 with Spleeter), and to load the model. */
    public record Speed(double load, double piece) { }

    private static Path note(Engine e) { return dir().resolve("speed-" + e.name().toLowerCase(Locale.ROOT) + ".txt"); }
    static Speed speed(Engine e) {
        try { String[] p = Tools.text(note(e)).trim().split(" "); return new Speed(Double.parseDouble(p[0]), Double.parseDouble(p[1])); } catch (IOException | RuntimeException x) { return null; }
    }
    static void remember(Engine e, Speed s) { try { Files.createDirectories(dir()); Tools.write(note(e), s.load + " " + s.piece); } catch (IOException ignored) { } }

    /** Seconds for this much music with these options. guess is used until the real model has been timed. */
    static double time(Recipe r, double seconds, Speed s) {
        int models = r.engine == Engine.DEMUCS && r.kind == Kind.BEST ? r.parts.size() : 1;
        return s.load * models + pieces(r, seconds) * s.piece * (r.engine == Engine.SPLEETER && r.kind == Kind.FOUR ? 3 : 1);
    }
    static double pieces(Recipe r, double seconds) {
        if (r.engine == Engine.SPLEETER) return Math.ceil(seconds / 11.9);
        return Math.ceil(seconds / (7.8 * (1 - Double.parseDouble(r.quality.overlap)))) * r.quality.shifts * (r.kind == Kind.BEST ? r.parts.size() : 1);
    }

    /** "45 seconds", "3 minutes", "1.5 hours": rounded, because it is only a guide. */
    static String about(double sec) {
        if (sec < 20) { long n = Math.max(1, Math.round(sec)); return n + (n == 1 ? " second" : " seconds"); }
        if (sec < 90) return Math.round(sec / 5) * 5 + " seconds";
        if (sec < 600) { double m = Math.round(sec / 30) / 2.0; return (m == Math.rint(m) ? String.valueOf((int) m) : String.valueOf(m)) + " minutes"; }
        if (sec < 5400) return Math.round(sec / 60) + " minutes";
        double h = Math.round(sec / 1800) / 2.0;
        return (h == Math.rint(h) ? String.valueOf((int) h) : String.valueOf(h)) + " hours";
    }

    // ------------------------------------------------------------------ what the user can choose

    public enum Kind {
        VOCALS("Vocals + instrumental", "Vocals + instr.", "htdemucs", 1, "Vocals", "Instrumental"),
        FOUR("4 stems", "4 stems", "htdemucs", 1, "Vocals", "Drums", "Bass", "Other"),
        BEST("4 stems, best (slower)", "4 stems, best", "htdemucs_ft", 4, "Vocals", "Drums", "Bass", "Other"),
        SIX("6 stems (adds guitar, piano)", "6 stems", "htdemucs_6s", 1, "Vocals", "Drums", "Bass", "Other", "Guitar", "Piano");
        final String label, brief, model;
        final int passes;
        final List<String> parts;
        Kind(String l, String b, String m, int p, String... s) { label = l; brief = b; model = m; passes = p; parts = List.of(s); }
        @Override public String toString() { return label; }
    }

    public enum Format {
        FLAC("FLAC", "flac", "-c:a", "flac", "-sample_fmt", "s32", "-bits_per_raw_sample", "24"), WAV("WAV 24-bit", "wav", "-c:a", "pcm_s24le"),
        MP3("MP3 320", "mp3", "-c:a", "libmp3lame", "-b:a", "320k", "-id3v2_version", "3");
        final String label, ext;
        final List<String> args;
        Format(String l, String e, String... a) { label = l; ext = e; args = List.of(a); }
        @Override public String toString() { return label; }
    }

    /** Demucs splits the song "shifts" times at slightly different offsets and averages the results. */
    public enum Quality {
        NORMAL("Normal quality", 1, "0.25"), HIGH("High quality", 3, "0.35"), MAX("Maximum quality", 10, "0.5");
        final String label, overlap;
        final int shifts;
        Quality(String l, int s, String o) { label = l; shifts = s; overlap = o; }
        @Override public String toString() { return label; }
    }


    /** How one song is split, and which of the parts are kept. */
    public record Recipe(Engine engine, Kind kind, List<String> parts, Quality quality, Format format) {
        static Recipe all(Engine e, Kind k, Quality q, Format f) { return new Recipe(e, k, k.parts, q, f); }
        /** The same with another engine, as far as that one can. */
        Recipe with(Engine e) {
            boolean can = e.kinds().contains(kind);
            return new Recipe(e, can ? kind : Kind.FOUR, can ? parts : Kind.FOUR.parts, e == Engine.SPLEETER ? Quality.NORMAL : quality, format);
        }
        /** Which settings made a stem, as noted in stems.txt. */
        String made() { return engine == Engine.SPLEETER ? SPLEETER + " " + Quality.NORMAL.name() : kind.model + " " + quality.name(); }
        String brief() {
            return (parts.size() == kind.parts.size() ? kind.brief : String.join(", ", parts) + (kind == Kind.BEST ? " (best)" : ""))
                    + (engine == Engine.SPLEETER ? " · Spleeter" : (quality == Quality.NORMAL ? "" : " · " + (quality == Quality.MAX ? "Max" : quality.label.replace(" quality", ""))) + (engine == Engine.PC ? " · on your computer" : "")) + " · " + format.label;
        }
    }

    /** Whether one song or track is split, and how. */
    public static final class Pick {
        boolean on;
        Recipe recipe;
    }

    /** How stems are arranged inside the Stems folder. */
    public enum Folders {
        ONE("One folder"), SONG("Folder per song"), STEM("Folder per stem");
        final String label;
        Folders(String l) { label = l; }
        @Override public String toString() { return label; }
    }
    static volatile Folders folders = Folders.ONE;
    private static final String SPLEETER = "spleeter";

    /** A song to split. Its stems are named after it: "01 - Artist - Title (Vocals).flac". album names the folders for each stem. */
    public record Job(Path song, Recipe recipe, Folders folders, String album, Path root) {
        /** Next to the song. */
        Job(Path song, Recipe recipe) { this(song, recipe, Stems.folders, "", song.resolveSibling("Stems")); }
        /** In a folder of its own, for a song that lies where the app may not write. */
        Job(Path song, Recipe recipe, Path root) { this(song, recipe, Stems.folders, "", root); }

        String name() {
            String f = song.getFileName().toString();
            return Exporter.safe(f.contains(".") ? f.substring(0, f.lastIndexOf('.')) : f, 140);
        }
        String file(String part) { return name() + " (" + part + ")." + recipe.format.ext; }
        /** Where this part goes. A song's own folder is shortened, because its name is in the path twice and Windows has a limit. */
        Path home(String part) {
            return switch (folders) {
                case ONE -> root();
                case SONG -> root().resolve(Exporter.safe(name(), 80));
                case STEM -> root().resolve(album.isBlank() ? part : Exporter.safe(album, 100) + " (" + part + ")");
            };
        }
    }

    // ------------------------------------------------------------------ existing stems

    /** A stem counts as done only if it was made after the song was last saved. */
    private static boolean fresh(Path stem, Path song) {
        try { return Files.getLastModifiedTime(stem).compareTo(Files.getLastModifiedTime(song)) >= 0; } catch (IOException e) { return false; }
    }

    private static final String NOTES = "stems.txt";

    /** Which settings made each stem file: "Song (Vocals).flac = htdemucs NORMAL". */
    private static Map<String, String> notes(Path dir) {
        Map<String, String> m = new TreeMap<>();
        try {
            for (String l : Files.readAllLines(dir.resolve(NOTES))) { int i = l.lastIndexOf(" = "); if (i > 0) m.put(l.substring(0, i), l.substring(i + 3)); } // a title may have one too
        } catch (IOException ignored) { /* none yet */ }
        return m;
    }

    public enum Choice { REPLACE, SEPARATE, SKIP }

    private static final String UNKNOWN = Kind.FOUR.model + " " + Quality.NORMAL.name(); // stems from before notes were kept
    private static final List<String> NAMES = List.of("Vocals", "Instrumental", "Drums", "Bass", "Other", "Guitar", "Piano");

    /** "htdemucs_ft MAX" -> "Best model, Maximum quality": used for folder names and in the question to the user. */
    static String describe(String made) {
        String[] p = made.split(" ");
        if (p[0].equals(SPLEETER)) return "Spleeter";
        String m = p[0].equals(Kind.BEST.model) ? "Best model, " : p[0].equals(Kind.SIX.model) ? "6 stems, " : "";
        for (Quality q : Quality.values()) if (p.length > 1 && q.name().equals(p[1])) return m + q.label;
        return m + Quality.NORMAL.label;
    }

    /** The folders for versions that are kept apart, such as "Maximum quality". */
    private static final List<String> VERSIONS = java.util.stream.Stream.concat(Arrays.stream(Kind.values()).flatMap(k -> Arrays.stream(Quality.values()).map(q -> describe(k.model + " " + q.name()))), java.util.stream.Stream.of("Spleeter")).distinct().collect(Collectors.toList());

    /** Every name this stem of the song can have. */
    private static List<String> names(Job j, String part) { return Arrays.stream(Format.values()).map(f -> j.name() + " (" + part + ")." + f.ext).collect(java.util.stream.Collectors.toList()); }

    private static boolean holds(Path dir, Job j, String part) { return Files.isDirectory(dir) && names(j, part).stream().anyMatch(f -> Files.isRegularFile(dir.resolve(f))); }

    /** True once the user chose to keep versions apart for this song. */
    private static boolean separated(Job j) { return NAMES.stream().anyMatch(p -> VERSIONS.stream().anyMatch(v -> holds(j.home(p).resolve(v), j, p))); }

    /** Where this stem belongs: in its folder, or in one for its quality in there. */
    static Path target(Job j, String part) { return separated(j) ? j.home(part).resolve(describe(j.recipe.made())) : j.home(part); }

    /** True if these exact stems exist, are newer than the song, and were made with the same settings. */
    static boolean made(Job j) {
        String a = j.folders == Folders.STEM ? placed(j) : null;
        return done(a == null ? j : new Job(j.song, j.recipe, j.folders, a, j.root));
    }
    static boolean done(Job j) {
        for (String p : j.recipe.parts) {
            Path dir = target(j, p);
            if (!fresh(dir.resolve(j.file(p)), j.song) || !notes(dir).getOrDefault(j.file(p), UNKNOWN).equals(j.recipe.made())) return false;
        }
        return true;
    }

    /** The settings of an existing stem that splitting would overwrite with a different version, or null. */
    static String clash(Job j) {
        for (String p : j.recipe.parts) {
            Path dir = target(j, p);
            String old = notes(dir).getOrDefault(j.file(p), UNKNOWN);
            if (Files.exists(dir.resolve(j.file(p))) && !old.equals(j.recipe.made())) return old;
        }
        return null;
    }

    private static void move(Path from, Path to) throws IOException {
        Files.createDirectories(to.getParent());
        Files.move(from, to);
        Map<String, String> old = notes(from.getParent());
        String made = old.remove(from.getFileName().toString());
        writeNotes(from.getParent(), old);
        Map<String, String> now = notes(to.getParent()); // read after, because it can be the same folder
        now.put(to.getFileName().toString(), made == null ? UNKNOWN : made);
        writeNotes(to.getParent(), now);
    }

    /** Moves the stems of a song into folders named after the settings that made them. */
    static void separate(Job j) throws IOException {
        for (String p : NAMES) {
            Path dir = j.home(p);
            Map<String, String> notes = notes(dir);
            for (String f : names(j, p)) if (Files.isRegularFile(dir.resolve(f))) move(dir.resolve(f), dir.resolve(describe(notes.getOrDefault(f, UNKNOWN))).resolve(f));
        }
    }

    private static List<Path> dirs(Path root) {
        try (var st = Files.list(root)) { return st.filter(Files::isDirectory).collect(java.util.stream.Collectors.toList()); } catch (IOException e) { return List.of(); }
    }

    /**
     * Brings a song's stems to the names and folders used now, so they needn't be made again: earlier versions wrote Stems\Song\Vocals.flac,
     * and the user may have changed the folder option. Returns whether anything moved.
     */
    static boolean adopt(Job j) throws IOException {
        boolean any = false;
        Path root = j.root(), first = root.resolve(j.name());
        List<Path> all = dirs(root);
        for (String p : NAMES) {
            Set<Path> from = new LinkedHashSet<>(List.of(first, root.resolve(Exporter.safe(j.name(), 80)), root, root.resolve(p)));
            for (Path d : all) if (d.getFileName().toString().endsWith(" (" + p + ")")) from.add(d);
            for (Path src : from) for (int i = 0; i <= VERSIONS.size(); i++) {
                String v = i < VERSIONS.size() ? VERSIONS.get(i) : "";
                Path dir = src.resolve(v), to = j.home(p).resolve(v);
                if (!Files.isDirectory(dir)) continue;
                for (Format f : Format.values()) {
                    String name = j.name() + " (" + p + ")." + f.ext;
                    for (String old : src.equals(first) ? List.of(name, p + "." + f.ext) : List.of(name)) {
                        if (!Files.isRegularFile(dir.resolve(old)) || Files.exists(to.resolve(name))) continue;
                        move(dir.resolve(old), to.resolve(name));
                        dropSheet(dir); // what is left in there gets a new one the next time
                        any = true;
                    }
                }
                if (!dir.equals(root)) dir.toFile().delete(); // only works when it is empty
            }
        }
        return any;
    }

    // ------------------------------------------------------------------ a folder for each stem

    /** The album in the name of the folder that already has stems of this song, or null. */
    private static String placed(Job j) {
        for (Path d : dirs(j.root())) for (String p : NAMES) {
            String n = d.getFileName().toString();
            if (!n.equals(p) && (!n.endsWith(" (" + p + ")") || n.equals(Exporter.safe(j.name(), 80)))) continue;
            if (holds(d, j, p) || VERSIONS.stream().anyMatch(v -> holds(d.resolve(v), j, p))) return n.equals(p) ? "" : n.substring(0, n.length() - p.length() - 3);
        }
        return null;
    }

    private static final String OURS = "REM Written by Mixcarver";

    private static boolean ours(Path cue) { try { return Tools.text(cue).startsWith(OURS); } catch (IOException e) { return false; } }

    private static void dropSheet(Path dir) throws IOException {
        try (var st = Files.list(dir)) { for (Path p : st.filter(x -> x.toString().endsWith(".cue")).collect(java.util.stream.Collectors.toList())) if (ours(p)) Files.delete(p); }
    }

    /** A cue sheet for a stem's folder: opened in a player, it plays that stem of every song in order. */
    static void sheet(Job j, String part, String ffmpeg, BooleanSupplier cancel) throws IOException, InterruptedException {
        Path dir = target(j, part), home = j.home(part), cue = dir.resolve(home.getFileName() + (dir.equals(home) ? "" : " - " + dir.getFileName()) + ".cue");
        String end = " (" + part + ")." + j.recipe.format.ext;
        if (!Files.isDirectory(dir) || Files.exists(cue) && !ours(cue)) return;
        List<Path> files;
        try (var st = Files.list(dir)) { files = st.filter(p -> p.getFileName().toString().endsWith(end)).sorted().collect(java.util.stream.Collectors.toList()); }
        if (files.isEmpty()) return;
        if (Files.exists(cue)) {
            String now = Tools.text(cue);
            boolean same = Arrays.stream(now.split("\n")).filter(l -> l.startsWith("FILE ")).count() == files.size();
            for (Path p : files) same &= now.contains("FILE \"" + p.getFileName() + "\"") && fresh(cue, p);
            if (same) return;
        }
        StringBuilder b = new StringBuilder(OURS + "\nTITLE \"" + Exporter.q(home.getFileName().toString()) + "\"\n");
        int n = 1;
        for (Path p : files) {
            Map<String, String> t = tags(p, ffmpeg, cancel);
            String name = p.getFileName().toString();
            b.append("FILE \"").append(name).append(name.endsWith(".mp3") ? "\" MP3\n" : "\" WAVE\n").append(String.format("  TRACK %02d AUDIO\n", n++))
                    .append("    TITLE \"").append(Exporter.q(t.getOrDefault("title", name.substring(0, name.lastIndexOf('.'))))).append("\"\n");
            if (!t.getOrDefault("artist", "").isBlank()) b.append("    PERFORMER \"").append(Exporter.q(t.get("artist"))).append("\"\n");
            b.append("    INDEX 01 00:00:00\n");
        }
        Tools.write(cue, b.toString());
    }

    private static String plain(String album) { return album == null ? "" : Exporter.safe(album.replaceFirst("^Album - ", ""), 60).replaceFirst("^untitled$", ""); }

    private static <T> T most(Collection<T> all) {
        Map<T, Integer> n = new LinkedHashMap<>();
        for (T t : all) n.merge(t, 1, Integer::sum);
        return n.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
    }

    /** "Album - Artist". The artist is the album's own, or the one on most of its songs, with or without guests. */
    static String title(String album, List<Map<String, String>> tags, List<Path> existing) {
        for (Path d : existing) for (String p : NAMES) { // songs saved later go where the rest of the album is
            String n = d.getFileName().toString(), end = " (" + p + ")";
            if (n.endsWith(end) && (n.equals(album + end) || n.startsWith(album + " - "))) return n.substring(0, n.length() - end.length());
        }
        String artist = most(tags.stream().map(t -> t.getOrDefault("album_artist", "")).collect(java.util.stream.Collectors.toList()));
        if (artist == null || artist.isBlank()) {
            List<String> all = tags.stream().map(t -> t.getOrDefault("artist", "")).filter(s -> !s.isBlank()).collect(java.util.stream.Collectors.toList());
            artist = "";
            long best = tags.size() / 2;
            for (String a : new LinkedHashSet<>(all)) {
                long n = all.stream().filter(x -> x.equals(a) || x.matches("(?is)" + java.util.regex.Pattern.quote(a) + "\\s*([,;/&]|feat|ft|with|x ).*")).count();
                if (n > best) { best = n; artist = a; }
            }
        }
        artist = Exporter.safe(artist, 40);
        return artist.equals("untitled") || artist.startsWith("RTRFM 92.1") || album.toLowerCase(Locale.ROOT).contains(artist.toLowerCase(Locale.ROOT)) ? album : album + " - " + artist;
    }

    /** Names the folders for songs saved next to each other: by album where that is what they are, or else after the folder they are in. */
    static List<String> albums(Path dir, Path root, List<Map<String, String>> tags) {
        String here = dir.getFileName() == null ? "" : dir.getFileName().toString();
        List<Path> existing = dirs(root);
        List<String> all = tags.stream().map(t -> plain(t.get("album"))).collect(java.util.stream.Collectors.toList());
        String top = most(all);
        if (top != null && !top.isBlank() && Collections.frequency(all, top) * 2 > all.size() && (here.equals("Tracks") || here.toLowerCase(Locale.ROOT).contains(top.toLowerCase(Locale.ROOT))))
            return Collections.nCopies(all.size(), title(top, tags, existing));
        List<String> out = new ArrayList<>();
        boolean whole = all.stream().allMatch(a -> !a.isBlank() && Collections.frequency(all, a) > 1);
        for (String a : all) {
            if (!whole) { out.add(plain(here)); continue; }
            List<Map<String, String>> of = new ArrayList<>();
            for (int i = 0; i < all.size(); i++) if (all.get(i).equals(a)) of.add(tags.get(i));
            out.add(title(a, of, existing));
        }
        return out;
    }

    private static Map<String, String> tags(Path song, String ffmpeg, BooleanSupplier cancel) throws IOException, InterruptedException {
        Map<String, String> m = new HashMap<>();
        Path f = Files.createTempFile("tags-", ".txt");
        try {
            Tools.run(List.of(ffmpeg, "-loglevel", "error", "-nostdin", "-y", "-i", song.toString(), "-map_chapters", "-1", "-f", "ffmetadata", f.toString()), l -> { }, cancel);
            for (String l : Files.readAllLines(f)) { int i = l.indexOf('='); if (i > 0) m.putIfAbsent(l.substring(0, i).toLowerCase(Locale.ROOT), l.substring(i + 1).replaceAll("\\\\(.)", "$1").strip()); }
        } catch (IOException e) { /* no tags, so it goes by the folder's name */ } finally { Files.deleteIfExists(f); }
        return m;
    }

    /** Works out the folder names, if there is to be one for each stem. */
    private static List<Job> place(List<Job> jobs, String ffmpeg, Consumer<String> status, BooleanSupplier cancel) throws IOException, InterruptedException {
        Map<Job, String> names = new HashMap<>();
        Map<Path, List<Job>> together = new LinkedHashMap<>();
        for (Job j : jobs) if (j.folders == Folders.STEM) { names.put(j, placed(j)); together.computeIfAbsent(j.song.toAbsolutePath().getParent(), k -> new ArrayList<>()).add(j); }
        for (var e : together.entrySet()) {
            if (e.getValue().stream().allMatch(j -> names.get(j) != null)) continue;
            status.accept("Stems · reading the album's name…");
            List<Map<String, String>> tags = new ArrayList<>();
            for (Job j : e.getValue()) tags.add(tags(j.song, ffmpeg, cancel));
            List<String> found = albums(e.getKey(), e.getValue().get(0).root, tags);
            for (int i = 0; i < found.size(); i++) if (names.get(e.getValue().get(i)) == null) names.put(e.getValue().get(i), found.get(i));
        }
        return jobs.stream().map(j -> j.folders == Folders.STEM ? new Job(j.song, j.recipe, j.folders, names.get(j), j.root) : j).collect(java.util.stream.Collectors.toList());
    }

    private static void writeNotes(Path dir, Map<String, String> notes) throws IOException {
        if (notes.isEmpty()) { Files.deleteIfExists(dir.resolve(NOTES)); return; }
        Files.write(dir.resolve(NOTES), notes.entrySet().stream().map(e -> e.getKey() + " = " + e.getValue()).collect(java.util.stream.Collectors.toList()));
    }

    // ------------------------------------------------------------------ splitting

    /** Asked between two pieces: waits while the work is paused, and throws if it was cancelled. */
    public interface Gate { void pass() throws InterruptedException; }

    /**
     * Writes "Song (Vocals).flac" and so on into a Stems folder next to each song. Returns how many songs were split.
     * ask is called at most once, before any work, with the songs whose stems would be replaced by a different version.
     */
    static int split(Pc pc, List<Job> jobs, boolean skip, Function<List<Job>, Choice> ask, Consumer<String> log, BiConsumer<String, Double> status, Gate gate, BooleanSupplier cancel)
            throws IOException, InterruptedException {
        String ffmpeg = Tools.need("ffmpeg").toString();
        jobs = place(jobs.stream().distinct().collect(Collectors.toList()), ffmpeg, m -> status.accept(m, -1.0), cancel);
        int renamed = 0;
        for (Job j : jobs) try { if (adopt(j)) renamed++; } catch (IOException e) { log.accept("  Couldn't rename the existing stems of " + j.name() + ": " + e.getMessage()); }
        if (renamed > 0) log.accept("  Moved the existing stems of " + renamed + (renamed == 1 ? " song" : " songs") + " to their new names and folder.");
        List<Job> todo = jobs.stream().filter(j -> !skip || !done(j)).collect(Collectors.toList());
        if (todo.size() < jobs.size()) log.accept("  Stems already there for " + (jobs.size() - todo.size()) + ", skipped.");
        List<Job> clashes = todo.stream().filter(j -> clash(j) != null).collect(Collectors.toList());
        Set<Job> apart = new HashSet<>();
        if (!clashes.isEmpty()) {
            status.accept("Stems · waiting for your choice…", -1.0);
            Choice c = ask.apply(clashes);
            if (c == Choice.SEPARATE) apart.addAll(clashes);
            if (c == Choice.SKIP) {
                todo.removeAll(clashes);
                log.accept("  Kept the existing stems of " + clashes.size() + (clashes.size() == 1 ? " song." : " songs."));
            }
        }
        // Songs with the same model one after another, so it is loaded once
        todo.sort(Comparator.comparing(j -> j.recipe.made() + j.recipe.kind));
        int made = 0;
        try (Splitter splitter = new Splitter(gate)) {
            for (int i = 0; i < todo.size(); i++) {
                Job j = todo.get(i);
                Path tmp = Files.createTempDirectory("stems-");
                double from = i, all = todo.size();
                String n = (i + 1) + "/" + todo.size(), tag = "Stems " + n + " · " + j.name();
                try {
                    status.accept(tag, from / all);
                    if (j.recipe.engine == Engine.PC) pc.split(j.song, j.name(), j.recipe, tmp, (t, p) -> status.accept("Stems " + n + " · " + t + " · " + j.name(), (from + p) / all));
                    else {
                    Path pcm = tmp.resolve("song.f32");
                    Tools.run(List.of(ffmpeg, "-loglevel", "error", "-nostdin", "-y", "-i", j.song.toString(), "-map", "0:a:0", "-ar", "44100", "-ac", "2", "-f", "f32le", pcm.toString()), l -> { }, cancel);
                    long room = tmp.toFile().getUsableSpace(), need = Files.size(pcm) * j.recipe.parts.size() + 300_000_000L;
                    if (room < need) throw new IOException(String.format("There isn't enough free space for %s. It needs about %.1f GB for a while.", j.name(), need / 1e9));
                    splitter.split(pcm, j.recipe, tmp, p -> status.accept(tag, (from + p) / all));
                    }
                    if (apart.contains(j)) separate(j); // old stems only move or get replaced now, when the new ones are ready
                    save(j, tmp, ffmpeg, cancel);
                    log.accept("  Stems of " + j.name() + ": " + (j.folders == Folders.STEM ? j.root() : target(j, j.recipe.parts.get(0))));
                    made++;
                } finally { Exporter.deleteTree(tmp); }
            }
        }
        Set<Path> sheets = new HashSet<>();
        for (Job j : jobs) if (j.folders == Folders.STEM) for (String p : j.recipe.parts)
            if (sheets.add(target(j, p))) try { sheet(j, p, ffmpeg, cancel); } catch (IOException e) { log.accept("  Couldn't write a cue sheet: " + e.getMessage()); }
        return made;
    }

    /** Converts the parts the user wants, with the song's tags, and moves them into place. */
    private static void save(Job j, Path tmp, String ffmpeg, BooleanSupplier cancel) throws IOException, InterruptedException {
        Path tags = tmp.resolve("tags.txt");
        Tools.run(List.of(ffmpeg, "-loglevel", "error", "-nostdin", "-y", "-i", j.song.toString(), "-map_chapters", "-1", "-f", "ffmetadata", tags.toString()), l -> { }, cancel);
        String text = Tools.text(tags);
        Map<String, Path> to = new HashMap<>();
        for (String p : j.recipe.parts) to.put(p, target(j, p)); // before anything changes in there
        for (String part : j.recipe.parts) {
            Tools.write(tags, text.replaceFirst("(?m)^(title=.*)$", "$1 (" + part + ")"));
            Format f = j.recipe.format;
            Path out = tmp.resolve("part." + f.ext);
            Path ready = tmp.resolve(part + ".flac"); // from the computer
            List<String> c = new ArrayList<>(List.of(ffmpeg, "-loglevel", "error", "-nostdin", "-y"));
            c.addAll(Files.exists(ready) ? List.of("-i", ready.toString()) : List.of("-f", "f32le", "-ar", "44100", "-ac", "2", "-i", tmp.resolve(part + ".f32").toString()));
            c.addAll(List.of("-f", "ffmetadata", "-i", tags.toString(), "-map", "0:a:0", "-map_metadata", "1"));
            c.addAll(f.args);
            c.add(out.toString());
            Tools.run(c, l -> { }, cancel);
            Path dir = Files.createDirectories(to.get(part));
            Files.move(out, dir.resolve(j.file(part)), StandardCopyOption.REPLACE_EXISTING);
            Map<String, String> notes = notes(dir);
            notes.put(j.file(part), j.recipe.made());
            writeNotes(dir, notes);
        }
    }
}
