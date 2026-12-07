package com.qiscus.sdk.chat.core.data.remote;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RecentIdsTest {

    @Test
    public void aRepeatedIdIsReportedOnce() {
        RecentIds ids = new RecentIds(3);
        assertTrue(ids.add("a"));
        assertFalse(ids.add("a"));
        assertTrue(ids.add("b"));
    }

    @Test
    public void theOldestIdIsForgottenBeyondCapacity() {
        RecentIds ids = new RecentIds(2);
        ids.add("a");
        ids.add("b");
        ids.add("c"); // drops "a"
        assertTrue(ids.add("a"));
        assertFalse(ids.add("c"));
    }

    @Test
    public void emptyIdsAreNeverRepeats() {
        RecentIds ids = new RecentIds(2);
        assertTrue(ids.add(null));
        assertTrue(ids.add(null));
        assertTrue(ids.add(""));
        assertTrue(ids.add(""));
    }
}
