package com.qiscus.sdk.chat.core.data.remote.phoenix;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * One Phoenix Channels frame, serializer v2.0.0: {@code [join_ref, ref, topic, event, payload]}.
 * <p>
 * Pure Gson, no Android classes, so it can be unit tested on the JVM.
 */
public final class PhoenixFrame {
    public static final String EVENT_JOIN = "phx_join";
    public static final String EVENT_LEAVE = "phx_leave";
    public static final String EVENT_REPLY = "phx_reply";
    public static final String EVENT_CLOSE = "phx_close";
    public static final String EVENT_ERROR = "phx_error";
    public static final String EVENT_HEARTBEAT = "heartbeat";
    public static final String TOPIC_PHOENIX = "phoenix";

    public final String joinRef;
    public final String ref;
    public final String topic;
    public final String event;
    public final JsonElement payload;

    public PhoenixFrame(String joinRef, String ref, String topic, String event, JsonElement payload) {
        this.joinRef = joinRef;
        this.ref = ref;
        this.topic = topic;
        this.event = event;
        this.payload = payload == null ? new JsonObject() : payload;
    }

    public String encode() {
        JsonArray array = new JsonArray();
        array.add(joinRef == null ? JsonNull.INSTANCE : new com.google.gson.JsonPrimitive(joinRef));
        array.add(ref == null ? JsonNull.INSTANCE : new com.google.gson.JsonPrimitive(ref));
        array.add(topic);
        array.add(event);
        array.add(payload);
        return array.toString();
    }

    /**
     * @return the decoded frame, or null when the text is not a valid v2 frame
     */
    public static PhoenixFrame decode(String text) {
        if (text == null) {
            return null;
        }
        try {
            JsonElement root = JsonParser.parseString(text);
            if (!root.isJsonArray()) {
                return null;
            }
            JsonArray array = root.getAsJsonArray();
            if (array.size() != 5) {
                return null;
            }
            JsonElement topic = array.get(2);
            JsonElement event = array.get(3);
            if (!isString(topic) || !isString(event)) {
                return null;
            }
            return new PhoenixFrame(
                    stringOrNull(array.get(0)),
                    stringOrNull(array.get(1)),
                    topic.getAsString(),
                    event.getAsString(),
                    array.get(4));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean isString(JsonElement element) {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString();
    }

    private static String stringOrNull(JsonElement element) {
        if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
            return null;
        }
        return element.getAsString();
    }

    /**
     * @return "ok"/"error" for a phx_reply frame, else null
     */
    public String replyStatus() {
        if (!EVENT_REPLY.equals(event) || !payload.isJsonObject()) {
            return null;
        }
        JsonElement status = payload.getAsJsonObject().get("status");
        return isString(status) ? status.getAsString() : null;
    }

    /**
     * @return the "response" object of a phx_reply frame (never null)
     */
    public JsonObject replyResponse() {
        if (payload.isJsonObject()) {
            JsonElement response = payload.getAsJsonObject().get("response");
            if (response != null && response.isJsonObject()) {
                return response.getAsJsonObject();
            }
        }
        return new JsonObject();
    }

    @Override
    public String toString() {
        // payload is deliberately left out: it can carry tokens and message bodies
        return "PhoenixFrame{topic=" + topic + ", event=" + event + ", ref=" + ref + "}";
    }
}
