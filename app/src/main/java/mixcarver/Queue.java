package mixcarver;

import mixcarver.Model.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.CRC32;

/**
 * Songs waiting to be saved and split, kept on disk. Each one is a copy of the song with every choice as it was when it was added,
 * so changing the song in the list afterwards changes nothing here.
 *
 * It is a log that only grows: one line for everything that happens, each with its own checksum. Adding a thousand songs is one write,
 * and finishing one is one short line. If the power goes, at most the line that was being written is lost.
 */
final class Queue {
    enum State { WAITING, SAVED, DONE, FAILED } // SAVED: the files are there, but stems still have to be made

    /** A file that was written, and the stems wanted of it, or null. */
    record Out(Path file, Map<String, Object> stems) { }

    static final class Entry {
        long id, batch, time;
        String key, name, what, dir;   // the song's address; what it is called; what will be done; where it goes
        boolean link;
        Map<String, Object> all;       // everything, as it is on disk
        State state = State.WAITING;
        String why = "";
        List<Out> files = List.of();
        long changed;                  // when the state last changed
        boolean open() { return state == State.WAITING || state == State.SAVED; }
    }

    private static final long KEEP = 7 * 24 * 3600_000L; // finished ones are forgotten after a week

    private final Path dir, file;
    final Session pictures;            // only for reading and writing songs as text
    private FileChannel lock, out;
    private final Map<Long, Entry> entries = new LinkedHashMap<>();
    private long next = 1;
    private int lines;
    /** Lines that couldn't be read when it was opened, apart from one that was cut off at the end. */
    int damaged;
    volatile Runnable changed = () -> { };

    private Queue(Path dir) { this.dir = dir; file = dir.resolve("queue.log"); pictures = new Session(dir); }

    /** Null if another Mixcarver window has it. */
    static Queue open(Path dir) throws IOException {
        Queue q = new Queue(dir);
        Files.createDirectories(dir);
        q.lock = FileChannel.open(dir.resolve("lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try { if (q.lock.tryLock() == null) { q.lock.close(); return null; } } catch (OverlappingFileLockException e) { q.lock.close(); return null; }
        try { q.load(); } catch (IOException | RuntimeException e) { q.lock.close(); throw e; }
        return q;
    }

    synchronized void close() {
        try { if (out != null) out.close(); lock.close(); } catch (IOException ignored) { }
    }

    // ------------------------------------------------------------------ the file

    private static String crc(byte[] b, int from, int to) { CRC32 c = new CRC32(); c.update(b, from, to - from); return String.format(Locale.ROOT, "%08x", c.getValue()); }

    @SuppressWarnings("unchecked")
    private void load() throws IOException {
        byte[] b = Files.exists(file) ? Files.readAllBytes(file) : new byte[0];
        int good = 0;
        for (int from = 0; from < b.length; ) {
            int to = from;
            while (to < b.length && b[to] != '\n') to++;
            if (to == b.length) break; // cut off
            try {
                if (to - from < 10 || !crc(b, from + 9, to).equals(new String(b, from, 8, StandardCharsets.US_ASCII))) throw new IllegalArgumentException();
                apply((Map<String, Object>) Json.parse(new String(b, from + 9, to - from - 9, StandardCharsets.UTF_8)));
            } catch (RuntimeException e) { damaged++; }
            lines++;
            good = from = to + 1;
        }
        if (damaged > 0) Files.copy(file, dir.resolve("queue-damaged.log"), StandardCopyOption.REPLACE_EXISTING);
        long old = System.currentTimeMillis() - KEEP;
        boolean gone = entries.values().removeIf(e -> e.state == State.DONE && e.changed < old);
        if (damaged > 0 || good < b.length || gone || lines > 200 && lines > 2 * entries.size()) compact(); else append();
        tidy();
    }

    private void append() throws IOException { out = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND); }

    private static void line(java.io.ByteArrayOutputStream o, Map<String, Object> m) {
        byte[] b = Json.write(m).getBytes(StandardCharsets.UTF_8);
        byte[] c = (crc(b, 0, b.length) + " ").getBytes(StandardCharsets.US_ASCII);
        o.write(c, 0, c.length); o.write(b, 0, b.length); o.write('\n');
    }

    /** On disk for certain when this returns. */
    private void write(List<Map<String, Object>> events) throws IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        for (Map<String, Object> m : events) line(o, m);
        long before = out.size();
        try {
            ByteBuffer b = ByteBuffer.wrap(o.toByteArray());
            while (b.hasRemaining()) out.write(b);
            out.force(false);
        } catch (IOException e) { try { out.truncate(before); } catch (IOException ignored) { } throw e; } // a full disk mustn't leave half a line in the middle
        for (Map<String, Object> m : events) apply(m);
        lines += events.size();
        if (lines > 2000 && lines > 4 * entries.size()) compact();
    }

    /** Writes it again with only what still counts. */
    private void compact() throws IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        lines = 0;
        for (Entry e : entries.values()) {
            line(o, e.all); lines++;
            if (e.state != State.WAITING || !e.why.isEmpty()) { line(o, stateLine(e.id, e.state, e.why, e.files, e.changed)); lines++; }
        }
        if (out != null) out.close();
        pictures.put(file, o.toByteArray());
        append();
    }

    /** Deletes pictures nothing here uses any more. */
    private void tidy() {
        Set<String> used = new HashSet<>();
        for (Entry e : entries.values()) named(e.all, used);
        pictures.tidy(used);
    }
    private static void named(Object o, Set<String> into) {
        if (o instanceof Map<?, ?> m) m.forEach((k, v) -> { if ("picture".equals(k)) into.add(String.valueOf(v)); else named(v, into); });
        else if (o instanceof List<?> l) l.forEach(x -> named(x, into));
    }

    // ------------------------------------------------------------------ what a line means

    private static long whole(Map<String, Object> m, String k) { return m.get(k) instanceof Number n ? n.longValue() : 0; }
    private static String text(Map<String, Object> m, String k) { String s = Json.str(m, k); return s == null ? "" : s; }

    private void apply(Map<String, Object> m) {
        switch (text(m, "e")) {
            case "add" -> {
                Entry e = new Entry();
                e.id = whole(m, "id"); e.batch = whole(m, "batch"); e.time = e.changed = whole(m, "time");
                e.key = text(m, "key"); e.name = text(m, "name"); e.what = text(m, "what"); e.dir = text(m, "dir"); e.link = Json.bool(m, "link"); e.all = m;
                if (e.id <= 0 || e.key.isEmpty()) throw new IllegalArgumentException();
                entries.put(e.id, e);
                next = Math.max(next, Math.max(e.id, e.batch) + 1);
            }
            case "state" -> {
                Entry e = entries.get(whole(m, "id"));
                if (e == null) return;
                e.state = State.valueOf(text(m, "s")); e.why = text(m, "why"); e.changed = whole(m, "time");
                List<Out> f = new ArrayList<>();
                for (Map<String, Object> x : Session.maps(m.get("files"))) f.add(new Out(Paths.get(text(x, "f")), Json.obj(x, "stems").isEmpty() ? null : Json.obj(x, "stems")));
                e.files = f;
            }
            case "gone" -> { if (m.get("ids") instanceof List<?> l) for (Object x : l) if (x instanceof Number n) entries.remove(n.longValue()); }
            default -> throw new IllegalArgumentException();
        }
    }

    private static Map<String, Object> stateLine(long id, State s, String why, List<Out> files, long time) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("e", "state"); m.put("id", (double) id); m.put("s", s.name()); m.put("time", (double) time);
        if (why != null && !why.isEmpty()) m.put("why", why);
        if (!files.isEmpty()) {
            List<Object> l = new ArrayList<>();
            for (Out f : files) { Map<String, Object> x = new LinkedHashMap<>(); x.put("f", f.file.toString()); if (f.stems != null) x.put("stems", f.stems); l.add(x); }
            m.put("files", l);
        }
        return m;
    }

    // ------------------------------------------------------------------ using it

    synchronized List<Entry> all() { return new ArrayList<>(entries.values()); }
    synchronized Entry get(long id) { return entries.get(id); }
    synchronized int open() { int n = 0; for (Entry e : entries.values()) if (e.open()) n++; return n; }

    static String key(Item i) { return i.file == null ? i.link() : i.file.toAbsolutePath().toString(); }

    /** The songs of these that already wait here. */
    synchronized Map<Item, List<Entry>> waiting(List<Item> items) {
        Map<String, List<Entry>> by = new HashMap<>();
        for (Entry e : entries.values()) if (e.state == State.WAITING) by.computeIfAbsent(e.key, k -> new ArrayList<>()).add(e);
        Map<Item, List<Entry>> m = new LinkedHashMap<>();
        for (Item i : items) if (by.containsKey(key(i))) m.put(i, by.get(key(i)));
        return m;
    }

    /**
     * Adds copies of these songs, and takes out those in replace, in one step. describe says in a few words what will be done.
     * Those in alone are files that are only split, where they are, with the stems wanted of them.
     */
    void add(Source s, List<Item> items, Map<Item, Map<String, Object>> alone, Map<String, Object> options, String dir, java.util.function.Function<Item, String> describe, Collection<Entry> replace) throws IOException {
        Map<String, byte[]> pics = new HashMap<>();
        List<Map<String, Object>> events = new ArrayList<>();
        synchronized (this) {
            long batch = next, id = next, now = System.currentTimeMillis();
            int total = s.items == null ? items.size() : s.items.size();
            for (Item i : items) {
                Map<String, Object> m = new LinkedHashMap<>(), src = new LinkedHashMap<>();
                m.put("e", "add"); m.put("id", (double) id++); m.put("batch", (double) batch); m.put("time", (double) now);
                m.put("key", key(i)); m.put("link", i.file == null); m.put("dir", dir);
                m.put("name", i.artist.isBlank() || i.title.isBlank() ? i.title.isBlank() ? i.rawTitle : i.title : i.artist + " - " + i.title);
                m.put("what", describe.apply(i)); m.put("opt", options);
                src.put("url", s.url); src.put("title", s.title); src.put("playlist", s.playlist); src.put("album", s.album); src.put("local", s.local); src.put("total", (double) total);
                src.put("whole", s.playlist && alone.isEmpty() && items.size() == total); src.put("count", (double) items.size());
                m.put("src", src); m.put("item", Session.item(i, null, pics));
                if (i.file != null) { m.put("size", (double) Files.size(i.file)); m.put("date", (double) Files.getLastModifiedTime(i.file).toMillis()); }
                events.add(m);
                if (alone.containsKey(i)) events.add(stateLine(id - 1, State.SAVED, "", List.of(new Out(i.file, alone.get(i))), now));
            }
            for (var p : pics.entrySet()) if (!Files.exists(pictures.at(p.getKey()))) pictures.put(pictures.at(p.getKey()), p.getValue());
            if (!replace.isEmpty()) events.add(gone(replace));
            write(events);
        }
        changed.run();
    }

    private static Map<String, Object> gone(Collection<Entry> l) {
        Map<String, Object> m = new LinkedHashMap<>();
        List<Object> ids = new ArrayList<>();
        for (Entry e : l) ids.add((double) e.id);
        m.put("e", "gone"); m.put("ids", ids);
        return m;
    }

    void remove(Collection<Entry> l) throws IOException {
        if (l.isEmpty()) return;
        synchronized (this) { write(List.of(gone(l))); }
        changed.run();
    }

    /** Ignored if the song was taken out meanwhile. */
    void set(long id, State s, String why, List<Out> files) throws IOException {
        synchronized (this) { if (!entries.containsKey(id)) return; write(List.of(stateLine(id, s, why, files, System.currentTimeMillis()))); }
        changed.run();
    }

    /** Failed ones wait again. Of those that only miss their stems, the files are kept. */
    void retry(Collection<Entry> l) throws IOException {
        List<Map<String, Object>> events = new ArrayList<>();
        for (Entry e : l) if (e.state == State.FAILED) events.add(stateLine(e.id, e.files.isEmpty() ? State.WAITING : State.SAVED, "", e.files, System.currentTimeMillis()));
        if (events.isEmpty()) return;
        synchronized (this) { write(events); }
        changed.run();
    }

    // ------------------------------------------------------------------ back to songs

    /** What the song came from, as far as saving it needs that. */
    static Source source(Entry e, Item i) {
        Map<String, Object> m = Json.obj(e.all, "src");
        Source s = Json.bool(m, "local") ? Source.files() : new Source(text(m, "url"), text(m, "title"));
        s.playlist = Json.bool(m, "playlist"); s.album = Json.bool(m, "album");
        s.items = Collections.nCopies((int) Math.max(1, whole(m, "total")), i); // only their number matters
        return s;
    }

    /** The song with its choices. A file still has to be read, and then given to finish(). */
    Item item(Entry e) { return pictures.item(Json.obj(e.all, "item")); }

    /** Whether the file is still the one that was added. */
    static void check(Entry e, Item i) throws IOException {
        if (i.file == null) return;
        if (!Files.isRegularFile(i.file)) throw new IOException("The file is no longer there.");
        if (Files.size(i.file) != whole(e.all, "size") || Files.getLastModifiedTime(i.file).toMillis() != whole(e.all, "date")) throw new IOException("The file was changed after it was added to the queue, so the cuts may no longer fit. Add it again.");
    }

    /** The files of a playlist that was added whole and is finished now, in order. Null if it isn't, or if any is missing. */
    synchronized List<Path> playlist(long batch) {
        List<Path> l = new ArrayList<>();
        int n = 0, want = -1;
        for (Entry e : entries.values()) {
            if (e.batch != batch) continue;
            Map<String, Object> s = Json.obj(e.all, "src");
            if (!Json.bool(s, "whole") || e.state != State.DONE) return null;
            want = (int) whole(s, "count"); n++;
            for (Out f : e.files) l.add(f.file);
        }
        return n == want && !l.isEmpty() ? l : null;
    }
}
