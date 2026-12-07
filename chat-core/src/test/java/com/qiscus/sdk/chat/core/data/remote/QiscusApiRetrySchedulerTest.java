package com.qiscus.sdk.chat.core.data.remote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import rx.Observable;

public class QiscusApiRetrySchedulerTest {

    private final List<String> threads = Collections.synchronizedList(new ArrayList<>());
    private final List<Integer> retries = Collections.synchronizedList(new ArrayList<>());

    private Observable<String> failing(int failures, Throwable error) {
        AtomicInteger tries = new AtomicInteger();
        return Observable.defer(() -> {
            threads.add(Thread.currentThread().getName());
            return tries.incrementAndGet() <= failures ? Observable.<String>error(error) : Observable.just("ok");
        });
    }

    @Test
    public void aRetriedSourceRunsAgainOnAnIoThread() {
        String result = QiscusApi.withRetry(failing(1, new IOException("connection reset")),
                (retryCount, throwable) -> retries.add(retryCount)).toBlocking().single();

        assertEquals("ok", result);
        assertEquals(Collections.singletonList(1), retries);
        assertEquals(2, threads.size());
        // Observable.timer without a scheduler would resubscribe on "RxComputationScheduler-N"
        assertTrue(threads.get(1), threads.get(1).startsWith("RxIoScheduler"));
    }

    @Test
    public void itGivesUpAfterThreeTries() {
        IOException error = new IOException("HTTP 502: bad gateway");
        try {
            QiscusApi.withRetry(failing(3, error), (retryCount, throwable) -> retries.add(retryCount))
                    .toBlocking().single();
            fail("expected the third failure");
        } catch (RuntimeException e) {
            assertSame(error, e.getCause());
        }
        assertEquals(java.util.Arrays.asList(1, 2), retries);
        assertEquals(3, threads.size());
        assertTrue(threads.get(2), threads.get(2).startsWith("RxIoScheduler"));
    }

    @Test
    public void aClientErrorIsNotRetried() {
        QiscusReplyNotAllowedException error = new QiscusReplyNotAllowedException("can't reply on system_event type");
        try {
            QiscusApi.withRetry(failing(1, error), (retryCount, throwable) -> retries.add(retryCount))
                    .toBlocking().single();
            fail("expected the reply error");
        } catch (QiscusReplyNotAllowedException e) {
            assertSame(error, e);
        }
        assertTrue(retries.isEmpty());
        assertEquals(1, threads.size());
    }
}
