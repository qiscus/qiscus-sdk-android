package com.qiscus.sdk.chat.core.data.remote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.qiscus.sdk.chat.core.data.model.QiscusAppConfig;

import org.junit.Test;

public class QiscusApiParserRealtimeConfigTest {

    private static QiscusAppConfig parse(String resultsJson) {
        JsonElement root = JsonParser.parseString("{\"results\":" + resultsJson + "}");
        return QiscusApiParser.parseQiscusAppConfig(root);
    }

    @Test
    public void missingFieldsDefaultToMqttAndNoUrl() {
        QiscusAppConfig config = parse("{\"base_url\":\"https://api.example.com\"}");

        assertEquals("mqtt", config.getRealtimeTransport());
        assertEquals("", config.getRealtimeUrl());
    }

    @Test
    public void phoenixAndBothArePassedThroughNormalized() {
        assertEquals("phoenix", parse("{\"realtime_transport\":\"phoenix\"," +
                "\"realtime_url\":\"wss://rt.example.com\"}").getRealtimeTransport());
        assertEquals("both", parse("{\"realtime_transport\":\" BOTH \"," +
                "\"realtime_url\":\"wss://rt.example.com\"}").getRealtimeTransport());
        assertEquals("mqtt", parse("{\"realtime_transport\":\"mqtt\"}").getRealtimeTransport());
    }

    @Test
    public void unknownNullOrWrongTypedTransportMeansMqtt() {
        assertEquals("mqtt", parse("{\"realtime_transport\":\"poll\"}").getRealtimeTransport());
        assertEquals("mqtt", parse("{\"realtime_transport\":\"\"}").getRealtimeTransport());
        assertEquals("mqtt", parse("{\"realtime_transport\":null}").getRealtimeTransport());
        assertEquals("mqtt", parse("{\"realtime_transport\":true}").getRealtimeTransport());
        assertEquals("mqtt", parse("{\"realtime_transport\":123}").getRealtimeTransport());
        assertEquals("mqtt", parse("{\"realtime_transport\":{\"a\":1}}").getRealtimeTransport());
    }

    @Test
    public void onlyWssUrlsAreAccepted() {
        assertEquals("wss://rt.example.com/socket/websocket",
                parse("{\"realtime_url\":\"wss://rt.example.com/socket/websocket\"}").getRealtimeUrl());
        assertEquals("wss://rt.example.com",
                parse("{\"realtime_url\":\" wss://rt.example.com \"}").getRealtimeUrl());
        assertEquals("", parse("{\"realtime_url\":\"ws://rt.example.com\"}").getRealtimeUrl());
        assertEquals("", parse("{\"realtime_url\":\"https://rt.example.com\"}").getRealtimeUrl());
        assertEquals("", parse("{\"realtime_url\":\"rt.example.com\"}").getRealtimeUrl());
        assertEquals("", parse("{\"realtime_url\":\"\"}").getRealtimeUrl());
        assertEquals("", parse("{\"realtime_url\":null}").getRealtimeUrl());
        assertEquals("", parse("{\"realtime_url\":42}").getRealtimeUrl());
    }

    @Test
    public void existingFieldsStillParse() {
        QiscusAppConfig config = parse("{\"base_url\":\"https://api.example.com\"," +
                "\"enable_realtime\":false,\"sync_interval\":7000," +
                "\"realtime_transport\":\"both\",\"realtime_url\":\"wss://rt.example.com\"}");

        assertEquals("https://api.example.com", config.getBaseURL());
        assertFalse(config.getEnableRealtime());
        assertEquals(Integer.valueOf(7000), config.getSyncInterval());
    }

    @Test
    public void configsWithDifferentTransportsAreNotEqual() {
        QiscusAppConfig mqtt = parse("{}");
        QiscusAppConfig phoenix = parse("{\"realtime_transport\":\"phoenix\",\"realtime_url\":\"wss://a.example.com\"}");

        assertEquals(mqtt, parse("{}"));
        assertEquals(mqtt.hashCode(), parse("{}").hashCode());
        org.junit.Assert.assertNotEquals(mqtt, phoenix);
    }

    @Test
    public void phoenixAppConfigAsSdkApiSendsIt() {
        // sdk-api applyRealtimeConfig for an app on "phoenix" (realtime.go:135-147)
        QiscusAppConfig config = parse("{\"base_url\":\"https://api.example.com\",\"enable_realtime\":false," +
                "\"broker_url\":\"realtime-disabled.invalid\",\"broker_lb_url\":\"\"," +
                "\"realtime_transport\":\"phoenix\",\"realtime_url\":\"wss://rt.example.com\"}");

        assertEquals("phoenix", config.getRealtimeTransport());
        assertEquals("wss://rt.example.com", config.getRealtimeUrl());
        assertFalse(config.getEnableRealtime());
    }

    @Test
    public void unknownTransportFromAnUnloadedRouteTableMeansMqttButIsFlaggedUnknown() {
        QiscusAppConfig config = parse("{\"enable_realtime\":false,\"realtime_transport\":\"unknown\",\"realtime_url\":\"\"}");

        assertEquals("mqtt", config.getRealtimeTransport());
        assertEquals("", config.getRealtimeUrl());
        // a reload must not apply this (QiscusCore.reloadRealtimeConfig retries instead)
        assertFalse(config.isRealtimeTransportKnown());
    }

    @Test
    public void knownTransportsAreFlaggedKnownAndAMissingOneIsNot() {
        org.junit.Assert.assertTrue(parse("{\"realtime_transport\":\"mqtt\"}").isRealtimeTransportKnown());
        org.junit.Assert.assertTrue(parse("{\"realtime_transport\":\"both\",\"realtime_url\":\"wss://a.example.com\"}")
                .isRealtimeTransportKnown());
        org.junit.Assert.assertTrue(parse("{\"realtime_transport\":\"phoenix\",\"realtime_url\":\"wss://a.example.com\"}")
                .isRealtimeTransportKnown());
        assertFalse(parse("{}").isRealtimeTransportKnown());
    }

    @Test
    public void tokensAsSdkApiSendsThem() {
        // GetRealtimeToken / GetRealtimeRoomToken through httpOkResponse (realtime.go:208,277)
        assertEquals("sock.jwt", QiscusApiParser.parseRealtimeToken(JsonParser.parseString(
                "{\"status\":200,\"results\":{\"token\":\"sock.jwt\",\"expires_at\":\"2026-12-02T08:00:00Z\"," +
                        "\"url\":\"wss://rt.example.com\"}}")));
        assertEquals("room.jwt", QiscusApiParser.parseRealtimeToken(JsonParser.parseString(
                "{\"status\":200,\"results\":{\"token\":\"room.jwt\",\"room_id\":42," +
                        "\"expires_at\":\"2026-12-02T08:00:00Z\"}}")));
    }

    @Test
    public void tokenIsReadFromResultsDataOrTopLevel() {
        assertEquals("t1", QiscusApiParser.parseRealtimeToken(
                JsonParser.parseString("{\"results\":{\"token\":\"t1\"}}")));
        assertEquals("t2", QiscusApiParser.parseRealtimeToken(
                JsonParser.parseString("{\"results\":{\"realtime_token\":\"t2\"}}")));
        assertEquals("t3", QiscusApiParser.parseRealtimeToken(
                JsonParser.parseString("{\"results\":{\"room_token\":\"t3\"}}")));
        assertEquals("t4", QiscusApiParser.parseRealtimeToken(
                JsonParser.parseString("{\"data\":{\"token\":\"t4\"}}")));
        assertEquals("t5", QiscusApiParser.parseRealtimeToken(
                JsonParser.parseString("{\"token\":\"t5\"}")));
        assertEquals("t6", QiscusApiParser.parseRealtimeToken(
                JsonParser.parseString("{\"results\":{\"token\":\"  t6 \"}}")));
    }

    @Test
    public void tokenIsNullWhenAbsentOrNotAString() {
        assertNull(QiscusApiParser.parseRealtimeToken(null));
        assertNull(QiscusApiParser.parseRealtimeToken(JsonParser.parseString("{}")));
        assertNull(QiscusApiParser.parseRealtimeToken(JsonParser.parseString("[]")));
        assertNull(QiscusApiParser.parseRealtimeToken(JsonParser.parseString("{\"results\":{\"token\":\"\"}}")));
        assertNull(QiscusApiParser.parseRealtimeToken(JsonParser.parseString("{\"results\":{\"token\":12}}")));
        assertNull(QiscusApiParser.parseRealtimeToken(JsonParser.parseString("{\"results\":\"oops\"}")));
    }
}
