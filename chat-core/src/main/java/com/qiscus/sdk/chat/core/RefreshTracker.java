package com.qiscus.sdk.chat.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Counts the token refreshes in flight of one QiscusCore and runs work once none is left. A
 * failed refresh decides whether its "refresh token invalid" answer means "log in again" only
 * after every other refresh finished (and saved its new token), so it cannot lose a race with a
 * parallel refresh that rotated the token.
 */
final class RefreshTracker {
    private int inFlight;
    private final List<Runnable> whenSettled = new ArrayList<>();

    synchronized void begin() {
        inFlight++;
    }

    /**
     * Ends one refresh.
     *
     * @return the work to run now because no refresh is left (empty otherwise)
     */
    synchronized List<Runnable> end() {
        if (inFlight > 0) {
            inFlight--;
        }
        if (inFlight > 0 || whenSettled.isEmpty()) {
            return new ArrayList<>();
        }
        List<Runnable> ready = new ArrayList<>(whenSettled);
        whenSettled.clear();
        return ready;
    }

    /**
     * @return true when the work must run now (no refresh in flight); false when it was queued
     * for the end of the last refresh
     */
    synchronized boolean runWhenSettled(Runnable work) {
        if (inFlight == 0) {
            return true;
        }
        whenSettled.add(work);
        return false;
    }
}
