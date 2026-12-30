package mixcarver;

import mixcarver.Model.Item;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/**
 * Reads the details of the next songs while earlier ones are being downloaded. One run of yt-dlp reads several songs,
 * because starting it is slow, above all on a phone.
 */
public final class Ahead implements AutoCloseable {
    /** Songs per run, and how few may be left before the next run starts. Few enough that their download links are still fresh. */
    static final int BATCH = 10, LOW = 4;

    private final List<Item> todo;
    private final BooleanSupplier cancel;
    private final Map<Item, CompletableFuture<Void>> pending = new ConcurrentHashMap<>();
    private final Semaphore more = new Semaphore(0);
    private volatile boolean closed;

    Ahead(List<Item> work, BooleanSupplier cancel) {
        this.cancel = cancel;
        todo = work.stream().filter(i -> i.file == null && i.page == null && !i.detailed).distinct().collect(java.util.stream.Collectors.toList());
        if (todo.size() < 2) return; // nothing to gain
        todo.forEach(i -> pending.put(i, new CompletableFuture<>()));
        Thread t = new Thread(this::work, "read-ahead");
        t.setDaemon(true);
        t.start();
    }

    private void work() {
        try {
            for (int from = 0; from < todo.size() && !stop(); from += BATCH) {
                List<Item> part = todo.subList(from, Math.min(todo.size(), from + BATCH));
                try { YouTube.readAll(part, i -> pending.get(i).complete(null), this::stop); }
                catch (IOException ignored) { /* each song that is still unread is read by itself, which also gives the reason */ }
                part.forEach(i -> pending.get(i).complete(null));
                int next = from + BATCH;
                while (next < todo.size() && !stop() && next - taken() > LOW) more.tryAcquire(300, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException ignored) {
        } finally { pending.values().forEach(f -> f.complete(null)); }
    }

    private volatile int taken;
    private int taken() { return taken; }
    private boolean stop() { return closed || cancel.getAsBoolean(); }

    /** Waits until this song has been read, or until it is clear that it has to be read by itself. */
    void await(Item it) throws InterruptedException {
        CompletableFuture<Void> f = pending.get(it);
        if (f == null) return;
        taken = Math.max(taken, todo.indexOf(it) + 1);
        more.release();
        while (true) {
            if (cancel.getAsBoolean()) throw new InterruptedException("Cancelled");
            try { f.get(150, TimeUnit.MILLISECONDS); return; } catch (TimeoutException e) { /* look again */ } catch (ExecutionException e) { return; }
        }
    }

    @Override public void close() { closed = true; more.release(); todo.forEach(YouTube::forget); }
}
