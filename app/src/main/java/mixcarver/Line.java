package mixcarver;

import android.media.*;

/** The way to the speaker: takes 16-bit stereo sound, and knows how much of it has been heard. */
final class Line implements AutoCloseable {
    private final AudioTrack track;
    private final int rate;
    private final AudioTimestamp stamp = new AudioTimestamp();
    private long written;
    private volatile boolean closed;

    /** buffer is in frames. quick = as little delay as the phone can do. */
    Line(int rate, int buffer, boolean quick) {
        this.rate = rate;
        int least = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack.Builder b = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(Math.max(least, buffer * 4));
        if (quick) b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
        track = b.build();
        if (track.getState() != AudioTrack.STATE_INITIALIZED) { track.release(); throw new IllegalStateException("no sound"); }
        track.play();
    }

    /** Waits until there is room. */
    void write(byte[] b, int n) { if (!closed && n > 0) { int k = track.write(b, 0, n); if (k > 0) written += k / 4; } }

    /** Seconds heard so far. */
    synchronized double heard() {
        if (closed) return 0;
        try {
            long head = track.getPlaybackHeadPosition() & 0xFFFFFFFFL;
            if (track.getTimestamp(stamp)) head = Math.max(0, Math.min(written, Math.round(stamp.framePosition + (System.nanoTime() - stamp.nanoTime) / 1e9 * rate)));
            return (double) head / rate;
        } catch (IllegalStateException e) { return 0; }
    }

    /** At once, without playing what is left. */
    synchronized void cut() { if (!closed) try { track.pause(); track.flush(); } catch (IllegalStateException ignored) { } }

    /** Plays what is left. Silence behind it pushes it out, since the phone holds back a part-filled buffer. */
    void drain(java.util.function.BooleanSupplier stop) {
        long end = written, late = System.nanoTime() + 2_000_000_000L;
        byte[] still = new byte[4096];
        while (!stop.getAsBoolean() && !closed && heard() * rate < end && System.nanoTime() < late) write(still, still.length);
    }

    @Override public synchronized void close() { if (!closed) { closed = true; track.release(); } }
}
