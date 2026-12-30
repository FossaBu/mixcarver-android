package mixcarver;

import java.io.*;
import java.nio.file.Path;
import java.util.*;

/**
 * Sound for dragging the play line. The music keeps its own pitch however the mouse moves, and it is one continuous sound: slower, faster, backwards or
 * nearly standing still. Backwards it is played in reverse. It is taken apart into its tones a hundred times a second (a phase vocoder), and each tone goes on from where it was, so there are no
 * pieces to hear. Only faster than four times, where nothing could be recognised any more, it plays a third of a second as it is and blends into the next spot.
 * When the line stops the sound stops, whether or not the mouse button is still down.
 * It reads from a plain copy of the sound (one channel, 24,000 values a second) that Cutter writes while it draws the picture.
 */
public final class Scrub extends Thread {
    static final int RATE = 24000, OUT = 48000;
    private static final int PAGE = 8192, STEP = RATE / 100, SIZE = 2048, HALF = SIZE / 2; // 85 ms are looked at together
    private static final int PIECE = RATE * 35 / 100 / STEP; // in steps of 10 ms
    private static final double PULL = 25, FAST = 4;

    private final RandomAccessFile in;
    volatile double target;      // where the line is, in seconds
    private volatile boolean ended;

    private double at, speed;    // follows the line as if on a spring, since mouse positions come in jumps. Speed 1 is normal
    private long line;           // where the line was at the last look
    private int still;           // how many steps it hasn't moved
    private double hop = 1;      // how many steps there were between its last moves: a slow drag comes in hops with pauses between them
    private int side;            // where the last move went
    private boolean stopped = true;
    private double head;         // the spot being heard
    private int left;            // of a piece that plays as it is
    private int way = 1;         // -1 when it is played in reverse
    private double moving;       // the speed lately, so a mouse that moves in small hops doesn't switch the sound on and off
    private boolean pieces;
    private double loud;         // 0 to 1, so nothing starts or stops with a click

    Scrub(Path sound, double from) throws IOException {
        super("scrub");
        setDaemon(true);
        in = new RandomAccessFile(sound.toFile(), "r");
        target = from;
        at = head = from * RATE;
        line = Math.round(at);
    }

    void end() { ended = true; }

    @Override public void run() {
        try (in; Line l = new Line(OUT, OUT / 20, true)) { // a twentieth of a second
            short[] s = new short[STEP * 2];
            byte[] b = new byte[s.length * 4];
            for (int more = 6; more > 0; ) {
                if (ended) more--;
                fill(s);
                for (int i = 0; i < s.length; i++) { b[i * 4] = b[i * 4 + 2] = (byte) s[i]; b[i * 4 + 1] = b[i * 4 + 3] = (byte) (s[i] >> 8); }
                l.write(b, b.length);
            }
            l.drain(() -> false); // the last bit fades, so letting go is soft too
        } catch (IllegalStateException | IllegalArgumentException | UnsupportedOperationException | IOException e) { /* the line still moves, without sound */ }
    }

    // ------------------------------------------------------------------ which spot

    /** The next hundredth of a second of sound. */
    void fill(short[] out) throws IOException {
        long x = Math.round(target * RATE);
        watch(x);
        for (int i = 0; i < 4; i++) { speed += (PULL * PULL * (x - at) / RATE - 2 * PULL * speed) * 0.0025; at += speed * RATE * 0.0025; }
        double want = place(x), was = loud;
        if (want == 0 && loud < 0.001) { loud = 0; fresh = true; Arrays.fill(sum, 0); } // nothing to hear, so nothing to work out
        else { sound(head); loud += (want - loud) * (want > loud ? 0.35 : ended || stopped ? 0.6 : 0.12); }
        for (int i = 0; i < STEP; i++) up(out, i * 2, sum[i] * (was + (loud - was) * i / STEP));
        System.arraycopy(sum, STEP, sum, 0, SIZE - STEP);
        Arrays.fill(sum, SIZE - STEP, SIZE, 0);
    }

    /**
     * Tells a stop from the pause between two hops of a slow drag. It waits a little longer than the pauses were lately: 70 ms after a normal drag, up to 200 ms
     * after a very slow one. Once stopped, a single hop is taken for an unsteady hand. The second one the same way starts the sound again.
     */
    private void watch(long x) {
        if (x == line) {
            if (++still >= Math.max(7, Math.min(20, hop * 1.5 + 3)) && !stopped) { stopped = true; hop = 1; }
        } else {
            int now = x > line ? 1 : -1, gap = still + 1;
            if (stopped) { if (gap <= 30 && now == side) { stopped = false; hop = Math.min(gap, 12); at = x; speed = moving = 0; fresh = true; left = 0; } }
            else hop = Math.max(gap, hop * 0.8);
            side = now; still = 0; line = x;
        }
    }

    /** Moves the spot being heard, and says how loud it should be. */
    private double place(long x) {
        if (ended) { head += STEP; return 0; }
        if (stopped) return 0;
        double v = Math.abs(speed);
        moving = Math.max(v, moving * 0.965);
        if (v > 0.03 && speed * way < 0) { way = -way; fresh = true; left = 0; }
        pieces = v > (pieces ? FAST * 0.75 : FAST);
        if (pieces) {
            if (--left > 0) head += STEP * way; else { left = PIECE; head = x; }
            return 1;
        }
        left = 0;
        head = at;
        return Math.min(1, moving / 0.12); // a tone that stands still is only a drone, so it gives way
    }

    // ------------------------------------------------------------------ taking the sound apart and putting it together

    private static final double[] WINDOW = new double[SIZE], COS = new double[HALF], SIN = new double[HALF];
    static {
        for (int i = 0; i < SIZE; i++) WINDOW[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / SIZE);
        for (int i = 0; i < HALF; i++) { COS[i] = Math.cos(2 * Math.PI * i / SIZE); SIN[i] = -Math.sin(2 * Math.PI * i / SIZE); }
    }
    private final double[] sum = new double[SIZE], re = new double[SIZE], im = new double[SIZE];
    private final double[] size = new double[HALF + 1], angle = new double[HALF + 1], before = new double[HALF + 1], turn = new double[HALF + 1], phase = new double[HALF + 1];
    private boolean fresh = true, struck;

    /** Adds the sound around one spot, with each tone going on from where it was. */
    private void sound(double spot) throws IOException {
        long from = Math.round(spot) - HALF * way;
        // Two real signals fit in one transform: the sound here, and the sound one step earlier, which tells how fast each tone turns
        for (int i = 0; i < SIZE; i++) { re[i] = value(from + i * way) * WINDOW[i]; im[i] = value(from + (i - STEP) * way) * WINDOW[i]; }
        fourier(re, im);
        double rise = 0, all = 1;
        for (int k = 0; k <= HALF; k++) {
            int m = (SIZE - k) % SIZE;
            double a = (re[k] + re[m]) / 2, b = (im[k] - im[m]) / 2, c = (im[k] + im[m]) / 2, d = (re[m] - re[k]) / 2;
            size[k] = Math.hypot(a, b); angle[k] = Math.atan2(b, a); before[k] = Math.atan2(d, c);
            double e = Math.sqrt(size[k]), f = Math.sqrt(Math.hypot(c, d));
            rise += Math.max(0, e - f); all += e;
        }
        boolean hit = rise / all > (struck ? 0.12 : 0.2); // a drum: starts all tones together, or it would be smeared out
        if (fresh || hit && !struck) System.arraycopy(angle, 0, phase, 0, phase.length);
        else {
            // Only the peaks go on by themselves. The values around each move along with it, which keeps the tone whole
            int start = 0, peak = -1;
            for (int k = 0; k <= HALF; k++) {
                if (!peak(k)) continue;
                if (peak >= 0) { int low = peak; for (int j = peak; j <= k; j++) if (size[j] < size[low]) low = j; region(start, low, peak); start = low; }
                peak = k;
            }
            region(start, HALF + 1, Math.max(0, peak));
            System.arraycopy(turn, 0, phase, 0, phase.length);
        }
        struck = hit; fresh = false;
        for (int k = 0; k <= HALF; k++) {
            re[k] = size[k] * Math.cos(phase[k]); im[k] = -size[k] * Math.sin(phase[k]); // turned over, so the same transform goes back
            if (k > 0 && k < HALF) { re[SIZE - k] = re[k]; im[SIZE - k] = -im[k]; }
        }
        fourier(re, im);
        for (int i = 0; i < SIZE; i++) sum[i] += re[i] / SIZE * WINDOW[i] * STEP / (SIZE * 0.375);
    }

    private boolean peak(int k) { for (int d = 1; d <= 2; d++) if (k >= d && size[k - d] >= size[k] || k + d <= HALF && size[k + d] > size[k]) return false; return true; }

    private void region(int from, int to, int peak) {
        double by = phase[peak] - before[peak]; // the new phase is the old one plus how far this tone turns in a step
        for (int j = from; j < to; j++) turn[j] = (angle[j] + by) % (2 * Math.PI);
    }

    private static void fourier(double[] a, double[] b) {
        for (int i = 1, j = 0; i < SIZE; i++) {
            int bit = SIZE >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) { double t = a[i]; a[i] = a[j]; a[j] = t; t = b[i]; b[i] = b[j]; b[j] = t; }
        }
        for (int n = 2; n <= SIZE; n <<= 1) for (int i = 0, h = n / 2, s = SIZE / n; i < SIZE; i += n) for (int k = 0; k < h; k++) {
            int u = i + k, v = u + h;
            double c = COS[k * s], d = SIN[k * s], r = a[v] * c - b[v] * d, m = a[v] * d + b[v] * c;
            a[v] = a[u] - r; b[v] = b[u] - m; a[u] += r; b[u] += m;
        }
    }

    // Doubles the number of values. The ones in between are worked out from the twelve around them, which keeps the treble clean.
    private static final double[] TAPS = new double[6];
    static { double sum = 0; for (int i = 0; i < 6; i++) { double t = (i + 0.5) * Math.PI, w = 0.54 + 0.46 * Math.cos((i + 0.5) * Math.PI / 6); TAPS[i] = Math.sin(t) / t * w; sum += 2 * TAPS[i]; } for (int i = 0; i < 6; i++) TAPS[i] /= sum; }
    private final double[] last = new double[12];
    private int next;
    private void up(short[] out, int i, double v) {
        last[next] = v;
        next = (next + 1) % 12;
        double mid = 0;
        for (int k = 0; k < 6; k++) mid += TAPS[k] * (last[(next + 5 - k) % 12] + last[(next + 6 + k) % 12]);
        out[i] = clip(last[(next + 5) % 12]); out[i + 1] = clip(mid);
    }
    private static short clip(double v) { return (short) Math.max(-32768, Math.min(32767, Math.round(v))); }

    private final Map<Long, short[]> pages = new LinkedHashMap<>(32, 0.75f, true) { @Override protected boolean removeEldestEntry(Map.Entry<Long, short[]> e) { return size() > 24; } };
    private long pageNo = -1;
    private short[] page;

    private int value(long i) throws IOException {
        if (i < 0) return 0;
        long n = i / PAGE;
        if (n != pageNo) {
            page = pages.get(n);
            pageNo = n;
            if (page == null) {
                byte[] b = new byte[PAGE * 2];
                int have = 0;
                in.seek(n * b.length);
                for (int r; have < b.length && (r = in.read(b, have, b.length - have)) > 0; ) have += r;
                page = new short[PAGE];
                for (int k = 0; k < have / 2; k++) page[k] = (short) (b[k * 2] & 255 | b[k * 2 + 1] << 8);
                if (have == b.length) pages.put(n, page); // the rest of an unfinished one may be there next time
            }
        }
        return page[(int) (i % PAGE)];
    }

    void close() { try { in.close(); } catch (IOException ignored) { } }
}
