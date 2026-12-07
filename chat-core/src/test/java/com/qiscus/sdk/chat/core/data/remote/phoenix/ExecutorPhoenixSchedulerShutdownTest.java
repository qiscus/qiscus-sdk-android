package com.qiscus.sdk.chat.core.data.remote.phoenix;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

public class ExecutorPhoenixSchedulerShutdownTest {

    @Test
    public void workPostedBeforeShutdownStillRunsIncludingNestedPosts() throws Exception {
        ExecutorPhoenixScheduler scheduler = new ExecutorPhoenixScheduler();
        AtomicInteger ran = new AtomicInteger();
        // like PhoenixRealtimeClient.disconnect(): a task that posts the socket close
        scheduler.post(() -> {
            ran.incrementAndGet();
            scheduler.post(ran::incrementAndGet);
        });

        scheduler.shutdown();

        assertTrue(scheduler.awaitTermination(2000));
        assertEquals(2, ran.get());
    }

    @Test
    public void delayedTasksAndLaterPostsAreDropped() throws Exception {
        ExecutorPhoenixScheduler scheduler = new ExecutorPhoenixScheduler();
        AtomicBoolean heartbeat = new AtomicBoolean();
        scheduler.schedule(200, () -> heartbeat.set(true));

        scheduler.shutdown();
        assertTrue(scheduler.awaitTermination(2000));
        Thread.sleep(300);

        assertFalse(heartbeat.get());
        // posting after shutdown is ignored, not thrown
        scheduler.post(() -> heartbeat.set(true));
        scheduler.io(() -> heartbeat.set(true));
        assertFalse(heartbeat.get());
    }
}
