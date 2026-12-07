/*
 * Copyright (c) 2016 Qiscus.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.qiscus.sdk.chat.core.data.remote;

import static com.qiscus.sdk.chat.core.event.QiscusRefreshTokenEvent.EXPIRED_TOKEN;
import static com.qiscus.sdk.chat.core.event.QiscusRefreshTokenEvent.TOKEN_EXPIRED_MESSAGE;
import static com.qiscus.sdk.chat.core.event.QiscusRefreshTokenEvent.UNAUTHORIZED;
import static com.qiscus.sdk.chat.core.event.QiscusRefreshTokenEvent.UNAUTHORIZED_MESSAGE;

import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.util.Pair;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.qiscus.sdk.chat.core.BuildConfig;
import com.qiscus.sdk.chat.core.QiscusCore;
import com.qiscus.sdk.chat.core.data.model.QAccount;
import com.qiscus.sdk.chat.core.data.model.QChatRoom;
import com.qiscus.sdk.chat.core.data.model.QMessage;
import com.qiscus.sdk.chat.core.data.model.QParticipant;
import com.qiscus.sdk.chat.core.data.model.QUser;
import com.qiscus.sdk.chat.core.data.model.QUserPresence;
import com.qiscus.sdk.chat.core.data.model.QiscusAppConfig;
import com.qiscus.sdk.chat.core.data.model.QiscusChannels;
import com.qiscus.sdk.chat.core.data.model.QiscusMQTT;
import com.qiscus.sdk.chat.core.data.model.QiscusNonce;
import com.qiscus.sdk.chat.core.data.model.QiscusRefreshToken;
import com.qiscus.sdk.chat.core.event.QMessageSentEvent;
import com.qiscus.sdk.chat.core.event.QMessageUpdateEvent;
import com.qiscus.sdk.chat.core.event.QiscusClearMessageEvent;
import com.qiscus.sdk.chat.core.event.QiscusRefreshTokenEvent;
import com.qiscus.sdk.chat.core.util.BuildVersionUtil;
import com.qiscus.sdk.chat.core.util.QiscusFileUtil;
import com.qiscus.sdk.chat.core.util.QiscusHashMapUtil;
import com.qiscus.sdk.chat.core.util.QiscusTextUtil;

import org.greenrobot.eventbus.EventBus;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.ConnectionSpec;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.logging.HttpLoggingInterceptor;
import okio.BufferedSink;
import okio.Okio;
import okio.Source;
import retrofit2.HttpException;
import retrofit2.Retrofit;
import retrofit2.adapter.rxjava.RxJavaCallAdapterFactory;
import retrofit2.converter.gson.GsonConverterFactory;
import retrofit2.http.Body;
import retrofit2.http.DELETE;
import retrofit2.http.GET;
import retrofit2.http.Header;
import retrofit2.http.Headers;
import retrofit2.http.PATCH;
import retrofit2.http.POST;
import retrofit2.http.Query;
import rx.Emitter;
import rx.Observable;
import rx.android.schedulers.AndroidSchedulers;
import rx.exceptions.OnErrorThrowable;
import rx.functions.Action2;
import rx.schedulers.Schedulers;

/**
 * Created on : August 18, 2016
 * Author     : zetbaitsu
 * Name       : Zetra
 * GitHub     : https://github.com/zetbaitsu
 */
public class QiscusApi {
    private static final int RTO_MAX_TRIES = 3;
    private static final int RTO_INITIAL_DELAY_MS = 500;
    static final String HEADER_APP_ID = "QISCUS-SDK-APP-ID";
    static final String HEADER_TOKEN = "QISCUS-SDK-TOKEN";
    static final String HEADER_USER_EMAIL = "QISCUS-SDK-USER-EMAIL";

    private OkHttpClient httpClient;
    private Api api;
    private String baseUrl;
    private QiscusCore qiscusCore;

    public QiscusApi(QiscusCore qiscusCore) {
        this.qiscusCore = qiscusCore;

        baseUrl = qiscusCore.getAppServer();
        httpClient = buildHttpClient();
        api = buildApi(baseUrl, httpClient);
    }

    public void reInitiateInstance() {
        String newBaseUrl = qiscusCore.getAppServer();
        OkHttpClient newHttpClient = buildHttpClient();
        Api newApi;
        try {
            newApi = buildApi(newBaseUrl, newHttpClient);
        } catch (IllegalArgumentException e) {
            // keep the previous client: a malformed base url must not crash the /config callback
            qiscusCore.getErrorLogger().print(e);
            return;
        }
        baseUrl = newBaseUrl;
        httpClient = newHttpClient;
        api = newApi;
    }

    private OkHttpClient buildHttpClient() {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectTimeout(60, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .addInterceptor(this::headersInterceptor)
                .addInterceptor(this::rtoInterceptor)
                .addInterceptor(
                        makeLoggingInterceptor(qiscusCore.getChatConfig().isEnableLog())
                );

        if (Build.VERSION.SDK_INT <= 19) {
            ConnectionSpec spec = new ConnectionSpec.Builder(ConnectionSpec.COMPATIBLE_TLS)
                    .supportsTlsExtensions(true)
                    .allEnabledTlsVersions()
                    .allEnabledCipherSuites()
                    .build();
            builder.connectionSpecs(Collections.singletonList(spec));
        } else {
            builder.connectionSpecs(Arrays.asList(
                    ConnectionSpec.MODERN_TLS,
                    ConnectionSpec.COMPATIBLE_TLS
            )).protocols(Arrays.asList(
                    Protocol.HTTP_2,
                    Protocol.HTTP_1_1
            ));
        }
        return builder.build();
    }

    private Api buildApi(String baseUrl, OkHttpClient client) {
        return new Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(client)
                .addConverterFactory(GsonConverterFactory.create())
                .addCallAdapterFactory(RxJavaCallAdapterFactory.create())
                .build()
                .create(Api.class);
    }

    private Response headersInterceptor(Interceptor.Chain chain) throws IOException {
        String[] current = currentIdentity();
        Request request = createNewBuilder(chain, current).build();
        if (isForPreviousUser(chain.request(), current[0], current[1], current[2])) {
            // made for a user who has logged out since (removeDeviceToken then clearUser): no token
            // refresh and no unauthorized event for that user
            return chain.proceed(request);
        }
        return refreshToken(chain, request);
    }

    /**
     * The app id, user id and token the requests are sent with now: {app id, user id, token}, the
     * user id and token empty when no user is set.
     */
    private String[] currentIdentity() {
        String appId = qiscusCore.getAppId();
        String userId = "";
        String token = "";
        if (qiscusCore.hasSetupUser()) {
            try {
                userId = qiscusCore.getQiscusAccount().getId();
                token = qiscusCore.getToken();
            } catch (RuntimeException e) {
                // clearUser ran between the checks (it can run on another thread): no user
                userId = "";
                token = "";
            }
        }
        return new String[]{appId, userId, token};
    }

    /**
     * True when the request carries the identity headers of the user it was made for (see
     * {@link #removeDeviceToken(String)}) and that user, or its app id, is not the current one
     * anymore, or has no token anymore (cleared while the identity was read). Such a request
     * keeps those headers instead of taking the current (empty) ones.
     */
    static boolean isForPreviousUser(Request request, String currentAppId, String currentUserId,
                                     String currentToken) {
        String userId = request.header(HEADER_USER_EMAIL);
        if (userId == null || userId.isEmpty()) {
            return false;
        }
        String appId = request.header(HEADER_APP_ID);
        String token = request.header(HEADER_TOKEN);
        return !userId.equals(currentUserId)
                || (appId != null && !appId.equals(currentAppId))
                || (token != null && !token.isEmpty() && (currentToken == null || currentToken.isEmpty()));
    }

    /**
     * Sets the app id, token and user headers to the current ones, except on a request made for a
     * previous user (see {@link #isForPreviousUser(Request, String, String, String)}), which keeps
     * its own.
     */
    static Request.Builder applyIdentityHeaders(Request request, String appId, String userId, String token) {
        Request.Builder builder = request.newBuilder();
        if (!isForPreviousUser(request, appId, userId, token)) {
            builder.header(HEADER_APP_ID, appId);
            builder.header(HEADER_TOKEN, token);
            builder.header(HEADER_USER_EMAIL, userId);
        }
        return builder;
    }

    /**
     * Retries a request that could not connect, or a GET that timed out, up to
     * {@link #RTO_MAX_TRIES} tries in total with exponential backoff (500 ms, 1 s). Any other
     * failure is thrown straight away. A non-GET request that timed out may already have reached
     * the server (post comment, create room), so it is not sent again.
     */
    private Response rtoInterceptor(Interceptor.Chain chain) throws IOException {
        // headersInterceptor ran before this one: the request already carries the headers
        Request request = chain.request();
        String requestKey = request.method() + "_" + request.url().encodedPath();
        int tryCount = 0;
        while (true) {
            try {
                return chain.proceed(request);
            } catch (SocketTimeoutException | ConnectException e) {
                if (e instanceof SocketTimeoutException && !"GET".equals(request.method())) {
                    throw e;
                }
                tryCount++;
                qiscusCore.getLogger().print("RTOCheck", "Request failed: " + requestKey
                        + " | try " + tryCount + "/" + RTO_MAX_TRIES
                        + " | error: " + e.getClass().getSimpleName());

                if (tryCount >= RTO_MAX_TRIES) {
                    throw new IOException("Request failed after " + tryCount + " retries", e);
                }

                long backoffDelay = (long) Math.pow(2, tryCount - 1) * RTO_INITIAL_DELAY_MS;
                try {
                    Thread.sleep(backoffDelay);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Retry interrupted", ex);
                }
            }
        }
    }

    private Request.Builder createNewBuilder(Interceptor.Chain chain, String[] current) {

        Request.Builder builder = applyIdentityHeaders(chain.request(), current[0], current[1], current[2]);
        JSONObject jsonCustomHeader = qiscusCore.getCustomHeader();

        builder.header("QISCUS-SDK-VERSION", "ANDROID_" + BuildConfig.CHAT_CORE_VERSION_STRING);
        builder.header("QISCUS-SDK-PLATFORM", "ANDROID");
        builder.header("QISCUS-SDK-DEVICE-BRAND", Build.MANUFACTURER);
        builder.header("QISCUS-SDK-DEVICE-MODEL", Build.MODEL);
        builder.header("QISCUS-SDK-DEVICE-OS-VERSION", BuildVersionUtil.OS_VERSION_NAME);

        if (jsonCustomHeader != null) {
            Iterator<String> keys = jsonCustomHeader.keys();

            while (keys.hasNext()) {
                String key = keys.next();
                try {
                    Object customHeader = jsonCustomHeader.get(key);
                    if (customHeader != null) {
                        builder.addHeader(key, customHeader.toString());
                    }
                } catch (JSONException e) {
                    e.printStackTrace();
                }
            }
        }

        return builder;
    }

    private Response refreshToken(Interceptor.Chain chain, Request request) throws IOException {
        Response initialResponse = chain.proceed(request);

        if (initialResponse != null
                && (initialResponse.code() == UNAUTHORIZED
                || initialResponse.code() == EXPIRED_TOKEN)) {
            try {
                JSONObject jsonResponse = new JSONObject(initialResponse.body().string());
                handleResponse(
                        initialResponse.code(), jsonResponse
                );
            } catch (JSONException e) {
                e.printStackTrace();
            } finally {
                initialResponse = chain.proceed(
                        createNewBuilder(chain, currentIdentity()).build()
                );
            }
        }

        return initialResponse;
    }

    private void handleResponse(int code, JSONObject jsonResponse) throws JSONException {
        if (!jsonResponse.has("error")) return;
        JSONObject jsonObject = jsonResponse.getJSONObject("error");

        autoRefreshToken(code, jsonObject);
    }

    /**
     * An expired token is refreshed when auto refresh is on; the app only hears about it when the
     * refresh succeeds (200) or when it has to log in again (401). Any other unauthorized answer
     * is forwarded to the app as is.
     */
    private void autoRefreshToken(int code, JSONObject jsonObject) throws JSONException {
        if (qiscusCore.isAutoRefreshToken()
                && code == EXPIRED_TOKEN
                && jsonObject.getString("message").equals(TOKEN_EXPIRED_MESSAGE)
        ) {
            qiscusCore.refreshToken(new QiscusCore.SetRefreshTokenListener() {
                @Override
                public void onSuccess(QiscusRefreshToken refreshToken) {
                    EventBus.getDefault().post(new QiscusRefreshTokenEvent(200, "Success"));
                }

                @Override
                public void onError(Throwable throwable) {
                    // not called: the failure listener below gets it
                }
            }, (throwable, refreshTokenReplaced) -> {
                // runs once no other refresh of this core is in flight, so a "refresh token
                // invalid" answer caused by a parallel refresh that rotated the token is seen as
                // replaced (stale), not as "log in again"
                if (!(throwable instanceof HttpException)) {
                    qiscusCore.getErrorLogger().print("RefreshToken", throwable);
                }
                QiscusRefreshTokenEvent event = refreshFailureEvent(throwable, !refreshTokenReplaced);
                if (event != null) {
                    EventBus.getDefault().post(event);
                }
            });
        } else {
            sendEvent(code, jsonObject);
        }
    }

    /**
     * Event for a failed automatic refresh of an expired token, or null when the app must not be
     * told (a parallel refresh already replaced the refresh token, so this answer is stale).
     * <ul>
     * <li>401 "refresh token invalid" with the refresh token unchanged: 401 "Unauthorized"
     * ({@link QiscusRefreshTokenEvent#isUnauthorized()}), the user must log in again.</li>
     * <li>any other HTTP error: "Unauthorized" with the answer's status (401 for a JSON body).</li>
     * <li>no HTTP answer (network): 403 "Unauthorized. Token is expired"
     * ({@link QiscusRefreshTokenEvent#isTokenExpired()}), as before auto refresh.</li>
     * </ul>
     */
    @Nullable
    static QiscusRefreshTokenEvent refreshFailureEvent(Throwable throwable, boolean refreshTokenUnchanged) {
        if (!(throwable instanceof HttpException)) {
            return new QiscusRefreshTokenEvent(EXPIRED_TOKEN, TOKEN_EXPIRED_MESSAGE);
        }
        HttpException httpEx = (HttpException) throwable;
        try {
            retrofit2.Response<?> response = httpEx.response();
            if (response != null && response.errorBody() != null) {
                // Gson, not org.json: same parsing on the JVM unit tests
                JsonObject jsonObject = JsonParser.parseString(response.errorBody().string()).getAsJsonObject();
                String message = jsonObject.getAsJsonObject("error").get("message").getAsString();
                int status = jsonObject.get("status").getAsInt();
                if (status == UNAUTHORIZED && "refresh token invalid".equals(message)) {
                    return refreshTokenUnchanged
                            ? new QiscusRefreshTokenEvent(UNAUTHORIZED, UNAUTHORIZED_MESSAGE) : null;
                }
                // need to relogin
                return new QiscusRefreshTokenEvent(UNAUTHORIZED, UNAUTHORIZED_MESSAGE);
            }
            return new QiscusRefreshTokenEvent(httpEx.code(), UNAUTHORIZED_MESSAGE);
        } catch (Exception e) {
            return new QiscusRefreshTokenEvent(EXPIRED_TOKEN, UNAUTHORIZED_MESSAGE);
        }
    }

    private void sendEvent(int code, JSONObject jsonObject) throws JSONException {
        String message = jsonObject.getString("message");
        if (message.contains(UNAUTHORIZED_MESSAGE) || message.contains(TOKEN_EXPIRED_MESSAGE)) {
            EventBus.getDefault().post(new QiscusRefreshTokenEvent(code, message));
        }
    }

    // debug logging only: the response line names the url and its body follows on the same
    // thread (one call is logged on its own thread), so the flag is per thread
    private static final ThreadLocal<Boolean> redactNextBody = new ThreadLocal<>();
    static final String REALTIME_TOKEN_REDACTED = "<realtime token response redacted>";

    static boolean isRealtimeTokenLine(String responseLine) {
        return responseLine.contains("/realtime_token") || responseLine.contains("/realtime_room_token");
    }

    /**
     * Returns what may be logged for one HttpLoggingInterceptor line: the body of a realtime
     * socket/room token response is replaced, so those one-time tokens never reach logcat.
     */
    static String redactLogLine(String message) {
        if (message.startsWith("-->")) {
            redactNextBody.remove();
        } else if (message.startsWith("<--")) {
            if (isRealtimeTokenLine(message)) {
                redactNextBody.set(Boolean.TRUE);
            } else {
                redactNextBody.remove();
            }
        } else if (message.startsWith("{") || message.startsWith("[")) {
            if (Boolean.TRUE.equals(redactNextBody.get())) {
                redactNextBody.remove();
                return REALTIME_TOKEN_REDACTED;
            }
        }
        return message;
    }

    private HttpLoggingInterceptor makeLoggingInterceptor(boolean isDebug) {
        HttpLoggingInterceptor logging = new HttpLoggingInterceptor(
                message -> HttpLoggingInterceptor.Logger.DEFAULT.log(redactLogLine(message)));
        // the user token is a credential too: never print it in the debug log
        logging.redactHeader("QISCUS-SDK-TOKEN");
        logging.setLevel(isDebug ? HttpLoggingInterceptor.Level.BODY : HttpLoggingInterceptor.Level.NONE);
        return logging;
    }

    @Deprecated
    public Observable<QiscusNonce> requestNonce() {
        if (qiscusCore.hasSetupUser()){
            qiscusCore.clearData();
        }

        return api.requestNonce().map(QiscusApiParser::parseNonce);
    }

    public Observable<QiscusNonce> getJWTNonce() {
        if (qiscusCore.hasSetupUser()){
            qiscusCore.clearData();
        }
        return api.requestNonce().map(QiscusApiParser::parseNonce);
    }

    @Deprecated
    public Observable<QAccount> login(String token) {
        return api.login(QiscusHashMapUtil.login(token)).map(QiscusApiParser::parseQiscusAccount);
    }

    public Observable<QAccount> setUserWithIdentityToken(String token) {
        return api.login(QiscusHashMapUtil.login(token)).map(QiscusApiParser::parseQiscusAccount);
    }

    @Deprecated
    public Observable<QAccount> loginOrRegister(String email, String password, String username, String avatarUrl) {
        return loginOrRegister(email, password, username, avatarUrl, null);
    }

    @Deprecated
    public Observable<QAccount> loginOrRegister(String email, String password, String username, String avatarUrl, JSONObject extras) {
        if (qiscusCore.hasSetupUser()){
            qiscusCore.clearData();
        }
        return api.loginOrRegister(QiscusHashMapUtil.loginOrRegister(
                email, password, username, avatarUrl, extras == null ? null : extras.toString()
        ))
                .map(QiscusApiParser::parseQiscusAccount);
    }

    public Observable<QAccount> setUser(String userId, String userKey, String username, String avatarURL, JSONObject extras) {
        if (qiscusCore.hasSetupUser()){
            qiscusCore.clearData();
        }
        return api.loginOrRegister(QiscusHashMapUtil.loginOrRegister(
                userId, userKey, username, avatarURL, extras == null ? null : extras.toString()))
                .map(QiscusApiParser::parseQiscusAccount);
    }

    @Deprecated
    public Observable<QAccount> updateProfile(String username, String avatarUrl) {
        return updateProfile(username, avatarUrl, null);
    }

    public Observable<QAccount> updateUser(String name, String avatarURL) {
        return updateUser(name, avatarURL, null);
    }

    @Deprecated
    public Observable<QAccount> updateProfile(String username, String avatarUrl, JSONObject extras) {
        return api.updateProfile(QiscusHashMapUtil.updateProfile(
                username, avatarUrl, extras == null ? null : extras.toString()))
                .map(QiscusApiParser::parseQiscusAccountWithoutToken);
    }

    public Observable<QAccount> updateUser(String name, String avatarURL, JSONObject extras) {
        return api.updateProfile(QiscusHashMapUtil.updateProfile(
                name, avatarURL, extras == null ? null : extras.toString()))
                .map(QiscusApiParser::parseQiscusAccountWithoutToken);
    }

    public Observable<QAccount> getUserData() {
        return api.getUserData()
                .map(QiscusApiParser::parseQiscusAccount);
    }

    @Deprecated
    public Observable<QChatRoom> getChatRoom(String withEmail, JSONObject options) {
        return api.createOrGetChatRoom(QiscusHashMapUtil.getChatRoom(Collections.singletonList(withEmail),
                options == null ? null : options.toString()))
                .map(QiscusApiParser::parseQiscusChatRoom);
    }

    public Observable<QChatRoom> chatUser(String userId, JSONObject extras) {
        return api.createOrGetChatRoom(QiscusHashMapUtil.getChatRoom(Collections.singletonList(userId),
                extras == null ? null : extras.toString()))
                .map(QiscusApiParser::parseQiscusChatRoom);
    }

    @Deprecated
    public Observable<QChatRoom> createGroupChatRoom(String name, List<String> emails, String avatarUrl, JSONObject options) {
        return api.createGroupChatRoom(QiscusHashMapUtil.createGroupChatRoom(
                name, emails, avatarUrl, options == null ? null : options.toString()))
                .map(QiscusApiParser::parseQiscusChatRoom);
    }

    public Observable<QChatRoom> createGroupChat(String name, List<String> userIds, String avatarURL, JSONObject extras) {
        return api.createGroupChatRoom(QiscusHashMapUtil.createGroupChatRoom(
                name, userIds, avatarURL, extras == null ? null : extras.toString()))
                .map(QiscusApiParser::parseQiscusChatRoom);
    }

    @Deprecated
    public Observable<QChatRoom> getGroupChatRoom(String uniqueId, String name, String avatarUrl, JSONObject options) {
        return api.createOrGetGroupChatRoom(QiscusHashMapUtil.getGroupChatRoom(
                uniqueId, name, avatarUrl, options == null ? null : options.toString()))
                .map(QiscusApiParser::parseQiscusChatRoom);
    }

    public Observable<QChatRoom> createChannel(String uniqueId, String name, String avatarURL, JSONObject extras) {
        return api.createOrGetGroupChatRoom(QiscusHashMapUtil.getGroupChatRoom(
                uniqueId, name, avatarURL, extras == null ? null : extras.toString()))
                .map(QiscusApiParser::parseQiscusChatRoom);
    }

    public Observable<QChatRoom> getChannel(String uniqueId) {
        return api.createOrGetGroupChatRoom(QiscusHashMapUtil.getGroupChatRoom(
                uniqueId, null, null, null))
                .map(QiscusApiParser::parseQiscusChatRoom);
    }

    @Deprecated
    public Observable<QChatRoom> getChatRoom(long roomId) {
        return api.getChatRooms(QiscusHashMapUtil.getChatRooms(
                Collections.singletonList(String.valueOf(roomId)), new ArrayList<>(), true, false))
                .map(QiscusApiParser::parseQiscusChatRoomInfo)
                .flatMap(Observable::from)
                .take(1);
    }

    public Observable<QChatRoom> getChatRoomInfo(long roomId) {
        return api.getChatRooms(QiscusHashMapUtil.getChatRooms(
                Collections.singletonList(String.valueOf(roomId)), new ArrayList<>(), true, false))
                .map(QiscusApiParser::parseQiscusChatRoomInfo)
                .flatMap(Observable::from)
                .take(1);
    }

    @Deprecated
    public Observable<Pair<QChatRoom, List<QMessage>>> getChatRoomComments(long roomId) {
        return api.getChatRoom(roomId)
                .map(QiscusApiParser::parseQiscusChatRoomWithComments);
    }

    public Observable<Pair<QChatRoom, List<QMessage>>> getChatRoomWithMessages(long roomId) {
        return api.getChatRoom(roomId)
                .map(QiscusApiParser::parseQiscusChatRoomWithComments);
    }

    @Deprecated
    public Observable<List<QChatRoom>> getChatRooms(int page, int limit, boolean showMembers) {
        return api.getChatRooms(page, limit, showMembers, false, null, false)
                .map(QiscusApiParser::parseQiscusChatRoomInfo);
    }

    public Observable<List<QChatRoom>> getAllChatRooms(boolean showParticipant, boolean showRemoved,
                                                       boolean showEmpty, int page, int limit) {
        return api.getChatRooms(page, limit, showParticipant, showEmpty, null, showRemoved)
                .map(QiscusApiParser::parseQiscusChatRoomInfo);
    }

    public Observable<List<QChatRoom>> getAllChatRooms(boolean showParticipant, boolean showRemoved,
                                                            boolean showEmpty, QChatRoom.RoomType roomType, int page, int limit) {
        String type = "all";
        if (roomType != null) {
            if (roomType == QChatRoom.RoomType.SINGLE) {
                type = "single";
            } else if (roomType == QChatRoom.RoomType.GROUP){
                type = "group";
            } else if (roomType == QChatRoom.RoomType.CHANNEL)  {
                type = "public_channel";
            }
        }

        return api.getChatRooms(page, limit, showParticipant, showEmpty, type, showRemoved)
                .map(QiscusApiParser::parseQiscusChatRoomInfo);
    }


    @Deprecated
    public Observable<List<QChatRoom>> getChatRooms(List<Long> roomIds, List<String> uniqueIds, boolean showMembers) {
        List<String> listOfRoomIds = new ArrayList<>();
        for (Long roomId : roomIds) {
            listOfRoomIds.add(String.valueOf(roomId));
        }
        return api.getChatRooms(QiscusHashMapUtil.getChatRooms(
                listOfRoomIds, uniqueIds, showMembers, false))
                .map(QiscusApiParser::parseQiscusChatRoomInfo);
    }

    public Observable<List<QChatRoom>> getChatRoomsWithUniqueIds(List<String> uniqueIds,
                                                                 boolean showRemoved, boolean showParticipant) {
        return api.getChatRooms(QiscusHashMapUtil.getChatRooms(
                null, uniqueIds, showParticipant, showRemoved))
                .map(QiscusApiParser::parseQiscusChatRoomInfo);
    }

    public Observable<List<QChatRoom>> getChatRooms(List<Long> roomIds, boolean showRemoved, boolean showParticipant) {
        List<String> listOfRoomIds = new ArrayList<>();
        for (Long roomId : roomIds) {
            listOfRoomIds.add(String.valueOf(roomId));
        }
        return api.getChatRooms(QiscusHashMapUtil.getChatRooms(
                listOfRoomIds, null, showParticipant, showRemoved))
                .map(QiscusApiParser::parseQiscusChatRoomInfo);
    }

    @Deprecated
    public Observable<QMessage> getComments(long roomId, long lastCommentId) {
        Long lastCommentId1 = lastCommentId;
        if (lastCommentId1 == 0) {
            lastCommentId1 = null;
        }
        return api.getComments(roomId, lastCommentId1, false, 20)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> QiscusApiParser.parseQMessage(jsonElement, roomId));
    }

    @Deprecated
    public Observable<QMessage> getCommentsAfter(long roomId, long lastCommentId) {
        Long lastCommentId1 = lastCommentId;
        if (lastCommentId1 == 0) {
            lastCommentId1 = null;
        }
        return api.getComments(roomId, lastCommentId1, true, 20)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> QiscusApiParser.parseQMessage(jsonElement, roomId));
    }

    public Observable<QMessage> getPreviousMessagesById(long roomId, int limit) {
        return getPreviousMessagesById(roomId, limit, 0);
    }

    public Observable<QMessage> getNextMessagesById(long roomId, int limit) {
        return getNextMessagesById(roomId, limit, 0);
    }

    public Observable<QMessage> getPreviousMessagesById(long roomId, int limit, long messageId) {
        Long messageId1 = messageId;
        if (messageId1 == 0) {
            messageId1 = null;
        }
        return api.getComments(roomId, messageId1, false, limit)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> QiscusApiParser.parseQMessage(jsonElement, roomId));
    }

    public Observable<QMessage> getNextMessagesById(long roomId, int limit, long messageId) {
        Long messageId1 = messageId;
        if (messageId1 == 0) {
            messageId1 = null;
        }
        return api.getComments(roomId, messageId1, true, limit)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> QiscusApiParser.parseQMessage(jsonElement, roomId));
    }

    @Deprecated
    public Observable<QMessage> postComment(QMessage qMessage) {
        if (isReplyToSystemEvent(qMessage)) {
            return Observable.error(new QiscusReplyNotAllowedException("can't reply on system_event type"));
        }

        qiscusCore.getChatConfig().getCommentSendingInterceptor().sendComment(qMessage);
        return api.postComment(QiscusHashMapUtil.postComment(qMessage))
                .map(jsonElement -> {
                    JsonObject jsonComment = jsonElement.getAsJsonObject()
                            .get("results").getAsJsonObject().get("comment").getAsJsonObject();
                    qMessage.setId(jsonComment.get("id").getAsLong());
                    qMessage.setPreviousMessageId(jsonComment.get("comment_before_id").getAsInt());

                    //timestamp is in nano seconds format, convert it to milliseconds by divide it
                    long timestamp = jsonComment.get("unix_nano_timestamp").getAsLong() / 1000000L;
                    qMessage.setTimestamp(new Date(timestamp));


                    if (jsonComment.has("type")) {
                        qMessage.setRawType(jsonComment.get("type").getAsString());
                        if (jsonComment.has("payload") && !jsonComment.get("payload").isJsonNull()) {
                            qMessage.setPayload(jsonComment.get("payload").toString());
                        }
                        if (qMessage.getType() == QMessage.Type.BUTTONS
                                || qMessage.getType() == QMessage.Type.REPLY
                                || qMessage.getType() == QMessage.Type.CARD) {
                            JsonObject payload = jsonComment.get("payload").getAsJsonObject();
                            if (payload.has("text")) {
                                String text = payload.get("text").getAsString();
                                if (QiscusTextUtil.isNotBlank(text)) {
                                    qMessage.setText(text.trim());
                                }
                            }
                        }
                    }

                    if (jsonComment.has("extras") && !jsonComment.get("extras").isJsonNull()) {
                        try {
                            qMessage.setExtras(new JSONObject(jsonComment.get("extras").getAsJsonObject().toString()));
                        } catch (JSONException e) {
                            e.printStackTrace();
                        }
                    }

                    QUser qUser = new QUser();
                    qUser.setAvatarUrl(jsonComment.get("user_avatar_url").getAsString());
                    qUser.setName(jsonComment.get("username").getAsString());
                    qUser.setId(jsonComment.get("email").getAsString());

                    if (jsonComment.has("user_extras") && !jsonComment.get("user_extras").isJsonNull()) {
                        try {
                            qUser.setExtras(new JSONObject(jsonComment.get("user_extras").getAsJsonObject().toString()));
                        } catch (JSONException e) {
                            e.printStackTrace();
                        }
                    }

                    qMessage.setSender(qUser);

                    qiscusCore.getLogger().print("Sent Comment...");
                    return qMessage;
                })
                .doOnNext(comment -> EventBus.getDefault().post(new QMessageSentEvent(comment)));
    }

    private static boolean isReplyToSystemEvent(QMessage message) {
        if (message.getType() != QMessage.Type.REPLY
                || message.getPayload() == null || message.getPayload().isEmpty()) {
            return false;
        }
        try {
            JSONObject payload = new JSONObject(message.getPayload());
            return payload.optString("replied_comment_type").equals("system_event");
        } catch (JSONException e) {
            return false;
        }
    }

    public Observable<QMessage> updateMessage(QMessage message) {

        return api.postUpdateComment(QiscusHashMapUtil.updateComment(message, qiscusCore.getQiscusAccount().getToken()))
                .map(jsonElement -> {
                    qiscusCore.getLogger().print("Update Comment...");
                    return message;
                })
                .doOnNext(comment -> EventBus.getDefault().post(new QMessageUpdateEvent(comment)));
    }

    public Observable<QMessage> sendMessage(QMessage message) {
        if (isReplyToSystemEvent(message)) {
            return Observable.error(new QiscusReplyNotAllowedException("can't reply on system_event type"));
        }

        qiscusCore.getChatConfig().getCommentSendingInterceptor().sendComment(message);
        return api.postComment(QiscusHashMapUtil.postComment(message))
                .map(jsonElement -> {
                    JsonObject jsonComment = jsonElement.getAsJsonObject()
                            .get("results").getAsJsonObject().get("comment").getAsJsonObject();
                    message.setId(jsonComment.get("id").getAsLong());
                    message.setPreviousMessageId(jsonComment.get("comment_before_id").getAsInt());

                    //timestamp is in nano seconds format, convert it to milliseconds by divide it
                    long timestamp = jsonComment.get("unix_nano_timestamp").getAsLong() / 1000000L;
                    message.setTimestamp(new Date(timestamp));

                    if (jsonComment.has("type")) {
                        message.setRawType(jsonComment.get("type").getAsString());
                        if (jsonComment.has("payload") && !jsonComment.get("payload").isJsonNull()) {
                            message.setPayload(jsonComment.get("payload").toString());
                        }
                        if (message.getType() == QMessage.Type.BUTTONS
                                || message.getType() == QMessage.Type.REPLY
                                || message.getType() == QMessage.Type.CARD) {
                            JsonObject payload = jsonComment.get("payload").getAsJsonObject();
                            if (payload.has("text")) {
                                String text = payload.get("text").getAsString();
                                if (QiscusTextUtil.isNotBlank(text)) {
                                    message.setText(text.trim());
                                }
                            }
                        }
                    }

                    if (jsonComment.has("extras") && !jsonComment.get("extras").isJsonNull()) {
                        try {
                            message.setExtras(new JSONObject(jsonComment.get("extras").getAsJsonObject().toString()));
                        } catch (JSONException e) {
                            e.printStackTrace();
                        }
                    }

                    QUser qUser = new QUser();
                    qUser.setAvatarUrl(jsonComment.get("user_avatar_url").getAsString());
                    qUser.setName(jsonComment.get("username").getAsString());
                    qUser.setId(jsonComment.get("email").getAsString());

                    if (jsonComment.has("user_extras") && !jsonComment.get("user_extras").isJsonNull()) {
                        try {
                            qUser.setExtras(new JSONObject(jsonComment.get("user_extras").getAsJsonObject().toString()));
                        } catch (JSONException e) {
                            e.printStackTrace();
                        }
                    }

                    message.setSender(qUser);

                    qiscusCore.getLogger().print("Sent Comment...");
                    return message;
                })
                .doOnNext(comment -> EventBus.getDefault().post(new QMessageSentEvent(comment)));
    }

    public Observable<QMessage> sendFileMessage(QMessage message, File file, ProgressListener progressUploadListener) {
        return withRetry("UploadFile", Observable.<QMessage>create(subscriber -> {
            try {
                String result = executeUpload(file, progressUploadListener);

                message.updateAttachmentUrl(Uri.parse(result).toString());
                qiscusCore.getDataStore().addOrUpdate(message);

                sendMessage(message)
                        .doOnSubscribe(() -> qiscusCore.getDataStore().addOrUpdate(message))
                        .subscribeOn(Schedulers.io())
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(commentSend -> {
                            subscriber.onNext(commentSend);
                            subscriber.onCompleted();
                        }, throwable -> {
                            qiscusCore.getErrorLogger().print(throwable);
                            subscriber.onError(throwable);
                        });
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print("UploadFile", e);
                subscriber.onError(e);
            }
        }, Emitter.BackpressureMode.BUFFER), null);
    }

    /**
     * Uploads the file and returns its url. A non 2xx answer becomes an exception whose message
     * starts with "TOKEN_EXPIRED: " (403, or 422 "Token is expired") or "HTTP &lt;code&gt;: ".
     */
    private String executeUpload(File file, ProgressListener progressListener) throws Exception {
        long fileLength = file.length();

        RequestBody requestBody = new MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("file", file.getName(),
                        new CountingFileRequestBody(qiscusCore, file, totalBytes -> {
                            int progress = (int) (totalBytes * 100 / fileLength);
                            progressListener.onProgress(progress);
                        }))
                .build();

        Request request = new Request.Builder()
                .url(baseUrl + "api/v2/mobile/upload")
                .post(requestBody)
                .build();

        try (Response response = httpClient.newCall(request).execute()) {
            String bodyString = response.body() != null ? response.body().string() : "";

            if (!response.isSuccessful()) {
                int code = response.code();
                String errorMessage = bodyString;
                try {
                    JSONObject errorJson = new JSONObject(bodyString);
                    if (errorJson.has("error")) {
                        JSONObject errorObj = errorJson.getJSONObject("error");
                        if (errorObj.has("message")) {
                            errorMessage = errorObj.getString("message");
                        } else if (errorObj.has("errors")) {
                            errorMessage = errorObj.getString("errors");
                        } else if (errorObj.has("detailed_messages")) {
                            errorMessage = errorObj.getJSONArray("detailed_messages").optString(0);
                        }
                    }
                } catch (JSONException ignored) {
                    // the error body is not JSON
                }

                Exception exception;
                if ((code == 422 && errorMessage.contains("Token is expired")) || code == 403) {
                    exception = new Exception("TOKEN_EXPIRED: " + errorMessage);
                } else {
                    exception = new Exception("HTTP " + code + ": " + errorMessage);
                }
                throw exception;
            }

            return new JSONObject(bodyString)
                    .getJSONObject("results")
                    .getJSONObject("file")
                    .getString("url");
        }
    }

    /**
     * A client error (4xx, expired token, a reply that is refused locally) fails the same way
     * again: only network errors and server errors are worth another upload/download.
     */
    static boolean isRetryable(Throwable throwable) {
        if (throwable instanceof Error || throwable instanceof QiscusReplyNotAllowedException) {
            return false; // e.g. "can't reply on system_event type"
        }
        if (throwable instanceof HttpException) {
            int code = ((HttpException) throwable).code();
            return code < 400 || code >= 500;
        }
        String message = throwable.getMessage();
        if (message != null && (message.startsWith("TOKEN_EXPIRED: ") || message.startsWith("HTTP 4")
                || message.startsWith("HTTP Error 4"))) {
            return false;
        }
        return true;
    }

    /**
     * Retries the source up to 2 more times (3 tries in total), waiting 1 s then 2 s, unless the
     * error is not retryable (see {@link #isRetryable(Throwable)}).
     */
    private <T> Observable<T> withRetry(String tag, Observable<T> source, @Nullable Runnable onRetry) {
        return withRetry(source, (retryCount, throwable) -> {
            qiscusCore.getErrorLogger().print(tag,
                    "Retry " + retryCount + " after " + retryCount + " s: " + throwable.getMessage());
            if (onRetry != null) {
                onRetry.run();
            }
        });
    }

    /**
     * See {@link #withRetry(String, Observable, Runnable)}. The wait runs on
     * {@link Schedulers#io()}, so a retried upload/download (blocking network and file work) is
     * subscribed again on an io thread, not on the computation scheduler that
     * {@code Observable.timer} uses by default.
     */
    static <T> Observable<T> withRetry(Observable<T> source, Action2<Integer, Throwable> onRetry) {
        return source.retryWhen(errors -> errors
                .zipWith(Observable.range(1, 3), (error, retryCount) -> new Pair<>(error, retryCount))
                .flatMap(pair -> {
                    Throwable throwable = pair.first;
                    int retryCount = pair.second;
                    if (retryCount < 3 && isRetryable(throwable)) {
                        onRetry.call(retryCount, throwable);
                        return Observable.timer(retryCount, TimeUnit.SECONDS, Schedulers.io());
                    }
                    return Observable.error(throwable);
                }));
    }

    @Deprecated
    public Observable<QMessage> sync(long lastCommentId) {
        return api.sync(lastCommentId)
                .onErrorReturn(throwable -> {
                    qiscusCore.getErrorLogger().print("Sync", throwable);
                    return null;
                })
                .filter(jsonElement -> jsonElement != null)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> {
                    JsonObject jsonComment = jsonElement.getAsJsonObject();
                    return QiscusApiParser.parseQMessage(jsonElement, jsonComment.get("room_id").getAsLong());
                });
    }

    public Observable<QMessage> synchronize(long lastMessageId) {
        return api.sync(lastMessageId)
                .onErrorReturn(throwable -> {
                    qiscusCore.getErrorLogger().print("Sync", throwable);
                    return null;
                })
                .filter(jsonElement -> jsonElement != null)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> {
                    JsonObject jsonComment = jsonElement.getAsJsonObject();
                    return QiscusApiParser.parseQMessage(jsonElement, jsonComment.get("room_id").getAsLong());
                });
    }

    public Observable<QMessage> sync() {
        QMessage latestComment = qiscusCore.getDataStore().getLatestComment();
        if (latestComment == null) {
            return synchronize(0);
        }
        return synchronize(latestComment.getId());
    }

    @Deprecated
    public Observable<Uri> uploadFile(File file, ProgressListener progressListener) {
        return withRetry("UploadFile", Observable.<Uri>create(subscriber -> {
            try {
                String result = executeUpload(file, progressListener);
                subscriber.onNext(Uri.parse(result));
                subscriber.onCompleted();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print("UploadFile", e);
                subscriber.onError(e);
            }
        }, Emitter.BackpressureMode.BUFFER), null);
    }

    public Observable<Uri> upload(File file, ProgressListener progressListener) {
        return withRetry("UploadFile", Observable.<Uri>create(subscriber -> {
            try {
                String result = executeUpload(file, progressListener);
                subscriber.onNext(Uri.parse(result));
                subscriber.onCompleted();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print("UploadFile", e);
                subscriber.onError(e);
            }
        }, Emitter.BackpressureMode.BUFFER), null);
    }

    public Observable<File> downloadFile(String url, String fileName, ProgressListener progressListener) {
        return withRetry("DownloadFile", Observable.<File>create(subscriber -> {
            InputStream inputStream = null;
            FileOutputStream fos = null;
            Response response = null;
            try {
                Request request = new Request.Builder().url(url).build();
                response = httpClient.newCall(request).execute();

                if (!response.isSuccessful()) {
                    String errorBody = response.body() != null ? response.body().string() : "No response body";
                    throw new IOException("HTTP Error " + response.code() + ": " + errorBody);
                }

                ResponseBody responseBody = response.body();
                if (responseBody == null) {
                    throw new IOException("Empty response body");
                }

                long fileLength = responseBody.contentLength();
                File output = new File(QiscusFileUtil.generateFilePath(fileName));
                fos = new FileOutputStream(output.getPath());

                inputStream = responseBody.byteStream();
                byte[] buffer = new byte[4096];
                long total = 0;
                int count;
                while ((count = inputStream.read(buffer)) != -1) {
                    total += count;
                    if (fileLength > 0) {
                        progressListener.onProgress((total * 100) / fileLength);
                    }
                    fos.write(buffer, 0, count);
                }
                fos.flush();

                subscriber.onNext(output);
                subscriber.onCompleted();
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print("DownloadFile", e);
                subscriber.onError(OnErrorThrowable.addValueAsLastCause(e, url));
            } finally {
                try {
                    if (fos != null) fos.close();
                    if (inputStream != null) inputStream.close();
                    if (response != null) response.close();
                } catch (IOException ignored) {
                    //Do nothing
                }
            }
        }, Emitter.BackpressureMode.BUFFER), () -> progressListener.onProgress(0));
    }

    public Observable<QChatRoom> updateChatRoom(long roomId, String name, String avatarURL, JSONObject extras) {
        return api.updateChatRoom(QiscusHashMapUtil.updateChatRoom(
                String.valueOf(roomId), name, avatarURL, extras == null ? null : extras.toString()))
                .map(QiscusApiParser::parseQiscusChatRoom)
                .doOnNext(qiscusChatRoom -> qiscusCore.getDataStore().addOrUpdate(qiscusChatRoom));
    }

    public Observable<Void> updateCommentStatus(long roomId, long lastReadId, long lastReceivedId) {
        return api.updateCommentStatus(QiscusHashMapUtil.updateCommentStatus(
                String.valueOf(roomId), String.valueOf(lastReadId), String.valueOf(lastReceivedId)))
                .map(jsonElement -> null);
    }

    @Deprecated
    public Observable<Void> registerFcmToken(String fcmToken) {
        return api.registerFcmToken(QiscusHashMapUtil.registerFcmToken(fcmToken, qiscusCore.getApps().getPackageName(), Settings.Secure.getString(qiscusCore.getApps().getContentResolver(), Settings.Secure.ANDROID_ID)))
                .map(jsonElement -> null);
    }

    public Observable<Void> registerDeviceToken(String token) {
        return api.registerFcmToken(QiscusHashMapUtil.registerFcmToken(token,  qiscusCore.getApps().getPackageName(), Settings.Secure.getString(qiscusCore.getApps().getContentResolver(), Settings.Secure.ANDROID_ID)))
                .map(jsonElement -> null);
    }

    /**
     * The request is sent with the app id, user and token of the user set when this is called:
     * {@link QiscusCore#clearUser()} right after it (refresh token off) clears the user before the
     * request runs on an io thread, and without its token the server would keep the device token on
     * that user. With refresh token on, clearUser sends logout in parallel and clears the user only
     * after logout answers, so the request normally still runs as the current user.
     */
    public Observable<Void> removeDeviceToken(String token) {
        String appId = null;
        String userId = null;
        String userToken = null;
        if (qiscusCore.hasSetupUser()) {
            String[] current = currentIdentity();
            appId = current[0];
            userId = current[1];
            userToken = current[2];
        }
        // null headers are left out: the interceptor then sends the current ones, as before
        return api.removeDeviceToken(appId, userToken, userId, QiscusHashMapUtil.removeFcmToken(token))
                .map(jsonElement -> null);
    }

    public Observable<Void> registerDeviceToken(String token, String packageId) {
        return api.registerFcmToken(QiscusHashMapUtil.registerFcmToken(token, packageId, Settings.Secure.getString(qiscusCore.getApps().getContentResolver(), Settings.Secure.ANDROID_ID)))
                .map(jsonElement -> null);
    }


    @Deprecated
    public Observable<Void> clearCommentsByRoomIds(List<Long> roomIds) {
        List<String> listOfRoomIds = new ArrayList<>();
        for (Long roomId : roomIds) {
            listOfRoomIds.add(String.valueOf(roomId));
        }
        return api.getChatRooms(QiscusHashMapUtil.getChatRooms(
                listOfRoomIds, null, false, false))
                .map(JsonElement::getAsJsonObject)
                .map(jsonObject -> jsonObject.get("results").getAsJsonObject())
                .map(jsonObject -> jsonObject.get("rooms_info").getAsJsonArray())
                .flatMap(Observable::from)
                .map(JsonElement::getAsJsonObject)
                .map(jsonObject -> jsonObject.get("unique_id").getAsString())
                .toList()
                .flatMap(this::clearCommentsByRoomUniqueIds);
    }

    @Deprecated
    public Observable<Void> clearCommentsByRoomUniqueIds(List<String> roomUniqueIds) {
        return api.clearChatRoomMessages(roomUniqueIds)
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.get("results").getAsJsonObject())
                .map(jsonResults -> jsonResults.get("rooms").getAsJsonArray())
                .flatMap(Observable::from)
                .map(JsonElement::getAsJsonObject)
                .doOnNext(json -> {
                    long roomId = json.get("id").getAsLong();
                    if (qiscusCore.getDataStore().deleteCommentsByRoomId(roomId)) {
                        EventBus.getDefault().post(new QiscusClearMessageEvent(roomId));
                    }
                })
                .toList()
                .map(qiscusChatRooms -> null);
    }

    public Observable<Void> clearMessagesByChatRoomIds(List<Long> roomIds) {
        List<String> listOfRoomIds = new ArrayList<>();
        for (Long roomId : roomIds) {
            listOfRoomIds.add(String.valueOf(roomId));
        }
        return api.getChatRooms(QiscusHashMapUtil.getChatRooms(
                listOfRoomIds, null, false, false))
                .map(JsonElement::getAsJsonObject)
                .map(jsonObject -> jsonObject.get("results").getAsJsonObject())
                .map(jsonObject -> jsonObject.get("rooms_info").getAsJsonArray())
                .flatMap(Observable::from)
                .map(JsonElement::getAsJsonObject)
                .map(jsonObject -> jsonObject.get("unique_id").getAsString())
                .toList()
                .flatMap(this::clearMessagesByChatRoomUniqueIds);
    }

    public Observable<Void> clearMessagesByChatRoomUniqueIds(List<String> roomUniqueIds) {
        return api.clearChatRoomMessages(roomUniqueIds)
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.get("results").getAsJsonObject())
                .map(jsonResults -> jsonResults.get("rooms").getAsJsonArray())
                .flatMap(Observable::from)
                .map(JsonElement::getAsJsonObject)
                .doOnNext(json -> {
                    long roomId = json.get("id").getAsLong();
                    if (qiscusCore.getDataStore().deleteCommentsByRoomId(roomId)) {
                        EventBus.getDefault().post(new QiscusClearMessageEvent(roomId));
                    }
                })
                .toList()
                .map(qiscusChatRooms -> null);
    }

    @Deprecated
    public Observable<List<QMessage>> deleteComments(List<String> commentUniqueIds,
                                                     boolean isHardDelete) {
        // isDeleteForEveryone => akan selalu true, karena deleteForMe deprecated
        return api.deleteComments(commentUniqueIds, true, isHardDelete)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> {
                    JsonObject jsonComment = jsonElement.getAsJsonObject();
                    return QiscusApiParser.parseQMessage(jsonElement, jsonComment.get("room_id").getAsLong());
                })
                .toList()
                .doOnNext(comments -> {
                    QAccount account = qiscusCore.getQiscusAccount();
                    QParticipant actor = new QParticipant();
                    actor.setId(account.getId());
                    actor.setName(account.getName());
                    actor.setAvatarUrl(account.getAvatarUrl());
                    actor.setExtras(account.getExtras());

                    List<QiscusDeleteCommentHandler.DeletedCommentsData.DeletedComment> deletedComments = new ArrayList<>();
                    for (QMessage comment : comments) {
                        deletedComments.add(new QiscusDeleteCommentHandler.DeletedCommentsData.DeletedComment(comment.getChatRoomId(),
                                comment.getUniqueId()));
                    }

                    QiscusDeleteCommentHandler.DeletedCommentsData deletedCommentsData
                            = new QiscusDeleteCommentHandler.DeletedCommentsData();
                    deletedCommentsData.setActor(actor);
                    deletedCommentsData.setHardDelete(isHardDelete);
                    deletedCommentsData.setDeletedComments(deletedComments);

                    qiscusCore.getDeleteCommentHandler().handle(deletedCommentsData);
                });
    }

    public Observable<List<QMessage>> deleteMessages(List<String> messageUniqueIds) {
        return api.deleteComments(messageUniqueIds, true, true)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> {
                    JsonObject jsonComment = jsonElement.getAsJsonObject();
                    return QiscusApiParser.parseQMessage(jsonElement, jsonComment.get("room_id").getAsLong());
                })
                .toList()
                .doOnNext(comments -> {
                    QAccount account = qiscusCore.getQiscusAccount();
                    QParticipant actor = new QParticipant();
                    actor.setId(account.getId());
                    actor.setName(account.getName());
                    actor.setAvatarUrl(account.getAvatarUrl());
                    actor.setExtras(account.getExtras());

                    List<QiscusDeleteCommentHandler.DeletedCommentsData.DeletedComment> deletedComments = new ArrayList<>();
                    for (QMessage comment : comments) {
                        deletedComments.add(new QiscusDeleteCommentHandler.DeletedCommentsData.DeletedComment(comment.getChatRoomId(),
                                comment.getUniqueId()));
                    }

                    QiscusDeleteCommentHandler.DeletedCommentsData deletedCommentsData
                            = new QiscusDeleteCommentHandler.DeletedCommentsData();
                    deletedCommentsData.setActor(actor);
                    deletedCommentsData.setHardDelete(true);
                    deletedCommentsData.setDeletedComments(deletedComments);

                    qiscusCore.getDeleteCommentHandler().handle(deletedCommentsData);
                });
    }

    @Deprecated
    public Observable<List<JSONObject>> getEvents(long startEventId) {
        return api.getEvents(startEventId)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("events").getAsJsonArray()))
                .map(jsonEvent -> {
                    try {
                        return new JSONObject(jsonEvent.toString());
                    } catch (JSONException e) {
                        return null;
                    }
                })
                .filter(jsonObject -> jsonObject != null)
                .doOnNext(qiscusCore.getPusherApi()::handleNotification)
                .toList();
    }

    public Observable<List<JSONObject>> synchronizeEvent(long lastEventId) {
        return api.getEvents(lastEventId)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("events").getAsJsonArray()))
                .map(jsonEvent -> {
                    try {
                        return new JSONObject(jsonEvent.toString());
                    } catch (JSONException e) {
                        return null;
                    }
                })
                .filter(jsonObject -> jsonObject != null)
                .doOnNext(qiscusCore.getPusherApi()::handleNotification)
                .toList();
    }

    public Observable<Long> getTotalUnreadCount() {
        return api.getTotalUnreadCount()
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.get("results").getAsJsonObject())
                .map(jsonResults -> jsonResults.get("total_unread_count").getAsLong());
    }

    @Deprecated
    public Observable<QChatRoom> addRoomMember(long roomId, List<String> emails) {
        return api.addRoomMember(QiscusHashMapUtil.addRoomMember(String.valueOf(roomId), emails))
                .flatMap(jsonElement -> getChatRoomInfo(roomId));
    }

    public Observable<QChatRoom> addParticipants(long roomId, List<String> userIds) {
        return api.addRoomMember(QiscusHashMapUtil.addRoomMember(String.valueOf(roomId), userIds))
                .flatMap(jsonElement -> getChatRoomInfo(roomId));
    }

    @Deprecated
    public Observable<QChatRoom> removeRoomMember(long roomId, List<String> userIds) {
        return api.removeRoomMember(QiscusHashMapUtil.removeRoomMember(String.valueOf(roomId), userIds))
                .flatMap(jsonElement -> getChatRoomInfo(roomId));
    }

    public Observable<QChatRoom> removeParticipants(long roomId, List<String> userIds) {
        return api.removeRoomMember(QiscusHashMapUtil.removeRoomMember(String.valueOf(roomId), userIds))
                .flatMap(jsonElement -> getChatRoomInfo(roomId));
    }


    public Observable<QUser> blockUser(String userId) {
        return api.blockUser(QiscusHashMapUtil.blockUser(userId))
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.getAsJsonObject("results"))
                .map(jsonResults -> jsonResults.getAsJsonObject("user"))
                .map(jsonAccount -> QiscusApiParser.parseQUser(jsonAccount));
    }

    public Observable<QUser> unblockUser(String userId) {
        return api.unblockUser(QiscusHashMapUtil.unblockUser(userId))
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.getAsJsonObject("results"))
                .map(jsonResults -> jsonResults.getAsJsonObject("user"))
                .map(jsonAccount -> QiscusApiParser.parseQUser(jsonAccount));
    }

    public Observable<List<QUser>> getBlockedUsers() {
        return getBlockedUsers(0, 100);
    }

    public Observable<List<QUser>> getBlockedUsers(long page, long limit) {
        return api.getBlockedUsers(page, limit)
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.getAsJsonObject("results"))
                .map(jsonResults -> jsonResults.getAsJsonArray("blocked_users"))
                .flatMap(Observable::from)
                .map(JsonElement::getAsJsonObject)
                .map(jsonAccount -> QiscusApiParser.parseQUser(jsonAccount))
                .toList();
    }

    @Deprecated
    public Observable<List<QParticipant>> getRoomMembers(String roomUniqueId, int offset,
                                                         MetaRoomMembersListener metaRoomMembersListener) {
        return getRoomMembers(roomUniqueId, offset, null, metaRoomMembersListener);
    }

    @Deprecated
    public Observable<List<QParticipant>> getRoomMembers(String roomUniqueId, int offset, String sorting,
                                                         MetaRoomMembersListener metaRoomMembersListener) {
        return api.getRoomParticipants(roomUniqueId, 0, 0, offset, sorting)
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.getAsJsonObject("results"))
                .doOnNext(jsonResults -> {
                    JsonObject meta = jsonResults.getAsJsonObject("meta");
                    if (metaRoomMembersListener != null) {
                        metaRoomMembersListener.onMetaReceived(
                                meta.get("current_offset").getAsInt(),
                                meta.get("per_page").getAsInt(),
                                meta.get("total").getAsInt()
                        );
                    }
                })
                .map(jsonResults -> jsonResults.getAsJsonArray("participants"))
                .flatMap(Observable::from)
                .map(JsonElement::getAsJsonObject)
                .map(QiscusApiParser::parseQiscusRoomMember)
                .toList();
    }

    public Observable<List<QParticipant>> getParticipants(String roomUniqueId, int page, int limit,
                                                          String sorting, MetaRoomParticipantsListener metaRoomParticipantListener) {
        return api.getRoomParticipants(roomUniqueId, page, limit, 0,
                sorting)
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.getAsJsonObject("results"))
                .doOnNext(jsonResults -> {
                    JsonObject meta = jsonResults.getAsJsonObject("meta");
                    if (metaRoomParticipantListener != null) {
                        metaRoomParticipantListener.onMetaReceived(
                                meta.get("current_page").getAsInt(),
                                meta.get("per_page").getAsInt(),
                                meta.get("total").getAsInt()
                        );
                    }
                })
                .map(jsonResults -> jsonResults.getAsJsonArray("participants"))
                .flatMap(Observable::from)
                .map(JsonElement::getAsJsonObject)
                .map(QiscusApiParser::parseQiscusRoomMember)
                .toList();
    }

    public Observable<List<QParticipant>> getParticipants(String roomUniqueId, int page, int limit, String sorting) {
        return api.getRoomParticipants(roomUniqueId, page, limit, 0, sorting)
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.getAsJsonObject("results"))
                .doOnNext(jsonResults -> {

                })
                .map(jsonResults -> jsonResults.getAsJsonArray("participants"))
                .flatMap(Observable::from)
                .map(JsonElement::getAsJsonObject)
                .map(QiscusApiParser::parseQiscusRoomMember)
                .toList();
    }

    public Observable<String> getMqttBaseUrl() {
        return Observable.create(subscriber -> {
            OkHttpClient httpClientLB;
            if (Build.VERSION.SDK_INT <= 19) {
                ConnectionSpec spec = new ConnectionSpec.Builder(ConnectionSpec.COMPATIBLE_TLS)
                        .supportsTlsExtensions(true)
                        .allEnabledTlsVersions()
                        .allEnabledCipherSuites()
                        .build();

                httpClientLB = new OkHttpClient.Builder()
                        .connectTimeout(60, TimeUnit.SECONDS)
                        .readTimeout(60, TimeUnit.SECONDS)
                        .addInterceptor(this::headersInterceptor)
                        .addInterceptor(this::rtoInterceptor)
                        .addInterceptor(
                                makeLoggingInterceptor(qiscusCore.getChatConfig().isEnableLog())
                        )
                        .connectionSpecs(Collections.singletonList(spec))
                        .build();

            } else {
                httpClientLB = new OkHttpClient.Builder()
                        .connectTimeout(60, TimeUnit.SECONDS)
                        .readTimeout(60, TimeUnit.SECONDS)
                        .addInterceptor(this::headersInterceptor)
                        .addInterceptor(this::rtoInterceptor)
                        .addInterceptor(
                                makeLoggingInterceptor(qiscusCore.getChatConfig().isEnableLog())
                        )
                        .build();
            }

            String url = qiscusCore.getBaseURLLB();
            Request okHttpRequest = new Request.Builder().url(url).build();
            try {
                Response response = httpClientLB.newCall(okHttpRequest).execute();
                JSONObject jsonResponse = new JSONObject(response.body().string());
                String node = jsonResponse.getString("node");
                subscriber.onNext(node);
                subscriber.onCompleted();
            } catch (IOException | JSONException e) {
                e.printStackTrace();
            }
        }, Emitter.BackpressureMode.BUFFER);
    }

    public Observable<List<QUser>> getUsers(String searchUsername) {
        return getUsers(searchUsername, 0, 100);
    }

    @Deprecated
    public Observable<List<QUser>> getUsers(long page, long limit, String query) {
        return api.getUserList(page, limit, "username asc", query)
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.getAsJsonObject("results"))
                .map(jsonResults -> jsonResults.getAsJsonArray("users"))
                .flatMap(Observable::from)
                .map(JsonElement::getAsJsonObject)
                .map(jsonAccount -> QiscusApiParser.parseQUser(jsonAccount))
                .toList();
    }

    public Observable<List<QUser>> getUsers(String searchUsername, long page, long limit) {
        return api.getUserList(page, limit, "username asc", searchUsername)
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.getAsJsonObject("results"))
                .map(jsonResults -> jsonResults.getAsJsonArray("users"))
                .flatMap(Observable::from)
                .map(JsonElement::getAsJsonObject)
                .map(jsonAccount -> QiscusApiParser.parseQUser(jsonAccount))
                .toList();
    }

    public Observable<Void> eventReport(String moduleName, String event, String message) {
        return api.eventReport(QiscusHashMapUtil.eventReport(moduleName, event, message))
                .map(jsonElement -> null);
    }

    public Observable<QiscusAppConfig> getAppConfig() {
        return api.getAppConfig()
                .map(QiscusApiParser::parseQiscusAppConfig);

    }

//    public Observable<QiscusRealtimeStatus> getRealtimeStatus(String topic) {
//        return api.getRealtimeStatus(QiscusHashMapUtil.getRealtimeStatus(topic))
//                .map(QiscusApiParser::parseQiscusRealtimeStatus);
//    }

    public Observable<List<QiscusChannels>> getChannels() {
        return api.getChannels()
                .map(QiscusApiParser::parseQiscusChannels);
    }

    public Observable<List<QiscusChannels>> getChannelsInfo(List<String> uniqueIds) {
        return api.getChannelsInfo(QiscusHashMapUtil.getChannelsInfo(uniqueIds))
                .map(QiscusApiParser::parseQiscusChannels);
    }

    public Observable<List<QiscusChannels>> joinChannels(List<String> uniqueIds) {
        return api.joinChannels(QiscusHashMapUtil.joinChannels(uniqueIds))
                .map(QiscusApiParser::parseQiscusChannels);
    }

    public Observable<List<QiscusChannels>> leaveChannels(List<String> uniqueIds) {
        return api.leaveChannels(QiscusHashMapUtil.leaveChannels(uniqueIds))
                .map(QiscusApiParser::parseQiscusChannels);
    }

    public Observable<List<QUserPresence>> getUsersPresence(List<String> userIds) {
        return api.getUsersPresence(QiscusHashMapUtil.getUsersPresence(userIds))
                .map(QiscusApiParser::parseQUsersPresence);
    }

    public Observable<List<QMessage>> getFileList(List<Long> roomIds, String fileType, String userId,
                                                       List<String> includeExtensions, List<String> excludeExtensions,
                                                       int page, int limit) {

        List<String> listOfRoomIds = new ArrayList<>();

        if (roomIds != null) {
            for (Long roomId : roomIds) {
                listOfRoomIds.add(String.valueOf(roomId));
            }
        }

        return api.fileList(QiscusHashMapUtil.fileList(listOfRoomIds, fileType, userId, includeExtensions, excludeExtensions, page, limit))
                .map(QiscusApiParser::parseFileListAndSearchMessage);
    }

    public Observable<List<QMessage>> searchMessage(String query, List<Long> roomIds,
                                                         String userId, List<String> type, int page, int limit) {
        List<String> listOfRoomIds = new ArrayList<>();
        for (Long roomId : roomIds) {
            listOfRoomIds.add(String.valueOf(roomId));
        }

        if (userId != null) {
            return api.searchMessage(QiscusHashMapUtil.searchMessage(query, listOfRoomIds, userId, type, null, page, limit))
                    .map(QiscusApiParser::parseFileListAndSearchMessage);
        } else {
            return api.searchMessage(QiscusHashMapUtil.searchMessage(query, listOfRoomIds, null, type, null, page, limit))
                    .map(QiscusApiParser::parseFileListAndSearchMessage);
        }
    }

    public Observable<List<QMessage>> searchMessage(String query, List<Long> roomIds,
                                                         String userId, List<String> type,
                                                         QChatRoom.RoomType roomType, int page, int limit) {
        List<String> listOfRoomIds = new ArrayList<>();
        for (Long roomId : roomIds) {
            listOfRoomIds.add(String.valueOf(roomId));
        }

        if (userId != null) {
            return api.searchMessage(QiscusHashMapUtil.searchMessage(query, listOfRoomIds, userId, type, roomType, page, limit))
                    .map(QiscusApiParser::parseFileListAndSearchMessage);
        } else {
            return api.searchMessage(QiscusHashMapUtil.searchMessage(query, listOfRoomIds, null, type, roomType, page, limit))
                    .map(QiscusApiParser::parseFileListAndSearchMessage);
        }
    }

    public Observable<Long> getRoomUnreadCount() {
        return api.getRoomUnreadCount(qiscusCore.getToken())
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.getAsJsonObject("results"))
                .map(jsonResults -> jsonResults.get("total_unread_count").getAsLong());

    }

    public Observable<QiscusRefreshToken> refreshToken(String userId, String refreshToken) {
        if (refreshToken == null) {
            throw new IllegalArgumentException("you need to logout first, and relogin");
        }

        return api.refreshToken(QiscusHashMapUtil.refreshToken(userId, refreshToken))
                .map(JsonElement::getAsJsonObject)
                .map(QiscusApiParser::parseRefreshToken);
    }


    public Observable<JsonObject> logout(String userId, String token) {
        return api.logout(QiscusHashMapUtil.logout(userId, token))
                .map(JsonElement::getAsJsonObject);
    }

    /**
     * One-time token for the Phoenix realtime gateway socket. Every connect and reconnect needs a
     * NEW token, never cache the result. Emits an error when the response has no token.
     */
    public Observable<String> getRealtimeToken() {
        return api.getRealtimeToken()
                .map(QiscusApiParser::parseRealtimeToken)
                .map(token -> {
                    if (token == null) {
                        throw new IllegalStateException("realtime_token response has no token");
                    }
                    return token;
                });
    }

    /**
     * Token that authorizes joining one room channel on the Phoenix realtime gateway.
     */
    public Observable<String> getRealtimeRoomToken(long roomId) {
        return api.getRealtimeRoomToken(roomId)
                .map(QiscusApiParser::parseRealtimeToken)
                .map(token -> {
                    if (token == null) {
                        throw new IllegalStateException("realtime_room_token response has no token");
                    }
                    return token;
                });
    }

    public Observable<QiscusMQTT> getMQTT() {
        return api.getMQTT()
                .map(QiscusApiParser::parseMQTT);
    }


    private interface Api {

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/event_report")
        Observable<JsonElement> eventReport(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/auth/nonce")
        Observable<JsonElement> requestNonce();

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/auth/verify_identity_token")
        Observable<JsonElement> login(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/login_or_register")
        Observable<JsonElement> loginOrRegister(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @PATCH("api/v2/mobile/my_profile")
        Observable<JsonElement> updateProfile(
                @Body HashMap<String, Object> data
        );

        @GET("api/v2/mobile/my_profile")
        Observable<JsonElement> getUserData(
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/get_or_create_room_with_target")
        Observable<JsonElement> createOrGetChatRoom(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/create_room")
        Observable<JsonElement> createGroupChatRoom(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/get_or_create_room_with_unique_id")
        Observable<JsonElement> createOrGetGroupChatRoom(
                @Body HashMap<String, Object> data
        );

        @GET("api/v2/mobile/get_room_by_id")
        Observable<JsonElement> getChatRoom(
                @Query("id") long roomId
        );

        @GET("api/v2/mobile/load_comments")
        Observable<JsonElement> getComments(
                @Query("topic_id") long roomId,
                @Query("last_comment_id") Long lastCommentId,
                @Query("after") boolean after,
                @Query("limit") int limit
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/post_comment")
        Observable<JsonElement> postComment(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/update_message")
        Observable<JsonElement> postUpdateComment(
                @Body HashMap<String, Object> data
        );

        @GET("api/v2/mobile/sync")
        Observable<JsonElement> sync(
                @Query("last_received_comment_id") long lastCommentId
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/update_room")
        Observable<JsonElement> updateChatRoom(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/update_comment_status")
        Observable<JsonElement> updateCommentStatus(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/set_user_device_token")
        Observable<JsonElement> registerFcmToken(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/remove_user_device_token")
        Observable<JsonElement> removeDeviceToken(
                @Header(HEADER_APP_ID) String appId,
                @Header(HEADER_TOKEN) String token,
                @Header(HEADER_USER_EMAIL) String userId,
                @Body HashMap<String, Object> data
        );

        @GET("api/v2/mobile/user_rooms")
        Observable<JsonElement> getChatRooms(
                @Query("page") int page,
                @Query("limit") int limit,
                @Query("show_participants") boolean showParticipants,
                @Query("show_empty") boolean showEmpty,
                @Query("room_type")  String roomType,
                @Query("show_removed") boolean showRemoved
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/rooms_info")
        Observable<JsonElement> getChatRooms(
                @Body HashMap<String, Object> data
        );

        @DELETE("api/v2/mobile/clear_room_messages")
        Observable<JsonElement> clearChatRoomMessages(
                @Query("room_channel_ids[]") List<String> roomUniqueIds
        );

        @DELETE("api/v2/mobile/delete_messages")
        Observable<JsonElement> deleteComments(
                @Query("unique_ids[]") List<String> commentUniqueIds,
                @Query("is_delete_for_everyone") boolean isDeleteForEveryone,
                @Query("is_hard_delete") boolean isHardDelete
        );

        @GET("api/v2/mobile/sync_event")
        Observable<JsonElement> getEvents(
                @Query("start_event_id") long startEventId
        );

        @GET("api/v2/mobile/total_unread_count")
        Observable<JsonElement> getTotalUnreadCount();

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/add_room_participants")
        Observable<JsonElement> addRoomMember(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/remove_room_participants")
        Observable<JsonElement> removeRoomMember(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("/api/v2/mobile/block_user")
        Observable<JsonElement> blockUser(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("/api/v2/mobile/unblock_user")
        Observable<JsonElement> unblockUser(
                @Body HashMap<String, Object> data
        );

        @GET("/api/v2/mobile/get_blocked_users")
        Observable<JsonElement> getBlockedUsers(
                @Query("page") long page,
                @Query("limit") long limit
        );

        @GET("/api/v2/mobile/room_participants")
        Observable<JsonElement> getRoomParticipants(
                @Query("room_unique_id") String roomUniqId,
                @Query("page") int page,
                @Query("limit") int limit,
                @Query("offset") int offset,
                @Query("sorting") String sorting
        );

        @GET("/api/v2/mobile/get_user_list")
        Observable<JsonElement> getUserList(
                @Query("page") long page,
                @Query("limit") long limit,
                @Query("order_query") String orderQuery,
                @Query("query") String query
        );

        @GET("api/v2/mobile/config")
        Observable<JsonElement> getAppConfig();

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/realtime")
        Observable<JsonElement> getRealtimeStatus(
                @Body HashMap<String, Object> data
        );

        @GET("api/v2/mobile/channels")
        Observable<JsonElement> getChannels();

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/channels/info")
        Observable<JsonElement> getChannelsInfo(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/channels/join")
        Observable<JsonElement> joinChannels(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/channels/leave")
        Observable<JsonElement> leaveChannels(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/users/status")
        Observable<JsonElement> getUsersPresence(
                @Body HashMap<String, Object> data
        );

        @GET("api/v2/mobile/get_room_unread_count")
        Observable<JsonElement> getRoomUnreadCount(
                @Query("token") String token
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/file_list")
        Observable<JsonElement> fileList(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/search")
        Observable<JsonElement> searchMessage(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/mobile/refresh_user_token")
        Observable<JsonElement> refreshToken(
                @Body HashMap<String, Object> data
        );

        @Headers("Content-Type: application/json")
        @POST("api/v2/sdk/logout")
        Observable<JsonElement> logout(
                @Body HashMap<String, Object> data
        );

        @GET("api/v2/mobile/mqtt_config")
        Observable<JsonElement> getMQTT(
        );

        @GET("api/v2/mobile/realtime_token")
        Observable<JsonElement> getRealtimeToken();

        @GET("api/v2/mobile/realtime_room_token")
        Observable<JsonElement> getRealtimeRoomToken(
                @Query("room_id") long roomId
        );

    }

    public interface MetaRoomMembersListener {
        void onMetaReceived(int currentOffset, int perPage, int total);
    }

    public interface MetaRoomParticipantsListener {
        void onMetaReceived(int currentPage, int perPage, int total);
    }

    public interface ProgressListener {
        void onProgress(long total);
    }

    private static class CountingFileRequestBody extends RequestBody {
        private static final int SEGMENT_SIZE = 2048;
        private static final int IGNORE_FIRST_NUMBER_OF_WRITE_TO_CALL = 0;
        private final File file;
        private final ProgressListener progressListener;
        private int numWriteToCall = -1;
        private QiscusCore qiscusCore;

        private CountingFileRequestBody(QiscusCore qiscusCore, File file, ProgressListener progressListener) {
            this.qiscusCore = qiscusCore;
            this.file = file;
            this.progressListener = progressListener;
        }

        @Override
        public MediaType contentType() {
            return MediaType.parse("application/octet-stream");
        }

        @Override
        public long contentLength() throws IOException {
            return file.length();
        }

        @Override
        public void writeTo(@NonNull BufferedSink sink) throws IOException {
            numWriteToCall++;

            Source source = null;
            try {
                source = Okio.source(file);
                long total = 0;
                long read;

                while ((read = source.read(sink.buffer(), SEGMENT_SIZE)) != -1) {
                    total += read;
                    sink.flush();

                    if (qiscusCore.getChatConfig().isEnableLog()) {
                        /**
                         * When we use HttpLoggingInterceptor,
                         * we have issue with progress update not valid.
                         * So we must check, first call is to HttpLoggingInterceptor
                         * second call is to request
                         */
                        if (numWriteToCall > IGNORE_FIRST_NUMBER_OF_WRITE_TO_CALL) {
                            progressListener.onProgress(total);
                        }
                    } else {
                        progressListener.onProgress(total);
                    }


                }
            } finally {
                if (source != null) {
                    try {
                        source.close();
                    } catch (RuntimeException rethrown) {
                        throw rethrown;
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }
}