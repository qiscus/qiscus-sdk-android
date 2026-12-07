package com.qiscus.sdk.chat.core.data.remote.phoenix;

/**
 * Token bucket for typing events: burst of 3, then one token every {@link #REFILL_MS}, which keeps
 * the client under the gateway typing rate limit (1/s, burst 3).
 */
public final class TypingThrottle {
    public static final int BURST = 3;
    // 1.1 s, a little under the gateway limit (1/s, burst 3, room_channel.ex), so network jitter
    // does not get a typing stop refused as rate_limited
    public static final long REFILL_MS = 1100L;

    // refills are fractional: without it 1000/1100 + 100/1100 can land just under 1.0
    private static final double EPSILON = 1e-9;

    private double tokens = BURST;
    private long lastRefillMs = -1;

    public synchronized boolean tryAcquire(long nowMs) {
        refill(nowMs);
        if (tokens >= 1.0 - EPSILON) {
            tokens -= 1.0;
            return true;
        }
        return false;
    }

    /**
     * @return milliseconds until the next token is available (0 when one is available now)
     */
    public synchronized long msUntilToken(long nowMs) {
        refill(nowMs);
        if (tokens >= 1.0 - EPSILON) {
            return 0;
        }
        return (long) Math.ceil((1.0 - tokens) * REFILL_MS);
    }

    private void refill(long nowMs) {
        if (lastRefillMs < 0) {
            lastRefillMs = nowMs;
            return;
        }
        long elapsed = nowMs - lastRefillMs;
        if (elapsed > 0) {
            tokens = Math.min(BURST, tokens + (double) elapsed / REFILL_MS);
            lastRefillMs = nowMs;
        }
    }
}
