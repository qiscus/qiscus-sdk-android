package com.qiscus.sdk.chat.core.data.remote.phoenix;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Production scheduler: one daemon loop thread for protocol state and a small pool for HTTP.
 */
public final class ExecutorPhoenixScheduler implements PhoenixScheduler {
    private final ScheduledExecutorService loop;
    private final ExecutorService io;

    public ExecutorPhoenixScheduler() {
        final AtomicInteger loopCount = new AtomicInteger();
        final AtomicInteger ioCount = new AtomicInteger();
        loop = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "qiscus-phoenix-loop-" + loopCount.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        io = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "qiscus-phoenix-io-" + ioCount.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    public void post(Runnable runnable) {
        try {
            loop.execute(guard(runnable));
        } catch (RuntimeException ignored) {
            // executor rejected: shutting down
        }
    }

    @Override
    public Cancelable schedule(long delayMs, Runnable runnable) {
        try {
            final ScheduledFuture<?> future = loop.schedule(guard(runnable), Math.max(0, delayMs),
                    TimeUnit.MILLISECONDS);
            return () -> future.cancel(false);
        } catch (RuntimeException e) {
            return () -> {
            };
        }
    }

    @Override
    public void io(Runnable runnable) {
        try {
            io.execute(guard(runnable));
        } catch (RuntimeException ignored) {
            // executor rejected: shutting down
        }
    }

    /** Loop hops before the threads stop; see {@link #shutdown()}. */
    static final int SHUTDOWN_DRAIN_HOPS = 3;

    /**
     * Stops both threads once the work already posted has run (V3: the owning QiscusPusherApi
     * was replaced by a new setup). A disconnect posts its socket close one or two loop hops
     * later (client -> socket), so the stop itself is posted a few hops deep: tasks queued before
     * it, and the tasks those post, still run (the websocket is closed), while delayed tasks
     * (heartbeats, reconnects) are dropped.
     */
    public void shutdown() {
        postShutdown(SHUTDOWN_DRAIN_HOPS);
    }

    private void postShutdown(final int hopsLeft) {
        try {
            loop.execute(() -> {
                if (hopsLeft > 1) {
                    postShutdown(hopsLeft - 1);
                } else {
                    loop.shutdownNow();
                    io.shutdownNow();
                }
            });
        } catch (RuntimeException e) {
            // already shutting down
            loop.shutdownNow();
            io.shutdownNow();
        }
    }

    /** For tests: true once both threads have stopped. */
    boolean awaitTermination(long timeoutMs) throws InterruptedException {
        return loop.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS)
                && io.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS);
    }

    /** Class name only: a message could carry a url with a token. Goes to logcat on Android. */
    static void report(String where, Throwable t) {
        System.err.println("qiscus-phoenix " + where + " failed: " + t.getClass().getName());
    }

    @Override
    public long nowMs() {
        // monotonic: a wall clock jump must not stall throttles or retry intervals
        return System.nanoTime() / 1_000_000L;
    }

    private static Runnable guard(final Runnable runnable) {
        return () -> {
            try {
                runnable.run();
            } catch (Throwable t) {
                // a failing task must never kill the loop thread, but it must leave a trace
                report("task", t);
            }
        };
    }
}
