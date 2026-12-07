package com.qiscus.sdk.chat.core.data.remote;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class QiscusApiLogRedactionTest {

    private static final String TOKEN_BODY = "{\"status\":200,\"results\":{\"token\":\"sock.jwt\"}}";

    @Test
    public void realtimeTokenResponseBodiesAreRedacted() {
        QiscusApi.redactLogLine("--> GET https://api.example.com/api/v2/mobile/realtime_token");
        QiscusApi.redactLogLine("<-- 200 OK https://api.example.com/api/v2/mobile/realtime_token (12ms)");
        assertEquals(QiscusApi.REALTIME_TOKEN_REDACTED, QiscusApi.redactLogLine(TOKEN_BODY));

        QiscusApi.redactLogLine("<-- 200 OK https://api.example.com/api/v2/mobile/realtime_room_token?room_id=42 (9ms)");
        assertEquals(QiscusApi.REALTIME_TOKEN_REDACTED, QiscusApi.redactLogLine(TOKEN_BODY));
    }

    @Test
    public void otherBodiesAreLoggedAsIs() {
        QiscusApi.redactLogLine("<-- 200 OK https://api.example.com/api/v2/mobile/config (8ms)");
        assertEquals(TOKEN_BODY, QiscusApi.redactLogLine(TOKEN_BODY));
    }

    @Test
    public void onlyTheBodyRightAfterTheTokenResponseIsRedacted() {
        QiscusApi.redactLogLine("<-- 200 OK https://api.example.com/api/v2/mobile/realtime_token (12ms)");
        assertEquals(QiscusApi.REALTIME_TOKEN_REDACTED, QiscusApi.redactLogLine(TOKEN_BODY));
        // the flag is consumed: a later body on the same thread is not hidden
        assertEquals("{\"a\":1}", QiscusApi.redactLogLine("{\"a\":1}"));

        // a token response without a logged body does not leak into the next request
        QiscusApi.redactLogLine("<-- 204 No Content https://api.example.com/api/v2/mobile/realtime_token");
        QiscusApi.redactLogLine("--> POST https://api.example.com/api/v2/mobile/post_comment");
        assertEquals("{\"comment\":\"hi\"}", QiscusApi.redactLogLine("{\"comment\":\"hi\"}"));
    }

    @Test
    public void nonBodyLinesPassThrough() {
        assertEquals("Content-Type: application/json",
                QiscusApi.redactLogLine("Content-Type: application/json"));
    }
}
