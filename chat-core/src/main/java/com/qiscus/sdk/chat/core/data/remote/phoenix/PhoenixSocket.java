package com.qiscus.sdk.chat.core.data.remote.phoenix;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/**
 * Phoenix Channels v2 socket (vsn=2.0.0) over a {@link PhoenixTransport}.
 * <p>
 * Responsibilities: connect with a fresh one-time token for every attempt, protocol heartbeat,
 * refs, join/leave/push, reply timeouts, and reconnect with exponential backoff + jitter.
 * Channel semantics (what to join, event mapping) live in {@link PhoenixRealtimeClient}.
 * <p>
 * All state is touched on the scheduler loop thread; public methods only post to it.
 */
public final class PhoenixSocket {
    public static final long HEARTBEAT_MS = 30000L;
    public static final long JOIN_TIMEOUT_MS = 10000L;
    /** An open() that never reports open/failure must not leave the socket stuck in CONNECTING. */
    public static final long CONNECT_TIMEOUT_MS = 20000L;
    public static final String VSN = "2.0.0";
    private static final String DEFAULT_PATH = "/socket/websocket";

    public interface TokenProvider {
        /** Blocking: fetches a NEW one-time socket token. Runs on the io thread. */
        String fetchSocketToken() throws Exception;
    }

    public interface Listener {
        /** Transport is open: the owner must (re)join its channels. */
        void onSocketOpen();

        /**
         * Transport closed or failed (including the server side max age close). Not called for a
         * token failure. The socket schedules a reconnect right after this returns unless the
         * owner called {@link #disconnect()} from inside.
         */
        void onSocketDown(boolean wasOpen, String reason);

        /** The one-time token could not be fetched. Reconnect is scheduled like for onSocketDown. */
        void onTokenFailure(Throwable t);
    }

    public interface ChannelHandler {
        /** @param status "ok", "error" or "timeout" */
        void onJoinReply(String status, JsonObject response);

        /** Server pushed event (everything except phx_reply / phx_close / phx_error). */
        void onEvent(String event, JsonElement payload);

        /** @param error true for phx_error (channel crashed), false for phx_close (closed on purpose) */
        void onChannelClosed(boolean error);
    }

    private enum State {IDLE, CONNECTING, OPEN, WAITING}

    private static final class Channel {
        final String topic;
        final String joinRef;
        final ChannelHandler handler;
        boolean joined;
        PhoenixScheduler.Cancelable joinTimer;

        Channel(String topic, String joinRef, ChannelHandler handler) {
            this.topic = topic;
            this.joinRef = joinRef;
            this.handler = handler;
        }
    }

    private final String baseUrl;
    private final TokenProvider tokenProvider;
    private final PhoenixTransport.Factory transportFactory;
    private final PhoenixScheduler scheduler;
    private final PhoenixBackoff backoff;
    private final Listener listener;

    // loop thread only
    private State state = State.IDLE;
    private int generation;
    private int attempt;
    private long refCounter;
    private PhoenixTransport transport;
    private PhoenixScheduler.Cancelable heartbeatTimer;
    private PhoenixScheduler.Cancelable reconnectTimer;
    private PhoenixScheduler.Cancelable connectTimer;
    private String pendingHeartbeatRef;
    private final Map<String, Channel> channels = new HashMap<>();

    private volatile boolean open;

    public PhoenixSocket(String baseUrl, TokenProvider tokenProvider, PhoenixTransport.Factory transportFactory,
                         PhoenixScheduler scheduler, Random random, Listener listener) {
        this.baseUrl = baseUrl;
        this.tokenProvider = tokenProvider;
        this.transportFactory = transportFactory;
        this.scheduler = scheduler;
        this.backoff = new PhoenixBackoff(random);
        this.listener = listener;
    }

    /**
     * Builds {@code <base>/socket/websocket?token=<token>&vsn=2.0.0}. A base url that already has
     * a path is used as is; query parameters already on the base are kept.
     */
    public static String buildUrl(String base, String token) {
        String path = base;
        String query = "";
        int q = base.indexOf('?');
        if (q >= 0) {
            path = base.substring(0, q);
            query = base.substring(q + 1);
        }
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        int schemeEnd = path.indexOf("://");
        String afterScheme = schemeEnd >= 0 ? path.substring(schemeEnd + 3) : path;
        if (afterScheme.indexOf('/') < 0) {
            // sdk-api's default realtime_url is a bare wss://host
            path = path + DEFAULT_PATH;
        } else if (path.endsWith("/socket")) {
            // Phoenix JS endpoint style (wss://host/socket): the websocket transport is below it
            path = path + "/websocket";
        }
        StringBuilder url = new StringBuilder(path).append('?');
        if (!query.isEmpty()) {
            url.append(query).append('&');
        }
        url.append("token=").append(encode(token)).append("&vsn=").append(VSN);
        return url.toString();
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    public boolean isOpen() {
        return open;
    }

    /** Idempotent: starts connecting if not already connecting, open or waiting to retry. */
    public void connect() {
        scheduler.post(() -> {
            if (state != State.IDLE) {
                return;
            }
            attempt = 0;
            startAttempt();
        });
    }

    /** Stops the socket and any pending reconnect. No listener callbacks follow. */
    public void disconnect() {
        scheduler.post(this::stopNow);
    }

    /** Drops the current transport (if any) and reconnects through the normal backoff path. */
    public void restart(String reason) {
        scheduler.post(() -> {
            if (state == State.OPEN && transport != null) {
                handleDown(true, reason);
            }
        });
    }

    public void resetBackoff() {
        scheduler.post(() -> attempt = 0);
    }

    /** Sends phx_join; only valid while open. Replaces a previous channel for the topic. */
    public void join(String topic, JsonObject params, ChannelHandler handler) {
        scheduler.post(() -> joinNow(topic, params, handler));
    }

    public void leave(String topic) {
        scheduler.post(() -> {
            Channel channel = channels.remove(topic);
            if (channel == null) {
                return;
            }
            cancel(channel.joinTimer);
            if (state == State.OPEN) {
                send(new PhoenixFrame(channel.joinRef, nextRef(), topic, PhoenixFrame.EVENT_LEAVE, new JsonObject()));
            }
        });
    }

    /** Forgets the channel locally without sending phx_leave (server already closed it). */
    public void forget(String topic) {
        scheduler.post(() -> {
            Channel channel = channels.remove(topic);
            if (channel != null) {
                cancel(channel.joinTimer);
            }
        });
    }

    /** Pushes an event on a joined channel; dropped when the channel is not joined. */
    public void push(String topic, String event, JsonObject payload) {
        scheduler.post(() -> {
            Channel channel = channels.get(topic);
            if (state != State.OPEN || channel == null || !channel.joined) {
                return;
            }
            send(new PhoenixFrame(channel.joinRef, nextRef(), topic, event, payload));
        });
    }

    // ---------------------------------------------------------------- loop thread internals

    private void startAttempt() {
        state = State.CONNECTING;
        final int gen = ++generation;
        scheduler.io(() -> {
            String token;
            try {
                token = tokenProvider.fetchSocketToken();
                if (token == null || token.isEmpty()) {
                    throw new IllegalStateException("empty socket token");
                }
            } catch (Throwable t) {
                final Throwable failure = t;
                scheduler.post(() -> onTokenFailed(gen, failure));
                return;
            }
            final String url = buildUrl(baseUrl, token);
            scheduler.post(() -> openTransport(gen, url));
        });
    }

    private void onTokenFailed(int gen, Throwable t) {
        if (gen != generation || state != State.CONNECTING) {
            return;
        }
        state = State.WAITING;
        notifyListener(() -> listener.onTokenFailure(t));
        if (state == State.WAITING) {
            scheduleReconnect();
        }
    }

    private void openTransport(int gen, String url) {
        if (gen != generation || state != State.CONNECTING) {
            return;
        }
        try {
            transport = transportFactory.open(url, new PhoenixTransport.Listener() {
            @Override
            public void onOpen() {
                scheduler.post(() -> onTransportOpen(gen));
            }

            @Override
            public void onMessage(String text) {
                scheduler.post(() -> onTransportMessage(gen, text));
            }

            @Override
            public void onClosed(int code, String reason) {
                scheduler.post(() -> onTransportDown(gen, "closed " + code));
            }

            @Override
            public void onFailure(Throwable t) {
                // message only: the url (with the token) must never be logged
                scheduler.post(() -> onTransportDown(gen, "failure " + t.getClass().getSimpleName()));
            }
            });
        } catch (RuntimeException e) {
            // e.g. a url OkHttp refuses: count it like any other failed attempt, never get stuck
            handleDown(false, "open failed " + e.getClass().getSimpleName());
            return;
        }
        cancel(connectTimer);
        connectTimer = scheduler.schedule(CONNECT_TIMEOUT_MS, () -> {
            if (gen == generation && state == State.CONNECTING) {
                handleDown(false, "connect timeout");
            }
        });
    }

    private void onTransportOpen(int gen) {
        if (gen != generation || state != State.CONNECTING) {
            return;
        }
        cancel(connectTimer);
        connectTimer = null;
        state = State.OPEN;
        open = true;
        pendingHeartbeatRef = null;
        scheduleHeartbeat();
        notifyListener(listener::onSocketOpen);
    }

    private void onTransportDown(int gen, String reason) {
        if (gen != generation || (state != State.CONNECTING && state != State.OPEN)) {
            return;
        }
        handleDown(state == State.OPEN, reason);
    }

    private void handleDown(boolean wasOpen, String reason) {
        generation++; // ignore everything the old transport may still deliver
        PhoenixTransport old = transport;
        transport = null;
        open = false;
        cancel(heartbeatTimer);
        heartbeatTimer = null;
        cancel(connectTimer);
        connectTimer = null;
        pendingHeartbeatRef = null;
        for (Channel channel : channels.values()) {
            cancel(channel.joinTimer);
        }
        channels.clear();
        state = State.WAITING;
        if (old != null) {
            try {
                old.close(1000, "client");
            } catch (RuntimeException ignored) {
                // already dead
            }
        }
        notifyListener(() -> listener.onSocketDown(wasOpen, reason));
        if (state == State.WAITING) {
            scheduleReconnect();
        }
    }

    private void scheduleReconnect() {
        long delay = backoff.delayMs(attempt);
        attempt++;
        cancel(reconnectTimer);
        reconnectTimer = scheduler.schedule(delay, () -> {
            if (state == State.WAITING) {
                startAttempt();
            }
        });
    }

    private void stopNow() {
        generation++;
        PhoenixTransport old = transport;
        transport = null;
        open = false;
        state = State.IDLE;
        attempt = 0;
        cancel(heartbeatTimer);
        heartbeatTimer = null;
        cancel(reconnectTimer);
        reconnectTimer = null;
        cancel(connectTimer);
        connectTimer = null;
        pendingHeartbeatRef = null;
        for (Channel channel : channels.values()) {
            cancel(channel.joinTimer);
        }
        channels.clear();
        if (old != null) {
            try {
                old.close(1000, "client disconnect");
            } catch (RuntimeException ignored) {
                // already dead
            }
        }
    }

    private void scheduleHeartbeat() {
        cancel(heartbeatTimer);
        final int gen = generation;
        heartbeatTimer = scheduler.schedule(HEARTBEAT_MS, () -> {
            if (gen != generation || state != State.OPEN) {
                return;
            }
            if (pendingHeartbeatRef != null) {
                // previous heartbeat never got its reply: the connection is dead
                handleDown(true, "heartbeat timeout");
                return;
            }
            String ref = nextRef();
            pendingHeartbeatRef = ref;
            send(new PhoenixFrame(null, ref, PhoenixFrame.TOPIC_PHOENIX, PhoenixFrame.EVENT_HEARTBEAT,
                    new JsonObject()));
            scheduleHeartbeat();
        });
    }

    private void joinNow(String topic, JsonObject params, ChannelHandler handler) {
        if (state != State.OPEN) {
            return;
        }
        Channel previous = channels.remove(topic);
        if (previous != null) {
            cancel(previous.joinTimer);
        }
        String ref = nextRef();
        final Channel channel = new Channel(topic, ref, handler);
        channels.put(topic, channel);
        channel.joinTimer = scheduler.schedule(JOIN_TIMEOUT_MS, () -> {
            if (channels.get(topic) == channel && !channel.joined) {
                handler.onJoinReply("timeout", new JsonObject());
            }
        });
        send(new PhoenixFrame(ref, ref, topic, PhoenixFrame.EVENT_JOIN, params == null ? new JsonObject() : params));
    }

    private void onTransportMessage(int gen, String text) {
        if (gen != generation || state != State.OPEN) {
            return;
        }
        PhoenixFrame frame = PhoenixFrame.decode(text);
        if (frame == null) {
            return;
        }
        if (PhoenixFrame.TOPIC_PHOENIX.equals(frame.topic)) {
            if (PhoenixFrame.EVENT_REPLY.equals(frame.event) && frame.ref != null
                    && frame.ref.equals(pendingHeartbeatRef)) {
                pendingHeartbeatRef = null;
            }
            return;
        }
        Channel channel = channels.get(frame.topic);
        if (channel == null) {
            return;
        }
        if (PhoenixFrame.EVENT_REPLY.equals(frame.event)) {
            if (frame.ref != null && frame.ref.equals(channel.joinRef)) {
                cancel(channel.joinTimer);
                String status = frame.replyStatus();
                channel.joined = "ok".equals(status);
                channel.handler.onJoinReply(status == null ? "error" : status, frame.replyResponse());
            }
            return;
        }
        if (frame.joinRef != null && !frame.joinRef.equals(channel.joinRef)) {
            return; // event of a previous incarnation of this channel
        }
        if (PhoenixFrame.EVENT_CLOSE.equals(frame.event)) {
            channels.remove(frame.topic);
            cancel(channel.joinTimer);
            channel.handler.onChannelClosed(false);
        } else if (PhoenixFrame.EVENT_ERROR.equals(frame.event)) {
            channels.remove(frame.topic);
            cancel(channel.joinTimer);
            channel.handler.onChannelClosed(true);
        } else {
            channel.handler.onEvent(frame.event, frame.payload);
        }
    }

    /**
     * A listener that throws must never leave the socket stuck (e.g. in WAITING without a
     * scheduled reconnect): the exception is reported and the state machine carries on.
     */
    private static void notifyListener(Runnable call) {
        try {
            call.run();
        } catch (Throwable t) {
            ExecutorPhoenixScheduler.report("listener", t);
        }
    }

    private void send(PhoenixFrame frame) {
        PhoenixTransport current = transport;
        if (current != null) {
            current.send(frame.encode());
        }
    }

    private String nextRef() {
        return Long.toString(++refCounter);
    }

    private static void cancel(PhoenixScheduler.Cancelable cancelable) {
        if (cancelable != null) {
            cancelable.cancel();
        }
    }
}
