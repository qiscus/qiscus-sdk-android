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

import android.provider.Settings;

import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.qiscus.sdk.chat.core.QiscusCore;
import com.qiscus.sdk.chat.core.data.local.QiscusDataStore;
import com.qiscus.sdk.chat.core.data.local.QiscusEventCache;
import com.qiscus.sdk.chat.core.data.model.QiscusAccount;
import com.qiscus.sdk.chat.core.data.model.QiscusChatRoom;
import com.qiscus.sdk.chat.core.data.model.QiscusComment;
import com.qiscus.sdk.chat.core.data.model.QiscusMQTT;
import com.qiscus.sdk.chat.core.data.model.QiscusRoomMember;
import com.qiscus.sdk.chat.core.data.remote.phoenix.ExecutorPhoenixScheduler;
import com.qiscus.sdk.chat.core.data.remote.phoenix.OkHttpPhoenixTransport;
import com.qiscus.sdk.chat.core.data.remote.phoenix.PhoenixRealtimeClient;
import com.qiscus.sdk.chat.core.data.remote.phoenix.PhoenixScheduler;
import com.qiscus.sdk.chat.core.data.remote.phoenix.RealtimeTransportMode;
import com.qiscus.sdk.chat.core.event.QiscusChatRoomEvent;
import com.qiscus.sdk.chat.core.event.QiscusChatRoomTypingAIEvent;
import com.qiscus.sdk.chat.core.event.QiscusCommentReceivedEvent;
import com.qiscus.sdk.chat.core.event.QiscusCommentUpdateEvent;
import com.qiscus.sdk.chat.core.event.QiscusMqttStatusEvent;
import com.qiscus.sdk.chat.core.event.QiscusSyncEvent;
import com.qiscus.sdk.chat.core.event.QiscusUserEvent;
import com.qiscus.sdk.chat.core.event.QiscusUserStatusEvent;
import com.qiscus.sdk.chat.core.util.QiscusAndroidUtil;
import com.qiscus.sdk.chat.core.util.QiscusErrorLogger;
import com.qiscus.sdk.chat.core.util.QiscusFileUtil;
import com.qiscus.sdk.chat.core.util.QiscusLogger;
import com.qiscus.sdk.chat.core.util.QiscusTextUtil;

import org.eclipse.paho.android.service.MqttAndroidClient;
import org.eclipse.paho.client.mqttv3.IMqttActionListener;
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken;
import org.eclipse.paho.client.mqttv3.IMqttToken;
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import rx.Observable;
import rx.android.schedulers.AndroidSchedulers;
import rx.schedulers.Schedulers;

public enum QiscusPusherApi implements MqttCallbackExtended, IMqttActionListener {

    INSTANCE;
    private static final String TAG = QiscusPusherApi.class.getSimpleName();
    private static final long RETRY_PERIOD = 4000;

    private static Gson gson;
    private static long reconnectCounter;

    static {
        gson = new GsonBuilder().setDateFormat("yyyy-MM-dd'T'HH:mm:ss").create();
    }

    private String clientId;
    private MqttAndroidClient mqttAndroidClient;
    private QiscusAccount qiscusAccount;
    private Runnable fallBackListenRoom;
    private Runnable fallBackListenUserStatus;
    private Runnable fallbackListenEvent;
    private ScheduledFuture<?> scheduledConnect;
    private ScheduledFuture<?> scheduledListenComment;
    private ScheduledFuture<?> scheduledListenNotification;
    private ScheduledFuture<?> scheduledListenRoom;
    private ScheduledFuture<?> scheduledListenUserStatus;
    private ScheduledFuture<?> scheduledListenEvent;
    private boolean connecting;
    private boolean reporting = true;
    private Runnable fallbackConnect = this::restartMqttConnection;
    private Runnable fallBackListenNotification = this::listenNotification;
    private ScheduledFuture<?> scheduledUserStatus;
    private Runnable fallBackListenComment = this::listenComment;
    private int setOfflineCounter;

    // ---- Phoenix realtime gateway (transport selected per app from /config realtime_transport)
    private final Map<Long, QiscusChatRoom> activeRooms = new ConcurrentHashMap<>();
    private volatile PhoenixRealtimeClient phoenixClient;
    private volatile String phoenixClientUrl;
    private volatile PhoenixScheduler phoenixScheduler;
    // sticky until the next /config: Phoenix failed before ever joining, MQTT takes over
    private volatile boolean phoenixFailed;
    private volatile boolean mqttStarted;
    private volatile boolean resubscribeRoomsOnMqtt;
    // the id in the user topics (<id>/c, /n, /update) this client subscribed: what arrives on them
    // and what to unsubscribe, also after realtime_id or the token changed; null when none
    private volatile String subscribedUserTopicId;
    // the MQTT connection logged in with a per-user login from mqtt_config (it sent a realtime_id)
    private final AtomicBoolean mqttLoginPerUser = new AtomicBoolean(false);
    // realtime_id of the login this client connected with ("" = token topics)
    private volatile String connectionRealtimeId = "";
    // the gateway binds user:me to the hash of the user token the socket token was signed for
    private volatile String phoenixClientToken;
    private volatile long lastRealtimeConfigRefreshMs;
    private volatile long lastMqttCompanionRetryMs;
    private volatile RealtimeTransportMode lastAppliedMode;
    private volatile String lastAppliedUrl;
    private volatile boolean transportChangedByConfig;
    private volatile boolean mqttReceivingUntilPhoenixJoins;
    private volatile long lastFallbackRetryMs;
    private volatile int fallbackRetries;
    private static final long REALTIME_CONFIG_REFRESH_MIN_MS = 5 * 60 * 1000L;
    private static final long MQTT_COMPANION_RETRY_MS = 5 * 60 * 1000L;

    QiscusPusherApi() {
        if (!QiscusCore.getEnableRealtime()) {
            return;
        }
        QiscusLogger.print("QiscusPusherApi", "Creating...");
        if (!EventBus.getDefault().isRegistered(this)) {
            EventBus.getDefault().register(this);
        }

        clientId = QiscusCore.getApps().getPackageName() + "-";
        clientId += Settings.Secure.getString(QiscusCore.getApps().getContentResolver(), Settings.Secure.ANDROID_ID);

        buildClient();

        connecting = false;
    }

    public static QiscusPusherApi getInstance() {
        return INSTANCE;
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public static void handleReceivedComment(QiscusComment qiscusComment) {
        QiscusAndroidUtil.runOnBackgroundThread(() -> handleComment(qiscusComment, false));
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public static void handleUpdateComment(QiscusComment qiscusComment) {
        QiscusAndroidUtil.runOnBackgroundThread(() -> handleComment(qiscusComment, true));
    }

    private static void handleComment(QiscusComment qiscusComment, Boolean isMessageUpdate) {
        QiscusComment savedComment = QiscusCore.getDataStore().getComment(qiscusComment.getUniqueId());
        if (savedComment != null && (savedComment.isDeleted() || savedComment.areContentsTheSame(qiscusComment))) {
            return;
        }

        if (!qiscusComment.isMyComment()) {
            QiscusPusherApi.getInstance().markAsDelivered(qiscusComment.getRoomId(), qiscusComment.getId());
        }

        if (isMessageUpdate == false) {
            if (QiscusCore.getChatConfig().getNotificationListener() != null) {
                QiscusCore.getChatConfig().getNotificationListener()
                        .onHandlePushNotification(QiscusCore.getApps(), qiscusComment);
            }

            QiscusAndroidUtil.runOnUIThread(() -> EventBus.getDefault().post(new QiscusCommentReceivedEvent(qiscusComment)));
        } else {
            QiscusAndroidUtil.runOnUIThread(() -> EventBus.getDefault().post(new QiscusCommentUpdateEvent(qiscusComment)));
        }

    }

    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public static void handleNotification(JSONObject jsonObject) {
        long eventId = jsonObject.optLong("id");

        QiscusEventCache.getInstance().setLastEventId(eventId);

        if (jsonObject.optString("action_topic").equals("delete_message")) {
            JSONObject payload = jsonObject.optJSONObject("payload");

            JSONObject actorJson = payload.optJSONObject("actor");
            QiscusRoomMember actor = new QiscusRoomMember();
            actor.setEmail(actorJson.optString("email"));
            actor.setUsername(actorJson.optString("name"));

            List<QiscusDeleteCommentHandler.DeletedCommentsData.DeletedComment> deletedComments = new ArrayList<>();
            JSONObject dataJson = payload.optJSONObject("data");
            JSONArray deletedCommentsJson = dataJson.optJSONArray("deleted_messages");
            int deletedCommentsJsonSize = deletedCommentsJson.length();
            for (int i = 0; i < deletedCommentsJsonSize; i++) {
                JSONObject deletedCommentJson = deletedCommentsJson.optJSONObject(i);
                long roomId = Long.valueOf(deletedCommentJson.optString("room_id", "0"));

                JSONArray commentUniqueIds = deletedCommentJson.optJSONArray("message_unique_ids");
                int commentUniqueIdsSize = commentUniqueIds.length();
                for (int j = 0; j < commentUniqueIdsSize; j++) {
                    deletedComments.add(new QiscusDeleteCommentHandler.DeletedCommentsData
                            .DeletedComment(roomId, commentUniqueIds.optString(j)));
                }
            }

            QiscusDeleteCommentHandler.DeletedCommentsData deletedCommentsData
                    = new QiscusDeleteCommentHandler.DeletedCommentsData();
            deletedCommentsData.setActor(actor);
            deletedCommentsData.setHardDelete(dataJson.optBoolean("is_hard_delete"));
            deletedCommentsData.setDeletedComments(deletedComments);

            QiscusDeleteCommentHandler.handle(deletedCommentsData);
        } else if (jsonObject.optString("action_topic").equals("clear_room")) {
            JSONObject payload = jsonObject.optJSONObject("payload");

            JSONObject actorJson = payload.optJSONObject("actor");
            QiscusRoomMember actor = new QiscusRoomMember();
            actor.setEmail(actorJson.optString("email"));
            actor.setUsername(actorJson.optString("name"));

            List<Long> roomIds = new ArrayList<>();
            JSONObject dataJson = payload.optJSONObject("data");
            JSONArray clearedRoomsJson = dataJson.optJSONArray("deleted_rooms");
            int clearedRoomsJsonSize = clearedRoomsJson.length();
            for (int i = 0; i < clearedRoomsJsonSize; i++) {
                JSONObject clearedRoomJson = clearedRoomsJson.optJSONObject(i);
                roomIds.add(clearedRoomJson.optLong("id"));
            }

            QiscusClearCommentsHandler.ClearCommentsData clearCommentsData
                    = new QiscusClearCommentsHandler.ClearCommentsData();
            //timestamp is in nano seconds format, convert it to milliseconds by divide it
            clearCommentsData.setTimestamp(jsonObject.optLong("timestamp") / 1000000L);
            clearCommentsData.setActor(actor);
            clearCommentsData.setRoomIds(roomIds);

            QiscusClearCommentsHandler.handle(clearCommentsData);
        } else if (jsonObject.optString("action_topic").equals("delivered")) {
            JSONObject payload = jsonObject.optJSONObject("payload");
            JSONObject dataJson = payload.optJSONObject("data");

            Long commentId = dataJson.optLong("comment_id");
            String commentUniqueID = dataJson.optString("comment_unique_id");
            Long roomId = dataJson.optLong("room_id");
            String sender = dataJson.optString("email");

            QiscusComment savedComment = QiscusCore.getDataStore().getComment(commentUniqueID);
            QiscusAccount qiscusAccount = QiscusCore.getQiscusAccount();

            if (savedComment != null && savedComment.getState() != QiscusComment.STATE_READ &&
                    !sender.equals(qiscusAccount.getEmail())) {

                QiscusChatRoomEvent event = new QiscusChatRoomEvent()
                        .setRoomId(roomId)
                        .setUser(sender)
                        .setEvent(QiscusChatRoomEvent.Event.DELIVERED)
                        .setCommentId(commentId)
                        .setCommentUniqueId(commentUniqueID);
                EventBus.getDefault().post(event);
            }
        } else if (jsonObject.optString("action_topic").equals("read")) {
            JSONObject payload = jsonObject.optJSONObject("payload");
            JSONObject dataJson = payload.optJSONObject("data");

            Long commentId = dataJson.optLong("comment_id");
            String commentUniqueID = dataJson.optString("comment_unique_id");
            Long roomId = dataJson.optLong("room_id");
            String sender = dataJson.optString("email");

            QiscusAccount qiscusAccount = QiscusCore.getQiscusAccount();
            if (!sender.equals(qiscusAccount.getEmail())) {
                QiscusChatRoomEvent event = new QiscusChatRoomEvent()
                        .setRoomId(roomId)
                        .setUser(sender)
                        .setEvent(QiscusChatRoomEvent.Event.READ)
                        .setCommentId(commentId)
                        .setCommentUniqueId(commentUniqueID);
                EventBus.getDefault().post(event);
            }
        }
    }

    @Nullable
    public static QiscusComment jsonToComment(JsonObject jsonObject) {
        try {
            QiscusComment qiscusComment = new QiscusComment();
            qiscusComment.setId(jsonObject.get("id").getAsLong());
            qiscusComment.setRoomId(jsonObject.get("room_id").getAsLong());
            qiscusComment.setUniqueId(jsonObject.get("unique_temp_id").getAsString());
            qiscusComment.setCommentBeforeId(jsonObject.get("comment_before_id").getAsLong());
            qiscusComment.setMessage(jsonObject.get("message").getAsString());
            qiscusComment.setSender(jsonObject.get("username").isJsonNull() ? null : jsonObject.get("username").getAsString());
            qiscusComment.setSenderEmail(jsonObject.get("email").getAsString());
            qiscusComment.setSenderAvatar(jsonObject.get("user_avatar").getAsString());

            //timestamp is in nano seconds format, convert it to milliseconds by divide it
            long timestamp = jsonObject.get("unix_nano_timestamp").getAsLong() / 1000000L;
            qiscusComment.setTime(new Date(timestamp));
            qiscusComment.setState(QiscusComment.STATE_ON_QISCUS);

            if (jsonObject.has("is_deleted")) {
                qiscusComment.setDeleted(jsonObject.get("is_deleted").getAsBoolean());
            }

            qiscusComment.setRoomName(jsonObject.get("room_name").isJsonNull() ?
                    qiscusComment.getSender() : jsonObject.get("room_name").getAsString());
            if (jsonObject.has("room_avatar")) {
                qiscusComment.setRoomAvatar(jsonObject.get("room_avatar").getAsString());
            }

            qiscusComment.setGroupMessage(!"single".equals(jsonObject.get("chat_type").getAsString()));
            if (!qiscusComment.isGroupMessage()) {
                qiscusComment.setRoomName(qiscusComment.getSender());
            }
            if (jsonObject.has("type")) {
                qiscusComment.setRawType(jsonObject.get("type").getAsString());
                qiscusComment.setExtraPayload(jsonObject.get("payload").toString());
                if (qiscusComment.getType() == QiscusComment.Type.BUTTONS
                        || qiscusComment.getType() == QiscusComment.Type.REPLY
                        || qiscusComment.getType() == QiscusComment.Type.CARD) {
                    JsonObject payload = jsonObject.get("payload").getAsJsonObject();
                    if (payload.has("text")) {
                        String text = payload.get("text").getAsString();
                        if (QiscusTextUtil.isNotBlank(text)) {
                            qiscusComment.setMessage(text.trim());
                        }
                    }
                }
            }

            if (jsonObject.has("extras") && !jsonObject.get("extras").isJsonNull()) {
                qiscusComment.setExtras(new JSONObject(jsonObject.get("extras").getAsJsonObject().toString()));
            }

            if (jsonObject.has("user_extras") && !jsonObject.get("user_extras").isJsonNull()) {
                qiscusComment.setUserExtras(new JSONObject(jsonObject.get("user_extras").getAsJsonObject().toString()));
            }

            return qiscusComment;
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }

    @Nullable
    public static QiscusComment jsonToComment(String json) {
        return jsonToComment(gson.fromJson(json, JsonObject.class));
    }

    private void buildClient() {
        Long epochTimeLong = System.currentTimeMillis() / 1000;
        String epochTime = epochTimeLong.toString();

        mqttAndroidClient = null;

        try {
            mqttAndroidClient = new MqttAndroidClient(QiscusCore.getApps().getApplicationContext(),
                    QiscusCore.getMqttBrokerUrl(), clientId + epochTime, new MemoryPersistence());
            mqttAndroidClient.setCallback(this);
            mqttAndroidClient.setTraceEnabled(false);
        } catch (NullPointerException n) {
            mqttAndroidClient = new MqttAndroidClient(QiscusCore.getApps().getApplicationContext(),
                    QiscusCore.getMqttBrokerUrl(), clientId + epochTime);
            mqttAndroidClient.setCallback(this);
            mqttAndroidClient.setTraceEnabled(false);
        }

    }

    /**
     * If isEnableMqttLB = true, MQTT broker url is from own MQTT_LB and save to shared pref
     */
    private void getMqttBrokerUrlFromLB() {
        QiscusLogger.print(TAG, "isEnableMqttLB : " + QiscusCore.isEnableMqttLB());
        QiscusLogger.print(TAG, "urlLB : " + QiscusCore.getBaseURLLB());

        boolean isValid = QiscusCore.isEnableMqttLB() &&
                QiscusCore.willGetNewNodeMqttBrokerUrl() &&
                QiscusAndroidUtil.isNetworkAvailable();

        if (isValid) {
            QiscusApi.getInstance()
                    .getMqttBaseUrl()
                    .map(s -> String.format("ssl://%s:1885", s))
                    .doOnNext(node -> QiscusCore.setCacheMqttBrokerUrl(node, false))
                    .map(node -> QiscusCore.getMqttBrokerUrl())
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(mqttBaseUrl -> {
                                QiscusLogger.print(TAG, "New MQTT Broker URL = " + mqttBaseUrl);
                            },
                            QiscusErrorLogger::print);
        }
    }

    private void eventReport(String moduleName, String event, String message) {
        if (QiscusCore.hasSetupUser() && reporting == true && QiscusCore.getEnableEventReport() == true) {
            QiscusApi.getInstance()
                    .eventReport(moduleName, event, message)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(aVoid -> {
                        reporting = false;
                    }, QiscusErrorLogger::print);
        }
    }

    /**
     * Connects the transport(s) the app is configured for: MQTT (default), Phoenix, or both.
     */
    public void connect() {
        RealtimeTransportMode mode = currentMode();
        if (mode.receivesOnPhoenix()) {
            startPhoenix();
        }
        if (mode.usesMqtt()) {
            connectMqtt();
        }
    }

    private void connectMqtt() {

        QiscusMQTT login = QiscusCore.getMqttLogin();
        String username = login.getUsernameMQTT();
        String password = login.getPasswordMQTT();


        if (username.isEmpty() || password.isEmpty()) {
            // a per-user answer is kept only while the user token is still this one
            String requestToken = QiscusCore.hasSetupUser() ? QiscusCore.getToken() : "";
            QiscusApi.getInstance().getMQTT()
                    .doOnSubscribe(() -> {
                        QiscusLogger.print("getMQTT started...");
                    })
                    .doOnCompleted(() -> {
                        QiscusLogger.print("getMQTT complete...");
                    })
                    .subscribeOn(Schedulers.io())
                    .subscribe(qiscusMQTT -> {
                        if (!qiscusMQTT.getRealtimeId().isEmpty()
                                && !QiscusCore.storePerUserMqttConfigLogin(qiscusMQTT, requestToken)) {
                            // the user token changed while mqtt_config was asked: this login and
                            // realtime_id are the old token's. Ask again unless a newer answer
                            // already stored a login.
                            QiscusLogger.print(TAG, "mqtt_config answered for an older user token");
                            if (QiscusCore.hasSetupUser() && QiscusCore.getMqttLogin().getUsernameMQTT().isEmpty()) {
                                connectMqtt();
                            }
                            return;
                        }
                        connectWithAuth(qiscusMQTT.getUsernameMQTT(), qiscusMQTT.getPasswordMQTT(),
                                qiscusMQTT.getRealtimeId());
                    }, throwable -> {
                        QiscusErrorLogger.print(throwable);
                        QiscusLogger.print("getMQTT failed... using result /config ... " + throwable.getMessage());
                        connectWithAuth(username, password, login.getRealtimeId());
                    });
        }else{
            connectWithAuth(username, password, login.getRealtimeId());
        }
    }

    private void connectWithAuth(String username, String password, String realtimeId) {
        if (!currentMode().usesMqtt()) {
            return; // the app moved to "phoenix" while the MQTT credentials were fetched
        }
        if (QiscusCore.hasSetupUser() && !connecting && QiscusAndroidUtil.isNetworkAvailable()
                && QiscusCore.getEnableRealtime() && QiscusCore.getStatusRealtimeEnableDisable()) {
            connecting = true;
            mqttStarted = true;
            qiscusAccount = QiscusCore.getQiscusAccount();
            // the topic id goes with the login it came with (one mqtt_config answer)
            connectionRealtimeId = realtimeId == null ? "" : realtimeId;
            mqttLoginPerUser.set(!connectionRealtimeId.isEmpty());
            MqttConnectOptions mqttConnectOptions = new MqttConnectOptions();
            mqttConnectOptions.setPassword(password.toCharArray());
            mqttConnectOptions.setUserName(username);
            mqttConnectOptions.setAutomaticReconnect(false);
            mqttConnectOptions.setCleanSession(false);

            try {
                mqttConnectOptions.setWill("u/" + qiscusAccount.getEmail()
                        + "/s", ("0:" + Calendar.getInstance(TimeZone.getTimeZone("UTC")).getTimeInMillis())
                        .getBytes(), 2, true);
                postMqttStatus(QiscusMqttStatusEvent.RECONNETING);
                mqttAndroidClient.connect(mqttConnectOptions, null, this);
                QiscusLogger.print(TAG, "Connecting...");
            } catch (MqttException | IllegalStateException e) {
                connecting = false;
                if (e != null) {
                    try {
                        QiscusLogger.print(TAG, "Connecting... error" + e.toString());
                    } catch (NullPointerException d) {
                        //ignored
                    } catch (Exception d) {
                        //ignored
                    }
                } else {
                    QiscusLogger.print(TAG, "Connecting... " + "Failure to connecting");
                }
            } catch (NullPointerException | IllegalArgumentException e) {
                connecting = false;
                if (e != null) {
                    try {
                        QiscusLogger.print(TAG, "Connecting... error" + e.toString());
                    } catch (NullPointerException d) {
                        //ignored
                    } catch (Exception d) {
                        //ignored
                    }
                } else {
                    QiscusLogger.print(TAG, "Connecting... " + "Failure to connecting");
                }
                restartConnection();
            }
        }
    }


    /**
     * @return true when the transport the app RECEIVES on is connected: MQTT in "mqtt" mode,
     * Phoenix (socket open and user:me joined) in "phoenix" and "both" mode
     */
    public boolean isConnected() {
        if (currentMode().receivesOnPhoenix()) {
            PhoenixRealtimeClient client = phoenixClient;
            return client != null && client.isConnected();
        }
        return isMqttConnected();
    }

    private boolean isMqttConnected() {
        try {
            return mqttAndroidClient != null && mqttAndroidClient.isConnected();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public void restartConnection() {
        RealtimeTransportMode mode = currentMode();
        if (mode.receivesOnPhoenix()) {
            if (!QiscusCore.getEnableRealtime()) {
                QiscusLogger.print("QiscusPusherApi", "Disconnect from AppConfig.");
                disconnect();
                return;
            }
            if (!QiscusCore.getStatusRealtimeEnableDisable()) {
                QiscusLogger.print(TAG, "QiscusPusherApi... " + "Disconnect manually from client");
                return;
            }
            startPhoenix();
            if (mode == RealtimeTransportMode.PHOENIX) {
                return;
            }
        }
        restartMqttConnection();
    }

    private void restartMqttConnection() {
        if (!currentMode().usesMqtt()) {
            return; // "phoenix": no broker (sdk-api disables it), never retry MQTT
        }

        if (isMqttConnected()) {
            QiscusLogger.print(TAG, "Connected... " + "connectCompleteFromRestartConnection");
            if (!QiscusCore.getEnableRealtime()) {
                disconnect();
            }
            return;
        }

        if (!QiscusCore.getEnableRealtime()) {
            QiscusLogger.print("QiscusPusherApi", "Disconnect from AppConfig.");
            return;
        }

        if (!QiscusCore.getStatusRealtimeEnableDisable()) {
            QiscusLogger.print(TAG, "QiscusPusherApi... " + "Disconnect manually from client");
            return;
        }


        if (connecting) {
            QiscusLogger.print(TAG, "Connecting... " + "connectingFromRestartConnection");
            return;
        }

        getMqttBrokerUrlFromLB();
        QiscusLogger.print("QiscusPusherApi", "Restart connection...");
        try {
            connecting = false;
            // the old client would report connectionLost to this API and schedule a restart
            mqttAndroidClient.setCallback(null);
            mqttAndroidClient.disconnect();
            mqttAndroidClient.close();

        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
            connecting = false;
        } catch (RuntimeException e) {
            connecting = false;
        }

        clearTasks();

        buildClient();
        connectMqtt();
    }

    private void clearTasks() {
        if (scheduledConnect != null) {
            scheduledConnect.cancel(true);
            scheduledConnect = null;
        }
        if (scheduledListenComment != null) {
            scheduledListenComment.cancel(true);
            scheduledListenComment = null;
        }
        if (scheduledListenNotification != null) {
            scheduledListenNotification.cancel(true);
            scheduledListenNotification = null;
        }
        if (scheduledListenRoom != null) {
            scheduledListenRoom.cancel(true);
            scheduledListenRoom = null;
        }
        if (scheduledListenUserStatus != null) {
            scheduledListenUserStatus.cancel(true);
        }
        if (scheduledListenEvent != null) {
            scheduledListenEvent.cancel(true);
            scheduledListenEvent = null;
        }
    }

    public void disconnect() {
        QiscusLogger.print(TAG, "Disconnecting...");
        stopPhoenix();
        disconnectMqtt();
    }

    private void disconnectMqtt() {
        if (!mqttStarted && currentMode() != RealtimeTransportMode.MQTT) {
            stopUserStatusUnlessPhoenixContinues(); // the resend loop also runs in "phoenix" mode
            return; // MQTT was never used in this session (Phoenix only)
        }
        mqttStarted = false;
        if (mqttAndroidClient == null) {
            return;
        }
        if (currentMode() == RealtimeTransportMode.MQTT) {
            publishOnlinePresence(false); // unchanged MQTT behaviour
        } else {
            // never through publishOnlinePresence here: when MQTT is down it calls connect(),
            // which would start Phoenix again in "both" mode while we are disconnecting
            publishOfflinePresenceIfConnected();
        }
        try {
            connecting = false;
            // the old client would report connectionLost to this API and schedule a restart
            mqttAndroidClient.setCallback(null);
            mqttAndroidClient.disconnect();
            mqttAndroidClient.close();
        } catch (MqttException | NullPointerException d) {
            //Do nothing
        } catch (IllegalArgumentException e) {
            //Do nothing
        }
        clearTasks();
        stopUserStatusUnlessPhoenixContinues();
    }

    /**
     * The id in the user topics: realtime_id from mqtt_config (modes "both" and "new"), else the
     * user token (mode "old", and when mqtt_config could not be read).
     */
    private String currentUserTopicId() {
        String realtimeId = connectionRealtimeId;
        if (realtimeId != null && !realtimeId.isEmpty()) {
            return realtimeId;
        }
        QiscusAccount account = qiscusAccount != null ? qiscusAccount : QiscusCore.getQiscusAccount();
        return account == null ? "" : account.getToken();
    }

    /** The id of the user topics this client subscribed, else the current one. */
    private String userTopicId() {
        String id = subscribedUserTopicId;
        return id != null ? id : currentUserTopicId();
    }

    private void listenComment() {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (currentMode().receivesOnPhoenix()) {
            return; // comments arrive on the Phoenix user:me channel
        }
        QiscusAccount qiscusAccount2 = QiscusCore.getQiscusAccount();
        qiscusAccount = qiscusAccount2;
        QiscusLogger.print(TAG, "Listening comment... ");
        try {
            String topicId = currentUserTopicId();
            mqttAndroidClient.subscribe(topicId + "/c", 2);
            mqttAndroidClient.subscribe(topicId + "/update", 2);
            subscribedUserTopicId = topicId;
        } catch (MqttException e) {
            try {
                eventReport("MQTT", "FAILED_LISTEN_COMMENT", e.toString());
            } catch (NullPointerException d) {
                //ignored
            } catch (Exception d) {
                //ignored
            }
            disconnect();
            restartConnection();
        } catch (NullPointerException | IllegalArgumentException e) {
            try {
                eventReport("MQTT", "FAILED_LISTEN_COMMENT", e.toString());
            } catch (NullPointerException d) {
                //ignored
            } catch (Exception d) {
                //ignored
            }
            QiscusErrorLogger.print(TAG, "Failure listen comment, try again in " + RETRY_PERIOD + " ms");
            connect();
            scheduledListenComment = QiscusAndroidUtil.runOnBackgroundThread(fallBackListenComment, RETRY_PERIOD);
        }
    }

    private void listenNotification() {
        if (currentMode().receivesOnPhoenix()) {
            return; // notifications arrive on the Phoenix user:me channel
        }
        QiscusLogger.print(TAG, "Listening notification...");
        QiscusAccount qiscusAccount2 = QiscusCore.getQiscusAccount();
        qiscusAccount = qiscusAccount2;
        try {
            String topicId = currentUserTopicId();
            mqttAndroidClient.subscribe(topicId + "/n", 2);
            subscribedUserTopicId = topicId;
        } catch (MqttException e) {
            try {
                eventReport("MQTT", "FAILED_LISTEN_NOTIFICATION", e.toString());
            } catch (NullPointerException d) {
                //ignored
            } catch (Exception d) {
                //ignored
            }
        } catch (NullPointerException | IllegalArgumentException e) {
            try {
                eventReport("MQTT", "FAILED_LISTEN_NOTIFICATION", e.toString());
            } catch (NullPointerException d) {
                //ignored
            } catch (Exception d) {
                //ignored
            }
            QiscusErrorLogger.print(TAG, "Failure listen notification, try again in " + RETRY_PERIOD + " ms");
            connect();
            scheduledListenNotification = QiscusAndroidUtil.runOnBackgroundThread(fallBackListenNotification, RETRY_PERIOD);
        }
    }

    public void unsubsribeCommentAndNotification() {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (currentMode().receivesOnPhoenix()) {
            return;
        }

        try {
            String topicId = userTopicId();
            subscribedUserTopicId = null;
            mqttAndroidClient.unsubscribe(topicId + "/c");
            mqttAndroidClient.unsubscribe(topicId + "/update");
            mqttAndroidClient.unsubscribe(topicId + "/n");
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
        }
    }

    public void subsribeCommentAndNotification() {
        if (currentMode().receivesOnPhoenix() && QiscusCore.getEnableRealtime()
                && QiscusCore.getStatusRealtimeEnableDisable()) {
            // called after a user token refresh: startPhoenix replaces a socket that is still
            // bound to the old token (a no-op when the token did not change)
            startPhoenix();
        }
        if (currentMode().usesMqtt() && QiscusCore.getRealtimeIdMQTT().isEmpty()
                && mqttLoginPerUser.compareAndSet(true, false)) {
            // the user token changed and QiscusCore forgot its per-user MQTT login: the broker
            // refuses the old login and realtime_id is new, so connect again with a new mqtt_config
            reconnectMqttWithNewLogin();
        } else {
            listenComment();
            listenNotification();
        }
        if (QiscusCore.isOnForeground()) {
            QiscusResendCommentHelper.tryResendPendingComment();
        }
    }

    /**
     * Closes the MQTT connection that logged in with the old token's per-user login and connects
     * again: connectMqtt asks mqtt_config first, because the login is empty now.
     */
    private void reconnectMqttWithNewLogin() {
        if (!QiscusCore.hasSetupUser() || !QiscusCore.getEnableRealtime()
                || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        QiscusLogger.print(TAG, "New user token: connecting again with a new MQTT login...");
        mqttLoginPerUser.set(false);
        subscribedUserTopicId = null;
        connectionRealtimeId = "";
        if (currentMode() == RealtimeTransportMode.MQTT && !activeRooms.isEmpty()) {
            resubscribeRoomsOnMqtt = true; // a new client id is a new session: the rooms too
        }
        try {
            connecting = false;
            // the old client would report connectionLost to this API and schedule a restart
            mqttAndroidClient.setCallback(null);
            mqttAndroidClient.disconnect();
            mqttAndroidClient.close();
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
        } catch (RuntimeException e) {
            //Do nothing
        }
        clearTasks();
        buildClient();
        connectMqtt();
    }

    @Deprecated
    public void listenRoom(QiscusChatRoom qiscusChatRoom) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (currentMode().receivesOnPhoenix()) {
            subscribeChatRoom(qiscusChatRoom);
            return;
        }
        QiscusLogger.print(TAG, "Listening room...");
        fallBackListenRoom = () -> listenRoom(qiscusChatRoom);
        try {
            long roomId = qiscusChatRoom.getId();
            if (!qiscusChatRoom.isChannel()) {
                mqttAndroidClient.subscribe("r/" + roomId + "/+/+/t", 2);
                mqttAndroidClient.subscribe("r/" + roomId + "/+/+/d", 2);
                mqttAndroidClient.subscribe("r/" + roomId + "/+/+/r", 2);
                mqttAndroidClient.subscribe("r/" + roomId + "/typing", 2);
            } else {
                mqttAndroidClient.subscribe(QiscusCore.getAppId() + "/" + qiscusChatRoom.getUniqueId() + "/c", 2);
                mqttAndroidClient.subscribe("r/" + roomId + "/typing", 2);
            }
        } catch (MqttException e) {
            //Do nothing
        } catch (NullPointerException | IllegalArgumentException e) {
            QiscusErrorLogger.print(TAG, "Failure listen room, try again in " + RETRY_PERIOD + " ms");
            connect();
            scheduledListenRoom = QiscusAndroidUtil.runOnBackgroundThread(fallBackListenRoom, RETRY_PERIOD);
        }
    }

    public void subscribeChatRoom(QiscusChatRoom qiscusChatRoom) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (qiscusChatRoom != null) {
            activeRooms.put(qiscusChatRoom.getId(), qiscusChatRoom);
        }
        RealtimeTransportMode mode = currentMode();
        if (mode.receivesOnPhoenix() && qiscusChatRoom != null) {
            // delivered/read/typing/room_typing arrive on room:<id>
            clearMqttRoomRetry();
            PhoenixRealtimeClient client = phoenixClient;
            // channel rooms are not on the gateway at all: joining would only use up the 200 cap
            if (client != null && !qiscusChatRoom.isChannel() && !client.joinRoom(qiscusChatRoom.getId())) {
                QiscusLogger.print(TAG, "Phoenix room not joined (cap reached): " + qiscusChatRoom.getId());
            }
            if (mode == RealtimeTransportMode.BOTH && qiscusChatRoom.isChannel()) {
                // the gateway drops channel room comments (qismo-realtime topics.ex): MQTT keeps them
                subscribeChannelCommentsOnMqtt(qiscusChatRoom);
            }
            return;
        }
        QiscusLogger.print(TAG, "Listening room...");
        fallBackListenRoom = () -> subscribeChatRoom(qiscusChatRoom);
        try {
            long roomId = qiscusChatRoom.getId();
            if (!qiscusChatRoom.isChannel()) {
                mqttAndroidClient.subscribe("r/" + roomId + "/+/+/t", 2);
                mqttAndroidClient.subscribe("r/" + roomId + "/+/+/d", 2);
                mqttAndroidClient.subscribe("r/" + roomId + "/+/+/r", 2);
                mqttAndroidClient.subscribe("r/" + roomId + "/typing", 2);

            } else {
                mqttAndroidClient.subscribe(QiscusCore.getAppId() + "/" + qiscusChatRoom.getUniqueId() + "/c", 2);
                mqttAndroidClient.subscribe("r/" + roomId + "/typing", 2);
            }
        } catch (MqttException e) {
            //Do nothing
        } catch (NullPointerException | IllegalArgumentException e) {
            QiscusErrorLogger.print(TAG, "Failure listen room, try again in " + RETRY_PERIOD + " ms");
            connect();
            scheduledListenRoom = QiscusAndroidUtil.runOnBackgroundThread(fallBackListenRoom, RETRY_PERIOD);
        }
    }

    @Deprecated
    public void unListenRoom(QiscusChatRoom qiscusChatRoom) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (currentMode().receivesOnPhoenix()) {
            unsubsribeChatRoom(qiscusChatRoom);
            return;
        }

        try {
            long roomId = qiscusChatRoom.getId();
            mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/t");
            mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/d");
            mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/r");
            mqttAndroidClient.unsubscribe(QiscusCore.getAppId() + "/" + qiscusChatRoom.getUniqueId() + "/c");
            mqttAndroidClient.unsubscribe("r/" + roomId + "/typing");
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
        }
        if (scheduledListenRoom != null) {
            scheduledListenRoom.cancel(true);
            scheduledListenRoom = null;
        }
        fallBackListenRoom = null;
    }


    public void unsubsribeChatRoom(QiscusChatRoom qiscusChatRoom) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (qiscusChatRoom != null) {
            activeRooms.remove(qiscusChatRoom.getId());
        }
        RealtimeTransportMode mode = currentMode();
        if (mode.receivesOnPhoenix() && qiscusChatRoom != null) {
            clearMqttRoomRetry();
            PhoenixRealtimeClient client = phoenixClient;
            if (client != null) {
                client.leaveRoom(qiscusChatRoom.getId());
            }
            if (mode == RealtimeTransportMode.BOTH && qiscusChatRoom.isChannel()) {
                try {
                    mqttAndroidClient.unsubscribe(QiscusCore.getAppId() + "/" + qiscusChatRoom.getUniqueId() + "/c");
                } catch (MqttException | NullPointerException | IllegalArgumentException e) {
                    //Do nothing
                }
            }
            return;
        }

        try {
            long roomId = qiscusChatRoom.getId();
            mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/t");
            mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/d");
            mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/r");
            mqttAndroidClient.unsubscribe(QiscusCore.getAppId() + "/" + qiscusChatRoom.getUniqueId() + "/c");
            mqttAndroidClient.unsubscribe("r/" + roomId + "/typing");
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
        }
        if (scheduledListenRoom != null) {
            scheduledListenRoom.cancel(true);
            scheduledListenRoom = null;
        }
        fallBackListenRoom = null;
    }

    @Deprecated
    public void listenUserStatus(String user) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (!currentMode().supportsPresenceAndCustomEvents()) {
            return; // the Phoenix gateway does not forward presence or custom events
        }

        fallBackListenUserStatus = () -> listenUserStatus(user);
        try {
            mqttAndroidClient.subscribe("u/" + user + "/s", 2);
        } catch (MqttException e) {
            //Do nothing
        } catch (NullPointerException | IllegalArgumentException e) {
            connect();
            scheduledListenUserStatus = QiscusAndroidUtil.runOnBackgroundThread(fallBackListenUserStatus, RETRY_PERIOD);
        }
    }

    public void subscribeUserOnlinePresence(String userId) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (!currentMode().supportsPresenceAndCustomEvents()) {
            return; // the Phoenix gateway does not forward presence or custom events
        }

        fallBackListenUserStatus = () -> subscribeUserOnlinePresence(userId);
        try {
            mqttAndroidClient.subscribe("u/" + userId + "/s", 2);
        } catch (MqttException e) {
            //Do nothing
        } catch (NullPointerException | IllegalArgumentException e) {
            connect();
            scheduledListenUserStatus = QiscusAndroidUtil.runOnBackgroundThread(fallBackListenUserStatus, RETRY_PERIOD);
        }
    }

    @Deprecated
    public void unListenUserStatus(String user) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (!currentMode().supportsPresenceAndCustomEvents()) {
            return; // the Phoenix gateway does not forward presence or custom events
        }

        try {
            mqttAndroidClient.unsubscribe("u/" + user + "/s");
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
        }
        if (scheduledListenUserStatus != null) {
            scheduledListenUserStatus.cancel(true);
            scheduledListenUserStatus = null;
        }
        fallBackListenUserStatus = null;
    }

    public void unsubscribeUserOnlinePresence(String userId) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (!currentMode().supportsPresenceAndCustomEvents()) {
            return; // the Phoenix gateway does not forward presence or custom events
        }

        try {
            mqttAndroidClient.unsubscribe("u/" + userId + "/s");
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
        }
        if (scheduledListenUserStatus != null) {
            scheduledListenUserStatus.cancel(true);
            scheduledListenUserStatus = null;
        }
        fallBackListenUserStatus = null;
    }

    @Deprecated
    private void setUserStatus(boolean online) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (!currentMode().supportsPresenceAndCustomEvents()) {
            return; // the Phoenix gateway does not forward presence or custom events
        }

        try {
            if (!isMqttConnected() && connecting != true) {
                connect();
            } else {
                try {
                    MqttMessage message = new MqttMessage();
                    message.setPayload(online ? "1".getBytes() : "0".getBytes());
                    message.setQos(1);
                    message.setRetained(true);
                    mqttAndroidClient.publish("u/" + qiscusAccount.getEmail() + "/s", message);
                } catch (MqttException | NullPointerException | IllegalArgumentException e) {
                    //Do nothing
                }
            }
        } catch (NullPointerException e) {
            connect();
        } catch (Exception ignored) {
            //ignored
        }

    }

    public void publishOnlinePresence(boolean isOnline) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (!currentMode().supportsPresenceAndCustomEvents()) {
            return; // the Phoenix gateway does not forward presence or custom events
        }

        try {
            if (!isMqttConnected() && connecting != true) {
                connect();
            } else {
                try {
                    MqttMessage message = new MqttMessage();
                    message.setPayload(isOnline ? "1".getBytes() : "0".getBytes());
                    message.setQos(1);
                    message.setRetained(true);
                    mqttAndroidClient.publish("u/" + qiscusAccount.getEmail() + "/s", message);
                } catch (MqttException | NullPointerException | IllegalArgumentException e) {
                    //Do nothing
                }
            }
        } catch (NullPointerException e) {
            connect();
        } catch (Exception ignored) {
            //ignored
        }

    }

    @Deprecated
    public void setUserTyping(long roomId, boolean typing) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }

        publishTypingOnPhoenix(roomId, typing);
        if (!currentMode().publishesTypingOnMqtt()) {
            return;
        }
        checkAndConnect();
        try {
            MqttMessage message = new MqttMessage();
            message.setPayload((typing ? "1" : "0").getBytes());
            mqttAndroidClient.publish("r/" + roomId + "/" + roomId + "/"
                    + qiscusAccount.getEmail() + "/t", message);
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
        }
    }

    public void publishTyping(long roomId, boolean isTyping) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }

        // "phoenix": gateway only. "both": gateway AND MQTT. "mqtt": MQTT only (unchanged).
        publishTypingOnPhoenix(roomId, isTyping);
        if (!currentMode().publishesTypingOnMqtt()) {
            return;
        }
        checkAndConnect();
        try {
            MqttMessage message = new MqttMessage();
            message.setPayload((isTyping ? "1" : "0").getBytes());
            mqttAndroidClient.publish("r/" + roomId + "/" + roomId + "/"
                    + qiscusAccount.getEmail() + "/t", message);
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
        }
    }

    @Deprecated
    public void setUserRead(long roomId, long commentId) {
        Observable.fromCallable(() -> QiscusCore.getDataStore().getChatRoom(roomId))
                .filter(room -> room != null)
                .flatMap(room -> QiscusApi.getInstance().updateCommentStatus(roomId, commentId, 0))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(aVoid -> {
                }, QiscusErrorLogger::print);
    }

    @Deprecated
    public void setUserDelivery(long roomId, long commentId) {
        Observable.fromCallable(() -> QiscusCore.getDataStore().getChatRoom(roomId))
                .filter(room -> room != null)
                .filter(room -> !room.isChannel())
                .flatMap(room -> QiscusApi.getInstance().updateCommentStatus(roomId, 0, commentId))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(aVoid -> {
                }, QiscusErrorLogger::print);
    }

    public void markAsRead(long roomId, long commentId) {
        Observable.fromCallable(() -> QiscusCore.getDataStore().getChatRoom(roomId))
                .filter(room -> room != null)
                .flatMap(room -> QiscusApi.getInstance().updateCommentStatus(roomId, commentId, 0))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(aVoid -> {
                }, QiscusErrorLogger::print);
    }

    public void markAsDelivered(long roomId, long commentId) {
        Observable.fromCallable(() -> QiscusCore.getDataStore().getChatRoom(roomId))
                .filter(room -> room != null)
                .filter(room -> !room.isChannel())
                .flatMap(room -> QiscusApi.getInstance().updateCommentStatus(roomId, 0, commentId))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(aVoid -> {
                }, QiscusErrorLogger::print);
    }

    @Deprecated
    public void setEvent(long roomId, JSONObject data) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (!currentMode().supportsPresenceAndCustomEvents()) {
            return; // the Phoenix gateway does not forward presence or custom events
        }

        checkAndConnect();
        try {
            JSONObject payload = new JSONObject();
            payload.put("sender", qiscusAccount.getEmail());
            payload.put("data", data);

            MqttMessage message = new MqttMessage();
            message.setPayload((payload.toString().getBytes()));

            mqttAndroidClient.publish("r/" + roomId + "/" + roomId + "/e", message);
        } catch (MqttException | NullPointerException | IllegalArgumentException | JSONException e) {
            //Do nothing
        }
    }

    public void publishCustomEvent(long roomId, JSONObject data) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (!currentMode().supportsPresenceAndCustomEvents()) {
            return; // the Phoenix gateway does not forward presence or custom events
        }

        checkAndConnect();
        try {
            JSONObject payload = new JSONObject();
            payload.put("sender", qiscusAccount.getEmail());
            payload.put("data", data);

            MqttMessage message = new MqttMessage();
            message.setPayload((payload.toString().getBytes()));

            mqttAndroidClient.publish("r/" + roomId + "/" + roomId + "/e", message);
        } catch (MqttException | NullPointerException | IllegalArgumentException | JSONException e) {
            //Do nothing
        }
    }

    @Deprecated
    public void listenEvent(long roomId) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (!currentMode().supportsPresenceAndCustomEvents()) {
            return; // the Phoenix gateway does not forward presence or custom events
        }
        QiscusLogger.print(TAG, "Listening event...");
        fallbackListenEvent = () -> listenEvent(roomId);
        try {
            mqttAndroidClient.subscribe("r/" + roomId + "/" + roomId + "/e", 2);
        } catch (MqttException e) {
            //Do nothing
        } catch (NullPointerException | IllegalArgumentException e) {
            connect();
            scheduledListenEvent = QiscusAndroidUtil.runOnBackgroundThread(fallbackListenEvent, RETRY_PERIOD);
        }
    }

    public void subsribeCustomEvent(long roomId) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (!currentMode().supportsPresenceAndCustomEvents()) {
            return; // the Phoenix gateway does not forward presence or custom events
        }

        QiscusLogger.print(TAG, "Listening event...");
        fallbackListenEvent = () -> subsribeCustomEvent(roomId);
        try {
            mqttAndroidClient.subscribe("r/" + roomId + "/" + roomId + "/e", 2);
        } catch (MqttException e) {
            //Do nothing
        } catch (NullPointerException | IllegalArgumentException e) {
            connect();
            scheduledListenEvent = QiscusAndroidUtil.runOnBackgroundThread(fallbackListenEvent, RETRY_PERIOD);
        }
    }

    @Deprecated
    public void unlistenEvent(long roomId) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (!currentMode().supportsPresenceAndCustomEvents()) {
            return; // the Phoenix gateway does not forward presence or custom events
        }

        try {
            mqttAndroidClient.unsubscribe("r/" + roomId + "/" + roomId + "/e");
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
        }
        if (scheduledListenEvent != null) {
            scheduledListenEvent.cancel(true);
            scheduledListenEvent = null;
        }
        fallbackListenEvent = null;
    }

    public void unsubsribeCustomEvent(long roomId) {
        if (!QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (!currentMode().supportsPresenceAndCustomEvents()) {
            return; // the Phoenix gateway does not forward presence or custom events
        }

        try {
            mqttAndroidClient.unsubscribe("r/" + roomId + "/" + roomId + "/e");
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
        }
        if (scheduledListenEvent != null) {
            scheduledListenEvent.cancel(true);
            scheduledListenEvent = null;
        }
        fallbackListenEvent = null;
    }

    private void checkAndConnect() {
        try {
            if (!isMqttConnected()) {
                connectMqtt();
            }
        } catch (NullPointerException e) {
            connectMqtt();
        } catch (Exception ignored) {
            //ignored
        }
    }

    @Override
    public void connectionLost(Throwable cause) {
        if (ignoreMqttCallback()) {
            return;
        }
        if (reconnectCounter == 0) {
            getMqttBrokerUrlFromLB();
        }else if (reconnectCounter >= 3){
            connecting = false;
            if (currentMode() == RealtimeTransportMode.BOTH) {
                // MQTT only carries typing/presence here, Phoenix keeps receiving
                return;
            }
            QiscusCore.setEnableDisableRealtime(false);
            EventBus.getDefault().post(QiscusMqttStatusEvent.DISCONNECTED);
            QiscusLogger.print(TAG, "Realtime using sync");
            return;
        }

        postMqttStatus(QiscusMqttStatusEvent.DISCONNECTED);
        reconnectCounter++;
        if (cause != null) {
            try {
                eventReport("MQTT", "CONNECTION_LOST", cause.toString());
            } catch (NullPointerException d) {
                //ignored
            } catch (Exception d) {
                //ignored
            }
        } else {
            eventReport("MQTT", "CONNECTION_LOST",
                    "Lost connection, will try reconnect in " + RETRY_PERIOD + " ms");
        }

        QiscusErrorLogger.print(TAG, "Lost connection, will try reconnect in "
                + RETRY_PERIOD + " ms");
        connecting = false;
        scheduledConnect = QiscusAndroidUtil.runOnBackgroundThread(fallbackConnect, RETRY_PERIOD);
    }

    @Override
    public void messageArrived(String topic, MqttMessage message) throws Exception {
        try {
            handleMessage(topic, new String(message.getPayload()));
        } catch (Exception ignored) {
            //Do nothing
        }
    }

    private void handleMessage(String topic, String message) {
        String userTopicId = userTopicId();
        if (topic.equals(userTopicId + "/n")) {
            try {
                handleNotification(new JSONObject(message));
            } catch (JSONException e) {
                QiscusLogger.print(e.getMessage());
            }
        } else if (topic.equals(userTopicId + "/c")
                || (topic.startsWith(QiscusCore.getAppId()) && topic.endsWith("/c"))) {
            QiscusComment qiscusComment = jsonToComment(message);
            if (qiscusComment == null) {
                return;
            }
            handleReceivedComment(qiscusComment);
        } else if (topic.equals(userTopicId + "/update")
                || (topic.startsWith(QiscusCore.getAppId()) && topic.endsWith("/update"))) {
            QiscusComment qiscusComment = jsonToComment(message);
            if (qiscusComment == null) {
                return;
            }
            handleUpdateComment(qiscusComment);
        } else if (topic.startsWith("r/") && topic.endsWith("/t")) {
            String[] data = topic.split("/");
            if (!data[3].equals(qiscusAccount.getEmail())) {
                QiscusChatRoomEvent event = new QiscusChatRoomEvent()
                        .setRoomId(Long.parseLong(data[1]))
                        .setUser(data[3])
                        .setEvent(QiscusChatRoomEvent.Event.TYPING)
                        .setTyping("1".equals(message));
                EventBus.getDefault().post(event);
            }
        } else if (topic.startsWith("r/") && topic.endsWith("/typing")) {
            String[] data = topic.split("/");
            try {
                JSONObject dataPayload = new JSONObject(message);
                String senderId = dataPayload.optString("sender_id");
                String senderName = dataPayload.optString("sender_name");
                String textMessage = dataPayload.optString("text");
                Boolean statusTyping = dataPayload.optInt("status") == 1;

                QiscusChatRoomTypingAIEvent event = new QiscusChatRoomTypingAIEvent()
                        .setRoomId(Long.parseLong(data[1]))
                        .setSenderId(senderId)
                        .setSenderName(senderName)
                        .setTyping(statusTyping)
                        .setTextMessage(textMessage);

                EventBus.getDefault().post(event);
            } catch (JSONException e) {
                throw new RuntimeException(e);
            }

        } else if (topic.startsWith("r/") && topic.endsWith("/d")) {
            String[] data = topic.split("/");
            if (!data[3].equals(qiscusAccount.getEmail())) {
                String[] payload = message.split(":");
                QiscusChatRoomEvent event = new QiscusChatRoomEvent()
                        .setRoomId(Long.parseLong(data[1]))
                        .setUser(data[3])
                        .setEvent(QiscusChatRoomEvent.Event.DELIVERED)
                        .setCommentId(Long.parseLong(payload[0]))
                        .setCommentUniqueId(payload[1]);
                EventBus.getDefault().post(event);
            }
        } else if (topic.startsWith("r/") && topic.endsWith("/r")) {
            String[] data = topic.split("/");
            if (!data[3].equals(qiscusAccount.getEmail())) {
                String[] payload = message.split(":");
                QiscusChatRoomEvent event = new QiscusChatRoomEvent()
                        .setRoomId(Long.parseLong(data[1]))
                        .setUser(data[3])
                        .setEvent(QiscusChatRoomEvent.Event.READ)
                        .setCommentId(Long.parseLong(payload[0]))
                        .setCommentUniqueId(payload[1]);
                EventBus.getDefault().post(event);
            }
        } else if (topic.startsWith("u/") && topic.endsWith("/s")) {
            String[] data = topic.split("/");
            if (!data[1].equals(qiscusAccount.getEmail())) {
                String[] status = message.split(":");
                Calendar calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
                calendar.setTimeInMillis(Long.parseLong(status[1].substring(0, 13)));
                QiscusUserStatusEvent event = new QiscusUserStatusEvent(data[1], "1".equals(status[0]),
                        calendar.getTime());
                EventBus.getDefault().post(event);
            }
        } else if (topic.startsWith("r/") && topic.endsWith("/e")) {
            String[] data = topic.split("/");
            JSONObject eventPayload = parseEventData(message);
            try {
                if (eventPayload != null &&
                        !eventPayload.getString("sender").equals(qiscusAccount.getEmail())) {
                    QiscusChatRoomEvent event = new QiscusChatRoomEvent()
                            .setRoomId(Long.parseLong(data[1]))
                            .setUser(eventPayload.getString("sender"))
                            .setEvent(QiscusChatRoomEvent.Event.CUSTOM)
                            .setEventData(eventPayload.getJSONObject("data"));
                    EventBus.getDefault().post(event);
                }
            } catch (JSONException e) {
                QiscusErrorLogger.print(e);
            }
        }
    }

    private JSONObject parseEventData(String message) {
        try {
            return new JSONObject(message);
        } catch (JSONException e) {
            QiscusErrorLogger.print(e);
        }
        return null;
    }

    @Override
    public void deliveryComplete(IMqttDeliveryToken token) {
    }

    @Override
    public void connectComplete(boolean reconnect, String serverUri) {
        if (ignoreMqttCallback()) {
            // a connect started before /config moved the app to "phoenix": release it. Closed
            // directly: disconnectMqtt() returns early when the config change already ran it
            mqttStarted = false;
            try {
                mqttAndroidClient.disconnect();
                mqttAndroidClient.close();
            } catch (MqttException | NullPointerException | IllegalArgumentException e) {
                //Do nothing
            } catch (RuntimeException e) {
                //Do nothing
            }
            return;
        }
        if (!isMqttConnected()) {
            connecting = false;
            reconnectCounter = 0;
            restartMqttConnection();
        } else {
            // if connected, update flag to true
            QiscusCore.setCacheMqttBrokerUrl(QiscusCore.getMqttBrokerUrl(), true);

            if (!QiscusCore.getEnableRealtime()) {
                disconnect();
                return;
            }

            try {
                QiscusLogger.print(TAG, "Connected..." + mqttAndroidClient.getClientId() + " " + QiscusCore.getMqttBrokerUrl());
                postMqttStatus(QiscusMqttStatusEvent.CONNECTED);
                reporting = true;

                connecting = false;
                reconnectCounter = 0;
                listenComment();
                listenNotification();
                if (resubscribeRoomsOnMqtt && currentMode() == RealtimeTransportMode.MQTT) {
                    // Phoenix handed over to MQTT: subscribe every room the app has open
                    resubscribeRoomsOnMqtt = false;
                    for (QiscusChatRoom room : activeRooms.values()) {
                        subscribeChatRoom(room);
                    }
                }
                if (currentMode() == RealtimeTransportMode.BOTH) {
                    // channel room comments are not on the gateway: keep them on MQTT
                    for (QiscusChatRoom room : activeRooms.values()) {
                        if (room.isChannel()) {
                            subscribeChannelCommentsOnMqtt(room);
                        }
                    }
                }
                if (fallBackListenRoom != null) {
                    scheduledListenRoom = QiscusAndroidUtil.runOnBackgroundThread(fallBackListenRoom);
                }
                if (fallBackListenUserStatus != null) {
                    scheduledListenUserStatus = QiscusAndroidUtil.runOnBackgroundThread(fallBackListenUserStatus);
                }
                if (scheduledConnect != null) {
                    scheduledConnect.cancel(true);
                    scheduledConnect = null;
                }
                scheduleUserStatus();
            } catch (NullPointerException e) {
                //ignored
                QiscusErrorLogger.print("QiscusPusherApi 2", " nullpointer: " + e);
            } catch (IllegalArgumentException e1) {
                //Do nothing
                QiscusErrorLogger.print("QiscusPusherApi 2", " IllegalArgumentException: " + e1);
                if (e1 != null) {
                    try {
                        QiscusLogger.print(TAG, "Connected..." + e1.toString());
                    } catch (NullPointerException e) {
                        //ignored
                    } catch (Exception e) {
                        //ignored
                    }
                }
            } catch (Exception e) {
                //ignored
                QiscusErrorLogger.print("QiscusPusherApi 2", " Exception: " + e);
            }
        }
    }

    @Override
    public void onSuccess(IMqttToken asyncActionToken) {

    }

    @Override
    public void onFailure(IMqttToken asyncActionToken, Throwable exception) {
        if (ignoreMqttCallback()) {
            return;
        }
        if (exception instanceof MqttException) {
            int reason = ((MqttException) exception).getReasonCode();
            if ((reason == MqttException.REASON_CODE_FAILED_AUTHENTICATION
                    || reason == MqttException.REASON_CODE_NOT_AUTHORIZED)
                    && QiscusCore.clearRefusedMqttLogin()) {
                // the broker refused the login from mqtt_config (per-user token reset, or the
                // shared account rotated / mode switched): the next connect asks mqtt_config again
                mqttLoginPerUser.set(false);
                QiscusLogger.print(TAG, "MQTT login refused: asking mqtt_config again on the next connect");
            }
        }
        if (reconnectCounter == 0) {
            getMqttBrokerUrlFromLB();
        }else if (reconnectCounter >= 3){
            if (currentMode() == RealtimeTransportMode.BOTH) {
                connecting = false;
                return;
            }
            QiscusCore.setEnableDisableRealtime(false);
            connecting = false;
            EventBus.getDefault().post(QiscusMqttStatusEvent.DISCONNECTED);
            QiscusLogger.print(TAG, "Realtime using sync");
            return;
        }

        postMqttStatus(QiscusMqttStatusEvent.DISCONNECTED);
        if (exception != null) {
            try {
                eventReport("MQTT", "FAILURE_TO_CONNECT", exception.toString());
            } catch (NullPointerException e) {
                //ignored
            } catch (Exception e) {
                //ignored
            }
        } else {
            eventReport("MQTT", "FAILURE_TO_CONNECT", "Failure to connect, try again in "
                    + RETRY_PERIOD + " ms");
        }

        reconnectCounter++;
        QiscusErrorLogger.print(TAG, "Failure to connect, try again in " + RETRY_PERIOD + " ms");
        connecting = false;
        scheduledConnect = QiscusAndroidUtil.runOnBackgroundThread(fallbackConnect, RETRY_PERIOD);
    }

    @Subscribe
    public void onUserEvent(QiscusUserEvent userEvent) {
        switch (userEvent) {
            case LOGOUT:
                activeRooms.clear();
                subscribedUserTopicId = null;
                mqttLoginPerUser.set(false);
                connectionRealtimeId = "";
                disconnect();
                break;
        }
    }

    private synchronized void scheduleUserStatus() {
        // one loop only: MQTT connects and Phoenix connects may both ask for it ("both")
        if (scheduledUserStatus != null) {
            scheduledUserStatus.cancel(false);
        }
        scheduledUserStatus = QiscusCore.getTaskExecutor()
                .scheduleWithFixedDelay(() -> {
                    if (QiscusCore.hasSetupUser()) {
                        if (QiscusCore.isOnForeground()) {
                            QiscusResendCommentHelper.tryResendPendingComment();
                        }
                        retryMqttCompanionIfDue();
                        // "both" fell back to MQTT: look again (growing interval) whether Phoenix works now
                        retryPhoenixAfterFallbackIfDue();
                        if (isMqttConnected()) {
                            if (QiscusCore.isOnForeground()) {
                                setOfflineCounter = 0;
                                publishOnlinePresence(true);
                            } else {
                                if (setOfflineCounter <= 2) {
                                    publishOnlinePresence(false);
                                    setOfflineCounter++;
                                }
                            }
                        }
                    } else {
                        stopUserStatus();
                    }
                }, 0, 10, TimeUnit.SECONDS);
    }

    /**
     * MQTT callbacks that arrive while the app is on "phoenix" (a connect started before /config
     * arrived, e.g. a cold start from a push) must not schedule retries against the disabled
     * broker, nor switch realtime off after 3 failures: that would also stop Phoenix.
     */
    private boolean ignoreMqttCallback() {
        if (currentMode().usesMqtt()) {
            return false;
        }
        connecting = false;
        return true;
    }

    /**
     * The 10 s loop (pending comment resend, presence) also serves "phoenix" mode. Leaving MQTT
     * while Phoenix keeps the session (both -> phoenix) must not stop it: Phoenix does not
     * reconnect on that switch, so nothing would start the loop again.
     */
    private void stopUserStatusUnlessPhoenixContinues() {
        if (currentMode() == RealtimeTransportMode.PHOENIX && phoenixClient != null) {
            if (scheduledUserStatus == null || scheduledUserStatus.isCancelled()) {
                scheduleUserStatus();
            }
            return;
        }
        stopUserStatus();
    }

    private synchronized void stopUserStatus() {
        if (scheduledUserStatus != null) {
            scheduledUserStatus.cancel(true);
        }
    }


    // ====================================================================================
    // Phoenix realtime gateway (qismo-realtime). MQTT stays the default and the fallback.
    // ====================================================================================

    /**
     * The transport in effect right now: the /config selection, degraded to MQTT when the
     * realtime url is empty or not wss://, or after Phoenix failed for this session.
     */
    RealtimeTransportMode currentMode() {
        return RealtimeTransportMode.effective(QiscusCore.getRealtimeTransportMode(),
                QiscusCore.getRealtimeUrl(), phoenixFailed);
    }

    /** In "both" mode MQTT is only a helper (typing/presence): connection status follows Phoenix. */
    private void postMqttStatus(QiscusMqttStatusEvent event) {
        if (currentMode() == RealtimeTransportMode.BOTH) {
            return;
        }
        EventBus.getDefault().post(event);
    }

    /**
     * Called by QiscusCore every time /config stored its realtime fields. Gives Phoenix another
     * chance (clears the sticky fallback) and lets go of whatever the new mode no longer uses.
     */
    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public void onRealtimeConfigChanged() {
        // every applied /config counts for the refresh throttle (the first load included)
        lastRealtimeConfigRefreshMs = System.currentTimeMillis();
        boolean wasFallback = phoenixFailed;
        phoenixFailed = false;
        RealtimeTransportMode mode = currentMode();
        String url = QiscusCore.getRealtimeUrl();
        transportChangedByConfig = wasFallback || mode != lastAppliedMode || !url.equals(lastAppliedUrl);
        lastAppliedMode = mode;
        lastAppliedUrl = url;
        PhoenixRealtimeClient client = phoenixClient;
        if (client != null && (!mode.receivesOnPhoenix() || !url.equals(phoenixClientUrl))) {
            stopPhoenix();
        }
        if (mqttStarted && mode.receivesOnPhoenix()) {
            if (!mode.usesMqtt()) {
                disconnectMqtt();
            } else if (isMqttConnected()) {
                // "both": MQTT keeps its receiving topics until Phoenix's user:me joined, so a
                // Phoenix that fails again (e.g. websockets blocked) leaves no gap. A comment that
                // arrives twice in the overlap is dropped by handleComment (same unique id).
                mqttReceivingUntilPhoenixJoins = true;
            }
        }
    }

    /** Phoenix proved it works: MQTT stops receiving what Phoenix now delivers ("both"). */
    private void onPhoenixJoined() {
        fallbackRetries = 0;
        if (!mqttReceivingUntilPhoenixJoins) {
            return;
        }
        mqttReceivingUntilPhoenixJoins = false;
        if (currentMode() == RealtimeTransportMode.BOTH && isMqttConnected()) {
            unsubscribeMqttReceiving();
        }
    }

    private synchronized PhoenixScheduler getPhoenixScheduler() {
        if (phoenixScheduler == null) {
            phoenixScheduler = new ExecutorPhoenixScheduler();
        }
        return phoenixScheduler;
    }

    private synchronized void startPhoenix() {
        if (!QiscusCore.hasSetupUser() || !QiscusAndroidUtil.isNetworkAvailable()
                || !QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        // checked again under the lock: a fallback to MQTT may have happened since the caller looked
        RealtimeTransportMode mode = currentMode();
        if (!mode.receivesOnPhoenix()) {
            return;
        }
        String url = QiscusCore.getRealtimeUrl();
        QiscusAccount account = QiscusCore.getQiscusAccount();
        String userToken = account == null ? null : account.getToken();
        if (phoenixClient != null && (!url.equals(phoenixClientUrl)
                || !java.util.Objects.equals(userToken, phoenixClientToken))) {
            // a new url, or a refreshed user token: user:me of the old socket stays bound to the
            // old token, so a new socket (with a token signed for the new one) is needed
            stopPhoenix();
        }
        if (phoenixClient == null) {
            // only "both" has an MQTT broker to fall back to; for an app on "phoenix" sdk-api
            // disables the broker, so the client keeps retrying and /sync covers the gaps
            PhoenixSink sink = new PhoenixSink();
            PhoenixRealtimeClient client = new PhoenixRealtimeClient(url, new PhoenixApi(), sink,
                    new OkHttpPhoenixTransport.OkHttpFactory(), getPhoenixScheduler(), new Random(),
                    message -> QiscusLogger.print(TAG, "Phoenix: " + message),
                    mode == RealtimeTransportMode.BOTH);
            sink.owner = client;
            phoenixClient = client;
            phoenixClientUrl = url;
            phoenixClientToken = userToken;
            for (QiscusChatRoom room : activeRooms.values()) {
                if (!room.isChannel()) {
                    client.joinRoom(room.getId());
                }
            }
        }
        qiscusAccount = QiscusCore.getQiscusAccount();
        phoenixClient.connect();
    }

    private synchronized void stopPhoenix() {
        PhoenixRealtimeClient client = phoenixClient;
        phoenixClient = null;
        phoenixClientUrl = null;
        if (client != null) {
            client.disconnect();
        }
    }

    private void publishTypingOnPhoenix(long roomId, boolean typing) {
        if (!currentMode().publishesTypingOnPhoenix()) {
            return;
        }
        PhoenixRealtimeClient client = phoenixClient;
        if (client != null) {
            client.publishTyping(roomId, typing);
        }
    }

    /**
     * "both" mode only: Phoenix failed 3 times in a row before it ever joined, MQTT takes over
     * receiving for this session (until the next /config).
     */
    private void fallbackToMqtt(String reason) {
        if (QiscusCore.getRealtimeTransportMode() != RealtimeTransportMode.BOTH) {
            // a client built in "both" and kept across both -> phoenix: no broker to fall back to
            // the client gave up and stopped: replace it by one that never gives up and reconnect
            QiscusLogger.print(TAG, "Phoenix give-up ignored outside \"both\": " + reason);
            stopPhoenix();
            QiscusAndroidUtil.runOnUIThread(this::restartConnection);
            return;
        }
        QiscusLogger.print(TAG, "Phoenix unavailable, falling back to MQTT: " + reason);
        phoenixFailed = true;
        lastFallbackRetryMs = System.currentTimeMillis();
        stopPhoenix();
        // MQTT is usually ALREADY connected in "both" mode (for typing/presence) but without the
        // receiving topics: reconcileTransport subscribes them instead of waiting for a connect
        QiscusAndroidUtil.runOnUIThread(() -> reconcileTransport(true));
    }

    /** "both" after a fallback: try Phoenix again on a growing schedule (5, 10, 20, 40, 60 min). */
    private void retryPhoenixAfterFallbackIfDue() {
        if (!phoenixFailed) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (this) {
            if (now - lastFallbackRetryMs < RealtimeTransportMode.fallbackRetryDelayMs(fallbackRetries)) {
                return;
            }
            lastFallbackRetryMs = now;
            fallbackRetries++;
        }
        refreshRealtimeConfigIfDue("retry after fallback", true);
    }

    /**
     * Makes the connections match currentMode() after a transport change (/config reloaded after
     * transport_changed) or a fallback: MQTT subscribes its receiving topics when it becomes the
     * receiving transport, then everything reconnects and a sync covers the switch.
     *
     * @param force false after a /config reload: nothing is done when that reload changed neither
     *              the effective mode nor the url (a periodic or foreground reload)
     */
    private void reconcileTransport(boolean force) {
        if (!force && !transportChangedByConfig) {
            return;
        }
        transportChangedByConfig = false;
        RealtimeTransportMode mode = currentMode();
        if (mode == RealtimeTransportMode.MQTT) {
            if (isMqttConnected()) {
                listenComment();
                listenNotification();
                for (QiscusChatRoom room : activeRooms.values()) {
                    subscribeChatRoom(room);
                }
                postMqttStatus(QiscusMqttStatusEvent.CONNECTED);
            } else {
                resubscribeRoomsOnMqtt = true;
            }
        }
        restartConnection();
        if (QiscusCore.hasSetupUser()) {
            syncFromPhoenix();
        }
    }

    /** MQTT -> "both": Phoenix receives now. Channel room comments stay on MQTT (not on the gateway). */
    private void unsubscribeMqttReceiving() {
        try {
            String topicId = userTopicId();
            subscribedUserTopicId = null;
            mqttAndroidClient.unsubscribe(topicId + "/c");
            mqttAndroidClient.unsubscribe(topicId + "/update");
            mqttAndroidClient.unsubscribe(topicId + "/n");
            for (QiscusChatRoom room : activeRooms.values()) {
                long roomId = room.getId();
                mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/t");
                mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/d");
                mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/r");
                mqttAndroidClient.unsubscribe("r/" + roomId + "/typing");
            }
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
        }
        clearMqttRoomRetry();
    }

    private void subscribeChannelCommentsOnMqtt(QiscusChatRoom room) {
        try {
            mqttAndroidClient.subscribe(QiscusCore.getAppId() + "/" + room.getUniqueId() + "/c", 2);
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            // not connected yet: connectComplete subscribes the channel rooms again
        }
    }

    /** A room retry left over from MQTT must not re-subscribe a room once Phoenix receives. */
    private void clearMqttRoomRetry() {
        fallBackListenRoom = null;
        if (scheduledListenRoom != null) {
            scheduledListenRoom.cancel(true);
            scheduledListenRoom = null;
        }
    }

    /** Offline presence without ever (re)connecting anything: used while disconnecting. */
    private void publishOfflinePresenceIfConnected() {
        if (!isMqttConnected() || qiscusAccount == null) {
            return;
        }
        try {
            MqttMessage message = new MqttMessage();
            message.setPayload("0".getBytes());
            message.setQos(1);
            message.setRetained(true);
            mqttAndroidClient.publish("u/" + qiscusAccount.getEmail() + "/s", message);
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
        }
    }

    private void syncFromPhoenix() {
        QiscusApi.getInstance().sync()
                .doOnSubscribe(() -> {
                    EventBus.getDefault().post(QiscusSyncEvent.STARTED);
                    QiscusLogger.print("Sync started...");
                })
                .doOnCompleted(() -> {
                    EventBus.getDefault().post(QiscusSyncEvent.COMPLETED);
                    QiscusLogger.print("Sync completed...");
                    if (QiscusCore.getEnableSyncEvent()) {
                        QiscusApi.getInstance().synchronizeEvent(QiscusEventCache.getInstance().getLastEventId())
                                .subscribeOn(Schedulers.io())
                                .subscribe(events -> {
                                }, QiscusErrorLogger::print);
                    }
                })
                .subscribeOn(Schedulers.io())
                .subscribe(QiscusPusherApi::handleReceivedComment, throwable -> {
                    QiscusErrorLogger.print(throwable);
                    EventBus.getDefault().post(QiscusSyncEvent.FAILED);
                    QiscusLogger.print("Sync failed...");
                });
    }

    /**
     * Gateway events are fed through the same handler MQTT messages use, by rebuilding the MQTT
     * topic they would have arrived on. That keeps one code path for parsing and dedup.
     */
    private void dispatchFromPhoenix(String userTopicSuffix, String topic, String payload) {
        // the MQTT callbacks (MqttAndroidClient) run on the main thread, and app subscribers of
        // the EventBus events posted by handleMessage rely on that: deliver Phoenix events there
        // too, which also keeps slow subscribers off the Phoenix loop (heartbeat) thread
        QiscusAndroidUtil.runOnUIThread(() -> {
            try {
                qiscusAccount = QiscusCore.getQiscusAccount();
                String resolved = userTopicSuffix != null ? userTopicId() + userTopicSuffix : topic;
                handleMessage(resolved, payload);
            } catch (Exception e) {
                QiscusErrorLogger.print(e);
            }
        });
    }

    /**
     * Reloads /config and reconciles the transport, at most once per
     * {@link #REALTIME_CONFIG_REFRESH_MIN_MS} unless forced. Covers what transport_changed alone
     * cannot: a missed event (socket closed, app in background), a failed reload, a sticky MQTT
     * fallback in "both", and a socket token answered 404 (app no longer on phoenix/both).
     * Apps configured on "mqtt" are never reloaded from here (unchanged behaviour).
     */
    private void refreshRealtimeConfigIfDue(String reason, boolean force) {
        if (!QiscusCore.hasSetupUser()) {
            return;
        }
        if (!force && QiscusCore.getRealtimeTransportMode() == RealtimeTransportMode.MQTT) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (this) {
            if (!force && now - lastRealtimeConfigRefreshMs < REALTIME_CONFIG_REFRESH_MIN_MS) {
                return;
            }
            lastRealtimeConfigRefreshMs = now;
        }
        QiscusLogger.print(TAG, "Reloading realtime config: " + reason);
        QiscusCore.reloadRealtimeConfig(() -> QiscusAndroidUtil.runOnUIThread(() -> reconcileTransport(false)));
    }

    /** App came to the foreground (BackgroundForegroundListener). */
    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public void onAppForeground() {
        refreshRealtimeConfigIfDue("foreground", false);
    }

    /**
     * "both": after the bounded MQTT retries are used up while Phoenix stays connected, nothing
     * else reconnects the MQTT companion (the sync job only restarts when isConnected() is false),
     * so channel room comments, presence and typing towards older SDKs would stay off. Retried
     * from the 10 s loop at most once per {@link #MQTT_COMPANION_RETRY_MS}.
     */
    private void retryMqttCompanionIfDue() {
        if (currentMode() != RealtimeTransportMode.BOTH || isMqttConnected() || connecting
                || !QiscusCore.getEnableRealtime() || !QiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (this) {
            if (now - lastMqttCompanionRetryMs < MQTT_COMPANION_RETRY_MS) {
                return;
            }
            lastMqttCompanionRetryMs = now;
        }
        reconnectCounter = 0;
        QiscusAndroidUtil.runOnUIThread(this::restartMqttConnection);
    }

    private final class PhoenixApi implements PhoenixRealtimeClient.Api {
        @Override
        public String fetchSocketToken() {
            try {
                return QiscusApi.getInstance().getRealtimeToken().toBlocking().first();
            } catch (retrofit2.HttpException e) {
                if (e.code() == 404) {
                    // sdk-api: "realtime transport is not phoenix", a transport_changed was missed
                    refreshRealtimeConfigIfDue("socket token 404", false);
                }
                throw e;
            }
        }

        @Override
        public String fetchRoomToken(long roomId) {
            return QiscusApi.getInstance().getRealtimeRoomToken(roomId).toBlocking().first();
        }
    }

    /**
     * Bound to ONE client: events still in flight from a client that was stopped or replaced
     * (url change, fallback, transport switch) are ignored, so they can never stop or switch
     * the client that replaced it.
     */
    private final class PhoenixSink implements PhoenixRealtimeClient.EventSink {
        volatile PhoenixRealtimeClient owner;

        private boolean stale() {
            return owner == null || owner != phoenixClient;
        }

        @Override
        public void onNewComment(String payload) {
            if (stale()) {
                return;
            }
            dispatchFromPhoenix("/c", null, payload);
        }

        @Override
        public void onCommentUpdated(String payload) {
            if (stale()) {
                return;
            }
            dispatchFromPhoenix("/update", null, payload);
        }

        @Override
        public void onNotification(String payload) {
            if (stale()) {
                return;
            }
            dispatchFromPhoenix("/n", null, payload);
        }

        @Override
        public void onRoomStatus(long roomId, String user, boolean read, String payload) {
            if (user == null || stale()) {
                return;
            }
            dispatchFromPhoenix(null, "r/" + roomId + "/" + roomId + "/" + user + (read ? "/r" : "/d"), payload);
        }

        @Override
        public void onTyping(long roomId, String user, boolean typing) {
            if (user == null || stale()) {
                return;
            }
            dispatchFromPhoenix(null, "r/" + roomId + "/" + roomId + "/" + user + "/t", typing ? "1" : "0");
        }

        @Override
        public void onTypingAI(long roomId, String payload) {
            if (stale()) {
                return;
            }
            dispatchFromPhoenix(null, "r/" + roomId + "/typing", payload);
        }

        @Override
        public void onRoomLeft(long roomId) {
            if (stale()) {
                return;
            }
            // removed from the room: a later restart or switch to MQTT must not join it again
            activeRooms.remove(roomId);
        }

        @Override
        public void onUserChannelJoined() {
            if (stale()) {
                return;
            }
            QiscusAndroidUtil.runOnUIThread(QiscusPusherApi.this::onPhoenixJoined);
            // the gateway requires a sync after every (re)join of user:me
            syncFromPhoenix();
            if (QiscusCore.isOnForeground()) {
                QiscusResendCommentHelper.tryResendPendingComment();
            }
        }

        @Override
        public void onResync() {
            if (stale()) {
                return;
            }
            syncFromPhoenix();
        }

        @Override
        public void onTransportChanged(String transport) {
            if (stale()) {
                return;
            }
            refreshRealtimeConfigIfDue("transport_changed", true);
        }

        @Override
        public void onConnectionChanged(boolean connected) {
            if (stale()) {
                return;
            }
            // same thread as the MQTT status events (main)
            QiscusAndroidUtil.runOnUIThread(() -> EventBus.getDefault().post(
                    connected ? QiscusMqttStatusEvent.CONNECTED : QiscusMqttStatusEvent.DISCONNECTED));
            if (connected && currentMode().receivesOnPhoenix()
                    && (scheduledUserStatus == null || scheduledUserStatus.isCancelled())) {
                // the 10 s loop: pending comment resend when there is no MQTT ("phoenix"), and the
                // MQTT companion retry / config refresh ("both")
                scheduleUserStatus();
            }
        }

        @Override
        public void onGiveUp(String reason) {
            if (stale()) {
                return;
            }
            fallbackToMqtt(reason);
        }
    }
}
