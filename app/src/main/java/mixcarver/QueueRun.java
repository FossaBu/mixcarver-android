package mixcarver;

import mixcarver.Model.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Works through the queue. It can be stopped at any moment, also by a power cut, and goes on from there the next time. */
final class QueueRun {
    /** The parts that differ between the apps. */
    interface Host {
        void log(String s);
        void status(String text, double part);
        BooleanSupplier cancel();
        /** Splits these into stems without asking anything. */
        void split(List<Stems.Job> jobs, boolean skip) throws IOException, InterruptedException;
        /** One of those jobs. stems is what Session.recipe made of the choice. */
        default Stems.Job job(Path song, Map<String, Object> stems, Stems.Folders folders) { return new Stems.Job(song, Session.recipe(stems), folders, "", Json.str(stems, "root") == null ? song.resolveSibling("Stems") : Paths.get(Json.str(stems, "root"))); }
    }

    /** Thrown by split when stems can't be made now, but later: the songs keep waiting for them. */
    static final class Later extends IOException { Later(String m) { super(m); } }
    private String later;               // why stems have to wait, once that is known
    final Set<Path> touched = new HashSet<>(); // folders with something new in them

    static final int GROUP = 8;        // songs saved before their stems are made together, since loading the model takes a while
    private static final long MINUTE = Long.getLong("mixcarver.minute", 60_000), ROOM = 1_000_000_000L;
    private static final int[] SLOWER = {15, 30, 60, 60}, OFFLINE = {1, 3, 5, 10, 15, 30, 60}; // minutes

    private final Queue q;
    private final Host h;
    private final BooleanSupplier cancel;
    /** Set to stop after the song that is being saved. */
    volatile boolean soon;
    /** The songs being worked on. */
    final Set<Long> now = java.util.concurrent.ConcurrentHashMap.newKeySet();
    int saved, split, failed, files;
    private int turn;
    Path last;                          // a folder with something new in it

    private static final class Hold { long until; int times; }
    private final Map<String, Hold> holds = new HashMap<>(); // sites that need a rest
    private final Set<String> given = new HashSet<>();       // sites that got enough chances in this run

    QueueRun(Queue q, Host h) { this.q = q; this.h = h; cancel = h.cancel(); }

    /** Returns what to tell the user. */
    String run() throws IOException, InterruptedException {
        List<Queue.Entry> left = new ArrayList<>();
        for (Queue.Entry e : q.all()) if (e.state == Queue.State.SAVED) left.add(e);
        for (int i = 0; i < left.size() && !stop(); i += GROUP) stems(left.subList(i, Math.min(left.size(), i + GROUP)));
        String why = "";
        while (!stop()) {
            List<Queue.Entry> group = new ArrayList<>();
            long wake = Long.MAX_VALUE, now = System.currentTimeMillis();
            int others = 0;
            for (Queue.Entry e : q.all()) {
                if (e.state != Queue.State.WAITING) continue;
                String site = site(e);
                if (given.contains(site)) { others++; continue; }
                Hold x = holds.get(site);
                if (x != null && x.until > now) { wake = Math.min(wake, x.until); continue; }
                if (group.size() < GROUP) group.add(e);
            }
            if (group.isEmpty()) {
                if (wake == Long.MAX_VALUE) { if (others > 0) why = " " + others + (others == 1 ? " song is" : " songs are") + " still waiting, because " + String.join(" and ", new TreeSet<>(given)) + " didn't answer properly."; break; }
                h.status("Waiting until " + new java.text.SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date(wake)) + ", because a site can't be reached or asked for fewer requests.", -1);
                while (System.currentTimeMillis() < wake && !stop() && !fresh()) Thread.sleep(300);
                continue;
            }
            if (!save(group)) { why = " Stopped, because the disk is almost full."; break; }
        }
        if (later != null) { int n = 0; for (Queue.Entry e : q.all()) if (e.state == Queue.State.SAVED) n++; if (n > 0) why += " " + n + (n == 1 ? " song still waits" : " songs still wait") + " for stems: " + later; }
        String m = files > 0 ? "Saved " + files + (files == 1 ? " file" : " files") + (split > 0 ? " and split " + split + (split == 1 ? " song" : " songs") + " into stems" : "") + "." : split > 0 ? "Split " + split + (split == 1 ? " song" : " songs") + " into stems." : saved > 0 ? "Everything was already saved." : "Nothing was saved.";
        return m + (failed > 0 ? " " + failed + (failed == 1 ? " song" : " songs") + " failed: the queue says why." : "") + why;
    }

    private boolean stop() { return soon || cancel.getAsBoolean(); }
    /** Whether something can be done after all while waiting, such as a song from another site that was just added. */
    private boolean fresh() { for (Queue.Entry e : q.all()) if (e.state == Queue.State.WAITING && !holds.containsKey(site(e)) && !given.contains(site(e))) return true; return false; }
    private static String site(Queue.Entry e) { return e.link ? Site.of(e.key).name() : ""; }

    /** False if there is no room left. */
    private boolean save(List<Queue.Entry> group) throws IOException, InterruptedException {
        Map<Long, Item> items = new LinkedHashMap<>();
        for (Queue.Entry e : group) try { items.put(e.id, q.item(e)); } catch (RuntimeException ex) { fail(e, "What was kept about this song can't be read. Add it again."); }
        List<Queue.Entry> cut = new ArrayList<>();
        boolean room = true;
        try (Ahead ahead = new Ahead(new ArrayList<>(items.values()), cancel)) {
            for (Queue.Entry e : group) {
                if (stop()) break;
                Item it = items.get(e.id);
                Queue.Entry same = q.get(e.id);
                if (it == null || same == null || same.state != Queue.State.WAITING) continue; // taken out meanwhile
                String site = site(e);
                Hold x = holds.get(site);
                if (given.contains(site) || x != null && x.until > System.currentTimeMillis()) continue;
                Exporter.Options o = options(Json.obj(e.all, "opt"));
                Files.createDirectories(o.outDir);
                if (o.outDir.toFile().getUsableSpace() < ROOM) { h.log("Less than 1 GB is free where the songs go."); room = false; break; }
                turn++;
                String tag = "[" + turn + "/" + (turn - 1 + q.open()) + "] " + e.name;
                h.log(tag);
                now.add(e.id); q.changed.run();
                try {
                    Queue.check(e, it);
                    if (it.file != null) { Media.read(it, cancel); q.pictures.reapply(it); }
                    if (it.preview) it.previewOk = true;
                    String look = o.art + " " + o.square;
                    if (it.savedLook != null && !it.savedLook.equals(look)) { it.onlyLook = !it.edited; it.edited = true; }
                    Source s = Queue.source(e, it);
                    int before = o.written;
                    List<Queue.Out> out = new ArrayList<>();
                    boolean any = false;
                    for (Exporter.Saved f : Exporter.export(s, it, ahead, o, used(e), h::log, (m, d) -> h.status(tag + "  ·  " + m, d), cancel)) {
                        Stems.Pick p = f.mark() != null ? f.mark().stems : o.split && it.cut() ? null : it.stems;
                        boolean on = p != null && p.on && p.recipe != null;
                        any |= on;
                        touched.add(f.file().getParent());
                        out.add(new Queue.Out(f.file(), on ? Session.recipe(p) : null));
                    }
                    if (o.last != null) last = o.last;
                    files += o.written - before; saved++;
                    holds.remove(site);
                    q.set(e.id, any ? Queue.State.SAVED : Queue.State.DONE, "", out);
                    if (any) cut.add(q.get(e.id)); else finished(e);
                } catch (IOException ex) {
                    if (cancel.getAsBoolean()) break;
                    Trouble t = it.file != null ? null : ex instanceof Trouble y ? y : Trouble.of(it.site(), null, ex.getMessage());
                    boolean offline = t != null && t.title.equals("No connection");
                    if (t != null && (t.stop || offline)) { rest(site, offline ? OFFLINE : SLOWER, t); continue; }
                    fail(e, String.valueOf(ex.getMessage()));
                } finally { now.remove(e.id); }
            }
        }
        cut.removeIf(Objects::isNull);
        if (!cancel.getAsBoolean()) stems(cut);
        return room;
    }

    /** Leaves a site alone for a while. Its songs keep waiting. */
    private void rest(String site, int[] minutes, Trouble t) {
        Hold x = holds.computeIfAbsent(site, k -> new Hold());
        if (x.times >= minutes.length) { given.add(site); h.log("  " + t.why + " Gave up on " + site + " for now. Its songs stay in the queue."); return; }
        int m = minutes[x.times++];
        x.until = System.currentTimeMillis() + m * MINUTE;
        h.log("  " + t.why + " Trying " + site + " again in " + m + (m == 1 ? " minute." : " minutes."));
    }

    private void fail(Queue.Entry e, String why) throws IOException { failed++; h.log("  FAILED: " + why); q.set(e.id, Queue.State.FAILED, why, List.of()); }

    /** Names that are taken: every original in the queue, and what other songs here became. A song may replace only its own files. */
    private Set<Path> used(Queue.Entry mine) {
        Set<Path> s = new HashSet<>();
        for (Queue.Entry e : q.all()) {
            if (!e.link) s.add(Paths.get(e.key.toLowerCase(Locale.ROOT)));
            if (!e.key.equals(mine.key)) for (Queue.Out f : e.files) s.add(Paths.get(f.file().toString().toLowerCase(Locale.ROOT)));
        }
        return s;
    }

    private void stems(List<Queue.Entry> l) throws IOException, InterruptedException {
        if (later != null) return;
        Map<Boolean, List<Stems.Job>> jobs = new TreeMap<>();
        Map<Queue.Entry, List<Stems.Job>> of = new LinkedHashMap<>();
        for (Queue.Entry e : l) {
            Map<String, Object> o = Json.obj(e.all, "opt");
            Stems.Folders f = Stems.Folders.ONE;
            for (Stems.Folders x : Stems.Folders.values()) if (x.name().equals(Json.str(o, "folders"))) f = x;
            List<Stems.Job> mine = new ArrayList<>();
            for (Queue.Out x : e.files) if (x.stems() != null && Files.isRegularFile(x.file())) mine.add(h.job(x.file(), x.stems(), f));
            of.put(e, mine);
            jobs.computeIfAbsent(Json.bool(o, "skip"), k -> new ArrayList<>()).addAll(mine);
        }
        String why = "Making stems failed. The log says more.";
        for (Queue.Entry e : l) now.add(e.id);
        q.changed.run();
        try { for (var j : jobs.entrySet()) for (List<Stems.Job> round : rounds(j.getValue())) if (!cancel.getAsBoolean() && later == null) try { h.split(round, j.getKey()); } catch (Later ex) { later = ex.getMessage(); h.log("  " + later); } catch (IOException ex) { why = String.valueOf(ex.getMessage()); h.log("  STEMS FAILED: " + why); } }
        finally { for (Queue.Entry e : l) now.remove(e.id); }
        if (cancel.getAsBoolean()) return; // they still wait
        for (var x : of.entrySet()) {
            Queue.Entry e = x.getKey();
            int want = 0, good = 0;
            for (Queue.Out f : e.files) if (f.stems() != null) want++;
            for (Stems.Job j : x.getValue()) if (Stems.made(j)) { touched.add(j.root()); good++; if (last == null) last = j.root(); }
            split += good;
            if (good == want) { q.set(e.id, Queue.State.DONE, "", e.files); finished(e); }
            else if (later == null || x.getValue().size() < want) { failed++; q.set(e.id, Queue.State.FAILED, x.getValue().size() < want ? "A saved file was moved before its stems were made." : why, e.files); }
        }
    }

    /** The same song with other settings has to come later, or both would be made at once and one would replace the other. */
    private static List<List<Stems.Job>> rounds(List<Stems.Job> jobs) {
        List<List<Stems.Job>> l = new ArrayList<>();
        Map<Path, Integer> times = new HashMap<>();
        for (Stems.Job j : jobs) {
            int n = times.merge(j.song(), 1, Integer::sum);
            if (n > l.size()) l.add(new ArrayList<>());
            l.get(n - 1).add(j);
        }
        return l;
    }

    /** Writes the playlist file once every song of a whole playlist is there. */
    private void finished(Queue.Entry e) {
        List<Path> all = q.playlist(e.batch);
        if (all == null) return;
        Source s = Queue.source(e, new Item());
        try { Exporter.m3u(Exporter.folder(options(Json.obj(e.all, "opt")), s).resolve(Exporter.safe(s.title, 90) + ".m3u8"), all); } catch (IOException ex) { h.log("Couldn't write the playlist file: " + ex.getMessage()); }
    }

    // ------------------------------------------------------------------ the options of that moment

    static Map<String, Object> text(Exporter.Options o) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dir", o.outDir.toString()); m.put("format", o.format.name()); m.put("art", o.art.name()); m.put("square", o.square); m.put("pattern", o.pattern);
        m.put("split", o.split); m.put("full", o.full); m.put("skip", o.skip); m.put("shift", o.shift); m.put("folders", Stems.folders.name());
        return m;
    }

    static Exporter.Options options(Map<String, Object> m) {
        Exporter.Options o = new Exporter.Options();
        o.outDir = Paths.get(Json.str(m, "dir")); o.format = Exporter.Format.valueOf(Json.str(m, "format")); o.art = Cover.Mode.valueOf(Json.str(m, "art"));
        o.square = Json.bool(m, "square"); o.pattern = Json.str(m, "pattern"); o.split = Json.bool(m, "split"); o.full = Json.bool(m, "full"); o.skip = Json.bool(m, "skip");
        o.shift = m.get("shift") instanceof Number n ? n.doubleValue() : 0;
        return o;
    }

    /** In a few words, what will be done with a song. */
    static String describe(Item i, Exporter.Options o) {
        boolean cut = o.split && i.cut();
        List<Stems.Pick> on = new ArrayList<>();
        int tracks = 0;
        if (cut) { for (Mark m : i.marks()) if (m.on) { tracks++; if (m.stems.on) on.add(m.stems); } } else if (i.stems.on) on.add(i.stems);
        String s = (cut ? "Cut into " + tracks + (tracks == 1 ? " track" : " tracks") + " · " : "") + o.format.label(i.file == null).replaceFirst(" \\(.*", "");
        if (!on.isEmpty()) s += " · stems" + (cut && on.size() < tracks ? " of " + on.size() : "") + ": " + on.get(0).recipe.kind() + (on.get(0).recipe.engine() == Stems.Engine.PC ? ", on your computer" : on.get(0).recipe.engine() == Stems.Engine.SPLEETER ? ", with Spleeter" : "");
        return s;
    }
}
