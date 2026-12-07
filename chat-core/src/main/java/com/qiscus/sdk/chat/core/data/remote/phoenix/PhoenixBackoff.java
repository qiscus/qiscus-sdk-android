package com.qiscus.sdk.chat.core.data.remote.phoenix;

import java.util.Random;

/**
 * Exponential backoff with jitter for reconnects. Every reconnect costs the SDK a one-time socket
 * token from sdk-api, so the jitter is required to avoid reconnect storms after a gateway restart.
 */
public final class PhoenixBackoff {
    public static final long BASE_MS = 1000L;
    public static final long CAP_MS = 60000L;

    private final Random random;

    public PhoenixBackoff(Random random) {
        this.random = random;
    }

    /**
     * @param attempt zero based failed attempt counter
     * @return delay in [d/2, d] where d = min(cap, base * 2^attempt)
     */
    public long delayMs(int attempt) {
        int shift = Math.max(0, Math.min(attempt, 20));
        long ceiling = Math.min(CAP_MS, BASE_MS << shift);
        long half = ceiling / 2;
        return half + (long) (random.nextDouble() * (ceiling - half));
    }
}
