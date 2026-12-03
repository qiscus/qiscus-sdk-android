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

import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.core.util.Pair;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.qiscus.sdk.chat.core.BuildConfig;
import com.qiscus.sdk.chat.core.QiscusCore;
import com.qiscus.sdk.chat.core.R;
import com.qiscus.sdk.chat.core.data.model.QUserPresence;
import com.qiscus.sdk.chat.core.data.model.QiscusAccount;
import com.qiscus.sdk.chat.core.data.model.QiscusAppConfig;
import com.qiscus.sdk.chat.core.data.model.QiscusChannels;
import com.qiscus.sdk.chat.core.data.model.QiscusChatRoom;
import com.qiscus.sdk.chat.core.data.model.QiscusComment;
import com.qiscus.sdk.chat.core.data.model.QiscusMQTT;
import com.qiscus.sdk.chat.core.data.model.QiscusNonce;
import com.qiscus.sdk.chat.core.data.model.QiscusRefreshToken;
import com.qiscus.sdk.chat.core.data.model.QiscusRoomMember;
import com.qiscus.sdk.chat.core.event.QiscusClearCommentsEvent;
import com.qiscus.sdk.chat.core.event.QiscusCommentSentEvent;
import com.qiscus.sdk.chat.core.event.QiscusCommentUpdateEvent;
import com.qiscus.sdk.chat.core.util.BuildVersionUtil;
import com.qiscus.sdk.chat.core.util.QiscusAndroidUtil;
import com.qiscus.sdk.chat.core.util.QiscusDateUtil;
import com.qiscus.sdk.chat.core.util.QiscusErrorLogger;
import com.qiscus.sdk.chat.core.util.QiscusFileUtil;
import com.qiscus.sdk.chat.core.util.QiscusHashMapUtil;
import com.qiscus.sdk.chat.core.util.QiscusLogger;
import com.qiscus.sdk.chat.core.util.QiscusTextUtil;

import org.greenrobot.eventbus.EventBus;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Executors;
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
import retrofit2.Retrofit;
import retrofit2.adapter.rxjava.RxJavaCallAdapterFactory;
import retrofit2.converter.gson.GsonConverterFactory;
import retrofit2.http.Body;
import retrofit2.http.DELETE;
import retrofit2.http.GET;
import retrofit2.http.Headers;
import retrofit2.http.PATCH;
import retrofit2.http.POST;
import retrofit2.http.Query;
import rx.Emitter;
import rx.Observable;
import rx.android.schedulers.AndroidSchedulers;
import rx.exceptions.OnErrorThrowable;
import rx.schedulers.Schedulers;

/**
 * Created on : August 18, 2016
 * Author     : zetbaitsu
 * Name       : Zetra
 * GitHub     : https://github.com/zetbaitsu
 */
public enum QiscusApi {
    INSTANCE;
    private OkHttpClient httpClient;
    private Api api;
    private String baseUrl;

    QiscusApi() {
        baseUrl = QiscusCore.getAppServer();

        if (Build.VERSION.SDK_INT <= 19) {
            ConnectionSpec spec = new ConnectionSpec.Builder(ConnectionSpec.COMPATIBLE_TLS)
                    .supportsTlsExtensions(true)
                    .allEnabledTlsVersions()
                    .allEnabledCipherSuites()
                    .build();

            httpClient = new OkHttpClient.Builder()
                    .connectTimeout(60, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .addInterceptor(QiscusInterceptor::headersInterceptor)
                    .addInterceptor(QiscusInterceptor::RTOInterceptor)
                    .addInterceptor(
                            QiscusInterceptor.makeLoggingInterceptor(
                                    QiscusCore.getChatConfig().isEnableLog()
                            )
                    )
                    .connectionSpecs(Collections.singletonList(spec))
                    .build();

        } else {
            httpClient = new OkHttpClient.Builder()
                    .connectionSpecs(Arrays.asList(
                            ConnectionSpec.MODERN_TLS,
                            ConnectionSpec.COMPATIBLE_TLS
                    ))
                    .protocols(Arrays.asList(
                            Protocol.HTTP_2,
                            Protocol.HTTP_1_1
                    ))
                    .connectTimeout(60, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .addInterceptor(QiscusInterceptor::headersInterceptor)
                    .addInterceptor(QiscusInterceptor::RTOInterceptor)
                    .addInterceptor(
                            QiscusInterceptor.makeLoggingInterceptor(
                                    QiscusCore.getChatConfig().isEnableLog()
                            )
                    )
                    .build();
        }

        api = new Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(httpClient)
                .addConverterFactory(GsonConverterFactory.create())
                .addCallAdapterFactory(RxJavaCallAdapterFactory.create())
                .build()
                .create(Api.class);
    }

    public static QiscusApi getInstance() {
        return INSTANCE;
    }

    public void reInitiateInstance() {
        baseUrl = QiscusCore.getAppServer();

        if (Build.VERSION.SDK_INT <= 19) {
            ConnectionSpec spec = new ConnectionSpec.Builder(ConnectionSpec.COMPATIBLE_TLS)
                    .supportsTlsExtensions(true)
                    .allEnabledTlsVersions()
                    .allEnabledCipherSuites()
                    .build();

            httpClient = new OkHttpClient.Builder()
                    .connectTimeout(60, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .addInterceptor(QiscusInterceptor::headersInterceptor)
                    .addInterceptor(QiscusInterceptor::RTOInterceptor)
                    .addInterceptor(
                            QiscusInterceptor.makeLoggingInterceptor(
                                    QiscusCore.getChatConfig().isEnableLog()
                            )
                    )
                    .connectionSpecs(Collections.singletonList(spec))
                    .build();

        } else {
            httpClient = new OkHttpClient.Builder()
                    .connectTimeout(60, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .addInterceptor(QiscusInterceptor::headersInterceptor)
                    .addInterceptor(QiscusInterceptor::RTOInterceptor)
                    .addInterceptor(
                            QiscusInterceptor.makeLoggingInterceptor(
                                    QiscusCore.getChatConfig().isEnableLog()
                            )
                    )
                    .build();
        }

        try {
            api = new Retrofit.Builder()
                    .baseUrl(baseUrl)
                    .client(httpClient)
                    .addConverterFactory(GsonConverterFactory.create())
                    .addCallAdapterFactory(RxJavaCallAdapterFactory.create())
                    .build()
                    .create(Api.class);
        } catch (IllegalArgumentException e) {
            QiscusErrorLogger.print(e);
            return;
        }

    }

    /*private Response headersInterceptor(Interceptor.Chain chain) throws IOException {
        Request.Builder builder = chain.request().newBuilder();
        JSONObject jsonCustomHeader = QiscusCore.getCustomHeader();

        builder.addHeader("QISCUS-SDK-APP-ID", QiscusCore.getAppId());
        builder.addHeader("QISCUS-SDK-TOKEN", QiscusCore.hasSetupUser() ? QiscusCore.getToken() : "");
        builder.addHeader("QISCUS-SDK-USER-EMAIL", QiscusCore.hasSetupUser() ? QiscusCore.getQiscusAccount().getEmail() : "");
        if (QiscusCore.getIsBuiltIn()) {
            builder.addHeader("QISCUS-SDK-VERSION", "ANDROID_" +
                    BuildConfig.CHAT_BUILT_IN_VERSION_MAJOR + "." +
                    BuildConfig.CHAT_BUILT_IN_VERSION_MINOR + "." +
                    BuildConfig.CHAT_BUILT_IN_VERSION_PATCH);
        } else {
            builder.addHeader("QISCUS-SDK-VERSION", "ANDROID_" +
                    BuildConfig.CHAT_CORE_VERSION_MAJOR + "." +
                    BuildConfig.CHAT_CORE_VERSION_MINOR + "." +
                    BuildConfig.CHAT_CORE_VERSION_PATCH);
        }
        builder.addHeader("QISCUS-SDK-PLATFORM", "ANDROID");
        builder.addHeader("QISCUS-SDK-DEVICE-BRAND", Build.MANUFACTURER);
        builder.addHeader("QISCUS-SDK-DEVICE-MODEL", Build.MODEL);
        builder.addHeader("QISCUS-SDK-DEVICE-OS-VERSION", BuildVersionUtil.OS_VERSION_NAME);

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
        Request req = builder.build();

        return chain.proceed(req);
    }

    private HttpLoggingInterceptor makeLoggingInterceptor(boolean isDebug) {
        HttpLoggingInterceptor logging = new HttpLoggingInterceptor();
        logging.setLevel(isDebug ? HttpLoggingInterceptor.Level.BODY : HttpLoggingInterceptor.Level.NONE);
        return logging;
    }*/

    @Deprecated
    public Observable<QiscusNonce> requestNonce() {
        if (QiscusCore.hasSetupUser()){
            QiscusCore.clearData();
        }
        return api.requestNonce().map(QiscusApiParser::parseNonce);
    }

    public Observable<QiscusNonce> getJWTNonce() {
        if (QiscusCore.hasSetupUser()){
            QiscusCore.clearData();
        }
        return api.requestNonce().map(QiscusApiParser::parseNonce);
    }

    @Deprecated
    public Observable<QiscusAccount> login(String token) {
        return api.login(QiscusHashMapUtil.login(token)).map(QiscusApiParser::parseQiscusAccount);
    }

    public Observable<QiscusAccount> setUserWithIdentityToken(String token) {
        return api.login(QiscusHashMapUtil.login(token)).map(QiscusApiParser::parseQiscusAccount);
    }

    @Deprecated
    public Observable<QiscusAccount> loginOrRegister(String email, String password, String username, String avatarUrl) {
        return loginOrRegister(email, password, username, avatarUrl, null);
    }

    @Deprecated
    public Observable<QiscusAccount> loginOrRegister(String email, String password, String username, String avatarUrl, JSONObject extras) {
        if (QiscusCore.hasSetupUser()){
            QiscusCore.clearData();
        }

        return api.loginOrRegister(QiscusHashMapUtil.loginOrRegister(
                email, password, username, avatarUrl, extras == null ? null : extras.toString()
        ))
                .map(QiscusApiParser::parseQiscusAccount);
    }

    public Observable<QiscusAccount> setUser(String userId, String userKey, String username, String avatarURL, JSONObject extras) {
        if (QiscusCore.hasSetupUser()){
            QiscusCore.clearData();
        }

        return api.loginOrRegister(QiscusHashMapUtil.loginOrRegister(
                userId, userKey, username, avatarURL, extras == null ? null : extras.toString()))
                .map(QiscusApiParser::parseQiscusAccount);
    }

    @Deprecated
    public Observable<QiscusAccount> updateProfile(String username, String avatarUrl) {
        return updateProfile(username, avatarUrl, null);
    }

    public Observable<QiscusAccount> updateUser(String name, String avatarURL) {
        return updateUser(name, avatarURL, null);
    }

    @Deprecated
    public Observable<QiscusAccount> updateProfile(String username, String avatarUrl, JSONObject extras) {
        return api.updateProfile(QiscusHashMapUtil.updateProfile(
                username, avatarUrl, extras == null ? null : extras.toString()))
                .map(QiscusApiParser::parseQiscusAccountWithoutToken);
    }

    public Observable<QiscusAccount> updateUser(String name, String avatarURL, JSONObject extras) {
        return api.updateProfile(QiscusHashMapUtil.updateProfile(
                name, avatarURL, extras == null ? null : extras.toString()))
                .map(QiscusApiParser::parseQiscusAccountWithoutToken);
    }

    public Observable<QiscusAccount> getUserData() {
        return api.getUserData()
                .map(QiscusApiParser::parseQiscusAccount);
    }

    @Deprecated
    public Observable<QiscusChatRoom> getChatRoom(String withEmail, JSONObject options) {
        return api.createOrGetChatRoom(QiscusHashMapUtil.getChatRoom(Collections.singletonList(withEmail),
                options == null ? null : options.toString()))
                .map(QiscusApiParser::parseQiscusChatRoom);
    }

    public Observable<QiscusChatRoom> chatUser(String userId, JSONObject extras) {
        return api.createOrGetChatRoom(QiscusHashMapUtil.getChatRoom(Collections.singletonList(userId),
                extras == null ? null : extras.toString()))
                .map(QiscusApiParser::parseQiscusChatRoom);
    }

    @Deprecated
    public Observable<QiscusChatRoom> createGroupChatRoom(String name, List<String> emails, String avatarUrl, JSONObject options) {
        return api.createGroupChatRoom(QiscusHashMapUtil.createGroupChatRoom(
                name, emails, avatarUrl, options == null ? null : options.toString()))
                .map(QiscusApiParser::parseQiscusChatRoom);
    }

    public Observable<QiscusChatRoom> createGroupChat(String name, List<String> userIds, String avatarURL, JSONObject extras) {
        return api.createGroupChatRoom(QiscusHashMapUtil.createGroupChatRoom(
                name, userIds, avatarURL, extras == null ? null : extras.toString()))
                .map(QiscusApiParser::parseQiscusChatRoom);
    }

    @Deprecated
    public Observable<QiscusChatRoom> getGroupChatRoom(String uniqueId, String name, String avatarUrl, JSONObject options) {
        return api.createOrGetGroupChatRoom(QiscusHashMapUtil.getGroupChatRoom(
                uniqueId, name, avatarUrl, options == null ? null : options.toString()))
                .map(QiscusApiParser::parseQiscusChatRoom);
    }

    public Observable<QiscusChatRoom> createChannel(String uniqueId, String name, String avatarURL, JSONObject extras) {
        return api.createOrGetGroupChatRoom(QiscusHashMapUtil.getGroupChatRoom(
                uniqueId, name, avatarURL, extras == null ? null : extras.toString()))
                .map(QiscusApiParser::parseQiscusChatRoom);
    }

    public Observable<QiscusChatRoom> getChannel(String uniqueId) {
        return api.createOrGetGroupChatRoom(QiscusHashMapUtil.getGroupChatRoom(
                uniqueId, null, null, null))
                .map(QiscusApiParser::parseQiscusChatRoom);
    }

    @Deprecated
    public Observable<QiscusChatRoom> getChatRoom(long roomId) {
        return api.getChatRooms(QiscusHashMapUtil.getChatRooms(
                Collections.singletonList(String.valueOf(roomId)), new ArrayList<>(), true, false))
                .map(QiscusApiParser::parseQiscusChatRoomInfo)
                .flatMap(Observable::from)
                .take(1);
    }

    public Observable<QiscusChatRoom> getChatRoomInfo(long roomId) {
        return api.getChatRooms(QiscusHashMapUtil.getChatRooms(
                Collections.singletonList(String.valueOf(roomId)), new ArrayList<>(), true, false))
                .map(QiscusApiParser::parseQiscusChatRoomInfo)
                .flatMap(Observable::from)
                .take(1);
    }

    @Deprecated
    public Observable<Pair<QiscusChatRoom, List<QiscusComment>>> getChatRoomComments(long roomId) {
        return api.getChatRoom(roomId)
                .map(QiscusApiParser::parseQiscusChatRoomWithComments);
    }

    public Observable<Pair<QiscusChatRoom, List<QiscusComment>>> getChatRoomWithMessages(long roomId) {
        return api.getChatRoom(roomId)
                .map(QiscusApiParser::parseQiscusChatRoomWithComments);
    }

    @Deprecated
    public Observable<List<QiscusChatRoom>> getChatRooms(int page, int limit, boolean showMembers) {
        return api.getChatRooms(page, limit, showMembers, false, null, false)
                .map(QiscusApiParser::parseQiscusChatRoomInfo);
    }

    public Observable<List<QiscusChatRoom>> getAllChatRooms(boolean showParticipant, boolean showRemoved,
                                                            boolean showEmpty, int page, int limit) {
        return api.getChatRooms(page, limit, showParticipant, showEmpty, null, showRemoved)
                .map(QiscusApiParser::parseQiscusChatRoomInfo);
    }

    public Observable<List<QiscusChatRoom>> getAllChatRooms(boolean showParticipant, boolean showRemoved,
                                                            boolean showEmpty, QiscusChatRoom.RoomType roomType, int page, int limit) {
        String type = "all";
        if (roomType != null) {
            if (roomType == QiscusChatRoom.RoomType.SINGLE) {
                type = "single";
            } else if (roomType == QiscusChatRoom.RoomType.GROUP) {
                type = "group";
            } else if (roomType == QiscusChatRoom.RoomType.CHANNEL)  {
                type = "public_channel";
            }
        }

        return api.getChatRooms(page, limit, showParticipant, showEmpty, type, showRemoved)
                .map(QiscusApiParser::parseQiscusChatRoomInfo);
    }

    @Deprecated
    public Observable<List<QiscusChatRoom>> getChatRooms(List<Long> roomIds, List<String> uniqueIds, boolean showMembers) {
        List<String> listOfRoomIds = new ArrayList<>();
        for (Long roomId : roomIds) {
            listOfRoomIds.add(String.valueOf(roomId));
        }
        return api.getChatRooms(QiscusHashMapUtil.getChatRooms(
                listOfRoomIds, uniqueIds, showMembers, false))
                .map(QiscusApiParser::parseQiscusChatRoomInfo);
    }

    public Observable<List<QiscusChatRoom>> getChatRoomsWithUniqueIds(List<String> uniqueIds,
                                                                      boolean showRemoved, boolean showParticipant) {
        return api.getChatRooms(QiscusHashMapUtil.getChatRooms(
                null, uniqueIds, showParticipant, showRemoved))
                .map(QiscusApiParser::parseQiscusChatRoomInfo);
    }

    public Observable<List<QiscusChatRoom>> getChatRooms(List<Long> roomIds, boolean showRemoved, boolean showParticipant) {
        List<String> listOfRoomIds = new ArrayList<>();
        for (Long roomId : roomIds) {
            listOfRoomIds.add(String.valueOf(roomId));
        }
        return api.getChatRooms(QiscusHashMapUtil.getChatRooms(
                listOfRoomIds, null, showParticipant, showRemoved))
                .map(QiscusApiParser::parseQiscusChatRoomInfo);
    }

    @Deprecated
    public Observable<QiscusComment> getComments(long roomId, long lastCommentId) {
        Long lastCommenID = lastCommentId;
        if (lastCommenID == 0) {
            lastCommenID = null;
        }

        return api.getComments(roomId, lastCommenID, false, 20)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> QiscusApiParser.parseQiscusComment(jsonElement, roomId));
    }

    @Deprecated
    public Observable<QiscusComment> getCommentsAfter(long roomId, long lastCommentId) {
        Long lastCommentID = lastCommentId;
        if (lastCommentID == 0) {
            lastCommentID = null;
        }

        return api.getComments(roomId, lastCommentID, true, 20)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> QiscusApiParser.parseQiscusComment(jsonElement, roomId));
    }

    public Observable<QiscusComment> getPreviousMessagesById(long roomId, int limit, long messageId) {
        Long messageID = messageId;
        if (messageID == 0) {
            messageID = null;
        }

        return api.getComments(roomId, messageID, false, limit)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> QiscusApiParser.parseQiscusComment(jsonElement, roomId));
    }

    public Observable<QiscusComment> getPreviousMessagesById(long roomId, int limit) {
        return api.getComments(roomId, null, false, limit)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> QiscusApiParser.parseQiscusComment(jsonElement, roomId));
    }

    public Observable<QiscusComment> getNextMessagesById(long roomId, int limit, long messageId) {
        Long messageID = messageId;
        if (messageID == 0) {
            messageID = null;
        }

        return api.getComments(roomId, messageID, true, limit)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> QiscusApiParser.parseQiscusComment(jsonElement, roomId));
    }

    public Observable<QiscusComment> getNextMessagesById(long roomId, int limit) {
        return api.getComments(roomId, null, true, limit)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> QiscusApiParser.parseQiscusComment(jsonElement, roomId));
    }

    public Observable<QiscusComment> updateMessage(QiscusComment message) {

        return api.postUpdateComment(QiscusHashMapUtil.updateComment(message))
                .map(jsonElement -> {
                    QiscusLogger.print("Update Comment...");
                    return message;
                })
                .doOnNext(comment -> EventBus.getDefault().post(new QiscusCommentUpdateEvent(comment)));
    }

    @Deprecated
    public Observable<QiscusComment> postComment(QiscusComment qiscusComment) {
        if (qiscusComment.getType() == QiscusComment.Type.REPLY) {
            if (qiscusComment.getExtraPayload() != null && !qiscusComment.getExtraPayload().equals("")) {
                try {
                    JSONObject payload = new JSONObject(qiscusComment.getExtraPayload());
                    if (payload.optString("replied_comment_type").equals("system_event")) {
                        return  Observable.error(new Error("can't reply on system_event type"));
                    }
                } catch (JSONException e) {
                    e.printStackTrace();
                }
            }

        }

        QiscusCore.getChatConfig().getCommentSendingInterceptor().sendComment(qiscusComment);
        return api.postComment(QiscusHashMapUtil.postComment(qiscusComment))
                .map(jsonElement -> {
                    JsonObject jsonComment = jsonElement.getAsJsonObject()
                            .get("results").getAsJsonObject().get("comment").getAsJsonObject();
                    qiscusComment.setId(jsonComment.get("id").getAsLong());
                    qiscusComment.setCommentBeforeId(jsonComment.get("comment_before_id").getAsInt());

                    //timestamp is in nano seconds format, convert it to milliseconds by divide it
                    long timestamp = jsonComment.get("unix_nano_timestamp").getAsLong() / 1000000L;
                    qiscusComment.setTime(new Date(timestamp));

                    if (jsonComment.has("type")) {
                        qiscusComment.setRawType(jsonComment.get("type").getAsString());
                        qiscusComment.setExtraPayload(jsonComment.get("payload").toString());
                        if (qiscusComment.getType() == QiscusComment.Type.BUTTONS
                                || qiscusComment.getType() == QiscusComment.Type.REPLY
                                || qiscusComment.getType() == QiscusComment.Type.CARD) {
                            JsonObject payload = jsonComment.get("payload").getAsJsonObject();
                            if (payload.has("text")) {
                                String text = payload.get("text").getAsString();
                                if (QiscusTextUtil.isNotBlank(text)) {
                                    qiscusComment.setMessage(text.trim());
                                }
                            }
                        }
                    }

                    if (jsonComment.has("extras") && !jsonComment.get("extras").isJsonNull()) {
                        try {
                            qiscusComment.setExtras(new JSONObject(jsonComment.get("extras").getAsJsonObject().toString()));
                        } catch (JSONException e) {
                            e.printStackTrace();
                        }
                    }

                    if (jsonComment.has("user_extras") && !jsonComment.get("user_extras").isJsonNull()) {
                        try {
                            qiscusComment.setUserExtras(new JSONObject(jsonComment.get("user_extras").getAsJsonObject().toString()));
                        } catch (JSONException e) {
                            e.printStackTrace();
                        }
                    }

                    qiscusComment.setCommentBeforeId(jsonComment.get("comment_before_id").getAsLong());


                    QiscusLogger.print("Sent Comment...");
                    return qiscusComment;
                })
                .doOnNext(comment -> EventBus.getDefault().post(new QiscusCommentSentEvent(comment)));
    }

    public Observable<QiscusComment> sendMessage(QiscusComment message) {

        if (message.getType() == QiscusComment.Type.REPLY) {
            if (message.getExtraPayload() != null && !message.getExtraPayload().equals("")) {
                try {
                    JSONObject payload = new JSONObject(message.getExtraPayload());
                    if (payload.optString("replied_comment_type").equals("system_event")) {
                        return  Observable.error(new Error("can't reply on system_event type"));
                    }
                } catch (JSONException e) {
                    e.printStackTrace();
                }
            }

        }

        QiscusCore.getChatConfig().getCommentSendingInterceptor().sendComment(message);
        return api.postComment(QiscusHashMapUtil.postComment(message))
                .map(jsonElement -> {
                    JsonObject jsonComment = jsonElement.getAsJsonObject()
                            .get("results").getAsJsonObject().get("comment").getAsJsonObject();
                    message.setId(jsonComment.get("id").getAsLong());
                    message.setCommentBeforeId(jsonComment.get("comment_before_id").getAsInt());

                    //timestamp is in nano seconds format, convert it to milliseconds by divide it
                    long timestamp = jsonComment.get("unix_nano_timestamp").getAsLong() / 1000000L;
                    message.setTime(new Date(timestamp));

                    if (jsonComment.has("type")) {
                        message.setRawType(jsonComment.get("type").getAsString());
                        message.setExtraPayload(jsonComment.get("payload").toString());
                        if (message.getType() == QiscusComment.Type.BUTTONS
                                || message.getType() == QiscusComment.Type.REPLY
                                || message.getType() == QiscusComment.Type.CARD) {
                            JsonObject payload = jsonComment.get("payload").getAsJsonObject();
                            if (payload.has("text")) {
                                String text = payload.get("text").getAsString();
                                if (QiscusTextUtil.isNotBlank(text)) {
                                    message.setMessage(text.trim());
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

                    if (jsonComment.has("user_extras") && !jsonComment.get("user_extras").isJsonNull()) {
                        try {
                            message.setUserExtras(new JSONObject(jsonComment.get("user_extras").getAsJsonObject().toString()));
                        } catch (JSONException e) {
                            e.printStackTrace();
                        }
                    }

                    message.setCommentBeforeId(jsonComment.get("comment_before_id").getAsLong());

                    QiscusLogger.print("Sent Comment...");
                    return message;
                })
                .doOnNext(comment -> EventBus.getDefault().post(new QiscusCommentSentEvent(comment)));
    }

    public Observable<QiscusComment> sendFileMessage(QiscusComment message, File file, ProgressListener progressUploadListener) {
        return Observable.<QiscusComment>create(subscriber -> {
                    long fileLength = file.length();

                    RequestBody requestBody = new MultipartBody.Builder()
                            .setType(MultipartBody.FORM)
                            .addFormDataPart("file", file.getName(),
                                    new CountingFileRequestBody(file, totalBytes -> {
                                        int progress = (int) (totalBytes * 100 / fileLength);
                                        progressUploadListener.onProgress(progress);
                                    }))
                            .build();

                    Request request = new Request.Builder()
                            .url(baseUrl + "api/v2/mobile/upload")
                            .post(requestBody)
                            .build();

                    try {
                        Response response = httpClient.newCall(request).execute();
                        String bodyString = response.body() != null ? response.body().string() : "";

                        // ======================
                        // HANDLE HTTP ERROR
                        // ======================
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
                                        errorMessage = errorObj
                                                .getJSONArray("detailed_messages")
                                                .optString(0);
                                    }
                                }
                            } catch (JSONException ignored) {
                                // error body bukan JSON
                            }

                            Exception exception;
                            if (code == 422 && errorMessage.contains("Token is expired")) {
                                exception = new Exception("TOKEN_EXPIRED: " + errorMessage);
                            } else if (code == 403) {
                                exception = new Exception("TOKEN_EXPIRED: " + errorMessage);
                            } else {
                                exception = new Exception("HTTP " + code + ": " + errorMessage);
                            }

                            QiscusErrorLogger.print("UploadFile", exception);
                            subscriber.onError(exception);
                            return;
                        }

                        // ======================
                        // SUCCESS UPLOAD FILE
                        // ======================
                        JSONObject responseJ = new JSONObject(bodyString);
                        String result = responseJ
                                .getJSONObject("results")
                                .getJSONObject("file")
                                .getString("url");

                        // update message attachment
                        message.updateAttachmentUrl(Uri.parse(result).toString());
                        QiscusCore.getDataStore().addOrUpdate(message);

                        // send message
                        QiscusApi.getInstance().sendMessage(message)
                                .doOnSubscribe(() -> QiscusCore.getDataStore().addOrUpdate(message))
                                .subscribeOn(Schedulers.io())
                                .observeOn(AndroidSchedulers.mainThread())
                                .subscribe(commentSend -> {
                                    subscriber.onNext(commentSend);
                                    subscriber.onCompleted();
                                }, throwable -> {
                                    QiscusErrorLogger.print(throwable);
                                    subscriber.onError(throwable);
                                });

                    } catch (IOException | JSONException e) {
                        QiscusErrorLogger.print("UploadFile", e);
                        subscriber.onError(e);
                    }

                }, Emitter.BackpressureMode.BUFFER)
                // retry otomatis
                .retryWhen(errors -> errors
                        // Zip error dengan angka retry (1–3)
                        .zipWith(Observable.range(1, 3), (error, retryCount) -> new Pair<>(error, retryCount))
                        .flatMap(pair -> {
                            Throwable throwable = pair.first;
                            int retryCount = pair.second;

                            if (retryCount < 3) {

                                QiscusErrorLogger.print("UploadFile",
                                        "Retry ke-" + retryCount + " setelah " + retryCount + " detik");

                                // Delay meningkat sesuai jumlah retry
                                return Observable.timer(retryCount, TimeUnit.SECONDS);
                            } else {
                                return Observable.error(throwable);
                            }
                        }));
    }

    @Deprecated
    public Observable<QiscusComment> sync(long lastCommentId) {
        return api.sync(lastCommentId)
                .onErrorReturn(throwable -> {
                    QiscusErrorLogger.print("Sync", throwable);
                    return null;
                })
                .filter(jsonElement -> jsonElement != null)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> {
                    JsonObject jsonComment = jsonElement.getAsJsonObject();
                    return QiscusApiParser.parseQiscusComment(jsonElement, jsonComment.get("room_id").getAsLong());
                });
    }

    public Observable<QiscusComment> synchronize(long lastMessageId) {
        return api.sync(lastMessageId)
                .onErrorReturn(throwable -> {
                    QiscusErrorLogger.print("Sync", throwable);
                    return null;
                })
                .filter(jsonElement -> jsonElement != null)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> {
                    JsonObject jsonComment = jsonElement.getAsJsonObject();
                    return QiscusApiParser.parseQiscusComment(jsonElement, jsonComment.get("room_id").getAsLong());
                });
    }

    public Observable<QiscusComment> sync() {
       return Observable.just(QiscusCore.getDataStore().getLatestComment())
               .flatMap(latestComment -> {
                   if (latestComment == null) {
                       return synchronize(0);
                   }
                   return synchronize(latestComment.getId());
               })
               .subscribeOn(Schedulers.io());

    }

    public Observable<QiscusMQTT> getMQTT() {
        return api.getMQTT()
                .map(QiscusApiParser::parseMQTT);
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


    @Deprecated
    public Observable<Uri> uploadFile(File file, ProgressListener progressListener) {
        return Observable.<Uri>create(subscriber -> {
                    long fileLength = file.length();

                    RequestBody requestBody = new MultipartBody.Builder()
                            .setType(MultipartBody.FORM)
                            .addFormDataPart("file", file.getName(),
                                    new CountingFileRequestBody(file, totalBytes -> {
                                        int progress = (int) (totalBytes * 100 / fileLength);
                                        progressListener.onProgress(progress);
                                    }))
                            .build();

                    Request request = new Request.Builder()
                            .url(baseUrl + "api/v2/mobile/upload")
                            .post(requestBody)
                            .build();

                    try {
                        Response response = this.httpClient.newCall(request).execute();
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
                                        errorMessage = errorObj
                                                .getJSONArray("detailed_messages")
                                                .optString(0);
                                    }
                                }
                            } catch (JSONException ignored) {
                                // kalau error body bukan JSON
                            }

                            Exception exception;
                            if (code == 422 && errorMessage.contains("Token is expired")) {
                                exception = new Exception("TOKEN_EXPIRED: " + errorMessage);
                            } else if (code == 403) {
                                exception = new Exception("TOKEN_EXPIRED: " + errorMessage);
                            } else {
                                exception = new Exception("HTTP " + code + ": " + errorMessage);
                            }

                            QiscusErrorLogger.print("UploadFile", exception);
                            subscriber.onError(exception);
                            return;
                        }

                        // === SUCCESS ===
                        JSONObject responseJ = new JSONObject(bodyString);
                        String result = responseJ
                                .getJSONObject("results")
                                .getJSONObject("file")
                                .getString("url");

                        subscriber.onNext(Uri.parse(result));
                        subscriber.onCompleted();

                    } catch (IOException | JSONException e) {
                        QiscusErrorLogger.print("UploadFile", e);
                        subscriber.onError(e);
                    }
                }, Emitter.BackpressureMode.BUFFER)
                // retry otomatis
                .retryWhen(errors -> errors
                        // Zip error dengan angka retry (1–3)
                        .zipWith(Observable.range(1, 3), (error, retryCount) -> new Pair<>(error, retryCount))
                        .flatMap(pair -> {
                            Throwable throwable = pair.first;
                            int retryCount = pair.second;

                            if (retryCount < 3) {

                                QiscusErrorLogger.print("UploadFile",
                                        "Retry ke-" + retryCount + " setelah " + retryCount + " detik");

                                // Delay meningkat sesuai jumlah retry
                                return Observable.timer(retryCount, TimeUnit.SECONDS);
                            } else {
                                return Observable.error(throwable);
                            }
                        }));
    }

    public Observable<Uri> upload(File file, ProgressListener progressListener) {
        return Observable.<Uri>create(subscriber -> {
                    long fileLength = file.length();

                    RequestBody requestBody = new MultipartBody.Builder()
                            .setType(MultipartBody.FORM)
                            .addFormDataPart("file", file.getName(),
                                    new CountingFileRequestBody(file, totalBytes -> {
                                        int progress = (int) (totalBytes * 100 / fileLength);
                                        progressListener.onProgress(progress);
                                    }))
                            .build();

                    Request request = new Request.Builder()
                            .url(baseUrl + "api/v2/mobile/upload")
                            .post(requestBody)
                            .build();

                    try {
                        Response response = this.httpClient.newCall(request).execute();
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
                                        errorMessage = errorObj
                                                .getJSONArray("detailed_messages")
                                                .optString(0);
                                    }
                                }
                            } catch (JSONException ignored) {
                                // kalau error body bukan JSON
                            }

                            Exception exception;
                            if (code == 422 && errorMessage.contains("Token is expired")) {
                                exception = new Exception("TOKEN_EXPIRED: " + errorMessage);
                            } else if (code == 403) {
                                exception = new Exception("TOKEN_EXPIRED: " + errorMessage);
                            } else {
                                exception = new Exception("HTTP " + code + ": " + errorMessage);
                            }

                            QiscusErrorLogger.print("UploadFile", exception);
                            subscriber.onError(exception);
                            return;
                        }

                        // === SUCCESS ===
                        JSONObject responseJ = new JSONObject(bodyString);
                        String result = responseJ
                                .getJSONObject("results")
                                .getJSONObject("file")
                                .getString("url");

                        subscriber.onNext(Uri.parse(result));
                        subscriber.onCompleted();

                    } catch (IOException | JSONException e) {
                        QiscusErrorLogger.print("UploadFile", e);
                        subscriber.onError(e);
                    }
                }, Emitter.BackpressureMode.BUFFER)
                .retryWhen(errors -> errors
                        // Zip error dengan angka retry (1–3)
                        .zipWith(Observable.range(1, 3), (error, retryCount) -> new Pair<>(error, retryCount))
                        .flatMap(pair -> {
                            Throwable throwable = pair.first;
                            int retryCount = pair.second;

                            if (retryCount < 3) {

                                QiscusErrorLogger.print("UploadFile",
                                        "Retry ke-" + retryCount + " setelah " + retryCount + " detik");

                                // Delay meningkat sesuai jumlah retry
                                return Observable.timer(retryCount, TimeUnit.SECONDS);
                            }else{
                                return Observable.error(throwable);
                            }
                        }));
    }

    public Observable<File> downloadFile(String url, String fileName, ProgressListener progressListener) {
        return Observable.<File>create(subscriber -> {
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
                                int progress = (int) ((total * 100) / fileLength);
                                progressListener.onProgress(progress);
                            }
                            fos.write(buffer, 0, count);
                        }

                        fos.flush();
                        subscriber.onNext(output);
                        subscriber.onCompleted();

                    } catch (Exception e) {
                        QiscusErrorLogger.print("DownloadFile", e);
                        subscriber.onError(e); // biar retryWhen bisa kerja
                    } finally {
                        try {
                            if (fos != null) fos.close();
                            if (inputStream != null) inputStream.close();
                            if (response != null) response.close();
                        } catch (IOException ignored) {}
                    }

                }, Emitter.BackpressureMode.BUFFER)
                // 🔁 Retry logic
                .retryWhen(errors -> errors
                        .zipWith(Observable.range(1, 3), (error, retryCount) -> new android.util.Pair<>(error, retryCount))
                        .flatMap(pair -> {
                            Throwable throwable = pair.first;
                            int retryCount = pair.second;
                            // 🔹 Retry kondisi umum: koneksi gagal, timeout, atau HTTP error
                            if (retryCount < 3) {

                                String message = throwable.getMessage() != null ? throwable.getMessage().toLowerCase() : "";

                                QiscusErrorLogger.print("DownloadFile",
                                        "Retry ke-" + retryCount + " setelah " + retryCount + " detik. Error: " + message);

                                progressListener.onProgress(0);

                                // Delay sebelum mencoba lagi
                                return Observable.timer(retryCount, TimeUnit.SECONDS);
                            } else {
                                return Observable.error(throwable); // hentikan retry
                            }
                        }));
    }


    public Observable<QiscusChatRoom> updateChatRoom(long roomId, String name, String avatarURL, JSONObject extras) {
        return api.updateChatRoom(QiscusHashMapUtil.updateChatRoom(
                String.valueOf(roomId), name, avatarURL, extras == null ? null : extras.toString()))
                .map(QiscusApiParser::parseQiscusChatRoom)
                .doOnNext(qiscusChatRoom -> QiscusCore.getDataStore().addOrUpdate(qiscusChatRoom));
    }

    public Observable<Void> updateCommentStatus(long roomId, long lastReadId, long lastReceivedId) {
        return api.updateCommentStatus(QiscusHashMapUtil.updateCommentStatus(
                String.valueOf(roomId), String.valueOf(lastReadId), String.valueOf(lastReceivedId)))
                .map(jsonElement -> null);
    }

    @Deprecated
    public Observable<Void> registerFcmToken(String fcmToken) {
        return api.registerFcmToken(QiscusHashMapUtil.registerFcmToken(fcmToken, QiscusCore.getApps().getPackageName()))
                .map(jsonElement -> null);
    }

    public Observable<Void> registerDeviceToken(String token) {
        return api.registerFcmToken(QiscusHashMapUtil.registerFcmToken(token, QiscusCore.getApps().getPackageName()))
                .map(jsonElement -> null);
    }

    public Observable<Void> registerDeviceToken(String token, String packageId) {
        return api.registerFcmToken(QiscusHashMapUtil.registerFcmToken(token, packageId))
                .map(jsonElement -> null);
    }

    public Observable<Void> removeDeviceToken(String token) {
        return api.removeDeviceToken(QiscusHashMapUtil.removeFcmToken(token))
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
                    if (QiscusCore.getDataStore().deleteCommentsByRoomId(roomId)) {
                        EventBus.getDefault().post(new QiscusClearCommentsEvent(roomId));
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
                    if (QiscusCore.getDataStore().deleteCommentsByRoomId(roomId)) {
                        EventBus.getDefault().post(new QiscusClearCommentsEvent(roomId));
                    }
                })
                .toList()
                .map(qiscusChatRooms -> null);
    }

    @Deprecated
    public Observable<List<QiscusComment>> deleteComments(List<String> commentUniqueIds,
                                                          boolean isHardDelete) {
        // isDeleteForEveryone => akan selalu true, karena deleteForMe deprecated
        return api.deleteComments(commentUniqueIds, true, isHardDelete)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> {
                    JsonObject jsonComment = jsonElement.getAsJsonObject();
                    return QiscusApiParser.parseQiscusComment(jsonElement, jsonComment.get("room_id").getAsLong());
                })
                .toList()
                .doOnNext(comments -> {
                    QiscusAccount account = QiscusCore.getQiscusAccount();
                    QiscusRoomMember actor = new QiscusRoomMember();
                    actor.setEmail(account.getEmail());
                    actor.setUsername(account.getUsername());
                    actor.setAvatar(account.getAvatar());
                    actor.setExtras(account.getExtras());

                    List<QiscusDeleteCommentHandler.DeletedCommentsData.DeletedComment> deletedComments = new ArrayList<>();
                    for (QiscusComment comment : comments) {
                        deletedComments.add(new QiscusDeleteCommentHandler.DeletedCommentsData.DeletedComment(comment.getRoomId(),
                                comment.getUniqueId()));
                    }

                    QiscusDeleteCommentHandler.DeletedCommentsData deletedCommentsData
                            = new QiscusDeleteCommentHandler.DeletedCommentsData();
                    deletedCommentsData.setActor(actor);
                    deletedCommentsData.setHardDelete(isHardDelete);
                    deletedCommentsData.setDeletedComments(deletedComments);

                    QiscusDeleteCommentHandler.handle(deletedCommentsData);
                });
    }

    public Observable<List<QiscusComment>> deleteMessages(List<String> messageUniqueIds) {
        return api.deleteComments(messageUniqueIds, true, true)
                .flatMap(jsonElement -> Observable.from(jsonElement.getAsJsonObject().get("results")
                        .getAsJsonObject().get("comments").getAsJsonArray()))
                .map(jsonElement -> {
                    JsonObject jsonComment = jsonElement.getAsJsonObject();
                    return QiscusApiParser.parseQiscusComment(jsonElement, jsonComment.get("room_id").getAsLong());
                })
                .toList()
                .doOnNext(comments -> {
                    QiscusAccount account = QiscusCore.getQiscusAccount();
                    QiscusRoomMember actor = new QiscusRoomMember();
                    actor.setEmail(account.getEmail());
                    actor.setUsername(account.getUsername());
                    actor.setAvatar(account.getAvatar());

                    List<QiscusDeleteCommentHandler.DeletedCommentsData.DeletedComment> deletedComments = new ArrayList<>();
                    for (QiscusComment comment : comments) {
                        deletedComments.add(new QiscusDeleteCommentHandler.DeletedCommentsData.DeletedComment(comment.getRoomId(),
                                comment.getUniqueId()));
                    }

                    QiscusDeleteCommentHandler.DeletedCommentsData deletedCommentsData
                            = new QiscusDeleteCommentHandler.DeletedCommentsData();
                    deletedCommentsData.setActor(actor);
                    deletedCommentsData.setHardDelete(true);
                    deletedCommentsData.setDeletedComments(deletedComments);

                    QiscusDeleteCommentHandler.handle(deletedCommentsData);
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
                .doOnNext(QiscusPusherApi::handleNotification)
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
                .doOnNext(QiscusPusherApi::handleNotification)
                .toList();
    }

    public Observable<Long> getTotalUnreadCount() {
        return api.getTotalUnreadCount()
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.get("results").getAsJsonObject())
                .map(jsonResults -> jsonResults.get("total_unread_count").getAsLong());
    }

    @Deprecated
    public Observable<QiscusChatRoom> addRoomMember(long roomId, List<String> emails) {
        return api.addRoomMember(QiscusHashMapUtil.addRoomMember(String.valueOf(roomId), emails))
                .flatMap(jsonElement -> getChatRoomInfo(roomId));
    }

    public Observable<QiscusChatRoom> addParticipants(long roomId, List<String> userIds) {
        return api.addRoomMember(QiscusHashMapUtil.addRoomMember(String.valueOf(roomId), userIds))
                .flatMap(jsonElement -> getChatRoomInfo(roomId));
    }

    @Deprecated
    public Observable<QiscusChatRoom> removeRoomMember(long roomId, List<String> userIds) {
        return api.removeRoomMember(QiscusHashMapUtil.removeRoomMember(String.valueOf(roomId), userIds))
                .flatMap(jsonElement -> getChatRoomInfo(roomId));
    }

    public Observable<QiscusChatRoom> removeParticipants(long roomId, List<String> userIds) {
        return api.removeRoomMember(QiscusHashMapUtil.removeRoomMember(String.valueOf(roomId), userIds))
                .flatMap(jsonElement -> getChatRoomInfo(roomId));
    }


    public Observable<QiscusAccount> blockUser(String userId) {
        return api.blockUser(QiscusHashMapUtil.blockUser(userId))
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.getAsJsonObject("results"))
                .map(jsonResults -> jsonResults.getAsJsonObject("user"))
                .map(jsonAccount -> {
                    try {
                        return QiscusApiParser.parseQiscusAccount(
                                new JSONObject(jsonAccount.toString()), false);
                    } catch (JSONException e) {
                        e.printStackTrace();
                    }
                    return null;
                });
    }

    public Observable<QiscusAccount> unblockUser(String userId) {
        return api.unblockUser(QiscusHashMapUtil.unblockUser(userId))
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.getAsJsonObject("results"))
                .map(jsonResults -> jsonResults.getAsJsonObject("user"))
                .map(jsonAccount -> {
                    try {
                        return QiscusApiParser.parseQiscusAccount(
                                new JSONObject(jsonAccount.toString()), false);
                    } catch (JSONException e) {
                        e.printStackTrace();
                    }
                    return null;
                });
    }

    public Observable<List<QiscusAccount>> getBlockedUsers() {
        return getBlockedUsers(0, 100);
    }

    public Observable<List<QiscusAccount>> getBlockedUsers(long page, long limit) {
        return api.getBlockedUsers(page, limit)
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.getAsJsonObject("results"))
                .map(jsonResults -> jsonResults.getAsJsonArray("blocked_users"))
                .flatMap(Observable::from)
                .map(JsonElement::getAsJsonObject)
                .map(jsonAccount -> {
                    try {
                        return QiscusApiParser.parseQiscusAccount(
                                new JSONObject(jsonAccount.toString()), false);
                    } catch (JSONException e) {
                        e.printStackTrace();
                    }
                    return null;
                })
                .toList();
    }

    @Deprecated
    public Observable<List<QiscusRoomMember>> getRoomMembers(String roomUniqueId, int offset,
                                                             MetaRoomMembersListener metaRoomMembersListener) {
        return getRoomMembers(roomUniqueId, offset, null, metaRoomMembersListener);
    }

    @Deprecated
    public Observable<List<QiscusRoomMember>> getRoomMembers(String roomUniqueId, int offset, String sorting,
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

    public Observable<List<QiscusRoomMember>> getParticipants(String roomUniqueId, int page, int limit,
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

    public Observable<List<QiscusRoomMember>> getParticipants(String roomUniqueId, int page, int limit, String sorting) {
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
                        .addInterceptor(QiscusInterceptor::headersInterceptor)
                        .addInterceptor(QiscusInterceptor::RTOInterceptor)
                        .addInterceptor(
                                QiscusInterceptor.makeLoggingInterceptor(
                                        QiscusCore.getChatConfig().isEnableLog()
                                )
                        )
                        .connectionSpecs(Collections.singletonList(spec))
                        .build();

            } else {
                httpClientLB = new OkHttpClient.Builder()
                        .connectTimeout(60, TimeUnit.SECONDS)
                        .readTimeout(60, TimeUnit.SECONDS)
                        .addInterceptor(QiscusInterceptor::headersInterceptor)
                        .addInterceptor(QiscusInterceptor::RTOInterceptor)
                        .addInterceptor(
                                QiscusInterceptor.makeLoggingInterceptor(
                                        QiscusCore.getChatConfig().isEnableLog()
                                )
                        )
                        .build();
            }

            String url = QiscusCore.getBaseURLLB();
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

    public Observable<List<QiscusAccount>> getUsers(String searchUsername) {
        return getUsers(searchUsername, 0, 100);
    }

    @Deprecated
    public Observable<List<QiscusAccount>> getUsers(long page, long limit, String query) {
        return api.getUserList(page, limit, "username asc", query)
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.getAsJsonObject("results"))
                .map(jsonResults -> jsonResults.getAsJsonArray("users"))
                .flatMap(Observable::from)
                .map(JsonElement::getAsJsonObject)
                .map(jsonAccount -> {
                    try {
                        return QiscusApiParser.parseQiscusAccount(
                                new JSONObject(jsonAccount.toString()), false);
                    } catch (JSONException e) {
                        e.printStackTrace();
                    }
                    return null;
                })
                .toList();
    }

    public Observable<List<QiscusAccount>> getUsers(String searchUsername, long page, long limit) {
        return api.getUserList(page, limit, "username asc", searchUsername)
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.getAsJsonObject("results"))
                .map(jsonResults -> jsonResults.getAsJsonArray("users"))
                .flatMap(Observable::from)
                .map(JsonElement::getAsJsonObject)
                .map(jsonAccount -> {
                    try {
                        return QiscusApiParser.parseQiscusAccount(
                                new JSONObject(jsonAccount.toString()), false);
                    } catch (JSONException e) {
                        e.printStackTrace();
                    }
                    return null;
                })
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

    public Observable<List<QUserPresence>> getUserPresence(List<String> userIds) {
        return api.usersPresence(QiscusHashMapUtil.usersPresence(userIds))
                .map(QiscusApiParser::parseQiscusUserPresence);
    }

    public Observable<List<QiscusComment>> getFileList(List<Long> roomIds, String fileType, String userId,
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

    public Observable<List<QiscusComment>> searchMessage(String query, List<Long> roomIds,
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

    public Observable<List<QiscusComment>> searchMessage(String query, List<Long> roomIds,
                                                         String userId, List<String> type,
                                                         QiscusChatRoom.RoomType roomType, int page, int limit) {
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
        return api.getRoomUnreadCount(QiscusCore.getQiscusAccount().getToken())
                .map(JsonElement::getAsJsonObject)
                .map(jsonResponse -> jsonResponse.getAsJsonObject("results"))
                .map(jsonResults -> jsonResults.get("total_unread_count").getAsLong());

    }

    /**
     * call this function if get error Unauthorized (403)
     */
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

        @GET("api/v2/mobile/mqtt_config")
        Observable<JsonElement> getMQTT(
        );

        @GET("api/v2/mobile/realtime_token")
        Observable<JsonElement> getRealtimeToken();

        @GET("api/v2/mobile/realtime_room_token")
        Observable<JsonElement> getRealtimeRoomToken(
                @Query("room_id") long roomId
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
        Observable<JsonElement> usersPresence(
                @Body HashMap<String, Object> data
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

        @GET("api/v2/mobile/get_room_unread_count")
        Observable<JsonElement> getRoomUnreadCount(
                @Query("token") String token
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

        private CountingFileRequestBody(File file, ProgressListener progressListener) {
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

            try (Source source = Okio.source(file)) {
                long total = 0;
                long read;

                while ((read = source.read(sink.buffer(), SEGMENT_SIZE)) != -1) {
                    total += read;
                    sink.flush();

                    if (QiscusCore.getChatConfig().isEnableLog()) {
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
            }
        }
    }
}