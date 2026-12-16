package com.qiscus.sdk.chat.core.data.remote;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Debug HTTP logging never prints realtime credentials. */
public class QiscusInterceptorRedactionTest {

    @Test
    public void mqttConfigResponseIsRedacted() {
        assertTrue(QiscusInterceptor.isRealtimeTokenLine(
                "<-- 200 https://api.qiscus.com/api/v2/mobile/mqtt_config (120ms)"));
    }

    @Test
    public void realtimeTokenResponsesAreRedacted() {
        assertTrue(QiscusInterceptor.isRealtimeTokenLine(
                "<-- 200 https://api.qiscus.com/api/v2/mobile/realtime_token (80ms)"));
        assertTrue(QiscusInterceptor.isRealtimeTokenLine(
                "<-- 200 https://api.qiscus.com/api/v2/mobile/realtime_room_token (80ms)"));
    }

    @Test
    public void otherResponsesAreLogged() {
        assertFalse(QiscusInterceptor.isRealtimeTokenLine(
                "<-- 200 https://api.qiscus.com/api/v2/mobile/user_rooms (95ms)"));
    }
}
