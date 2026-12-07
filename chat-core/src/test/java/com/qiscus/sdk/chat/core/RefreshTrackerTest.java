package com.qiscus.sdk.chat.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

public class RefreshTrackerTest {

    @Test
    public void workRunsAtOnceWhenNoRefreshIsInFlight() {
        RefreshTracker tracker = new RefreshTracker();
        assertTrue(tracker.runWhenSettled(() -> { }));
    }

    @Test
    public void aFailureWaitsForTheParallelRefreshToEnd() {
        RefreshTracker tracker = new RefreshTracker();
        tracker.begin(); // winner
        tracker.begin(); // loser
        assertTrue(tracker.end().isEmpty()); // loser ends first
        Runnable report = () -> { };
        assertFalse(tracker.runWhenSettled(report)); // queued: winner still running

        List<Runnable> ready = tracker.end(); // winner saved its token and ended
        assertEquals(1, ready.size());
        assertTrue(ready.get(0) == report);
        assertTrue(tracker.end().isEmpty());
    }

    @Test
    public void endWithoutBeginNeverGoesNegative() {
        RefreshTracker tracker = new RefreshTracker();
        assertTrue(tracker.end().isEmpty());
        assertTrue(tracker.runWhenSettled(() -> { }));
    }
}
