package com.qiscus.sdk.chat.core.data.remote.phoenix;

/**
 * Threading seam for the Phoenix client. All protocol state is touched on one "loop" thread via
 * {@link #post} / {@link #schedule}; blocking work (HTTP token fetches) runs through {@link #io}.
 * Tests replace it with a manual scheduler.
 */
public interface PhoenixScheduler {
    interface Cancelable {
        void cancel();
    }

    void post(Runnable runnable);

    Cancelable schedule(long delayMs, Runnable runnable);

    void io(Runnable runnable);

    long nowMs();
}
