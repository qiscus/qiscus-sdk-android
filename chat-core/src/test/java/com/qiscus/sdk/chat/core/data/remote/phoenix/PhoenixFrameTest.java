package com.qiscus.sdk.chat.core.data.remote.phoenix;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.Test;

public class PhoenixFrameTest {

    @Test
    public void encodesJoinAsFiveElementArray() {
        JsonObject params = new JsonObject();
        params.addProperty("token", "room-token");
        PhoenixFrame frame = new PhoenixFrame("1", "1", "room:42", PhoenixFrame.EVENT_JOIN, params);

        assertEquals("[\"1\",\"1\",\"room:42\",\"phx_join\",{\"token\":\"room-token\"}]", frame.encode());
    }

    @Test
    public void encodesHeartbeatWithNullJoinRef() {
        PhoenixFrame frame = new PhoenixFrame(null, "7", "phoenix", PhoenixFrame.EVENT_HEARTBEAT, new JsonObject());

        assertEquals("[null,\"7\",\"phoenix\",\"heartbeat\",{}]", frame.encode());
    }

    @Test
    public void decodesEventWithNullRefs() {
        PhoenixFrame frame = PhoenixFrame.decode(
                "[null,null,\"user:me\",\"message\",{\"payload\":\"{\\\"id\\\":1}\",\"ts\":1}]");

        assertNotNull(frame);
        assertNull(frame.joinRef);
        assertNull(frame.ref);
        assertEquals("user:me", frame.topic);
        assertEquals("message", frame.event);
        assertEquals("{\"id\":1}", frame.payload.getAsJsonObject().get("payload").getAsString());
    }

    @Test
    public void decodesReplyAndExposesStatusAndResponse() {
        PhoenixFrame ok = PhoenixFrame.decode(
                "[\"3\",\"3\",\"user:me\",\"phx_reply\",{\"status\":\"ok\",\"response\":{\"a\":1}}]");
        PhoenixFrame error = PhoenixFrame.decode(
                "[\"3\",\"3\",\"user:me\",\"phx_reply\",{\"status\":\"error\",\"response\":{}}]");

        assertEquals("ok", ok.replyStatus());
        assertEquals(1, ok.replyResponse().get("a").getAsInt());
        assertEquals("error", error.replyStatus());
    }

    @Test
    public void replyStatusIsNullForNonReplyFrames() {
        PhoenixFrame frame = PhoenixFrame.decode("[null,null,\"user:me\",\"resync\",{\"jitter_ms\":100}]");

        assertNull(frame.replyStatus());
        assertTrue(frame.replyResponse().entrySet().isEmpty());
    }

    @Test
    public void roundTripKeepsEveryField() {
        JsonObject payload = JsonParser.parseString("{\"status\":1}").getAsJsonObject();
        PhoenixFrame original = new PhoenixFrame("9", "12", "room:5", "typing", payload);

        PhoenixFrame decoded = PhoenixFrame.decode(original.encode());

        assertEquals("9", decoded.joinRef);
        assertEquals("12", decoded.ref);
        assertEquals("room:5", decoded.topic);
        assertEquals("typing", decoded.event);
        assertEquals(payload, decoded.payload);
    }

    @Test
    public void malformedInputDecodesToNull() {
        assertNull(PhoenixFrame.decode(null));
        assertNull(PhoenixFrame.decode(""));
        assertNull(PhoenixFrame.decode("not json"));
        assertNull(PhoenixFrame.decode("{\"topic\":\"x\"}"));
        assertNull(PhoenixFrame.decode("[1,2,3]"));
        assertNull(PhoenixFrame.decode("[null,null,1,\"event\",{}]"));
        assertNull(PhoenixFrame.decode("[null,null,\"topic\",null,{}]"));
    }

    @Test
    public void toStringNeverContainsThePayload() {
        JsonObject payload = new JsonObject();
        payload.addProperty("token", "secret-token");
        PhoenixFrame frame = new PhoenixFrame("1", "1", "room:1", PhoenixFrame.EVENT_JOIN, payload);

        assertFalse(frame.toString().contains("secret-token"));
    }
}
