package com.qiscus.sdk.chat.core.data.remote.phoenix;

import java.util.ArrayList;
import java.util.List;

/**
 * Fakes shared by the Phoenix tests: a manual single-thread scheduler and a scripted transport.
 */
final class PhoenixTestSupport {
    private PhoenixTestSupport() {
    }

    /** Runs everything on the caller thread, in order, like a single loop thread would. */
    static final class FakeScheduler implements PhoenixScheduler {
        private static final class Timed {
            final long at;
            final long seq;
            final Runnable runnable;
            boolean cancelled;

            Timed(long at, long seq, Runnable runnable) {
                this.at = at;
                this.seq = seq;
                this.runnable = runnable;
            }
        }

        long now = 1_000_000L;
        private long seq;
        private boolean draining;
        private final List<Runnable> queue = new ArrayList<>();
        private final List<Timed> timers = new ArrayList<>();

        @Override
        public void post(Runnable runnable) {
            queue.add(runnable);
            drain();
        }

        @Override
        public void io(Runnable runnable) {
            post(runnable);
        }

        @Override
        public Cancelable schedule(long delayMs, Runnable runnable) {
            final Timed timed = new Timed(now + Math.max(0, delayMs), seq++, runnable);
            timers.add(timed);
            return () -> timed.cancelled = true;
        }

        @Override
        public long nowMs() {
            return now;
        }

        private void drain() {
            if (draining) {
                return;
            }
            draining = true;
            try {
                while (!queue.isEmpty()) {
                    queue.remove(0).run();
                }
            } finally {
                draining = false;
            }
        }

        /** Moves time forward, running due timers in order. */
        void advance(long ms) {
            long target = now + ms;
            while (true) {
                Timed next = null;
                for (Timed timed : timers) {
                    if (!timed.cancelled && timed.at <= target && (next == null || timed.at < next.at
                            || (timed.at == next.at && timed.seq < next.seq))) {
                        next = timed;
                    }
                }
                if (next == null) {
                    break;
                }
                timers.remove(next);
                now = Math.max(now, next.at);
                final Timed run = next;
                post(run.runnable);
            }
            now = target;
        }

        int pendingTimers() {
            int count = 0;
            for (Timed timed : timers) {
                if (!timed.cancelled) {
                    count++;
                }
            }
            return count;
        }
    }

    /** Transport that records what was sent and lets the test play the server. */
    static final class FakeTransport implements PhoenixTransport {
        final String url;
        final Listener listener;
        final List<String> sent = new ArrayList<>();
        boolean closed;

        FakeTransport(String url, Listener listener) {
            this.url = url;
            this.listener = listener;
        }

        @Override
        public boolean send(String text) {
            sent.add(text);
            return true;
        }

        @Override
        public void close(int code, String reason) {
            closed = true;
        }

        void serverOpen() {
            listener.onOpen();
        }

        void serverSend(String frame) {
            listener.onMessage(frame);
        }

        void serverClose() {
            listener.onClosed(1000, "max age");
        }

        void serverFail() {
            listener.onFailure(new java.io.IOException("boom"));
        }

        PhoenixFrame lastSent() {
            return PhoenixFrame.decode(sent.get(sent.size() - 1));
        }

        PhoenixFrame sentFrame(String event, String topic) {
            for (int i = sent.size() - 1; i >= 0; i--) {
                PhoenixFrame frame = PhoenixFrame.decode(sent.get(i));
                if (frame != null && frame.event.equals(event) && frame.topic.equals(topic)) {
                    return frame;
                }
            }
            return null;
        }

        /** Server side phx_reply ok for a frame the client sent. */
        void replyOk(PhoenixFrame request) {
            serverSend("[\"" + request.joinRef + "\",\"" + request.ref + "\",\"" + request.topic
                    + "\",\"phx_reply\",{\"status\":\"ok\",\"response\":{}}]");
        }

        void replyError(PhoenixFrame request) {
            serverSend("[\"" + request.joinRef + "\",\"" + request.ref + "\",\"" + request.topic
                    + "\",\"phx_reply\",{\"status\":\"error\",\"response\":{\"reason\":\"nope\"}}]");
        }
    }

    static final class FakeFactory implements PhoenixTransport.Factory {
        final List<FakeTransport> opened = new ArrayList<>();

        @Override
        public PhoenixTransport open(String url, PhoenixTransport.Listener listener) {
            FakeTransport transport = new FakeTransport(url, listener);
            opened.add(transport);
            return transport;
        }

        FakeTransport last() {
            return opened.get(opened.size() - 1);
        }
    }
}
