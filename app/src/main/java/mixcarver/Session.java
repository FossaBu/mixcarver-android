package mixcarver;

import mixcarver.Model.*;

import java.io.IOException;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** The user's work on disk: the files, the songs behind links, and everything changed about them. Written every few seconds, so a crash or a power cut loses next to nothing. */
public final class Session {
    static final String RESCUED = "Recovered cuts";

    private final Path dir, file;
    private FileChannel lock;
    private String last = "";

    Session(Path dir) { this.dir = dir; file = dir.resolve("work.json"); }

    /** Null if another Mixcarver window already keeps its work there, or it can't be written. Tests keep nothing unless they name a folder. */
    static Session open() {
        String test = System.getProperty("mixcarver.session");
        if (test == null && System.getProperty("mixcarver.settings") != null) return null;
        Session s = new Session(test != null ? Paths.get(test) : Tools.HOME.resolve("session"));
        try {
            Files.createDirectories(s.dir);
            s.lock = FileChannel.open(s.dir.resolve("lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            if (s.lock.tryLock() == null) { s.lock.close(); return null; }
            Files.createDirectories(s.songs());
            try (var st = Files.newDirectoryStream(s.songs(), "part*")) { for (Path p : st) Exporter.deleteTree(p); } // downloads that were cut short
            return s;
        } catch (IOException | OverlappingFileLockException e) { return null; }
    }

    /** Songs downloaded for Listen and cut. */
    Path songs() { return dir.resolve("songs"); }

    /** What was kept, or null. A file that can't be understood is put aside, not written over. */
    @SuppressWarnings("unchecked")
    Map<String, Object> read() throws IOException {
        if (!Files.exists(file)) return null;
        try { return (Map<String, Object>) Json.parse(Tools.text(file)); }
        catch (RuntimeException | java.nio.charset.CharacterCodingException e) {
            Files.move(file, dir.resolve("work-unreadable.json"), StandardCopyOption.REPLACE_EXISTING);
            throw new IOException("the file is damaged");
        }
    }

    /** Writes only what changed since the last time, and never leaves half a file behind. */
    synchronized void write(String json, Map<String, byte[]> pictures) throws IOException {
        if (json.equals(last)) return;
        for (var p : pictures.entrySet()) if (!Files.exists(dir.resolve(p.getKey()))) put(dir.resolve(p.getKey()), p.getValue());
        put(file, json.getBytes(StandardCharsets.UTF_8));
        last = json;
        tidy(pictures.keySet());
    }

    Path at(String name) { return dir.resolve(name); }

    void put(Path to, byte[] b) throws IOException {
        Path part = dir.resolve(to.getFileName() + ".part");
        Files.write(part, b, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
        Files.move(part, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    synchronized void clear() throws IOException { Files.deleteIfExists(file); last = ""; tidy(Set.of()); Exporter.deleteTree(songs()); }

    /** Deletes pictures nothing uses any more. */
    void tidy(Set<String> keep) {
        try (var st = Files.newDirectoryStream(dir, "*.img")) { for (Path p : st) if (!keep.contains(p.getFileName().toString())) Files.deleteIfExists(p); }
        catch (IOException | DirectoryIteratorException ignored) { }
    }

    // ------------------------------------------------------------------ to text

    static Map<String, Object> source(Source s, Item drafted, List<Cutter.Row> draft, Map<String, byte[]> pics) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("url", s.url); m.put("title", s.title); m.put("wanted", s.wantedId); m.put("list", s.list);
        m.put("local", s.local); m.put("playlist", s.playlist); m.put("album", s.album); m.put("search", s.search); m.put("single", s.single);
        if (!s.asked.isEmpty()) { Map<String, Object> n = new LinkedHashMap<>(); s.asked.forEach((k, v) -> n.put(k.name(), v)); m.put("asked", n); }
        m.put("items", s.items.stream().map(i -> item(i, i == drafted ? draft : null, pics)).collect(java.util.stream.Collectors.toList()));
        return m;
    }

    static Map<String, Object> item(Item i, List<Cutter.Row> draft, Map<String, byte[]> pics) {
        if (i.saved != null) { cover(i.savedPics, pics); return i.saved; } // not read yet, or it can't be read now, so what was kept stays
        Map<String, Object> m = new LinkedHashMap<>();
        if (i.file != null) m.put("file", i.file.toString());
        else {
            m.put("id", i.id); m.put("page", i.page); m.put("rawTitle", i.rawTitle); m.put("channel", i.channel); m.put("thumbUrl", i.thumbUrl); m.put("artUrl", i.artUrl);
            m.put("preview", i.preview); m.put("previewOk", i.previewOk); m.put("locked", i.locked); m.put("duration", i.duration); m.put("index", i.index);
            m.put("detailed", i.detailed);
        }
        m.put("checked", i.checked);
        if (i.file == null || i.detailed) {
            m.put("artist", i.artist); m.put("title", i.title); m.put("album", i.album); m.put("year", i.year);
            m.put("edited", i.edited); m.put("cut", i.cutChoice); m.put("use", i.use); m.put("savedLook", i.savedLook);
            look(m, i.cover, i.stems, pics);
            Map<String, Object> lists = new LinkedHashMap<>();
            if (i.detailed) i.lists.forEach((k, v) -> lists.put(k, v.stream().map(x -> mark(x, x.start, x.artist, x.title, x.fadeIn, x.fadeOut, pics)).collect(java.util.stream.Collectors.toList())));
            m.put("lists", lists);
            if (!i.tracklist.isEmpty()) m.put("tracklist", i.tracklist);
            if (draft != null && draft.size() > 1) m.put("draft", draft.stream().map(r -> mark(r.from, r.start, r.artist, r.title, r.fadeIn, r.fadeOut, pics)).collect(java.util.stream.Collectors.toList()));
        }
        return m;
    }

    /** from may be null: a cut made just now. */
    private static Map<String, Object> mark(Mark from, double start, String artist, String title, double fadeIn, double fadeOut, Map<String, byte[]> pics) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("start", start); m.put("artist", artist); m.put("title", title);
        if (fadeIn > 0) m.put("fadeIn", fadeIn);
        if (fadeOut > 0) m.put("fadeOut", fadeOut);
        if (from != null) { if (!from.on) m.put("off", true); look(m, from.cover, from.stems, pics); }
        return m;
    }

    private static void look(Map<String, Object> m, Cover c, Stems.Pick p, Map<String, byte[]> pics) {
        if (c.pick != Cover.Pick.AUTO) m.put("cover", c.pick.name());
        if (c.pick == Cover.Pick.CUSTOM && c.custom != null) { String n = name(c.custom); pics.put(n, c.custom); m.put("picture", n); }
        if (p.recipe != null) m.put("stems", recipe(p));
    }

    static Map<String, Object> recipe(Stems.Pick p) {
        Stems.Recipe r = p.recipe;
        return new LinkedHashMap<>(Map.of("on", p.on, "engine", r.engine().name(), "kind", r.kind().name(), "parts", r.parts(), "quality", r.quality().name(), "format", r.format().name()));
    }

    private static void cover(Map<String, byte[]> from, Map<String, byte[]> pics) { if (from != null) pics.putAll(from); }

    private static final Map<byte[], String> NAMES = Collections.synchronizedMap(new WeakHashMap<>()); // arrays compare by identity, which is what is wanted here
    private static String name(byte[] b) {
        return NAMES.computeIfAbsent(b, x -> {
            try { return Net.hex(java.security.MessageDigest.getInstance("SHA-1").digest(x)) + ".img"; } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
        });
    }

    // ------------------------------------------------------------------ and back

    Source source(Map<String, Object> m) {
        boolean local = Json.bool(m, "local");
        Source s = local ? Source.files() : new Source(Json.str(m, "url"), or(Json.str(m, "title"), ""));
        s.wantedId = Json.str(m, "wanted"); s.list = Json.str(m, "list");
        s.playlist = Json.bool(m, "playlist"); s.album = Json.bool(m, "album"); s.search = Json.bool(m, "search"); s.single = Json.bool(m, "single");
        if (m.get("asked") instanceof Map<?, ?> n) for (Search.In i : Search.In.values()) if (n.get(i.name()) instanceof Number x) s.asked.put(i, x.intValue());
        s.restored = !local;
        s.items = new ArrayList<>();
        for (Map<String, Object> x : maps(m.get("items"))) try { s.items.add(item(x)); } catch (RuntimeException e) { /* one bad entry mustn't cost the others */ }
        return s;
    }

    Item item(Map<String, Object> m) {
        String f = Json.str(m, "file");
        Item i = new Item(f == null ? null : Paths.get(f));
        i.checked = Json.bool(m, "checked");
        if (f != null) { // the file is read again first: its cover and other tags aren't kept here
            i.saved = m;
            i.savedPics = new HashMap<>();
            collect(m, i.savedPics);
            return i;
        }
        i.id = Json.str(m, "id"); i.page = Json.str(m, "page"); i.rawTitle = or(Json.str(m, "rawTitle"), ""); i.channel = or(Json.str(m, "channel"), "");
        i.thumbUrl = Json.str(m, "thumbUrl"); i.artUrl = Json.str(m, "artUrl");
        i.preview = Json.bool(m, "preview"); i.previewOk = Json.bool(m, "previewOk"); i.locked = Json.bool(m, "locked");
        i.duration = num(m, "duration"); i.index = (int) num(m, "index");
        apply(i, m);
        i.detailed = Json.bool(m, "detailed");
        return i;
    }

    /** Puts the kept changes back on a file that has just been read. */
    void reapply(Item i) {
        Map<String, Object> m = i.saved;
        if (m == null || !i.detailed) return;
        if (m.containsKey("title")) try { apply(i, m); } catch (RuntimeException ignored) { }
        i.saved = null; i.savedPics = null;
    }

    private void apply(Item i, Map<String, Object> m) {
        i.artist = or(Json.str(m, "artist"), ""); i.title = or(Json.str(m, "title"), ""); i.album = or(Json.str(m, "album"), ""); i.year = or(Json.str(m, "year"), "");
        i.edited = Json.bool(m, "edited"); i.cutChoice = m.get("cut") instanceof Boolean b ? b : null; i.savedLook = Json.str(m, "savedLook");
        look(m, i.cover, i.stems);
        i.lists.clear();
        Json.obj(m, "lists").forEach((k, v) -> i.lists.put(k, marks(v)));
        i.tracklist = new ArrayList<>();
        if (m.get("tracklist") instanceof List<?> l) for (Object x : l) i.tracklist.add(String.valueOf(x));
        i.use = Json.str(m, "use");
        if (!i.lists.containsKey(i.use)) i.use = i.lists.isEmpty() ? null : i.lists.keySet().iterator().next();
        List<Mark> draft = marks(m.get("draft"));
        if (draft.size() > 1) { i.lists.put(RESCUED, draft); i.use = RESCUED; i.cutChoice = true; i.edited = true; } // the app ended while these were being made
    }

    private List<Mark> marks(Object o) {
        List<Mark> out = new ArrayList<>();
        for (Map<String, Object> m : maps(o)) {
            Mark k = new Mark(num(m, "start"), or(Json.str(m, "artist"), ""), or(Json.str(m, "title"), ""));
            k.on = !Json.bool(m, "off");
            k.fadeIn = num(m, "fadeIn"); k.fadeOut = num(m, "fadeOut");
            look(m, k.cover, k.stems);
            out.add(k);
        }
        return out;
    }

    private void look(Map<String, Object> m, Cover c, Stems.Pick p) {
        c.pick = pick(Cover.Pick.values(), Json.str(m, "cover"), Cover.Pick.AUTO);
        if (c.pick == Cover.Pick.CUSTOM && (c.custom = picture(Json.str(m, "picture"))) == null) c.pick = Cover.Pick.AUTO;
        Map<String, Object> s = Json.obj(m, "stems");
        if (s.isEmpty()) return;
        p.recipe = recipe(s);
        p.on = Json.bool(s, "on");
    }

    static Stems.Recipe recipe(Map<String, Object> s) {
        Stems.Kind kind = pick(Stems.Kind.values(), Json.str(s, "kind"), Stems.Kind.VOCALS);
        List<String> parts = s.get("parts") instanceof List<?> l ? l.stream().map(String::valueOf).filter(kind.parts::contains).collect(java.util.stream.Collectors.toList()) : List.of();
        return new Stems.Recipe(pick(Stems.Engine.values(), Json.str(s, "engine"), Stems.Engine.DEMUCS), kind, parts.isEmpty() ? kind.parts : parts, pick(Stems.Quality.values(), Json.str(s, "quality"), Stems.Quality.NORMAL), pick(Stems.Format.values(), Json.str(s, "format"), Stems.Format.FLAC));
    }

    private final Map<String, byte[]> loaded = new HashMap<>(); // the same picture is often on many tracks
    private byte[] picture(String name) {
        if (name == null || !name.matches("[0-9a-f]{40}\\.img")) return null;
        return loaded.computeIfAbsent(name, n -> { try { return Files.readAllBytes(dir.resolve(n)); } catch (IOException e) { return null; } });
    }

    /** Every picture named somewhere in there, so it isn't deleted while the file hasn't been read. */
    private void collect(Object o, Map<String, byte[]> into) {
        if (o instanceof Map<?, ?> m) m.forEach((k, v) -> { if ("picture".equals(k)) { byte[] b = picture(String.valueOf(v)); if (b != null) into.put(String.valueOf(v), b); } else collect(v, into); });
        else if (o instanceof List<?> l) l.forEach(x -> collect(x, into));
    }

    private static <E extends Enum<E>> E pick(E[] all, String name, E usual) { for (E e : all) if (e.name().equals(name)) return e; return usual; }
    private static String or(String s, String usual) { return s == null ? usual : s; }
    private static double num(Map<String, Object> m, String k) { return m.get(k) instanceof Double d ? d : 0; }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> maps(Object o) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (o instanceof List<?> l) for (Object x : l) if (x instanceof Map<?, ?>) out.add((Map<String, Object>) x);
        return out;
    }
}
