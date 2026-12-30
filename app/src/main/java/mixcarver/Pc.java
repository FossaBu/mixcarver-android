package mixcarver;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Build;
import mixcarver.Wire.Line;
import mixcarver.Wire.Meeting;
import mixcarver.Wire.Peer;

import java.io.IOException;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.*;

/** Lets Mixcarver on a computer split the songs. The phone only listens while it has something for the computer, and only the paired one gets an answer. */
public final class Pc implements AutoCloseable {
    /** The computer said why it won't do it, so trying again makes no sense. */
    static final class Refused extends IOException { Refused(String m) { super(m); } }
    /** Nothing answered. */
    static final class Away extends IOException { Away(String m) { super(m); } }

    static final String HELP = "Open Mixcarver on the computer, and connect both to the same Wi-Fi, or use a USB cable with USB tethering turned on.";

    // ------------------------------------------------------------------ which computer

    private static Path file() { return Tools.HOME.resolve("computer.json"); }
    private static Peer peer;
    private static boolean read;
    static synchronized Peer peer() {
        if (!read) { read = true; try { Object o = Json.parse(Tools.text(file())); peer = new Peer(Json.str(o, "name"), Base64.getDecoder().decode(Json.str(o, "key")), null); } catch (IOException | RuntimeException e) { peer = null; } }
        return peer;
    }
    /** A random number that only computers this phone is paired with get to see, so that pairing again replaces the old entry there. */
    private static String id() throws IOException {
        Path f = Tools.HOME.resolve("phone-id.txt");
        try { String s = Tools.text(f).trim(); if (!s.isEmpty()) return s; } catch (IOException e) { /* the first time */ }
        String s = UUID.randomUUID().toString();
        Tools.write(f, s);
        return s;
    }
    static String name() { Peer p = peer(); return p == null ? null : p.name(); }
    static synchronized void forget() throws IOException { Files.deleteIfExists(file()); peer = null; read = true; }
    private static synchronized void keep(Peer p) throws IOException {
        Tools.write(file(), Json.write(Map.of("name", p.name(), "key", Base64.getEncoder().encodeToString(p.key()))));
        peer = p; read = true;
    }

    /** Whether stems were set up on the computer when it last connected. */
    static volatile boolean ready;

    // ------------------------------------------------------------------ being found

    /** Open while the phone waits for the computer. */
    private static final class Door implements AutoCloseable {
        private final byte[] key;
        private final DatagramSocket ear;
        private final ServerSocket door;
        private final WifiManager.MulticastLock calls;

        Door(Context c, byte[] key) throws IOException {
            this.key = key;
            calls = c.getSystemService(WifiManager.class).createMulticastLock("mixcarver:find");
            ear = new DatagramSocket(null);
            ServerSocket d = null;
            try { ear.setReuseAddress(true); ear.bind(new InetSocketAddress(Wire.PORT)); d = new ServerSocket(0, 4); }
            catch (IOException e) { ear.close(); throw e; }
            door = d;
            door.setSoTimeout(300);
            calls.acquire();
            Thread t = new Thread(this::answer, "door"); t.setDaemon(true); t.start();
        }
        private void answer() {
            byte[] b = new byte[100];
            while (!ear.isClosed()) try {
                DatagramPacket p = new DatagramPacket(b, b.length);
                ear.receive(p);
                byte[] nonce = Wire.called(b, p.getLength());
                if (nonce == null || !Wire.near(p.getAddress())) continue;
                byte[] a = Wire.answer(nonce, door.getLocalPort(), key);
                ear.send(new DatagramPacket(a, a.length, p.getSocketAddress()));
            } catch (IOException e) { if (!ear.isClosed()) try { Thread.sleep(200); } catch (InterruptedException x) { return; } }
        }
        /** The next device from nearby that connects, or null when the time is over. */
        Socket next(long until, BooleanSupplier cancel) throws IOException, InterruptedException {
            while (System.nanoTime() < until) {
                if (cancel.getAsBoolean()) throw new InterruptedException("Cancelled");
                try { Socket s = door.accept(); if (Wire.near(s.getInetAddress())) return s; s.close(); } catch (SocketTimeoutException ignored) { /* look again */ }
            }
            return null;
        }
        @Override public void close() { ear.close(); try { door.close(); } catch (IOException ignored) { } if (calls.isHeld()) calls.release(); }
    }

    private static long in(int seconds) { return System.nanoTime() + seconds * 1_000_000_000L; }

    /** Gets to know a computer. compare shows the code and waits for the answer; it returns false if the codes differ. Returns the computer's name, or null if it was refused. */
    static String pair(Context c, BiFunction<String, String, Boolean> compare, BooleanSupplier cancel) throws IOException, InterruptedException {
        try (Door d = new Door(c, null)) {
            for (long until = in(180); ; ) {
                Socket s = d.next(until, cancel);
                if (s == null) throw new Away("No computer was found. " + HELP);
                try (s) {
                    Meeting m;
                    Object hello;
                    try { m = Wire.meet(s, true); hello = m.line().hear(); m.line().say("name", Build.MODEL); } catch (IOException e) { continue; } // something else that knocked
                    String name = tidy(Json.str(hello, "name"));
                    boolean yes = compare.apply(name, m.code());
                    m.line().say("same", yes, "id", yes ? id() : null);
                    if (!yes) return null;
                    m.line().wait(180);
                    if (!Json.bool(m.line().hear(), "same")) throw new Refused("It was cancelled on the computer.");
                    if (!Json.bool(m.line().hear(), "kept")) throw new IOException("The computer couldn't save the connection.");
                    keep(new Peer(name, m.key(), null));
                    learn(hello);
                    return name;
                }
            }
        }
    }
    private static String tidy(String s) { s = s == null ? "" : s.replaceAll("\\p{Cntrl}", " ").strip(); return s.isEmpty() ? "Computer" : s.length() > 60 ? s.substring(0, 60) : s; }

    /** Notes how fast the computer says it is: seconds to start, and per minute of music. A minute is 10.3 pieces. */
    private static void learn(Object hello) {
        ready = Json.bool(hello, "ready");
        try { Stems.remember(Stems.Engine.PC, new Stems.Speed(Double.parseDouble(Json.str(hello, "start")) + 3, Double.parseDouble(Json.str(hello, "minute")) / 10.3)); }
        catch (RuntimeException ignored) { /* it hasn't been measured there */ }
    }

    // ------------------------------------------------------------------ a job

    private final Context context;
    private final BooleanSupplier cancel;
    private Line line;

    Pc(Context c, BooleanSupplier cancel) { context = c; this.cancel = cancel; }

    /** Waits until the computer connects. */
    void connect(int seconds) throws IOException, InterruptedException {
        close();
        Peer p = peer();
        if (p == null) throw new Refused("No computer is connected. Connect one in Settings, or choose another engine.");
        try (Door d = new Door(context, p.key())) {
            for (long until = in(seconds); ; ) {
                Socket s = d.next(until, cancel);
                if (s == null) throw new Away(p.name() + " isn't answering. " + HELP);
                try {
                    Line l = Wire.open(s, p.key(), true);
                    Object hello = l.hear();
                    if (!Json.bool(hello, "ready")) { l.close(); throw new Refused("Stems aren't set up on " + p.name() + " yet. In Mixcarver there, turn on Split into stems and install it."); }
                    learn(hello);
                    line = l;
                    return;
                } catch (Refused e) { throw e; } catch (IOException e) { s.close(); }
            }
        }
    }

    /** Sends one song and puts "Vocals.flac" and so on into dir. If the connection breaks, it waits for the computer and starts the song again. */
    void split(Path song, String name, Stems.Recipe r, Path dir, BiConsumer<String, Double> progress) throws IOException, InterruptedException {
        for (int go = 1; ; go++) try {
            if (line == null) { progress.accept("looking for " + name(), 0.0); connect(go == 1 ? 25 : 60); }
            once(song, name, r, dir, progress);
            return;
        } catch (Refused | Away e) { close(); throw e; }
        catch (IOException e) { close(); if (cancel.getAsBoolean()) throw new InterruptedException("Cancelled"); if (go == 3) throw new IOException("The connection to the computer kept breaking (" + e.getMessage() + ")."); }
    }

    private void once(Path song, String name, Stems.Recipe r, Path dir, BiConsumer<String, Double> progress) throws IOException, InterruptedException {
        Line l = line;
        long size = Files.size(song);
        l.wait(30);
        l.say("song", true, "name", name, "kind", r.kind().name(), "parts", r.parts(), "quality", r.quality().name(), "size", size);
        if (!Json.bool(answer(l), "send")) throw new IOException("The computer sent something unexpected.");
        l.send(song, size, p -> progress.accept("sending to " + name(), 0.05 * p), cancel);
        // While it works, both sides say every now and then that they are still there.
        Thread mouth = new Thread(() -> { try { while (true) { Thread.sleep(4000); l.say("here", true); } } catch (IOException | InterruptedException ignored) { } }, "pc-mouth");
        mouth.setDaemon(true); mouth.start();
        try {
            while (true) {
                if (cancel.getAsBoolean()) { l.close(); throw new InterruptedException("Cancelled"); }
                Object o = answer(l);
                if (Json.bool(o, "made")) break;
                String done = Json.str(o, "done"), text = Json.str(o, "text");
                progress.accept(text != null ? tidy(text) : "on " + name(), done == null ? 0.05 : 0.05 + 0.8 * Double.parseDouble(done));
            }
        } catch (NumberFormatException e) { throw new IOException("The computer sent something unexpected.", e); }
        finally { mouth.interrupt(); mouth.join(3000); }
        l.say("go", true);
        for (int i = 0; ; i++) {
            Object o = answer(l);
            if (Json.bool(o, "finished")) break;
            String part = Json.str(o, "part");
            if (!r.parts().contains(part)) throw new IOException("The computer sent something unexpected.");
            long n = Long.parseLong(Json.str(o, "size"));
            if (n < 0 || n > dir.toFile().getUsableSpace() - 100_000_000L) throw new Refused("There isn't enough free space on the phone for the stems.");
            double from = i;
            l.receive(dir.resolve(part + ".flac"), n, p -> progress.accept("getting the stems", 0.85 + 0.15 * (from + p) / r.parts().size()), cancel);
        }
        for (String p : r.parts()) if (!Files.exists(dir.resolve(p + ".flac"))) throw new IOException("The computer didn't send all the stems.");
    }

    private static Object answer(Line l) throws IOException {
        Object o = l.hear();
        String bad = Json.str(o, "error");
        if (bad != null) throw new Refused("The computer said: " + (bad.length() > 400 ? bad.substring(0, 400) : bad));
        return o;
    }

    @Override public void close() { Line l = line; line = null; if (l != null) { try { l.say("bye", true); } catch (IOException ignored) { } l.close(); } }
}
