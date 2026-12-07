package com.qiscus.sdk.chat.core.data.remote;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import okhttp3.Request;
import org.junit.Test;

/**
 * removeDeviceToken(...) then clearUser() right away: the request is built with the identity of
 * the user set at call time and runs later, after clearUser has emptied the current identity.
 */
public class QiscusApiIdentityHeadersTest {

    private static final String URL = "https://api.example.com/api/v2/mobile/remove_user_device_token";

    private static Request plain() {
        return new Request.Builder().url(URL).build();
    }

    private static Request pinned(String appId, String userId, String token) {
        return new Request.Builder().url(URL)
                .addHeader(QiscusApi.HEADER_APP_ID, appId)
                .addHeader(QiscusApi.HEADER_TOKEN, token)
                .addHeader(QiscusApi.HEADER_USER_EMAIL, userId)
                .build();
    }

    private static void assertIdentity(Request request, String appId, String userId, String token) {
        assertEquals(appId, request.header(QiscusApi.HEADER_APP_ID));
        assertEquals(userId, request.header(QiscusApi.HEADER_USER_EMAIL));
        assertEquals(token, request.header(QiscusApi.HEADER_TOKEN));
        // header() replaces: never two values of the same header
        assertEquals(1, request.headers(QiscusApi.HEADER_TOKEN).size());
        assertEquals(1, request.headers(QiscusApi.HEADER_USER_EMAIL).size());
        assertEquals(1, request.headers(QiscusApi.HEADER_APP_ID).size());
    }

    @Test
    public void aPlainRequestTakesTheCurrentIdentity() {
        assertIdentity(QiscusApi.applyIdentityHeaders(plain(), "app", "alice", "t-alice").build(),
                "app", "alice", "t-alice");
        // no user set: empty token and user, as before
        assertIdentity(QiscusApi.applyIdentityHeaders(plain(), "app", "", "").build(), "app", "", "");
        assertFalse(QiscusApi.isForPreviousUser(plain(), "app", "", ""));
    }

    @Test
    public void aRequestPinnedToAUserWhoLoggedOutKeepsThatUsersToken() {
        Request request = pinned("app", "alice", "t-alice");

        // clearUser() ran before the request did
        assertTrue(QiscusApi.isForPreviousUser(request, "app", "", ""));
        assertIdentity(QiscusApi.applyIdentityHeaders(request, "app", "", "").build(),
                "app", "alice", "t-alice");

        // another user has logged in since
        assertTrue(QiscusApi.isForPreviousUser(request, "app", "bob", "t-bob"));
        assertIdentity(QiscusApi.applyIdentityHeaders(request, "app", "bob", "t-bob").build(),
                "app", "alice", "t-alice");

        // same user id on another app id
        assertTrue(QiscusApi.isForPreviousUser(request, "other-app", "alice", "t-other"));
        assertIdentity(QiscusApi.applyIdentityHeaders(request, "other-app", "alice", "t-other").build(),
                "app", "alice", "t-alice");

        // clearUser ran while the identity was read: the user id is still there, the token is not
        assertTrue(QiscusApi.isForPreviousUser(request, "app", "alice", ""));
        assertIdentity(QiscusApi.applyIdentityHeaders(request, "app", "alice", "").build(),
                "app", "alice", "t-alice");
    }

    @Test
    public void aRequestPinnedToTheCurrentUserTakesTheCurrentToken() {
        // the token was refreshed between the call and the request
        Request request = pinned("app", "alice", "t-old");
        assertFalse(QiscusApi.isForPreviousUser(request, "app", "alice", "t-new"));
        assertIdentity(QiscusApi.applyIdentityHeaders(request, "app", "alice", "t-new").build(),
                "app", "alice", "t-new");
    }
}
