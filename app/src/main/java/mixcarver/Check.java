package mixcarver;

import android.app.ActivityManager;
import android.content.*;
import android.os.*;
import mixcarver.Stems.*;

import java.util.*;

/** Looks at whether this phone can make stems, before anything is downloaded and before each job. It only ever warns. */
public final class Check {
    public enum Level { GOOD, SLOW, WEAK }

    final double memory, free;    // GB: in the phone, and unused right now
    final double space;           // GB free
    final int battery;            // percent
    final boolean charging, saver;
    final int heat;               // Android's own scale, 0 to 6
    final boolean metered;        // mobile data, or a hotspot
    private double power;         // measured, see measure()

    Check(Context c) {
        ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
        c.getSystemService(ActivityManager.class).getMemoryInfo(m);
        memory = m.totalMem / 1e9; free = m.availMem / 1e9;
        space = Tools.HOME.toFile().getUsableSpace() / 1e9;
        BatteryManager b = c.getSystemService(BatteryManager.class);
        battery = b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        charging = b.isCharging();
        PowerManager p = c.getSystemService(PowerManager.class);
        metered = c.getSystemService(android.net.ConnectivityManager.class).isActiveNetworkMetered();
        saver = p.isPowerSaveMode(); heat = p.getCurrentThermalStatus();
    }

    // ------------------------------------------------------------------ how fast it is

    /** Billions of sums a second that the phone showed here, next to how long Demucs and Spleeter took per piece on the same phone. */
    static final double MEASURED = 2.7, DEMUCS = 20, SPLEETER = 1.75;

    private static double kept;

    /** Works the fast cores for about a second and a half with the kind of sums the models are made of. */
    Check measure() throws InterruptedException {
        if (kept > 0) { power = kept; return this; }
        int n = Splitter.threads();
        double[] each = new double[n];
        Thread[] t = new Thread[n];
        for (int i = 0; i < n; i++) { int k = i; (t[i] = new Thread(() -> each[k] = sums(), "check")).start(); }
        for (Thread x : t) x.join();
        double all = 0;
        for (double x : each) all += x;
        kept = power = all;
        return this;
    }

    private static volatile float sink;
    private static double sums() {
        int n = 96;
        float[] a = new float[n * n], b = new float[n * n], c = new float[n * n];
        for (int i = 0; i < a.length; i++) { a[i] = i % 7 * 0.1f; b[i] = i % 5 * 0.1f; }
        long warm = System.nanoTime() + 700_000_000L;
        while (System.nanoTime() < warm) multiply(a, b, c, n);
        long from = System.nanoTime(), done = 0;
        while (System.nanoTime() - from < 800_000_000L) { multiply(a, b, c, n); done += 2L * n * n * n; }
        sink = c[5];
        return done / (double) (System.nanoTime() - from);
    }
    private static void multiply(float[] a, float[] b, float[] c, int n) {
        for (int i = 0; i < n; i++) for (int k = 0; k < n; k++) row(b, k * n, c, i * n, a[i * n + k], n);
    }
    private static void row(float[] b, int from, float[] c, int to, float x, int n) { for (int j = 0; j < n; j++) c[to + j] = c[to + j] * 0.5f + b[from + j] * x; }

    double power() { return power; }

    /** What was timed with the real model, or else a guess from the short test. */
    Speed speed(Engine e) {
        Speed s = Stems.speed(e);
        if (s != null) return s;
        if (e == Engine.PC) return new Speed(12, 0.6); // until the computer has said how fast it is
        double by = power > 0 ? MEASURED / power : 1;
        return new Speed((e == Engine.DEMUCS ? 7 : 0.4) * by, (e == Engine.DEMUCS ? DEMUCS : SPLEETER) * by);
    }
    boolean timed(Engine e) { return Stems.speed(e) != null; }

    /** Seconds for a 4-minute song. */
    double song(Recipe r) { return Stems.time(r, 240, speed(r.engine())); }

    // ------------------------------------------------------------------ what to say about it

    /** GB that an engine takes up while it works. */
    static double needs(Engine e) { return e == Engine.DEMUCS ? 1.3 : 0.6; }

    /** Phones report a little less memory than their box says. */
    Level level(Engine e) {
        if (e == Engine.PC) return Level.GOOD;
        if (memory < (e == Engine.DEMUCS ? 3.8 : 2.6)) return Level.WEAK;
        double s = Stems.time(Recipe.all(e, Kind.FOUR, Quality.NORMAL, Stems.Format.FLAC), 240, speed(e));
        return s > 1500 ? Level.WEAK : s > 480 || memory < (e == Engine.DEMUCS ? 5.6 : 3.5) ? Level.SLOW : Level.GOOD;
    }

    /** What could go wrong on this phone with this engine, in plain words. Empty if nothing. */
    List<String> worries(Engine e) {
        List<String> l = new ArrayList<>();
        if (e == Engine.PC) return l;
        String gb = String.format(Locale.ROOT, "%.0f GB", Math.ceil(memory));
        if (memory < (e == Engine.DEMUCS ? 3.8 : 2.6)) l.add("It has " + gb + " of memory. " + e.label + " works best with " + (e == Engine.DEMUCS ? "6 GB or more. Android may close the app part-way through a song." : "4 GB or more. Android may close the app part-way through."));
        else if (memory < (e == Engine.DEMUCS ? 5.6 : 3.5)) l.add("It has " + gb + " of memory, which is just enough. Close other apps first.");
        double s = Stems.time(Recipe.all(e, Kind.FOUR, Quality.NORMAL, Stems.Format.FLAC), 240, speed(e));
        if (s > 480) l.add("Its processor is slow for this. A 4-minute song would take about " + Stems.about(s) + ".");
        return l;
    }

    /** What to know right before a job: things that can change from one day to the next. */
    List<String> now(Recipe r, double seconds, long download) {
        List<String> l = new ArrayList<>();
        double time = Stems.time(r, seconds, speed(r.engine()));
        boolean here = r.engine() != Engine.PC; // the work itself is done on the phone
        if (here && free < needs(r.engine())) l.add(String.format(Locale.ROOT, "Only %.1f GB of memory is free. Close other apps first, or Android may stop the work.", free));
        if (metered && download > 0) l.add(String.format(Locale.ROOT, "The phone is on mobile data, and this downloads %.0f MB. Connect to Wi-Fi first if your plan is limited.", download / 1e6));
        if (here && saver) l.add("Battery saver is on, which makes this much slower.");
        if (here && heat >= PowerManager.THERMAL_STATUS_MODERATE) l.add("The phone is already hot. Let it cool down first.");
        if (!charging && battery < (here ? 30 : 10)) l.add("The battery is at " + battery + "%. Plug the phone in.");
        double room = (seconds * 44100 * 8 * (1 + r.parts().size()) + download) / 1e9 + 0.5;
        if (space < room) l.add(String.format(Locale.ROOT, "Only %.1f GB is free, and this can need up to %.1f GB for a while.", space, room));
        if (time > 5.5 * 3600) l.add("Android only lets this work run for 6 hours a day. Split fewer songs at once.");
        return l;
    }
}
