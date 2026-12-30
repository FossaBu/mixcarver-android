package mixcarver;

import ai.onnxruntime.*;
import mixcarver.Stems.*;

import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.function.DoubleConsumer;

/**
 * Runs the models. It reads a song in short pieces from a plain copy of its sound (44,100 values a second, two channels, as 32-bit numbers) and writes each stem the same way,
 * so a mix of many hours needs no more memory than a short song.
 */
final class Splitter implements AutoCloseable {
    static final int RATE = 44100, PIECE = 343980; // 7.8 seconds, what Demucs looks at together

    private final Gate gate;
    private final OrtEnvironment env = OrtEnvironment.getEnvironment();
    private final Map<String, OrtSession> loaded = new LinkedHashMap<>();
    /** Measured while working: the time for loading and for one piece. */
    private double loading, piece;

    Splitter(Gate gate) { this.gate = gate; }

    /** The fast cores only. The small ones would hold them up. */
    static int threads() {
        int n = Runtime.getRuntime().availableProcessors();
        List<Long> f = new ArrayList<>();
        for (int i = 0; i < n; i++) try { f.add(Long.parseLong(Tools.text(Paths.get("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq")).trim())); } catch (IOException | RuntimeException e) { return Math.max(1, Math.min(4, n / 2)); }
        long top = Collections.max(f), low = Collections.min(f);
        int fast = (int) f.stream().filter(x -> x > low || top == low).count();
        return Math.max(1, Math.min(4, fast));
    }

    private OrtSession model(ModelFile f) throws OrtException {
        OrtSession s = loaded.get(f.name());
        if (s != null) return s;
        long t = System.nanoTime();
        Path from = ready(f);
        t = System.nanoTime();
        try (OrtSession.SessionOptions o = new OrtSession.SessionOptions()) {
            o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            o.addConfigEntry("optimization.disable_specified_optimizers", "ConstantFolding"); // it takes over 4 GB with Demucs
            o.setCPUArenaAllocator(false); // or else memory stays taken between two pieces
            o.setMemoryPatternOptimization(false);
            o.setIntraOpNumThreads(threads());
            s = env.createSession(from.toString(), o);
        }
        loading = (System.nanoTime() - t) / 1e9;
        loaded.put(f.name(), s);
        return s;
    }

    /** Unpacks the weights the first time a model is used. */
    private static Path ready(ModelFile f) {
        Path wide = f.wide(), part = wide.resolveSibling(wide.getFileName() + ".part");
        if (Files.exists(wide)) return wide;
        try {
            Weights.unpack(f.path(), part);
            Files.move(part, wide, StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(f.path());
            return wide;
        } catch (IOException | RuntimeException e) { // no room, for example. It works without, only slower
            try { Files.deleteIfExists(part); } catch (IOException ignored) { }
            return f.path();
        }
    }

    /** Lets go of models this song doesn't need, since each one takes a lot of memory. */
    private void only(List<ModelFile> keep) {
        loaded.entrySet().removeIf(e -> { if (keep.stream().anyMatch(f -> f.name().equals(e.getKey()))) return false; shut(e.getValue()); return true; });
    }
    private static void shut(OrtSession s) { try { s.close(); } catch (OrtException ignored) { } }
    @Override public void close() { only(List.of()); }

    /** Writes "Vocals.f32" and so on into dir. */
    void split(Path pcm, Recipe r, Path dir, DoubleConsumer progress) throws IOException, InterruptedException {
        List<ModelFile> all = Stems.models(r);
        for (ModelFile f : all) if (!f.here()) throw new IOException("The model for these stems isn't on the phone any more. Try again to download it.");
        try {
            if (r.engine() == Engine.SPLEETER) { only(all); spleeter(pcm, r, all, dir, progress); }
            else if (r.kind() == Kind.BEST) for (int i = 0; i < all.size(); i++) {
                double from = i;
                only(List.of(all.get(i)));
                String part = r.parts().stream().filter(all.get(i).part()::equalsIgnoreCase).findFirst().orElseThrow();
                demucs(pcm, all.get(i), Map.of(part, sources(part)), r.quality(), dir, p -> progress.accept((from + p) / all.size()));
            } else {
                Map<String, int[]> want = new LinkedHashMap<>();
                for (String p : r.parts()) want.put(p, sources(p));
                only(all);
                demucs(pcm, all.get(0), want, r.quality(), dir, progress);
            }
        } catch (OrtException e) { throw new IOException(e.getMessage() != null && e.getMessage().toLowerCase(Locale.ROOT).contains("alloc") ? "The phone ran out of memory. Close other apps and try again, or use Spleeter." : "The model couldn't run: " + e.getMessage()); }
        if (piece > 0) Stems.remember(r.engine(), new Speed(loading, r.engine() == Engine.SPLEETER && r.kind() == Kind.FOUR ? piece / 3 : piece));
    }

    /** Which of the model's outputs make up a part. */
    private static int[] sources(String part) {
        return switch (part) { case "Drums" -> new int[]{0}; case "Bass" -> new int[]{1}; case "Other" -> new int[]{2}; case "Vocals" -> new int[]{3}; case "Guitar" -> new int[]{4}; case "Piano" -> new int[]{5};
            default -> new int[]{0, 1, 2}; }; // instrumental: all but the vocals
    }

    // ------------------------------------------------------------------ Demucs

    /**
     * Pieces overlap and are blended. For a higher quality the song is gone through several times from slightly different starts, and all of it is averaged.
     * All the pieces are done in the order of their place in the song, so whatever lies before the next one is finished and can be written.
     */
    private void demucs(Path pcm, ModelFile file, Map<String, int[]> want, Quality q, Path dir, DoubleConsumer progress) throws IOException, InterruptedException, OrtException {
        progress.accept(0);
        OrtSession s = model(file);
        String in = s.getInputNames().iterator().next(), out = s.getOutputNames().iterator().next();
        List<String> parts = new ArrayList<>(want.keySet());
        float[][] sum = new float[parts.size()][PIECE * 2];
        float[] weight = new float[PIECE], blend = new float[PIECE];
        for (int i = 0; i < PIECE; i++) blend[i] = Math.min(i + 1, PIECE - i) / (PIECE / 2f);
        FloatBuffer mix = ByteBuffer.allocateDirect(PIECE * 2 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        List<FileChannel> to = new ArrayList<>();
        try (FileChannel from = FileChannel.open(pcm)) {
            long frames = from.size() / 8;
            double level = level(from, frames);
            int step = (int) (PIECE * (1 - Double.parseDouble(q.overlap)));
            List<Long> starts = new ArrayList<>();
            Random random = new Random(1);
            for (int k = 0; k < q.shifts; k++) for (long at = k == 0 ? 0 : -random.nextInt(RATE / 2); at < frames; at += step) starts.add(at);
            Collections.sort(starts);
            for (String p : parts) to.add(FileChannel.open(dir.resolve(p + ".f32"), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE));
            float[] x = new float[PIECE * 2];
            long base = starts.isEmpty() ? 0 : starts.get(0);
            double[] times = new double[starts.size()];
            for (int n = 0; n < starts.size(); n++) {
                gate.pass();
                long at = starts.get(n), t = System.nanoTime();
                flush(sum, weight, (int) Math.min(PIECE, at - base), base, frames, level, to);
                base = at;
                read(from, at, x);
                for (int i = 0; i < PIECE; i++) { mix.put(i, (float) (x[i * 2] / level)); mix.put(PIECE + i, (float) (x[i * 2 + 1] / level)); }
                try (OnnxTensor a = OnnxTensor.createTensor(env, mix, new long[]{1, 2, PIECE}); OrtSession.Result r = s.run(Map.of(in, a))) {
                    FloatBuffer y = ((OnnxTensor) r.get(out).orElseThrow()).getFloatBuffer();
                    float[] one = new float[PIECE];
                    for (int p = 0; p < parts.size(); p++) for (int src : want.get(parts.get(p))) for (int c = 0; c < 2; c++) {
                        y.position((src * 2 + c) * PIECE); y.get(one);
                        float[] acc = sum[p];
                        for (int i = 0; i < PIECE; i++) acc[i * 2 + c] += one[i] * blend[i];
                    }
                }
                for (int i = 0; i < PIECE; i++) weight[i] += blend[i];
                times[n] = (System.nanoTime() - t) / 1e9;
                progress.accept((n + 1.0) / starts.size());
            }
            flush(sum, weight, PIECE, base, frames, level, to);
            piece = middle(times);
        } finally { for (FileChannel c : to) c.close(); }
    }

    /** How loud the song is. Demucs was trained on songs brought to the same level. */
    private static double level(FileChannel from, long frames) throws IOException {
        float[] x = new float[1 << 16];
        double sum = 0, squares = 0;
        for (long at = 0; at < frames; at += x.length / 2) {
            read(from, at, x);
            for (int i = 0; i < x.length; i += 2) { double m = (x[i] + x[i + 1]) / 2; sum += m; squares += m * m; }
        }
        double mean = sum / Math.max(1, frames);
        return Math.max(1e-5, Math.sqrt(Math.max(0, squares / Math.max(1, frames) - mean * mean)));
    }

    /** Writes the first n values, which nothing will be added to any more, and moves the rest up. */
    private static void flush(float[][] sum, float[] weight, int n, long base, long frames, double level, List<FileChannel> to) throws IOException {
        if (n <= 0) return;
        int a = (int) Math.max(0, -base), b = (int) Math.min(n, frames - base);
        for (int p = 0; p < sum.length; p++) {
            float[] s = sum[p];
            if (b > a) {
                ByteBuffer o = ByteBuffer.allocateDirect((b - a) * 8).order(ByteOrder.LITTLE_ENDIAN);
                FloatBuffer f = o.asFloatBuffer();
                for (int i = a; i < b; i++) { float w = (float) (level / Math.max(1e-6, weight[i])); f.put(s[i * 2] * w); f.put(s[i * 2 + 1] * w); }
                while (o.hasRemaining()) to.get(p).write(o);
            }
            System.arraycopy(s, n * 2, s, 0, s.length - n * 2);
            Arrays.fill(s, s.length - n * 2, s.length, 0);
        }
        System.arraycopy(weight, n, weight, 0, weight.length - n);
        Arrays.fill(weight, weight.length - n, weight.length, 0);
    }

    /** Fills x with both channels from this place on. Outside the song there is silence. */
    private static void read(FileChannel from, long at, float[] x) throws IOException {
        Arrays.fill(x, 0);
        int skip = (int) Math.max(0, -at);
        if (skip * 2 >= x.length) return;
        ByteBuffer b = ByteBuffer.allocate((x.length - skip * 2) * 4).order(ByteOrder.LITTLE_ENDIAN);
        long pos = (at + skip) * 8;
        while (b.hasRemaining()) { int n = from.read(b, pos); if (n <= 0) break; pos += n; }
        b.flip();
        FloatBuffer f = b.asFloatBuffer();
        f.get(x, skip * 2, f.remaining());
    }

    private static double middle(double[] t) { double[] s = t.clone(); Arrays.sort(s); return s.length == 0 ? 0 : s[s.length / 2]; }

    // ------------------------------------------------------------------ Spleeter

    private static final int SIZE = 4096, HOP = 1024, PAD = SIZE - HOP, ROWS = 512;

    /**
     * The song is taken apart into its tones, the models say how much of each tone belongs to which stem, and it is put back together.
     * The models know tones up to 11 or 16 kHz. What lies above gets the average of its moment, so nothing goes missing.
     */
    private void spleeter(Path pcm, Recipe r, List<ModelFile> files, Path dir, DoubleConsumer progress) throws IOException, InterruptedException, OrtException {
        progress.accept(0);
        int bins = r.kind() == Kind.FOUR ? 1536 : 1024, half = SIZE / 2 + 1;
        List<OrtSession> models = new ArrayList<>();
        for (ModelFile f : files) models.add(model(f));
        Fourier fft = new Fourier(SIZE);
        float[] window = new float[SIZE];
        for (int i = 0; i < SIZE; i++) window[i] = (float) (0.5 - 0.5 * Math.cos(2 * Math.PI * i / SIZE));
        FloatBuffer in = ByteBuffer.allocateDirect(2 * ROWS * bins * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        int parts = files.size();
        FileChannel[] to = new FileChannel[parts];
        float[][] tail = new float[parts][(ROWS * HOP + SIZE) * 2];
        float[] weight = new float[ROWS * HOP + SIZE];
        float[][] re = new float[ROWS][SIZE], im = new float[ROWS][SIZE];
        float[] x = new float[(ROWS * HOP + SIZE) * 2], u = new float[SIZE], v = new float[SIZE];
        float[][] y = new float[parts][2 * ROWS * bins];
        try (FileChannel from = FileChannel.open(pcm)) {
            for (int p = 0; p < parts; p++) {
                String name = files.get(p).part(), part = r.kind().parts.stream().filter(name::equalsIgnoreCase).findFirst().orElseThrow();
                if (r.parts().contains(part)) to[p] = FileChannel.open(dir.resolve(part + ".f32"), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            }
            long frames = from.size() / 8, rows = (PAD + frames + HOP - 1) / HOP;
            int blocks = (int) ((rows + ROWS - 1) / ROWS);
            double[] times = new double[blocks];
            for (int n = 0; n < blocks; n++) {
                gate.pass();
                long t = System.nanoTime(), at = (long) n * ROWS * HOP - PAD;
                read(from, at, x);
                for (int k = 0; k < ROWS; k++) { // both channels in one transform
                    float[] a = re[k], b = im[k];
                    for (int i = 0; i < SIZE; i++) { a[i] = x[(k * HOP + i) * 2] * window[i]; b[i] = x[(k * HOP + i) * 2 + 1] * window[i]; }
                    fft.run(a, b);
                    for (int f = 0; f < bins; f++) {
                        int m = (SIZE - f) % SIZE;
                        in.put(k * bins + f, (float) Math.hypot(a[f] + a[m], b[f] - b[m]) / 2);
                        in.put((ROWS + k) * bins + f, (float) Math.hypot(b[f] + b[m], a[m] - a[f]) / 2);
                    }
                }
                try (OnnxTensor a = OnnxTensor.createTensor(env, in, new long[]{2, 1, ROWS, bins})) {
                    for (int p = 0; p < parts; p++) try (OrtSession.Result o = models.get(p).run(Map.of(models.get(p).getInputNames().iterator().next(), a))) { ((OnnxTensor) o.get(0)).getFloatBuffer().get(y[p]); }
                }
                for (int p = 0; p < parts; p++) {
                    if (to[p] == null) continue;
                    float[] acc = tail[p];
                    float[][] mask = new float[2][half];
                    for (int k = 0; k < ROWS; k++) {
                        for (int c = 0; c < 2; c++) {
                            double mean = 0;
                            int o = (c * ROWS + k) * bins;
                            for (int f = 0; f < bins; f++) {
                                double all = 1e-10, own = y[p][o + f];
                                for (int e = 0; e < parts; e++) all += (double) y[e][o + f] * y[e][o + f];
                                mean += mask[c][f] = (float) ((own * own + 1e-10 / parts) / all);
                            }
                            Arrays.fill(mask[c], bins, half, (float) (mean / bins));
                        }
                        float[] a = re[k], b = im[k];
                        for (int f = 0; f < half; f++) { // take the channels apart, weaken each tone, and put them together again
                            int m = (SIZE - f) % SIZE;
                            float lr = (a[f] + a[m]) / 2 * mask[0][f], li = (b[f] - b[m]) / 2 * mask[0][f], rr = (b[f] + b[m]) / 2 * mask[1][f], ri = (a[m] - a[f]) / 2 * mask[1][f];
                            u[f] = lr - ri; v[f] = -(li + rr);  // turned over, so the same transform goes back
                            u[m] = lr + ri; v[m] = -(rr - li);
                        }
                        fft.run(u, v);
                        for (int i = 0; i < SIZE; i++) { acc[(k * HOP + i) * 2] += u[i] / SIZE * window[i]; acc[(k * HOP + i) * 2 + 1] -= v[i] / SIZE * window[i]; }
                    }
                }
                for (int k = 0; k < ROWS; k++) for (int i = 0; i < SIZE; i++) weight[k * HOP + i] += window[i] * window[i];
                int ready = n == blocks - 1 ? weight.length : ROWS * HOP;
                int first = (int) Math.max(0, -at), end = (int) Math.min(ready, frames - at);
                for (int p = 0; p < parts; p++) {
                    if (to[p] == null) continue;
                    float[] acc = tail[p];
                    if (end > first) {
                        ByteBuffer o = ByteBuffer.allocateDirect((end - first) * 8).order(ByteOrder.LITTLE_ENDIAN);
                        FloatBuffer f = o.asFloatBuffer();
                        for (int i = first; i < end; i++) { float w = weight[i] > 1e-8f ? 1 / weight[i] : 0; f.put(acc[i * 2] * w); f.put(acc[i * 2 + 1] * w); }
                        while (o.hasRemaining()) to[p].write(o);
                    }
                    System.arraycopy(acc, ROWS * HOP * 2, acc, 0, SIZE * 2); Arrays.fill(acc, SIZE * 2, acc.length, 0);
                }
                System.arraycopy(weight, ROWS * HOP, weight, 0, SIZE); Arrays.fill(weight, SIZE, weight.length, 0);
                times[n] = (System.nanoTime() - t) / 1e9;
                progress.accept((n + 1.0) / blocks);
            }
            piece = middle(times);
        } finally { for (FileChannel c : to) if (c != null) c.close(); }
    }

    /** A plain fast Fourier transform. */
    static final class Fourier {
        private final int n;
        private final float[] cos, sin;
        private final int[] order;
        Fourier(int n) {
            this.n = n; cos = new float[n / 2]; sin = new float[n / 2]; order = new int[n];
            for (int i = 0; i < n / 2; i++) { cos[i] = (float) Math.cos(2 * Math.PI * i / n); sin[i] = (float) -Math.sin(2 * Math.PI * i / n); }
            int bits = Integer.numberOfTrailingZeros(n);
            for (int i = 0; i < n; i++) order[i] = Integer.reverse(i) >>> 32 - bits;
        }
        void run(float[] a, float[] b) {
            for (int i = 0; i < n; i++) { int j = order[i]; if (i < j) { float t = a[i]; a[i] = a[j]; a[j] = t; t = b[i]; b[i] = b[j]; b[j] = t; } }
            for (int size = 2; size <= n; size <<= 1) {
                int h = size / 2, s = n / size;
                for (int i = 0; i < n; i += size) for (int k = 0; k < h; k++) {
                    int u = i + k, v = u + h;
                    float c = cos[k * s], d = sin[k * s], r = a[v] * c - b[v] * d, m = a[v] * d + b[v] * c;
                    a[v] = a[u] - r; b[v] = b[u] - m; a[u] += r; b[u] += m;
                }
            }
        }
    }
}
