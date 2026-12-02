package com.qiscus.sdk.chat.core.data.remote.phoenix;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * qismo-realtime gateway client: joins {@code user:me}, joins {@code room:<id>} channels with a
 * room token, and turns gateway events into {@link EventSink} callbacks.
 * <p>
 * Gateway facts this class relies on: the inner {@code payload} string of user:me events is the
 * same JSON MQTT carried; room events are {@code {room_id, user, payload, ts}}; at most 200 rooms
 * per socket; {@code room_left} closes the channel and it must not be rejoined; every (re)join of
 * user:me must be followed by a sync; presence and custom events are not forwarded at all.
 */
public final class PhoenixRealtimeClient implements PhoenixSocket.Listener {
    public static final int MAX_ROOMS = 200;
    /** Consecutive failures before the first successful join after which the owner falls back to MQTT. */
    public static final int MAX_FAILURES_BEFORE_FIRST_JOIN = 3;
    public static final int MAX_ROOM_JOIN_ATTEMPTS = 3;
    public static final long DEFAULT_TRANSPORT_CHANGED_JITTER_MS = 5000L;
    /** The reconnect backoff is reset only after the user channel stayed joined this long. */
    public static final long STABLE_CONNECTION_MS = 30000L;
    /** An explicit joinRoom retries a refused room at most this often (iOS: refusedRoomRetryInterval). */
    public static final long REFUSED_ROOM_RETRY_MS = 30000L;

    public static final String USER_TOPIC = "user:me";
    public static final String ROOM_TOPIC_PREFIX = "room:";

    public interface Api {
        /** Blocking. A NEW one-time token for every call. */
        String fetchSocketToken() throws Exception;

        /** Blocking. */
        String fetchRoomToken(long roomId) throws Exception;
    }

    public interface Log {
        void d(String message);
    }

    public interface EventSink {
        void onNewComment(String payload);

        void onCommentUpdated(String payload);

        void onNotification(String payload);

        /** @param payload "<commentId>:<commentUniqueId>", same as the MQTT payload */
        void onRoomStatus(long roomId, String user, boolean read, String payload);

        void onTyping(long roomId, String user, boolean typing);

        /** @param payload the JSON string MQTT carried on r/&lt;room&gt;/typing */
        void onTypingAI(long roomId, String payload);

        /** user:me joined (first time or re-join): run a sync now. */
        void onUserChannelJoined();

        /** gateway asked for a resync; the jitter wait is already done. */
        void onResync();

        /** gateway says the app's transport changed; the jitter wait is already done. */
        void onTransportChanged(String transport);

        void onConnectionChanged(boolean connected);

        /**
         * Phoenix failed before ever joining, N times in a row: owner falls back to MQTT. Called
         * once, and only when the client was built with {@code allowGiveUp}.
         */
        void onGiveUp(String reason);

        /** The server removed the user from the room (room_left / phx_close): forget the room. */
        void onRoomLeft(long roomId);
    }

    private final Api api;
    private final EventSink sink;
    private final PhoenixScheduler scheduler;
    private final Random random;
    private final PhoenixBackoff backoff;
    private final Log log;
    private final PhoenixSocket socket;
    private final TypingThrottle typingThrottle = new TypingThrottle();

    private final Object roomLock = new Object();
    private final Set<Long> wantedRooms = new LinkedHashSet<>();

    // loop thread only
    private final Map<Long, Integer> roomAttempts = new HashMap<>();
    // wanted rooms whose last join was refused, with the refusal time; joined again on the next
    // reconnect, or by joinRoom after REFUSED_ROOM_RETRY_MS
    private final Map<Long, Long> refusedAt = new HashMap<>();
    private final Map<Long, Boolean> pendingTyping = new HashMap<>();
    private PhoenixScheduler.Cancelable typingFlushTimer;
    private PhoenixScheduler.Cancelable stableTimer;
    private final boolean allowGiveUp;
    private boolean started;
    private boolean everJoined;
    private boolean userJoined;
    private boolean gaveUp;
    private int failures;

    private volatile boolean connected;
    // bumped whenever the socket goes down or is stopped: room token fetches of an older
    // connection are dropped instead of queueing in front of the new connection's work
    private volatile int session;

    /**
     * @param allowGiveUp true when there is a transport to fall back to (MQTT in "both" mode).
     *                    In "phoenix" mode the server disables the MQTT broker for the app, so the
     *                    client never gives up and keeps reconnecting with backoff instead.
     */
    public PhoenixRealtimeClient(String realtimeUrl, Api api, EventSink sink, PhoenixTransport.Factory transportFactory,
                                 PhoenixScheduler scheduler, Random random, Log log, boolean allowGiveUp) {
        this.allowGiveUp = allowGiveUp;
        this.api = api;
        this.sink = sink;
        this.scheduler = scheduler;
        this.random = random;
        this.backoff = new PhoenixBackoff(random);
        this.log = log;
        this.socket = new PhoenixSocket(realtimeUrl, api::fetchSocketToken, transportFactory, scheduler, random, this);
    }

    /** socket open AND user:me joined */
    public boolean isConnected() {
        return connected;
    }

    public void connect() {
        scheduler.post(() -> {
            // callers invoke this on every sync cycle while disconnected: only a real (re)start of
            // the session resets the failure accounting
            if (!started) {
                started = true;
                gaveUp = false;
                failures = 0;
                everJoined = false;
            }
            if (!gaveUp) {
                socket.connect();
            }
        });
    }

    /** Closes the socket and stops reconnecting. Wanted rooms are kept for the next connect(). */
    public void disconnect() {
        scheduler.post(() -> {
            started = false;
            session++;
            socket.disconnect();
            userJoined = false;
            roomAttempts.clear();
            pendingTyping.clear();
            cancelTimer(typingFlushTimer);
            typingFlushTimer = null;
            cancelTimer(stableTimer);
            stableTimer = null;
            setConnected(false, false);
        });
    }

    /** @return false when the 200 room cap is reached (the room is then not joined) */
    public boolean joinRoom(long roomId) {
        synchronized (roomLock) {
            if (!wantedRooms.contains(roomId) && wantedRooms.size() >= MAX_ROOMS) {
                log("room cap reached (" + MAX_ROOMS + "), not joining room " + roomId);
                return false;
            }
            wantedRooms.add(roomId);
        }
        scheduler.post(() -> {
            Long refused = refusedAt.get(roomId);
            if (refused != null) {
                if (scheduler.nowMs() - refused < REFUSED_ROOM_RETRY_MS) {
                    return; // an app re-subscribing often must not cost a token + join each time
                }
                refusedAt.remove(roomId);
            }
            roomAttempts.put(roomId, 0);
            requestRoomJoin(roomId);
        });
        return true;
    }

    public void leaveRoom(long roomId) {
        synchronized (roomLock) {
            wantedRooms.remove(roomId);
        }
        scheduler.post(() -> {
            roomAttempts.remove(roomId);
            refusedAt.remove(roomId);
            pendingTyping.remove(roomId); // a throttled typing for a left room must not go out
            socket.leave(roomTopic(roomId));
        });
    }

    /** Forgets every wanted room (logout). */
    public void clearRooms() {
        List<Long> rooms;
        synchronized (roomLock) {
            rooms = new ArrayList<>(wantedRooms);
            wantedRooms.clear();
        }
        scheduler.post(() -> {
            roomAttempts.clear();
            refusedAt.clear();
            pendingTyping.clear();
            for (Long roomId : rooms) {
                socket.leave(roomTopic(roomId));
            }
        });
    }

    public Set<Long> wantedRooms() {
        synchronized (roomLock) {
            return new LinkedHashSet<>(wantedRooms);
        }
    }

    /**
     * Publishes typing on the room channel, throttled to 1/s with burst 3. A denied event is kept
     * (latest state per room wins) and sent as soon as a token is available, so a "stop typing"
     * is never lost.
     */
    public void publishTyping(long roomId, boolean typing) {
        scheduler.post(() -> {
            long now = scheduler.nowMs();
            if (pendingTyping.isEmpty() && typingThrottle.tryAcquire(now)) {
                sendTyping(roomId, typing);
                return;
            }
            pendingTyping.put(roomId, typing);
            scheduleTypingFlush();
        });
    }

    // ---------------------------------------------------------------- PhoenixSocket.Listener

    @Override
    public void onSocketOpen() {
        userJoined = false;
        socket.join(USER_TOPIC, new JsonObject(), new PhoenixSocket.ChannelHandler() {
            @Override
            public void onJoinReply(String status, JsonObject response) {
                onUserJoinReply(status);
            }

            @Override
            public void onEvent(String event, JsonElement payload) {
                onUserEvent(event, payload);
            }

            @Override
            public void onChannelClosed(boolean error) {
                log("user channel closed, error=" + error);
                userJoined = false;
                setConnected(false, true);
                socket.restart("user channel closed");
            }
        });
    }

    @Override
    public void onSocketDown(boolean wasOpen, String reason) {
        boolean hadJoined = userJoined;
        userJoined = false;
        session++;
        cancelTimer(stableTimer);
        stableTimer = null;
        roomAttempts.clear();
        setConnected(false, true);
        log("socket down: " + reason);
        if (!hadJoined) {
            countFailure("socket " + reason);
        }
    }

    @Override
    public void onTokenFailure(Throwable t) {
        log("socket token failed: " + t.getClass().getSimpleName());
        countFailure("token " + t.getClass().getSimpleName());
    }

    // ---------------------------------------------------------------- user:me

    private void onUserJoinReply(String status) {
        if (!"ok".equals(status)) {
            // the restart goes through onSocketDown, which does the failure accounting
            log("user channel join " + status);
            socket.restart("user join " + status);
            return;
        }
        userJoined = true;
        everJoined = true;
        failures = 0;
        // reset the reconnect backoff only once the connection proved stable: a server that
        // accepts the join and drops the socket right away must not cause a reconnect (token
        // fetch + /sync) every second
        cancelTimer(stableTimer);
        stableTimer = scheduler.schedule(STABLE_CONNECTION_MS, () -> {
            stableTimer = null;
            if (userJoined) {
                socket.resetBackoff();
            }
        });
        setConnected(true, true);
        sink.onUserChannelJoined();
        // a new connection: every wanted room is joined again, refused ones included
        refusedAt.clear();
        for (Long roomId : wantedRooms()) {
            roomAttempts.put(roomId, 0);
            requestRoomJoin(roomId);
        }
    }

    private void onUserEvent(String event, JsonElement payload) {
        switch (event) {
            case "message":
                String message = innerPayload(payload);
                if (message != null) {
                    sink.onNewComment(message);
                }
                break;
            case "message_updated":
                String updated = innerPayload(payload);
                if (updated != null) {
                    sink.onCommentUpdated(updated);
                }
                break;
            case "notification":
                String notification = innerPayload(payload);
                if (notification != null) {
                    sink.onNotification(notification);
                }
                break;
            case "resync": {
                // {"payload": "{\"reason\":..,\"jitter_ms\":10000}", "ts"} (qismo-realtime feed.ex,
                // sdk-api pubsub.Resync): wait a random 0..jitter_ms, then sync
                JsonObject inner = innerObject(payload);
                scheduler.schedule(randomDelay(jitterMs(inner, 0L)), sink::onResync);
                break;
            }
            case "transport_changed": {
                // {"payload": "{\"transport\":..,\"previous\":..,\"realtime_url\":..}", "ts"}
                // (sdk-api realtimeAnnounceTransport): no jitter in the event, so use our own window
                JsonObject inner = innerObject(payload);
                final String transport = stringField(inner, "transport");
                scheduler.schedule(randomDelay(jitterMs(inner, DEFAULT_TRANSPORT_CHANGED_JITTER_MS)),
                        () -> sink.onTransportChanged(transport));
                break;
            }
            default:
                break; // unknown events are ignored
        }
    }

    // ---------------------------------------------------------------- rooms

    private void requestRoomJoin(final long roomId) {
        if (!userJoined || !socket.isOpen() || !wantedRooms().contains(roomId)) {
            return;
        }
        final int requestSession = session;
        scheduler.io(() -> {
            if (requestSession != session) {
                return; // the connection this join was for is gone
            }
            String token;
            try {
                token = api.fetchRoomToken(roomId);
                if (token == null || token.isEmpty()) {
                    throw new IllegalStateException("empty room token");
                }
            } catch (Throwable t) {
                final String name = t.getClass().getSimpleName();
                scheduler.post(() -> onRoomTokenFailed(roomId, name));
                return;
            }
            final String roomToken = token;
            scheduler.post(() -> doRoomJoin(roomId, roomToken));
        });
    }

    private void doRoomJoin(final long roomId, String roomToken) {
        if (!userJoined || !socket.isOpen() || !wantedRooms().contains(roomId)) {
            return;
        }
        JsonObject params = new JsonObject();
        params.addProperty("token", roomToken);
        socket.join(roomTopic(roomId), params, new PhoenixSocket.ChannelHandler() {
            @Override
            public void onJoinReply(String status, JsonObject response) {
                if ("ok".equals(status)) {
                    roomAttempts.put(roomId, 0);
                    refusedAt.remove(roomId);
                    return;
                }
                socket.forget(roomTopic(roomId));
                if ("timeout".equals(status)) {
                    // no answer is not a refusal: retry a few times with backoff
                    log("room " + roomId + " join timed out");
                    scheduleRoomRejoin(roomId);
                    return;
                }
                // refused ("unauthorized"): not a member, revoked, over the 200 room cap, or a
                // transient refusal (the gateway fails closed when it cannot read Redis,
                // qismo-realtime sessions.ex / room_channel.ex). Never loop, but keep the room
                // wanted: the next reconnect joins it again, and so does an explicit joinRoom
                // after REFUSED_ROOM_RETRY_MS (same as iOS)
                log("room " + roomId + " join refused");
                if (wantedRooms().contains(roomId)) {
                    refusedAt.put(roomId, scheduler.nowMs());
                }
            }

            @Override
            public void onEvent(String event, JsonElement payload) {
                onRoomEvent(roomId, event, payload);
            }

            @Override
            public void onChannelClosed(boolean error) {
                if (error) {
                    scheduleRoomRejoin(roomId);
                } else {
                    // closed on purpose by the server (room_left): must not rejoin
                    forgetLeftRoom(roomId);
                }
            }
        });
    }

    private void forgetLeftRoom(long roomId) {
        boolean wasWanted;
        synchronized (roomLock) {
            wasWanted = wantedRooms.remove(roomId);
        }
        roomAttempts.remove(roomId);
        refusedAt.remove(roomId);
        pendingTyping.remove(roomId);
        if (wasWanted) {
            sink.onRoomLeft(roomId);
        }
    }

    private void onRoomTokenFailed(long roomId, String reason) {
        log("room token failed for " + roomId + ": " + reason);
        scheduleRoomRejoin(roomId);
    }

    private void scheduleRoomRejoin(final long roomId) {
        int attempt = roomAttempts.containsKey(roomId) ? roomAttempts.get(roomId) : 0;
        if (attempt >= MAX_ROOM_JOIN_ATTEMPTS) {
            log("giving up rejoining room " + roomId);
            return;
        }
        roomAttempts.put(roomId, attempt + 1);
        scheduler.schedule(backoff.delayMs(attempt), () -> requestRoomJoin(roomId));
    }

    private void onRoomEvent(long topicRoomId, String event, JsonElement payload) {
        long roomId = longField(payload, topicRoomId, "room_id");
        String user = stringField(payload, "user");
        switch (event) {
            case "delivered":
            case "read":
                String status = statusPayload(payload);
                if (status != null) {
                    sink.onRoomStatus(roomId, user, "read".equals(event), status);
                }
                break;
            case "typing":
                sink.onTyping(roomId, user, isTypingOn(innerElement(payload)));
                break;
            case "room_typing":
                String ai = innerPayload(payload);
                if (ai != null) {
                    sink.onTypingAI(roomId, ai);
                }
                break;
            case "room_left":
                // {"room_id": id}, then the server stops the channel (room_channel.ex:84-88)
                log("room_left " + topicRoomId);
                socket.forget(roomTopic(topicRoomId));
                forgetLeftRoom(topicRoomId);
                break;
            default:
                break;
        }
    }

    // ---------------------------------------------------------------- typing

    private void sendTyping(long roomId, boolean typing) {
        JsonObject payload = new JsonObject();
        payload.addProperty("status", typing ? 1 : 0);
        socket.push(roomTopic(roomId), "typing", payload);
    }

    private void scheduleTypingFlush() {
        if (typingFlushTimer != null) {
            return;
        }
        long wait = Math.max(50L, typingThrottle.msUntilToken(scheduler.nowMs()));
        typingFlushTimer = scheduler.schedule(wait, () -> {
            typingFlushTimer = null;
            flushTyping();
        });
    }

    private void flushTyping() {
        List<Long> rooms = new ArrayList<>(pendingTyping.keySet());
        for (Long roomId : rooms) {
            if (!typingThrottle.tryAcquire(scheduler.nowMs())) {
                break;
            }
            Boolean typing = pendingTyping.remove(roomId);
            if (typing != null) {
                sendTyping(roomId, typing);
            }
        }
        if (!pendingTyping.isEmpty()) {
            scheduleTypingFlush();
        }
    }

    // ---------------------------------------------------------------- helpers

    private void countFailure(String reason) {
        if (!allowGiveUp || everJoined || gaveUp) {
            return;
        }
        failures++;
        if (failures >= MAX_FAILURES_BEFORE_FIRST_JOIN) {
            gaveUp = true;
            socket.disconnect();
            sink.onGiveUp(reason);
        }
    }

    private void setConnected(boolean value, boolean notify) {
        boolean changed = connected != value;
        connected = value;
        if (changed && notify) {
            sink.onConnectionChanged(value);
        }
    }

    private long randomDelay(long jitterMs) {
        if (jitterMs <= 0) {
            return 0L;
        }
        return (long) (random.nextDouble() * (jitterMs + 1));
    }

    private static long jitterMs(JsonElement payload, long fallback) {
        if (payload != null && payload.isJsonObject()) {
            JsonElement jitter = payload.getAsJsonObject().get("jitter_ms");
            if (jitter != null && jitter.isJsonPrimitive()) {
                try {
                    return Math.max(0L, jitter.getAsLong());
                } catch (NumberFormatException ignored) {
                    // fall through
                }
            }
        }
        return fallback;
    }

    private static String roomTopic(long roomId) {
        return ROOM_TOPIC_PREFIX + roomId;
    }

    private void log(String message) {
        if (log != null) {
            log.d(message);
        }
    }

    private static void cancelTimer(PhoenixScheduler.Cancelable cancelable) {
        if (cancelable != null) {
            cancelable.cancel();
        }
    }

    // payload parsing: tolerant, the inner "payload" may be a string, number, bool or object

    /** The inner "payload" of a gateway event as the string MQTT would have carried. */
    static String innerPayload(JsonElement payload) {
        JsonElement inner = innerElement(payload);
        if (inner == null || inner.isJsonNull()) {
            return null;
        }
        if (inner.isJsonPrimitive()) {
            return inner.getAsString();
        }
        return inner.toString();
    }

    /**
     * Control events (resync, transport_changed) carry their data as a JSON STRING in "payload".
     * @return that string parsed as an object (an object payload is accepted too), never null
     */
    static JsonObject innerObject(JsonElement payload) {
        JsonElement inner = innerElement(payload);
        if (inner != null && inner.isJsonObject()) {
            return inner.getAsJsonObject();
        }
        if (inner != null && inner.isJsonPrimitive() && inner.getAsJsonPrimitive().isString()) {
            try {
                JsonElement parsed = JsonParser.parseString(inner.getAsString());
                if (parsed.isJsonObject()) {
                    return parsed.getAsJsonObject();
                }
            } catch (RuntimeException ignored) {
                // not JSON: treat as empty
            }
        }
        return new JsonObject();
    }

    private static JsonElement innerElement(JsonElement payload) {
        if (payload == null || !payload.isJsonObject()) {
            return null;
        }
        return payload.getAsJsonObject().get("payload");
    }

    /** "<commentId>:<commentUniqueId>" for delivered/read, from the MQTT style string or an object. */
    static String statusPayload(JsonElement payload) {
        JsonElement inner = innerElement(payload);
        if (inner == null || inner.isJsonNull()) {
            return null;
        }
        if (inner.isJsonObject()) {
            JsonObject object = inner.getAsJsonObject();
            String id = firstString(object, "comment_id", "id");
            String unique = firstString(object, "comment_unique_id", "unique_id");
            if (id == null || unique == null) {
                return null;
            }
            return id + ":" + unique;
        }
        String text = inner.getAsString();
        return text.contains(":") ? text : null;
    }

    static boolean isTypingOn(JsonElement inner) {
        if (inner == null || inner.isJsonNull()) {
            return false;
        }
        if (inner.isJsonObject()) {
            return isTypingOn(inner.getAsJsonObject().get("status"));
        }
        if (inner.isJsonPrimitive()) {
            JsonPrimitive primitive = inner.getAsJsonPrimitive();
            if (primitive.isBoolean()) {
                return primitive.getAsBoolean();
            }
            String text = primitive.getAsString();
            return "1".equals(text) || "true".equalsIgnoreCase(text);
        }
        return false;
    }

    private static String stringField(JsonElement payload, String... names) {
        if (payload == null || !payload.isJsonObject()) {
            return null;
        }
        return firstString(payload.getAsJsonObject(), names);
    }

    private static String firstString(JsonObject object, String... names) {
        for (String name : names) {
            JsonElement element = object.get(name);
            if (element != null && element.isJsonPrimitive()) {
                return element.getAsString();
            }
        }
        return null;
    }

    private static long longField(JsonElement payload, long fallback, String name) {
        if (payload != null && payload.isJsonObject()) {
            JsonElement element = payload.getAsJsonObject().get(name);
            if (element != null && element.isJsonPrimitive()) {
                try {
                    return element.getAsLong();
                } catch (NumberFormatException ignored) {
                    // fall back to the topic id
                }
            }
        }
        return fallback;
    }
}
