package mixcarver;

import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * The models come with their weights in half precision, to be a small download. ONNX Runtime can unpack those by itself, but takes over 4 GB
 * of memory for it, which makes Android close other apps. This writes a model with the weights unpacked, a piece at a time.
 * Only the few parts of the ONNX format that matter here are understood; everything else is copied as it is.
 */
final class Weights {
    private Weights() { }

    private static final int FLOAT = 1, HALF = 10;

    /** One field of a message: its number, where it starts, and where its content is. */
    private record Field(int number, int type, int start, int from, int to) { }

    private static List<Field> fields(ByteBuffer b, int from, int to) throws IOException {
        List<Field> l = new ArrayList<>();
        int[] p = {from};
        while (p[0] < to) {
            int start = p[0]; long tag = varint(b, p); int type = (int) tag & 7, at = p[0], end;
            switch (type) {
                case 0 -> { varint(b, p); end = p[0]; }
                case 1 -> end = at + 8;
                case 2 -> { long n = varint(b, p); at = p[0]; if (n < 0 || at + n > to) throw new IOException("The model is damaged."); end = (int) (at + n); }
                case 5 -> end = at + 4;
                default -> throw new IOException("The model is damaged.");
            }
            p[0] = end;
            l.add(new Field((int) (tag >>> 3), type, start, at, end));
        }
        return l;
    }
    private static long varint(ByteBuffer b, int[] p) { long v = 0; for (int s = 0; s < 70; s += 7) { byte x = b.get(p[0]++); v |= (long) (x & 127) << s; if (x >= 0) break; } return v; }
    private static long number(ByteBuffer b, Field f) { return varint(b, new int[]{f.from}); }
    private static String text(ByteBuffer b, Field f) { byte[] a = new byte[f.to - f.from]; ByteBuffer d = b.duplicate(); d.position(f.from); d.get(a); return new String(a, StandardCharsets.UTF_8); }

    private static void put(OutputStream o, long v) throws IOException { while ((v & ~127L) != 0) { o.write((int) v & 127 | 128); v >>>= 7; } o.write((int) v); }
    private static int size(long v) { int n = 1; while ((v >>>= 7) != 0) n++; return n; }
    private static void copy(ByteBuffer b, int from, int to, OutputStream o) throws IOException {
        ByteBuffer d = b.duplicate(); d.position(from); byte[] a = new byte[1 << 16];
        while (from < to) { int n = Math.min(a.length, to - from); d.get(a, 0, n); o.write(a, 0, n); from += n; }
    }

    /** A weight that will be unpacked, and its new name: that of the step that used to unpack it. */
    private record Weight(byte[] head, String name, Field raw) {
        long size() { return head.length + 1 + Weights.size(2L * (raw.to - raw.from)) + 2L * (raw.to - raw.from); }
    }

    /** Returns how many weights were unpacked. */
    static int unpack(Path model, Path to) throws IOException {
        ByteBuffer b;
        try (FileChannel c = FileChannel.open(model)) { b = c.map(FileChannel.MapMode.READ_ONLY, 0, c.size()); }
        List<Field> top = fields(b, 0, b.limit());
        Field graph = top.stream().filter(f -> f.number == 7).findFirst().orElseThrow(() -> new IOException("The model is damaged."));
        List<Field> parts = fields(b, graph.from, graph.to);

        Map<String, Integer> uses = new HashMap<>();
        Map<String, Field> casts = new HashMap<>(); // what is unpacked -> the step that does it
        Map<Field, String> made = new HashMap<>();
        for (Field f : parts) if (f.number == 1) {
            List<String> in = new ArrayList<>(); String out = null, op = null; boolean toFloat = false;
            for (Field x : fields(b, f.from, f.to)) switch (x.number) {
                case 1 -> { in.add(text(b, x)); uses.merge(text(b, x), 1, Integer::sum); }
                case 2 -> out = text(b, x);
                case 4 -> op = text(b, x);
                case 5 -> { String n = ""; long v = 0; for (Field a : fields(b, x.from, x.to)) { if (a.number == 1) n = text(b, a); if (a.number == 3) v = number(b, a); } if (n.equals("to") && v == FLOAT) toFloat = true; }
                default -> { }
            }
            if ("Cast".equals(op) && toFloat && in.size() == 1) { casts.put(in.get(0), f); made.put(f, out); }
        }
        for (Field f : parts) if (f.number == 12) uses.merge(text(b, fields(b, f.from, f.to).get(0)), 1, Integer::sum); // what the model gives back

        Map<Field, Weight> weights = new HashMap<>(); Set<Field> gone = new HashSet<>();
        for (Field f : parts) if (f.number == 5) {
            String name = null; long type = 0; Field raw = null; ByteArrayOutputStream head = new ByteArrayOutputStream();
            for (Field x : fields(b, f.from, f.to)) switch (x.number) {
                case 1 -> copy(b, x.start, x.to, head);
                case 2 -> type = number(b, x);
                case 8 -> name = text(b, x);
                case 9 -> raw = x;
                default -> { }
            }
            Field cast = casts.get(name);
            if (type != HALF || raw == null || cast == null || uses.get(name) != 1) continue;
            byte[] n = made.get(cast).getBytes(StandardCharsets.UTF_8);
            head.write(2 << 3); put(head, FLOAT);
            head.write(8 << 3 | 2); put(head, n.length); head.write(n);
            weights.put(f, new Weight(head.toByteArray(), made.get(cast), raw)); gone.add(cast);
        }

        long all = 0;
        for (Field f : parts) if (!gone.contains(f)) { Weight w = weights.get(f); all += w == null ? f.to - f.start : 1 + size(w.size()) + w.size(); }
        try (OutputStream o = new BufferedOutputStream(Files.newOutputStream(to), 1 << 17)) {
            for (Field t : top) {
                if (t != graph) { copy(b, t.start, t.to, o); continue; }
                o.write(7 << 3 | 2); put(o, all);
                for (Field f : parts) {
                    if (gone.contains(f)) continue;
                    Weight w = weights.get(f);
                    if (w == null) { copy(b, f.start, f.to, o); continue; }
                    o.write(5 << 3 | 2); put(o, w.size()); o.write(w.head);
                    o.write(9 << 3 | 2); put(o, 2L * (w.raw.to - w.raw.from));
                    ByteBuffer d = b.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                    byte[] a = new byte[1 << 16]; ByteBuffer out = ByteBuffer.wrap(a).order(ByteOrder.LITTLE_ENDIAN);
                    for (int i = w.raw.from; i < w.raw.to; i += 2) { out.putFloat(wide(d.getShort(i))); if (!out.hasRemaining()) { o.write(a); out.clear(); } }
                    o.write(a, 0, out.position());
                }
            }
        }
        return weights.size();
    }

    static float wide(short h) {
        int s = (h & 0x8000) << 16, e = h >> 10 & 31, m = h & 1023;
        if (e == 0) { float f = m * 0x1p-24f; return s != 0 ? -f : f; }
        return Float.intBitsToFloat(s | (e == 31 ? 0x7f800000 : e + 112 << 23) | m << 13);
    }
}
