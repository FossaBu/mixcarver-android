package mixcarver;

import java.io.*;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/** Plays a file on this phone from any point. ffmpeg decodes it as it plays, so even a mix of many hours needs no extra space. */
public final class Player {
    private final String ffmpeg;
    private final Path file;
    private final Runnable changed;
    private final Consumer<String> trouble;
    private Run run;
    private double speed = 1;
    private double at; // where it stands while it isn't playing

    Player(String ffmpeg, Path file, Runnable changed, Consumer<String> trouble) { this.ffmpeg = ffmpeg; this.file = file; this.changed = changed; this.trouble = trouble; }

    static List<String> decode(String ffmpeg, Path file, double from, int rate, int channels) { return decode(ffmpeg, file, from, rate, channels, 1); }

    /** speed changes how fast it goes, not how high it sounds. */
    static List<String> decode(String ffmpeg, Path file, double from, int rate, int channels, double speed) {
        List<String> c = new java.util.ArrayList<>(List.of(ffmpeg, "-loglevel", "error", "-nostdin", "-ss", String.format(java.util.Locale.ROOT, "%.3f", from), "-i", file.toString(), "-map", "0:a:0"));
        if (speed != 1) { // above 2 the filter leaves sound out, so it is used twice
            double each = speed > 2 ? Math.sqrt(speed) : speed;
            String f = String.format(java.util.Locale.ROOT, "atempo=%.6f", each);
            c.addAll(List.of("-af", speed > 2 ? f + "," + f : f));
        }
        c.addAll(List.of("-ac", String.valueOf(channels), "-ar", String.valueOf(rate), "-f", "s16le", "pipe:1"));
        return c;
    }

    /** How loud each moment should be, from 0 to 1, or null to leave it as it is. */
    volatile java.util.function.DoubleUnaryOperator gain;
    void fade(byte[] b, int frames, double at, double each) {
        var g = gain;
        if (g == null) return;
        double now = g.applyAsDouble(at);
        for (int i = 0; i < frames; i += 64) { // worked out every 64 values, and evenly in between
            int n = Math.min(64, frames - i);
            double next = g.applyAsDouble(at + (i + n) * each);
            if (now < 1 || next < 1) for (int k = 0; k < n * 2; k++) {
                int p = (i * 2 + k) * 2, v = (int) Math.round((short) (b[p] & 255 | b[p + 1] << 8) * (now + (next - now) * (k / 2) / n));
                b[p] = (byte) v; b[p + 1] = (byte) (v >> 8);
            }
            now = next;
        }
    }

    /** Where to stop, or infinity to play to the end. It may change while it plays. */
    volatile double until = Double.POSITIVE_INFINITY;

    synchronized double speed() { return speed; }
    synchronized void speed(double x) { if (x == speed) return; double t = at(); boolean on = run != null; stop(); speed = x; at = t; if (on) play(); }
    synchronized boolean playing() { return run != null; }
    synchronized double at() { return run == null ? at : run.at(); }
    synchronized void seek(double t) { boolean on = run != null; stop(); at = Math.max(0, t); if (on) play(); }
    synchronized void pause() { double t = at(); stop(); at = t; }
    synchronized void play() { stop(); run = new Run(at, speed); run.start(); }
    synchronized void stop() { if (run != null) { Run r = run; run = null; r.end(); } }

    private synchronized void over(Run r, String error) {
        if (run != r) return; // something else plays by now
        at = r.stopped >= 0 ? r.stopped : r.at();
        run = null;
        changed.run();
        if (error != null) trouble.accept(error);
    }

    private final class Run extends Thread {
        final double from, speed;
        volatile boolean ended;
        volatile double stopped = -1; // the spot it was told to stop at
        volatile Line line;
        volatile Process process;
        Run(double from, double speed) { super("player"); this.from = from; this.speed = speed; setDaemon(true); }

        double at() { Line l = line; return from + (l == null ? 0 : l.heard() * speed); }

        void end() { ended = true; Line l = line; if (l != null) l.cut(); Process p = process; if (p != null) p.destroyForcibly(); }

        @Override public void run() {
            String error = null;
            try (Line l = new Line(44100, 44100 / 4, false)) { // a quarter of a second
                Process p = process = Tools.program(decode(ffmpeg, file, from, 44100, 2, speed)).redirectError(new File("/dev/null")).start();
                if (ended) { p.destroyForcibly(); return; }
                line = l;
                byte[] b = new byte[8192];
                long done = 0;
                boolean there = false;
                try (InputStream in = p.getInputStream()) {
                    for (int n; !ended && (n = Net.fill(in, b, b.length)) > 0; done += n / 4) { 
                        long left = until == Double.POSITIVE_INFINITY ? Long.MAX_VALUE : Math.max(0, Math.round((until - from) / speed * 44100) - done);
                        int some = (int) Math.min(n / 4, left);
                        fade(b, some, from + done / 44100.0 * speed, speed / 44100);
                        l.write(b, some * 4);
                        if (some < n / 4 || left == some) { there = true; break; }
                    }
                }
                if (!ended) l.drain(() -> ended);
                if (!ended) { if (there) stopped = until; over(this, null); }
            } catch (IllegalStateException | IllegalArgumentException | UnsupportedOperationException e) { error = "The phone couldn't open its sound output. Try again.";
            } catch (IOException e) { if (!ended) error = "This couldn't be played: " + e.getMessage();
            } finally { Process p = process; if (p != null) p.destroyForcibly(); }
            if (error != null && !ended) over(this, error);
        }
    }
}
