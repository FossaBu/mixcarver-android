package mixcarver;

import android.os.Handler;
import android.os.Looper;
import mixcarver.Model.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Cutting by ear: plays a mix, keeps a picture of its sound, and lets the user mark where each track starts. The screen that shows it is in CutScreen. */
public final class Cutter {
    static final int PER_SECOND = 100;     // loudness values kept for each second
    static final double CLOSE = 0.5;       // two cuts are never nearer than this
    static final double[] SPEEDS = {0.5, 0.75, 1, 1.25, 1.5, 2, 3, 4};
    static final double NEAREST = 2, FARTHEST = 600; // seconds in the close-up

    /** A cut while it is being edited. The track it came from keeps its cover and stem choices. */
    public static final class Row {
        final Mark from; double start, fadeIn, fadeOut; String artist, title;
        int listed = -1; // which song of the tracklist it is
        Row(Mark from, double start, String artist, String title) { if (from != null) { fadeIn = from.fadeIn; fadeOut = from.fadeOut; } this.from = from; this.start = start; this.artist = artist; this.title = title; }
    }

    final List<Row> rows = new ArrayList<>();
    final Item item;
    final Player player;
    String note = "Tap to go somewhere, drag to hear where you are.";
    Row chosen;                            // the track that the buttons are about
    final List<String> songs;              // the tracklist, to name the cuts after
    double length;
    boolean edited;
    private final Path file;
    private final String ffmpeg;
    private final Runnable changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    volatile byte[] loud = new byte[0];
    volatile int known;                    // how much of the picture is ready
    private volatile Process reader;
    private final Thread reading;
    private volatile Path soundDir;
    private volatile Path sound;           // a plain copy of the sound, for dragging the line. Gone when the screen closes
    private volatile boolean silent;       // there was no room for that copy
    private Scrub scrub;                   // while the line is being dragged
    private boolean resume, dragging;      // whether it was playing before that; whether the line was moved, not just tapped
    private Row only;                      // the one track that is playing, or null when it plays on through the cuts
    private volatile boolean shut;
    private volatile double[][] fades = {}; // start, end, fade in, fade out of the tracks that have any

    /** changed is called on the screen's own thread whenever something should be drawn again. */
    Cutter(Item it, Path file, List<Mark> marks, Runnable changed) {
        item = it; this.file = file; length = it.duration; this.changed = changed;
        ffmpeg = String.valueOf(Tools.find("ffmpeg"));
        for (Mark m : marks) rows.add(new Row(m, m.start, m.artist, m.title));
        if (rows.isEmpty()) rows.add(new Row(null, 0, it.by(), "Track 1"));
        songs = it.tracklist;
        if (marks.isEmpty()) Tracklist.next(rows, rows.get(0), songs, it.by()); else Tracklist.match(rows, songs);
        chosen = rows.get(0);
        player = new Player(ffmpeg, file, () -> main.post(() -> { if (!player().playing()) only = null; refresh(); }), m -> main.post(() -> say(m)));
        player.gain = this::gain;
        reading = new Thread(this::read, "loudness");
        reading.setDaemon(true);
        reading.start();
        refresh();
    }

    private Player player() { return player; }
    void say(String s) { note = s; changed.run(); }

    List<Comments.Note> chat = List.of(); // what people wrote about moments in this mix. Never cuts
    boolean chatShown = true;

    /** Asks the site for comments, in the background. */
    void readChat(java.util.concurrent.Executor ui) {
        if (!Comments.can(item)) return;
        Thread t = new Thread(() -> {
            try { List<Comments.Note> l = Comments.read(item, () -> shut); ui.execute(() -> { if (!shut && !l.isEmpty()) { chat = l; changed.run(); } }); }
            catch (IOException | InterruptedException | RuntimeException ignored) { /* they are a bonus */ }
        }, "comments");
        t.setDaemon(true); t.start();
    }

    /** Shows what was written about this moment. */
    void readOut(double at, double reach) {
        if (!chatShown) return;
        List<Comments.Note> l = Comments.near(chat, at, reach);
        if (l.isEmpty()) return;
        say(Timestamps.show(Math.floor(l.get(0).at())) + "  “" + l.get(0).text() + "”" + (l.size() > 1 ? "  (+" + (l.size() - 1) + ")" : ""));
    }

    void shut() {
        shut = true;
        player.stop();
        if (scrub != null) scrub.end();
        Process p = reader; if (p != null) p.destroyForcibly();
        new Thread(() -> { // once nothing uses the copy any more
            try { reading.join(5000); if (scrub != null) scrub.join(2000); } catch (InterruptedException e) { return; }
            if (soundDir != null) Exporter.deleteTree(soundDir);
        }, "tidy").start();
    }

    // ------------------------------------------------------------------ playing

    void toggle() { only = null; player.until = Double.POSITIVE_INFINITY; if (player.playing()) player.pause(); else { if (length > 0 && player.at() >= length - 0.2) player.seek(0); player.play(); } refresh(); }
    void go(double t) { seek(Math.max(0, length > 0 ? Math.min(t, length) : t)); refresh(); }
    /** Moves the line. When one track is playing, it is the one there from now on. */
    private void seek(double t) { if (only != null) only = at(t); limit(); player.seek(t); }
    Row at(double t) { Row x = rows.get(0); for (Row r : rows) if (r.start <= t + 0.005) x = r; return x; }
    /** The cut to stop at may have been moved or removed meanwhile. */
    private void limit() {
        if (only != null && !rows.contains(only)) only = at(player.at());
        int i = only == null ? -1 : rows.indexOf(only);
        player.until = i < 0 || i + 1 >= rows.size() ? Double.POSITIVE_INFINITY : rows.get(i + 1).start;
    }
    void move(double s) { go(player.at() + s); }
    void choose(Row r) { chosen = r; go(r.start); }
    /** Plays the chosen track and stops at the next cut. */
    void hear() { play(chosen, chosen.start); }
    private void play(Row r, double from) { player.pause(); only = r; go(from); only = r; limit(); player.play(); refresh(); }
    /** Whether one track plays, not everything. */
    boolean single() { return only != null && player.playing(); }

    /** Plays the fade out of the chosen track, and the two seconds before it. */
    void hearFade() {
        Row x = chosen;
        if (x.fadeOut <= 0) return;
        play(x, Math.max(x.start, end(x) - Exporter.fades(x.fadeIn, x.fadeOut, end(x) - x.start)[1] - 2));
    }

    /** The cuts so far, or null if nothing was changed. */
    List<Row> draft() { return edited ? rows : null; }

    boolean scrubbing() { return scrub != null; }
    /** Where the play line is. */
    double line() { return scrub != null ? scrub.target : player.at(); }

    /** Takes hold of the line. From here it plays as it is dragged, instead of by itself. */
    void grab(double t) {
        if (scrub != null) return;
        resume = player.playing(); dragging = false;
        player.pause();
        player.seek(t);
        try { scrub = sound == null ? null : new Scrub(sound, t); } catch (IOException e) { scrub = null; }
        if (scrub != null) scrub.start();
        else if (silent) note = "There isn't enough free space to hear the sound while dragging.";
        refresh();
    }

    void drag(double t) {
        dragging = true;
        t = Math.max(0, Math.min(length, t));
        if (scrub == null) { player.seek(t); refresh(); return; }
        scrub.target = t;
        if (t * PER_SECOND > known) note = "This part is still being read, so it can't be heard while dragging yet.";
        refresh();
    }

    void drop() {
        double t = line();
        if (scrub != null) { scrub.end(); scrub = null; }
        if (dragging) only = null; // like in other editors, dragging the line pauses, and a tap plays on from there
        seek(t);
        if (resume && !dragging) player.play();
        resume = false;
        refresh();
    }

    void refresh() {
        List<double[]> f = new ArrayList<>();
        for (Row r : rows) {
            if (r.fadeIn <= 0 && r.fadeOut <= 0) continue;
            double[] x = Exporter.fades(r.fadeIn, r.fadeOut, end(r) - r.start);
            f.add(new double[]{r.start, end(r), x[0], x[1]});
        }
        fades = f.toArray(new double[0][]);
        limit();
        changed.run();
    }

    // ------------------------------------------------------------------ fades

    double end(Row r) { int i = rows.indexOf(r); return i + 1 < rows.size() ? rows.get(i + 1).start : length; }
    boolean faded() { return fades.length > 0; }

    /** How loud this moment will be once saved. */
    double gain(double t) {
        for (double[] f : fades) if (t >= f[0] && t < f[1])
            return Math.max(0, Math.min(1, Math.min(f[2] > 0 ? (t - f[0]) / f[2] : 1, f[3] > 0 ? (f[1] - t) / f[3] : 1)));
        return 1;
    }

    /** Gives the chosen track, or all of them, these fades. Null leaves one as it is. */
    void fade(Double in, Double out, boolean every) {
        boolean tight = false;
        for (Row x : rows) {
            if (!every && x != chosen) continue;
            if (in != null && x.fadeIn != in) { x.fadeIn = in; edited = true; }
            if (out != null && x.fadeOut != out) { x.fadeOut = out; edited = true; }
            tight |= x.fadeIn + x.fadeOut > end(x) - x.start;
        }
        note = tight ? "Some fades are longer than their track, so they are shortened to fit." : chosen.fadeIn + chosen.fadeOut > 0 ? "You hear the fades when you play it. Dragging the line plays it without them." : "";
        refresh();
    }

    // ------------------------------------------------------------------ cuts

    void cut() {
        double t = Math.round(player.at() * 100) / 100.0;
        if (rows.stream().anyMatch(r -> Math.abs(r.start - t) < CLOSE)) { say("There is already a cut here."); return; }
        if (length > 0 && t > length - 1) { say("That is the end of the mix."); return; }
        Row n = new Row(null, t, item.by(), "Track");
        rows.add(n);
        boolean named = Tracklist.next(rows, n, songs, item.by());
        if (only != null) only = n; // the line is in the new one now
        note = "Cut at " + Timestamps.show(t) + (named ? ", and named after the next song on the tracklist." : ".");
        changed(n);
    }

    /** Names the chosen track after a song on the tracklist. */
    void give(int song) { Tracklist.give(rows, chosen, song, songs, item.by()); note = "Track " + (rows.indexOf(chosen) + 1) + " is now called " + chosen.title + "."; changed(chosen); }

    void remove(Row r) {
        if (rows.size() == 1) { say("At least one track has to stay."); return; }
        int i = rows.indexOf(r);
        rows.remove(r);
        note = "Removed one cut. Its sound joined the track before.";
        changed(rows.get(Math.min(i, rows.size() - 1)));
    }

    /** Moves the chosen cut and plays from there, so the change can be heard. */
    void nudge(double by) { Row x = chosen; shift(x, x.start + by); changed(x); go(x.start); }

    /** Keeps a cut between its neighbours. */
    void shift(Row x, double to) {
        int i = rows.indexOf(x);
        double lo = i == 0 ? 0 : rows.get(i - 1).start + CLOSE, hi = i + 1 < rows.size() ? rows.get(i + 1).start - CLOSE : length > 0 ? length - 1 : to;
        x.start = Math.round(Math.max(lo, Math.min(hi, to)) * 100) / 100.0;
        edited = true;
    }

    /** A new start typed by hand. False if it can't be used. */
    boolean start(Row x, String typed) {
        Double t = Timestamps.parseTime(typed);
        if (t == null || length > 0 && t > length - 1 || rows.stream().anyMatch(o -> o != x && Math.abs(o.start - t) < CLOSE)) return false;
        x.start = t;
        changed(x);
        return true;
    }

    void changed(Row select) {
        edited = true;
        rows.sort(Comparator.comparingDouble(r -> r.start));
        for (int i = 0; i < rows.size(); i++) if (rows.get(i).title.matches("Track( \\d+)?")) rows.get(i).title = "Track " + (i + 1);
        chosen = select;
        refresh();
    }

    /** The finished list, or null if there is no cut yet. */
    List<Mark> accept() {
        if (rows.size() < 2) { say("Add at least one cut first: play the mix and tap Cut here where a new track starts."); return null; }
        List<Mark> result = new ArrayList<>();
        for (Row r : rows) {
            Mark m = r.from != null ? r.from : new Mark(0, "", "");
            m.start = r.start; m.artist = r.artist; m.title = r.title; m.fadeIn = r.fadeIn; m.fadeOut = r.fadeOut;
            result.add(m);
        }
        return result;
    }

    // ------------------------------------------------------------------ the picture

    /** Reads the whole file once, quickly, keeping only how loud each moment is. */
    private void read() {
        final int rate = Scrub.RATE, step = rate / PER_SECOND;
        byte[] keep = new byte[Math.max(1024, (int) (length * PER_SECOND) + 64)];
        loud = keep;
        try (OutputStream copy = copy()) {
            Process p = reader = Tools.program(Player.decode(ffmpeg, file, 0, rate, 1)).redirectError(new File("/dev/null")).start();
            if (shut) { p.destroyForcibly(); return; }
            int n = 0;
            try (InputStream in = new BufferedInputStream(p.getInputStream(), 1 << 16)) {
                byte[] b = new byte[step * 2];
                while (!shut && Net.fill(in, b, b.length) == b.length) {
                    int max = 0;
                    for (int i = 0; i < b.length; i += 2) max = Math.max(max, Math.abs((short) (b[i] & 255 | b[i + 1] << 8)));
                    if (n == keep.length) loud = keep = Arrays.copyOf(keep, n * 2);
                    if (sound != null && !silent) try { copy.write(b); } catch (IOException e) { silent = true; sound = null; }
                    keep[n++] = (byte) (max >> 8);
                    if (n % PER_SECOND == 0) { if (!silent) copy.flush(); known = n; if (n % (PER_SECOND * 60) == 0) main.post(changed); }
                }
            }
            known = n;
            int all = n;
            main.post(() -> { if (!shut && all > 0 && length <= 0) length = 1.0 * all / PER_SECOND; changed.run(); });
        } catch (IOException e) { /* no picture, but everything else works */ }
    }

    /** Where the plain copy goes: about 170 MB for each hour. Without room for it, everything but the sound while dragging works. */
    private OutputStream copy() {
        try {
            Path dir = soundDir = Files.createTempDirectory("mixcarver-sound-");
            if (dir.toFile().getUsableSpace() > (long) (length * Scrub.RATE * 2) + 500_000_000L) {
                Path f = dir.resolve("sound.pcm");
                OutputStream o = new BufferedOutputStream(Files.newOutputStream(f), 1 << 16);
                sound = f;
                return o;
            }
        } catch (IOException e) { /* the same as no room */ }
        silent = true;
        return new OutputStream() { @Override public void write(int b) { } @Override public void write(byte[] b, int o, int n) { } };
    }
}
