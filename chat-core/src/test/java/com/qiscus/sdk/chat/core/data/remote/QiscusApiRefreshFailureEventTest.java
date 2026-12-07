package com.qiscus.sdk.chat.core.data.remote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.qiscus.sdk.chat.core.event.QiscusRefreshTokenEvent;

import java.io.IOException;

import okhttp3.MediaType;
import okhttp3.ResponseBody;
import org.junit.Test;
import retrofit2.HttpException;
import retrofit2.Response;

public class QiscusApiRefreshFailureEventTest {

    private static HttpException http(int code, String body) {
        return new HttpException(Response.error(code,
                ResponseBody.create(body, MediaType.parse("application/json"))));
    }

    private static final String INVALID =
            "{\"status\":401,\"error\":{\"message\":\"refresh token invalid\"}}";

    @Test
    public void invalidRefreshTokenAsksTheAppToLogInAgain() {
        QiscusRefreshTokenEvent event = QiscusApi.refreshFailureEvent(http(401, INVALID), true);
        assertTrue(event.isUnauthorized());
    }

    @Test
    public void invalidRefreshTokenReplacedByAParallelRefreshIsSilent() {
        assertNull(QiscusApi.refreshFailureEvent(http(401, INVALID), false));
    }

    @Test
    public void otherHttpErrorsAskTheAppToLogInAgain() {
        QiscusRefreshTokenEvent event = QiscusApi.refreshFailureEvent(
                http(401, "{\"status\":401,\"error\":{\"message\":\"user not found\"}}"), false);
        assertTrue(event.isUnauthorized());
    }

    @Test
    public void unreadableErrorBodyStillReportsUnauthorized() {
        QiscusRefreshTokenEvent event = QiscusApi.refreshFailureEvent(http(500, "oops"), true);
        assertEquals(QiscusRefreshTokenEvent.EXPIRED_TOKEN, event.getCode());
        assertTrue(event.isUnauthorized());
    }

    @Test
    public void networkFailureReportsTheTokenAsExpired() {
        QiscusRefreshTokenEvent event = QiscusApi.refreshFailureEvent(new IOException("offline"), true);
        assertTrue(event.isTokenExpired());
    }
}
