package com.qiscus.sdk.chat.core.data.remote;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.SocketTimeoutException;

import okhttp3.MediaType;
import okhttp3.ResponseBody;
import org.junit.Test;
import retrofit2.HttpException;
import retrofit2.Response;

public class QiscusApiRetryPolicyTest {

    private static HttpException http(int code) {
        return new HttpException(Response.error(code,
                ResponseBody.create("{}", MediaType.parse("application/json"))));
    }

    @Test
    public void networkAndServerErrorsAreRetried() {
        assertTrue(QiscusApi.isRetryable(new SocketTimeoutException("timeout")));
        assertTrue(QiscusApi.isRetryable(new IOException("Request failed after 3 retries")));
        assertTrue(QiscusApi.isRetryable(new Exception("HTTP 502: bad gateway")));
        assertTrue(QiscusApi.isRetryable(new IOException("HTTP Error 503: down")));
        assertTrue(QiscusApi.isRetryable(http(500)));
    }

    @Test
    public void clientErrorsAreNotRetried() {
        assertFalse(QiscusApi.isRetryable(new Exception("TOKEN_EXPIRED: Unauthorized. Token is expired")));
        assertFalse(QiscusApi.isRetryable(new Exception("HTTP 413: file too large")));
        assertFalse(QiscusApi.isRetryable(new IOException("HTTP Error 404: not found")));
        assertFalse(QiscusApi.isRetryable(http(422)));
        assertFalse(QiscusApi.isRetryable(new Error("can't reply on system_event type")));
        assertFalse(QiscusApi.isRetryable(new QiscusReplyNotAllowedException("can't reply on system_event type")));
    }
}
