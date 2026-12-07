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

    /**
     * Stops both threads (V3: the owning QiscusPusherApi was replaced by a new setup). Tasks
     * posted afterwards are dropped.
     */
    public void shutdown() {
        loop.shutdownNow();
        io.shutdownNow();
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
