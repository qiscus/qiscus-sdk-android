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
import com.qiscus.sdk.chat.core.data.model.QAccount;
import com.qiscus.sdk.chat.core.data.model.QChatRoom;
import com.qiscus.sdk.chat.core.data.model.QMessage;
import com.qiscus.sdk.chat.core.data.model.QParticipant;
import com.qiscus.sdk.chat.core.data.model.QUser;
import com.qiscus.sdk.chat.core.data.model.QiscusMQTT;
import com.qiscus.sdk.chat.core.data.remote.phoenix.ExecutorPhoenixScheduler;
import com.qiscus.sdk.chat.core.data.remote.phoenix.OkHttpPhoenixTransport;
import com.qiscus.sdk.chat.core.data.remote.phoenix.PhoenixRealtimeClient;
import com.qiscus.sdk.chat.core.data.remote.phoenix.RealtimeTransportMode;
import com.qiscus.sdk.chat.core.event.QMessageReceivedEvent;
import com.qiscus.sdk.chat.core.event.QMessageUpdateEvent;
import com.qiscus.sdk.chat.core.event.QiscusChatRoomEvent;
import com.qiscus.sdk.chat.core.event.QiscusChatRoomTypingAIEvent;
import com.qiscus.sdk.chat.core.event.QiscusMqttStatusEvent;
import com.qiscus.sdk.chat.core.event.QiscusSyncEvent;
import com.qiscus.sdk.chat.core.event.QiscusUserEvent;
import com.qiscus.sdk.chat.core.event.QiscusUserStatusEvent;
import com.qiscus.sdk.chat.core.util.QiscusAndroidUtil;
import com.qiscus.sdk.chat.core.util.QiscusErrorLogger;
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

import rx.Observable;
import rx.android.schedulers.AndroidSchedulers;
import rx.schedulers.Schedulers;

public class QiscusPusherApi implements MqttCallbackExtended, IMqttActionListener {

    private static final String TAG = QiscusPusherApi.class.getSimpleName();
    private static final long RETRY_PERIOD = 4000;

    private Gson gson;
    private long reconnectCounter;

    private String clientId;
    private MqttAndroidClient mqttAndroidClient;
    private QAccount qAccount;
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
    private ScheduledFuture<?> scheduledUserStatus;
    private int setOfflineCounter;
    private QiscusCore qiscusCore;
    private Runnable fallbackConnect = this::restartMqttConnection;
    private Runnable fallBackListenComment = this::listenComment;
    private Runnable fallBackListenNotification = this::listenNotification;
    // set when the QiscusCore is set up again and replaces this instance: nothing may reconnect
    private volatile boolean released;

    // ---- Phoenix realtime gateway (transport selected per app from /config realtime_transport).
    // All of this state belongs to this QiscusCore instance (one client, scheduler and throttle
    // per app id).
    private final Map<Long, QChatRoom> activeRooms = new ConcurrentHashMap<>();
    private volatile PhoenixRealtimeClient phoenixClient;
    private volatile String phoenixClientUrl;
    private volatile ExecutorPhoenixScheduler phoenixScheduler;
    // sticky until the next /config: Phoenix failed before ever joining, MQTT takes over
    private volatile boolean phoenixFailed;
    private volatile boolean mqttStarted;
    private volatile boolean resubscribeRoomsOnMqtt;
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
    // comments received on a realtime transport outside "mqtt" mode, see handleMessage
    private final RecentIds recentRealtimeComments = new RecentIds(256);
    private static final long REALTIME_CONFIG_REFRESH_MIN_MS = 5 * 60 * 1000L;
    private static final long MQTT_COMPANION_RETRY_MS = 5 * 60 * 1000L;

    public QiscusPusherApi(QiscusCore qiscusCore) {
        this.qiscusCore = qiscusCore;
    }

    public void initConnect(QiscusCore qiscusCore){
        if (released) {
            return;
        }
        this.qiscusCore = qiscusCore;
        gson = new GsonBuilder().setDateFormat("yyyy-MM-dd'T'HH:mm:ss").create();
        if (qiscusCore.getEnableRealtime()) {
            qiscusCore.getLogger().print(TAG, "Creating... ");
            if (!EventBus.getDefault().isRegistered(this)) {
                EventBus.getDefault().register(this);
            }

            clientId = qiscusCore.getApps().getPackageName() + "-";
            clientId += Settings.Secure.getString(qiscusCore.getApps().getContentResolver(), Settings.Secure.ANDROID_ID);
            clientId += "-" + qiscusCore.getAppId();
            if (currentMode() == RealtimeTransportMode.MQTT
                    || mqttAndroidClient == null || (!isMqttConnected() && !connecting)) {
                buildClient();
                connecting = false;
            }
            // else "both"/"phoenix": the sync timer calls this while Phoenix reconnects; a live or
            // connecting MQTT companion must not be dropped (it would leak its connection)

            connect();
        }
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public void handleReceivedComment(QMessage qMessage) {
        QiscusAndroidUtil.runOnBackgroundThread(() -> handleComment(qMessage, false));
    }

    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public void handleUpdateComment(QMessage qiscusComment) {
        QiscusAndroidUtil.runOnBackgroundThread(() -> handleComment(qiscusComment, true));
    }


    private void handleComment(QMessage qMessage, Boolean isMessageUpdate) {
        QMessage savedComment = qiscusCore.getDataStore().getComment(qMessage.getUniqueId());
        if (savedComment != null && savedComment.areContentsTheSame(qMessage)) {
            return;
        }

        if (!qMessage.getSender().getId().equals(qiscusCore.getQiscusAccount().getId())) {
            markAsDelivered(qMessage.getChatRoomId(), qMessage.getId());
        }

        if (isMessageUpdate == false) {
            QiscusAndroidUtil.runOnUIThread(() -> EventBus.getDefault().post(new QMessageReceivedEvent(qMessage)));

            if (qiscusCore.getChatConfig().getNotificationListener() != null) {
                qiscusCore.getChatConfig().getNotificationListener()
                        .onHandlePushNotification(qiscusCore.getApps(), qMessage);
            }
        } else {
            QiscusAndroidUtil.runOnUIThread(() -> EventBus.getDefault().post(new QMessageUpdateEvent(qMessage)));
        }

    }

    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public void handleNotification(JSONObject jsonObject) {
        long eventId = jsonObject.optLong("id");

        qiscusCore.getEventCache().setLastEventId(eventId);

        if (jsonObject.optString("action_topic").equals("delete_message")) {
            JSONObject payload = jsonObject.optJSONObject("payload");

            JSONObject actorJson = payload.optJSONObject("actor");
            QParticipant actor = new QParticipant();
            actor.setId(actorJson.optString("email"));
            actor.setName(actorJson.optString("name"));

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

            qiscusCore.getDeleteCommentHandler().handle(deletedCommentsData);
        } else if (jsonObject.optString("action_topic").equals("clear_room")) {
            JSONObject payload = jsonObject.optJSONObject("payload");

            JSONObject actorJson = payload.optJSONObject("actor");
            QParticipant actor = new QParticipant();
            actor.setId(actorJson.optString("email"));
            actor.setName(actorJson.optString("name"));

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

            qiscusCore.getClearCommentsHandler().handle(clearCommentsData);
        } else if (jsonObject.optString("action_topic").equals("delivered")) {
            JSONObject payload = jsonObject.optJSONObject("payload");
            JSONObject dataJson = payload.optJSONObject("data");

            Long commentId = dataJson.optLong("comment_id");
            String commentUniqueID = dataJson.optString("comment_unique_id");
            Long roomId = dataJson.optLong("room_id");
            String sender = dataJson.optString("email");

            QMessage savedComment = qiscusCore.getDataStore().getComment(commentUniqueID);
            QAccount qAccount = qiscusCore.getQiscusAccount();

            if (savedComment != null && savedComment.getStatus() != QMessage.STATE_READ &&
                    !sender.equals(qAccount.getId())) {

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

            QAccount qAccount = qiscusCore.getQiscusAccount();
            if (!sender.equals(qAccount.getId())) {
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
    public QMessage jsonToComment(JsonObject jsonObject) {
        try {
            QMessage qMessage = new QMessage();
            qMessage.setId(jsonObject.get("id").getAsLong());
            qMessage.setChatRoomId(jsonObject.get("room_id").getAsLong());
            qMessage.setUniqueId(jsonObject.get("unique_temp_id").getAsString());
            qMessage.setPreviousMessageId(jsonObject.get("comment_before_id").getAsLong());
            qMessage.setText(jsonObject.get("message").getAsString());
            if (jsonObject.has("app_code")){
                qMessage.setAppId(jsonObject.get("app_code").getAsString());
            }

            QUser qUser = new QUser();
            qUser.setAvatarUrl(jsonObject.get("user_avatar").getAsString());
            qUser.setName(jsonObject.get("username").isJsonNull() ? null : jsonObject.get("username").getAsString());
            qUser.setId(jsonObject.get("email").getAsString());
            if (jsonObject.has("user_extras") && !jsonObject.get("user_extras").isJsonNull()) {
                try {
                    qUser.setExtras(new JSONObject(jsonObject.get("user_extras").getAsJsonObject().toString()));
                } catch (JSONException e) {
                    e.printStackTrace();
                }
            }
            qMessage.setSender(qUser);

            qMessage.getSender().setId(jsonObject.get("email").getAsString());
            qMessage.getSender().setAvatarUrl(jsonObject.get("user_avatar").getAsString());

            //timestamp is in nano seconds format, convert it to milliseconds by divide it
            long timestamp = jsonObject.get("unix_nano_timestamp").getAsLong() / 1000000L;
            qMessage.setTimestamp(new Date(timestamp));
            qMessage.setStatus(QMessage.STATE_SENT);

            if (jsonObject.has("type")) {
                qMessage.setRawType(jsonObject.get("type").getAsString());
                if (jsonObject.has("payload") && !jsonObject.get("payload").isJsonNull()) {
                    qMessage.setPayload(jsonObject.get("payload").toString());
                }

                if (qMessage.getType() == QMessage.Type.BUTTONS
                        || qMessage.getType() == QMessage.Type.REPLY
                        || qMessage.getType() == QMessage.Type.CARD) {
                    JsonObject payload = jsonObject.get("payload").getAsJsonObject();
                    if (payload.has("text")) {
                        String text = payload.get("text").getAsString();
                        if (QiscusTextUtil.isNotBlank(text)) {
                            qMessage.setText(text.trim());
                        }
                    }
                }
            }

            if (jsonObject.has("extras") && !jsonObject.get("extras").isJsonNull()) {
                qMessage.setExtras(new JSONObject(jsonObject.get("extras").getAsJsonObject().toString()));
            }

            return qMessage;
        } catch (Exception e) {
            e.printStackTrace();
        }
        return null;
    }

    @Nullable
    public QMessage jsonToComment(String json) {
        return jsonToComment(gson.fromJson(json, JsonObject.class));
    }

    public void buildClient() {
        Long epochTimeLong = System.currentTimeMillis() / 1000;
        String epochTime = epochTimeLong.toString();

        mqttAndroidClient = null;
        try {
            mqttAndroidClient = new MqttAndroidClient(qiscusCore.getApps().getApplicationContext(),
                    qiscusCore.getMqttBrokerUrl(), clientId + epochTime, new MemoryPersistence());
            mqttAndroidClient.setCallback(this);
            mqttAndroidClient.setTraceEnabled(false);
        } catch (NullPointerException e) {
            mqttAndroidClient = new MqttAndroidClient(qiscusCore.getApps().getApplicationContext(),
                    qiscusCore.getMqttBrokerUrl(), clientId + epochTime);
            mqttAndroidClient.setCallback(this);
            mqttAndroidClient.setTraceEnabled(false);

        }

    }

    /**
     * If isEnableMqttLB = true, MQTT broker url is from own MQTT_LB and save to shared pref
     */
    private void getMqttBrokerUrlFromLB() {
        qiscusCore.getLogger().print(TAG, "isEnableMqttLB : " + qiscusCore.isEnableMqttLB());
        qiscusCore.getLogger().print(TAG, "urlLB : " + qiscusCore.getBaseURLLB());

        boolean isValid = qiscusCore.isEnableMqttLB() &&
                qiscusCore.willGetNewNodeMqttBrokerUrl() &&
                qiscusCore.getAndroidUtil().isNetworkAvailable();

        if (isValid) {
            qiscusCore.getApi()
                    .getMqttBaseUrl()
                    .map(s -> String.format("ssl://%s:1885", s))
                    .doOnNext(node -> qiscusCore.setCacheMqttBrokerUrl(node, false))
                    .map(node -> qiscusCore.getMqttBrokerUrl())
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(mqttBaseUrl -> {
                                qiscusCore.getLogger().print(TAG, "New MQTT Broker URL = " + mqttBaseUrl);
                            },
                            qiscusCore.getErrorLogger()::print);
        }
    }

    private void eventReport(String moduleName, String event, String message) {
        if (qiscusCore.hasSetupUser() && reporting == true && qiscusCore.getEnableEventReport() == true) {
            qiscusCore.getApi()
                    .eventReport(moduleName, event, message)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(aVoid -> {
                        reporting = false;
                    }, qiscusCore.getErrorLogger()::print);
        }
    }

    /**
     * Connects the transport(s) the app is configured for: MQTT (default), Phoenix, or both.
     */
    public void connect() {
        if (released) {
            return;
        }
        RealtimeTransportMode mode = currentMode();
        if (mode.receivesOnPhoenix()) {
            startPhoenix();
        }
        // "both": the sync timer calls this while Phoenix is down; a live MQTT client must not be
        // connected again (paho ignores it and the connecting flag would stay set)
        if (mode.usesMqtt() && !isMqttConnected()) {
            connectMqtt();
        }
    }

    private void connectMqtt() {

        String username = qiscusCore.getUserNameMQTT();
        String password = qiscusCore.getPasswordMQTT();


        if (qiscusCore.getUserNameMQTT().isEmpty() || qiscusCore.getPasswordMQTT().isEmpty()) {
            qiscusCore.getApi().getMQTT()
                    .doOnSubscribe(() -> {
                        qiscusCore.getLogger().print("getMQTT started...");
                    })
                    .doOnCompleted(() -> {
                        qiscusCore.getLogger().print("getMQTT complete...");
                    })
                    .subscribeOn(Schedulers.io())
                    .subscribe(qiscusMQTT -> {
                        cacheMqttCredentials(qiscusCore, qiscusMQTT);
                        connectWithAuth(qiscusMQTT.getUsernameMQTT(), qiscusMQTT.getPasswordMQTT());
                    }, throwable -> {
                        qiscusCore.getLogger().print("getMQTT failed... using result /config ... " + throwable.getMessage());
                        connectWithAuth(username, password);
                    });
        }else{
            connectWithAuth(username, password);
        }
    }

    /**
     * Keeps the credentials returned by getMQTT() on the QiscusCore that owns this
     * connection, so the next connect reuses them instead of fetching them again.
     */
    static void cacheMqttCredentials(QiscusCore qiscusCore, QiscusMQTT qiscusMQTT) {
        qiscusCore.setUserNameMQTT(qiscusMQTT.getUsernameMQTT() == null ? "" : qiscusMQTT.getUsernameMQTT());
        qiscusCore.setPasswordMQTT(qiscusMQTT.getPasswordMQTT() == null ? "" : qiscusMQTT.getPasswordMQTT());
    }

    /**
     * @return true when the broker refused the credentials
     */
    static boolean isAuthFailure(Throwable exception) {
        if (!(exception instanceof MqttException)) {
            return false;
        }
        int reason = ((MqttException) exception).getReasonCode();
        return reason == MqttException.REASON_CODE_FAILED_AUTHENTICATION
                || reason == MqttException.REASON_CODE_NOT_AUTHORIZED;
    }

    /**
     * Sets the MQTT username/password only when present: an app without broker auth (or a failed
     * credential fetch) connects without them, as before broker auth existed.
     */
    static void applyCredentials(MqttConnectOptions options, String username, String password) {
        if (username != null && !username.isEmpty()) {
            options.setUserName(username);
        }
        if (password != null && !password.isEmpty()) {
            options.setPassword(password.toCharArray());
        }
    }

    private void connectWithAuth(String username, String password) {
        if (released || !currentMode().usesMqtt()) {
            return; // the app moved to "phoenix" while the MQTT credentials were fetched
        }
        if (qiscusCore.hasSetupUser() && !connecting && qiscusCore.getAndroidUtil().isNetworkAvailable()
                && qiscusCore.getEnableRealtime() && qiscusCore.getStatusRealtimeEnableDisable()) {
            connecting = true;
            mqttStarted = true;
            qAccount = qiscusCore.getQiscusAccount();
            MqttConnectOptions mqttConnectOptions = new MqttConnectOptions();
            applyCredentials(mqttConnectOptions, username, password);
            mqttConnectOptions.setAutomaticReconnect(false);
            mqttConnectOptions.setCleanSession(false);

            try {
                mqttConnectOptions.setWill("u/" + qAccount.getId()
                        + "/s", ("0:" + Calendar.getInstance(TimeZone.getTimeZone("UTC")).getTimeInMillis())
                        .getBytes(), 2, true);
                postMqttStatus(QiscusMqttStatusEvent.RECONNETING);
                mqttAndroidClient.connect(mqttConnectOptions, null, this);
                qiscusCore.getLogger().print(TAG, "Connecting... " + qiscusCore.getAppId());
            } catch (MqttException | IllegalStateException e) {
                connecting = false;
                if (e != null) {
                    try {
                        qiscusCore.getLogger().print(TAG, "Connecting... error" + e.toString());
                    } catch (NullPointerException d) {
                        //ignored
                    } catch (Exception d) {
                        //ignored
                    }
                } else {
                    qiscusCore.getLogger().print(TAG, "Connecting... " + "Failure to connecting");
                }
            } catch (NullPointerException | IllegalArgumentException e) {
                connecting = false;
                if (e != null) {
                    try {
                        qiscusCore.getLogger().print(TAG, "Connecting... error" + e.toString());
                    } catch (NullPointerException d) {
                        //ignored
                    } catch (Exception d) {
                        //ignored
                    }
                } else {
                    qiscusCore.getLogger().print(TAG, "Connecting... " + "Failure to connecting");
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
            if (mqttAndroidClient != null) {
                return mqttAndroidClient.isConnected();
            } else {
                return false;
            }
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public void restartConnection() {
        if (released) {
            return;
        }
        RealtimeTransportMode mode = currentMode();
        if (mode.receivesOnPhoenix()) {
            if (!qiscusCore.getEnableRealtime()) {
                qiscusCore.getLogger().print(TAG, "Disconnect from AppConfig.");
                disconnect();
                return;
            }
            if (!qiscusCore.getStatusRealtimeEnableDisable()) {
                qiscusCore.getLogger().print(TAG, "QiscusPusherApi... " + "Disconnect manually from client");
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
        if (released || !currentMode().usesMqtt()) {
            return; // "phoenix": no broker (sdk-api disables it), never retry MQTT
        }

        if (isMqttConnected()) {
            qiscusCore.getLogger().print(TAG, "Connected... " + "connectCompleteFromRestartConnection");
            if (!qiscusCore.getEnableRealtime()) {
                disconnect();
            }
            return;
        }

        if (!qiscusCore.getEnableRealtime()) {
            return;
        }

        if (!qiscusCore.getStatusRealtimeEnableDisable()) {
            qiscusCore.getLogger().print(TAG, "QiscusPusherApi... " + "Disconnect manually from client");
            return;
        }

        if (connecting) {
            qiscusCore.getLogger().print(TAG, "Connecting... " + "connectingFromRestartConnection");
            return;
        }

        getMqttBrokerUrlFromLB();
        qiscusCore.getLogger().print("QiscusPusherApi", "Restart connection...");
        try {
            connecting = false;
            mqttAndroidClient.disconnect();
            mqttAndroidClient.close();

        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
            connecting = false;
        }catch (RuntimeException e) {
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
        qiscusCore.getLogger().print(TAG, "Disconnecting...");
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
     * Disconnects and stops listening to SDK events for good; called when the QiscusCore is set
     * up again and this instance is replaced.
     */
    public void release() {
        released = true;
        activeRooms.clear();
        disconnect();
        stopUserStatus();
        ExecutorPhoenixScheduler scheduler = phoenixScheduler;
        phoenixScheduler = null;
        if (scheduler != null) {
            scheduler.shutdown();
        }
        if (EventBus.getDefault().isRegistered(this)) {
            EventBus.getDefault().unregister(this);
        }
    }

    private void listenComment() {
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }

        if (currentMode().receivesOnPhoenix()) {
            return; // comments arrive on the Phoenix user:me channel
        }
        qiscusCore.getLogger().print(TAG, "Listening comment...");
        try {
            // the token in the topic changes after a token refresh, so read the saved account
            qAccount = qiscusCore.getQiscusAccount();
            mqttAndroidClient.subscribe(qAccount.getToken() + "/c", 2);
            mqttAndroidClient.subscribe(qAccount.getToken() + "/update", 2);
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
            qiscusCore.getErrorLogger().print(TAG, "Failure listen comment, try again in " + RETRY_PERIOD + " ms");
            connect();
            scheduledListenComment = qiscusCore.getAndroidUtil().runOnBackgroundThread(fallBackListenComment, RETRY_PERIOD);
        }
    }

    private void listenNotification() {
        if (currentMode().receivesOnPhoenix()) {
            return; // notifications arrive on the Phoenix user:me channel
        }
        qiscusCore.getLogger().print(TAG, "Listening notification...");
        try {
            qAccount = qiscusCore.getQiscusAccount();
            mqttAndroidClient.subscribe(qAccount.getToken() + "/n", 2);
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
            qiscusCore.getErrorLogger().print(TAG, "Failure listen notification, try again in " + RETRY_PERIOD + " ms");
            connect();
            scheduledListenNotification = qiscusCore.getAndroidUtil().runOnBackgroundThread(fallBackListenNotification, RETRY_PERIOD);
        }
    }

    /**
     * Unsubscribes the comment, update and notification topics of the current token (called
     * before the token is refreshed, as the topics contain the token).
     */
    public void unsubsribeCommentAndNotification() {
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (currentMode().receivesOnPhoenix()) {
            return;
        }

        try {
            mqttAndroidClient.unsubscribe(qAccount.getToken() + "/c");
            mqttAndroidClient.unsubscribe(qAccount.getToken() + "/update");
            mqttAndroidClient.unsubscribe(qAccount.getToken() + "/n");
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
        }
    }

    /**
     * Subscribes the comment, update and notification topics of the saved token.
     */
    public void subsribeCommentAndNotification() {
        if (currentMode().receivesOnPhoenix() && qiscusCore.getEnableRealtime()
                && qiscusCore.getStatusRealtimeEnableDisable()) {
            // called after a user token refresh: startPhoenix replaces a socket that is still
            // bound to the old token (a no-op when the token did not change)
            startPhoenix();
            return;
        }
        if (!isMqttConnected()) {
            return; // connectComplete subscribes them once connected
        }
        listenComment();
        listenNotification();
    }

    @Deprecated
    public void listenRoom(QChatRoom qChatRoom) {
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (currentMode().receivesOnPhoenix()) {
            subscribeChatRoom(qChatRoom);
            return;
        }
        qiscusCore.getLogger().print(TAG, "Listening room...");
        fallBackListenRoom = () -> listenRoom(qChatRoom);
        try {
            long roomId = qChatRoom.getId();
            if (!qChatRoom.getType().equals("channel")) {
                mqttAndroidClient.subscribe("r/" + roomId + "/+/+/t", 2);
                mqttAndroidClient.subscribe("r/" + roomId + "/+/+/d", 2);
                mqttAndroidClient.subscribe("r/" + roomId + "/+/+/r", 2);
                mqttAndroidClient.subscribe("r/" + roomId + "/typing", 2);
            } else {
                mqttAndroidClient.subscribe(qiscusCore.getAppId() + "/" + qChatRoom.getUniqueId() + "/c", 2);
                mqttAndroidClient.subscribe("r/" + roomId + "/typing", 2);
            }
        } catch (MqttException e) {
            //Do nothing
        } catch (NullPointerException | IllegalArgumentException e) {
            qiscusCore.getErrorLogger().print(TAG, "Failure listen room, try again in " + RETRY_PERIOD + " ms");
            //connect();
            scheduledListenRoom = qiscusCore.getAndroidUtil().runOnBackgroundThread(fallBackListenRoom, RETRY_PERIOD);
        }
    }

    public void subscribeChatRoom(QChatRoom qChatRoom) {
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (qChatRoom != null) {
            activeRooms.put(qChatRoom.getId(), qChatRoom);
        }
        RealtimeTransportMode mode = currentMode();
        if (mode.receivesOnPhoenix() && qChatRoom != null) {
            // delivered/read/typing/room_typing arrive on room:<id>
            clearMqttRoomRetry();
            PhoenixRealtimeClient client = phoenixClient;
            // channel rooms are not on the gateway at all: joining would only use up the 200 cap
            if (client != null && !isChannel(qChatRoom) && !client.joinRoom(qChatRoom.getId())) {
                qiscusCore.getLogger().print(TAG, "Phoenix room not joined (cap reached): " + qChatRoom.getId());
            }
            if (mode == RealtimeTransportMode.BOTH && isChannel(qChatRoom)) {
                // the gateway drops channel room comments (qismo-realtime topics.ex): MQTT keeps them
                subscribeChannelCommentsOnMqtt(qChatRoom);
            }
            return;
        }
        qiscusCore.getLogger().print(TAG, "Listening room...");
        fallBackListenRoom = () -> subscribeChatRoom(qChatRoom);
        try {
            long roomId = qChatRoom.getId();
            if (!qChatRoom.getType().equals("channel")) {
                mqttAndroidClient.subscribe("r/" + roomId + "/+/+/t", 2);
                mqttAndroidClient.subscribe("r/" + roomId + "/+/+/d", 2);
                mqttAndroidClient.subscribe("r/" + roomId + "/+/+/r", 2);
                mqttAndroidClient.subscribe("r/" + roomId + "/typing", 2);
            } else {
                mqttAndroidClient.subscribe(qiscusCore.getAppId() + "/" + qChatRoom.getUniqueId() + "/c", 2);
                mqttAndroidClient.subscribe("r/" + roomId + "/typing", 2);
            }
        } catch (MqttException e) {
            //Do nothing
        } catch (NullPointerException | IllegalArgumentException e) {
            qiscusCore.getErrorLogger().print(TAG, "Failure listen room, try again in " + RETRY_PERIOD + " ms");
            //connect();
            scheduledListenRoom = qiscusCore.getAndroidUtil().runOnBackgroundThread(fallBackListenRoom, RETRY_PERIOD);
        }
    }

    @Deprecated
    public void unListenRoom(QChatRoom qChatRoom) {
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (currentMode().receivesOnPhoenix()) {
            unsubsribeChatRoom(qChatRoom);
            return;
        }

        try {
            long roomId = qChatRoom.getId();
            mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/t");
            mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/d");
            mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/r");
            mqttAndroidClient.unsubscribe(qiscusCore.getAppId() + "/" + qChatRoom.getUniqueId() + "/c");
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


    public void unsubsribeChatRoom(QChatRoom qChatRoom) {
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (qChatRoom != null) {
            activeRooms.remove(qChatRoom.getId());
        }
        RealtimeTransportMode mode = currentMode();
        if (mode.receivesOnPhoenix() && qChatRoom != null) {
            clearMqttRoomRetry();
            PhoenixRealtimeClient client = phoenixClient;
            if (client != null) {
                client.leaveRoom(qChatRoom.getId());
            }
            if (mode == RealtimeTransportMode.BOTH && isChannel(qChatRoom)) {
                try {
                    mqttAndroidClient.unsubscribe(qiscusCore.getAppId() + "/" + qChatRoom.getUniqueId() + "/c");
                } catch (MqttException | NullPointerException | IllegalArgumentException e) {
                    //Do nothing
                }
            }
            return;
        }

        try {
            long roomId = qChatRoom.getId();
            mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/t");
            mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/d");
            mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/r");
            mqttAndroidClient.unsubscribe(qiscusCore.getAppId() + "/" + qChatRoom.getUniqueId() + "/c");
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
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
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
            //connect();
            scheduledListenUserStatus = qiscusCore.getAndroidUtil().runOnBackgroundThread(fallBackListenUserStatus, RETRY_PERIOD);
        }
    }

    public void subscribeUserOnlinePresence(String userId) {
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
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
            //connect();
            scheduledListenUserStatus = qiscusCore.getAndroidUtil().runOnBackgroundThread(fallBackListenUserStatus, RETRY_PERIOD);
        }
    }

    @Deprecated
    public void unListenUserStatus(String user) {
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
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
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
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
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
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
                    mqttAndroidClient.publish("u/" + qAccount.getId() + "/s", message);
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
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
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
                    mqttAndroidClient.publish("u/" + qAccount.getId() + "/s", message);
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
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }

        // "phoenix": gateway only. "both": gateway AND MQTT. "mqtt": MQTT only (unchanged).
        publishTypingOnPhoenix(roomId, typing);
        if (!currentMode().publishesTypingOnMqtt()) {
            return;
        }
        checkAndConnect();
        try {
            MqttMessage message = new MqttMessage();
            message.setPayload((typing ? "1" : "0").getBytes());
            mqttAndroidClient.publish("r/" + roomId + "/" + roomId + "/"
                    + qAccount.getId() + "/t", message);
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
        }
    }

    public void publishTyping(long roomId, boolean isTyping) {
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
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
                    + qAccount.getId() + "/t", message);
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
        }
    }

    @Deprecated
    public void setUserRead(long roomId, long commentId) {
        Observable.fromCallable(() -> qiscusCore.getDataStore().getChatRoom(roomId))
                .filter(room -> room != null)
                .flatMap(room -> qiscusCore.getApi().updateCommentStatus(roomId, commentId, 0))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(aVoid -> {
                }, qiscusCore.getErrorLogger()::print);
    }

    @Deprecated
    public void setUserDelivery(long roomId, long commentId) {
        Observable.fromCallable(() -> qiscusCore.getDataStore().getChatRoom(roomId))
                .filter(room -> room != null)
                .filter(room -> !room.getType().equals("channel"))
                .flatMap(room -> qiscusCore.getApi().updateCommentStatus(roomId, 0, commentId))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(aVoid -> {
                }, qiscusCore.getErrorLogger()::print);
    }

    public void markAsRead(long roomId, long commentId) {
        Observable.fromCallable(() -> qiscusCore.getDataStore().getChatRoom(roomId))
                .filter(room -> room != null)
                .flatMap(room -> qiscusCore.getApi().updateCommentStatus(roomId, commentId, 0))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(aVoid -> {
                }, qiscusCore.getErrorLogger()::print);
    }

    public void markAsDelivered(long roomId, long commentId) {
        Observable.fromCallable(() -> qiscusCore.getDataStore().getChatRoom(roomId))
                .filter(room -> room != null)
                .filter(room -> !room.getType().equals("channel"))
                .flatMap(room -> qiscusCore.getApi().updateCommentStatus(roomId, 0, commentId))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(aVoid -> {
                }, qiscusCore.getErrorLogger()::print);
    }

    @Deprecated
    public void setEvent(long roomId, JSONObject data) {
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (!currentMode().supportsPresenceAndCustomEvents()) {
            return; // the Phoenix gateway does not forward presence or custom events
        }

        checkAndConnect();
        try {
            JSONObject payload = new JSONObject();
            payload.put("sender", qAccount.getId());
            payload.put("data", data);

            MqttMessage message = new MqttMessage();
            message.setPayload((payload.toString().getBytes()));

            mqttAndroidClient.publish("r/" + roomId + "/" + roomId + "/e", message);
        } catch (MqttException | NullPointerException | IllegalArgumentException | JSONException e) {
            //Do nothing
        }
    }

    public void publishCustomEvent(long roomId, JSONObject data) {
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (!currentMode().supportsPresenceAndCustomEvents()) {
            return; // the Phoenix gateway does not forward presence or custom events
        }

        checkAndConnect();
        try {
            JSONObject payload = new JSONObject();
            payload.put("sender", qAccount.getId());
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
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (!currentMode().supportsPresenceAndCustomEvents()) {
            return; // the Phoenix gateway does not forward presence or custom events
        }

        qiscusCore.getLogger().print(TAG, "Listening event...");
        fallbackListenEvent = () -> listenEvent(roomId);
        try {
            mqttAndroidClient.subscribe("r/" + roomId + "/" + roomId + "/e", 2);
        } catch (MqttException e) {
            //Do nothing
        } catch (NullPointerException | IllegalArgumentException e) {
            connect();
            scheduledListenEvent = qiscusCore.getAndroidUtil().runOnBackgroundThread(fallbackListenEvent, RETRY_PERIOD);
        }
    }

    public void subsribeCustomEvent(long roomId) {
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        if (!currentMode().supportsPresenceAndCustomEvents()) {
            return; // the Phoenix gateway does not forward presence or custom events
        }
        
        qiscusCore.getLogger().print(TAG, "Listening event...");
        fallbackListenEvent = () -> subsribeCustomEvent(roomId);
        try {
            mqttAndroidClient.subscribe("r/" + roomId + "/" + roomId + "/e", 2);
        } catch (MqttException e) {
            //Do nothing
        } catch (NullPointerException | IllegalArgumentException e) {
            connect();
            scheduledListenEvent = qiscusCore.getAndroidUtil().runOnBackgroundThread(fallbackListenEvent, RETRY_PERIOD);
        }
    }

    @Deprecated
    public void unlistenEvent(long roomId) {
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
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
        if (!qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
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
            if (!isMqttConnected() && !connecting) {
                buildClient();
                connectMqtt();
            }
        } catch (NullPointerException e) {
            if (!isMqttConnected() && !connecting) {
                buildClient();
                connectMqtt();
            }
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
        }else if (reconnectCounter >= 3) {
            connecting = false;
            if (currentMode() == RealtimeTransportMode.BOTH) {
                // MQTT only carries typing/presence here, Phoenix keeps receiving
                return;
            }
            qiscusCore.setEnableDisableRealtime(false);
            EventBus.getDefault().post(QiscusMqttStatusEvent.DISCONNECTED);
            qiscusCore.getErrorLogger().print(TAG, "Realtime using sync");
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

        qiscusCore.getErrorLogger().print(TAG, "Lost connection, will try reconnect in "
                + RETRY_PERIOD + " ms");
        connecting = false;
        scheduledConnect = qiscusCore.getAndroidUtil().runOnBackgroundThread(fallbackConnect, RETRY_PERIOD);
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
        if (topic.equals(qAccount.getToken() + "/n")) {
            try {
                handleNotification(new JSONObject(message));
            } catch (JSONException e) {
                qiscusCore.getLogger().print(e.getMessage());
            }
        } else if (topic.equals(qAccount.getToken() + "/c")
                || (topic.startsWith(qiscusCore.getAppId()) && topic.endsWith("/c"))) {
            QMessage qMessage = jsonToComment(message);
            if (qMessage == null) {
                return;
            }
            if (currentMode() != RealtimeTransportMode.MQTT
                    && !recentRealtimeComments.add(qMessage.getUniqueId())) {
                return; // "both": the same comment arrived on MQTT and on Phoenix
            }
            handleReceivedComment(qMessage);
        } else if (topic.equals(qAccount.getToken() + "/update")
                || (topic.startsWith(qiscusCore.getAppId()) && topic.endsWith("/update"))) {
            QMessage qMessage = jsonToComment(message);
            if (qMessage == null) {
                return;
            }
            handleUpdateComment(qMessage);
        } else if (topic.startsWith("r/") && topic.endsWith("/t")) {
            String[] data = topic.split("/");
            if (!data[3].equals(qAccount.getId())) {
                QiscusChatRoomEvent event = new QiscusChatRoomEvent()
                        .setRoomId(Long.parseLong(data[1]))
                        .setUser(data[3])
                        .setEvent(QiscusChatRoomEvent.Event.TYPING)
                        .setTyping("1".equals(message));
                EventBus.getDefault().post(event);
            }
        }else if (topic.startsWith("r/") && topic.endsWith("/typing")) {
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
            if (!data[3].equals(qAccount.getId())) {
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
            if (!data[3].equals(qAccount.getId())) {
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
            if (!data[1].equals(qAccount.getId())) {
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
                        !eventPayload.getString("sender").equals(qAccount.getId())) {
                    QiscusChatRoomEvent event = new QiscusChatRoomEvent()
                            .setRoomId(Long.parseLong(data[1]))
                            .setUser(eventPayload.getString("sender"))
                            .setEvent(QiscusChatRoomEvent.Event.CUSTOM)
                            .setEventData(eventPayload.getJSONObject("data"));
                    EventBus.getDefault().post(event);
                }
            } catch (JSONException e) {
                qiscusCore.getErrorLogger().print(e);
            }
        }
    }

    private JSONObject parseEventData(String message) {
        try {
            return new JSONObject(message);
        } catch (JSONException e) {
            qiscusCore.getErrorLogger().print(e);
        }
        return null;
    }

    @Override
    public void deliveryComplete(IMqttDeliveryToken token) {
    }

    @Override
    public void connectComplete(boolean reconnect, String serverUri) {
        if (released || ignoreMqttCallback()) {
            // a connect started before /config moved the app to "phoenix" (or before this
            // instance was replaced): release it. Closed directly: disconnectMqtt() returns early
            // when the config change already ran it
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
            qiscusCore.setCacheMqttBrokerUrl(qiscusCore.getMqttBrokerUrl(), true);

            if (!qiscusCore.getEnableRealtime()) {
                disconnect();
                return;
            }

            try {
                qiscusCore.getLogger().print(TAG, "Connected..." + mqttAndroidClient.getClientId() + " " + qiscusCore.getMqttBrokerUrl());
                postMqttStatus(QiscusMqttStatusEvent.CONNECTED);
                reporting = true;

                connecting = false;
                reconnectCounter = 0;
                listenComment();
                listenNotification();
                if (resubscribeRoomsOnMqtt && currentMode() == RealtimeTransportMode.MQTT) {
                    // Phoenix handed over to MQTT: subscribe every room the app has open
                    resubscribeRoomsOnMqtt = false;
                    for (QChatRoom room : activeRooms.values()) {
                        subscribeChatRoom(room);
                    }
                }
                if (currentMode() == RealtimeTransportMode.BOTH) {
                    // channel room comments are not on the gateway: keep them on MQTT
                    for (QChatRoom room : activeRooms.values()) {
                        if (isChannel(room)) {
                            subscribeChannelCommentsOnMqtt(room);
                        }
                    }
                }
                if (fallBackListenRoom != null) {
                    scheduledListenRoom = qiscusCore.getAndroidUtil().runOnBackgroundThread(fallBackListenRoom);
                }
                if (fallBackListenUserStatus != null) {
                    scheduledListenUserStatus = qiscusCore.getAndroidUtil().runOnBackgroundThread(fallBackListenUserStatus);
                }
                if (scheduledConnect != null) {
                    scheduledConnect.cancel(true);
                    scheduledConnect = null;
                }
                scheduleUserStatus();
            } catch (NullPointerException e) {
                //ignored
                qiscusCore.getErrorLogger().print("QiscusPusherApi 2", "listen nullpointer: " + e);
            } catch (IllegalArgumentException e1) {
                //Do nothing
                qiscusCore.getErrorLogger().print("QiscusPusherApi 2", "listen IllegalArgumentException: " + e1);
                if (e1 != null) {
                    try {
                        qiscusCore.getLogger().print(TAG, "Connected..." + e1.toString());
                    } catch (NullPointerException e) {
                        //ignored
                    } catch (Exception e) {
                        //ignored
                    }
                }
            } catch (Exception e) {
                //ignored
                qiscusCore.getErrorLogger().print("QiscusPusherApi 2", " Exception: " + e);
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
        if (isAuthFailure(exception)) {
            // rotated broker password or another broker: fetch the credentials again next time
            qiscusCore.setUserNameMQTT("");
            qiscusCore.setPasswordMQTT("");
        }
        if (reconnectCounter == 0) {
            getMqttBrokerUrlFromLB();
        }else if (reconnectCounter >= 3){
            if (currentMode() == RealtimeTransportMode.BOTH) {
                connecting = false;
                return;
            }
            qiscusCore.setEnableDisableRealtime(false);
            connecting = false;
            EventBus.getDefault().post(QiscusMqttStatusEvent.DISCONNECTED);
            qiscusCore.getErrorLogger().print(TAG, "Realtime using sync");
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
        qiscusCore.getErrorLogger().print(TAG, "Failure to connect, try again in " + RETRY_PERIOD + " ms");
        connecting = false;
        scheduledConnect = qiscusCore.getAndroidUtil().runOnBackgroundThread(fallbackConnect, RETRY_PERIOD);
    }

    @Subscribe
    public void onUserEvent(QiscusUserEvent userEvent) {
        switch (userEvent) {
            case LOGOUT:
                // QiscusUserEvent is global: with several app ids another QiscusCore may have
                // logged out. Our own clearData() has already removed the user when this arrives.
                if (qiscusCore.hasSetupUser()) {
                    break;
                }
                activeRooms.clear();
                disconnect();
                break;
        }
    }

    private synchronized void scheduleUserStatus() {
        if (released) {
            return;
        }
        // one loop only: MQTT connects and Phoenix connects may both ask for it ("both")
        if (scheduledUserStatus != null) {
            scheduledUserStatus.cancel(false);
        }
        scheduledUserStatus = qiscusCore.getTaskExecutor()
                .scheduleWithFixedDelay(() -> {
                    // an exception would cancel the fixed-delay task for good
                    try {
                        if (qiscusCore.hasSetupUser()) {
                            if (qiscusCore.isOnForeground()) {
                                qiscusCore.getQiscusResendCommentHelper().tryResendPendingComment();
                            }
                            retryMqttCompanionIfDue();
                            if (qiscusCore.isRealtimeConfigStale()) {
                                // the last /config failed: try again (throttled)
                                refreshRealtimeConfigIfDue("last config failed", false);
                            }
                            // "both" fell back to MQTT: look again (growing interval) whether Phoenix works now
                            retryPhoenixAfterFallbackIfDue();
                            if (isMqttConnected()) {
                                if (qiscusCore.isOnForeground()) {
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
                    } catch (Exception e) {
                        qiscusCore.getErrorLogger().print(e);
                    }
                }, 0, 10, TimeUnit.SECONDS);
    }

    /**
     * MQTT callbacks that arrive while the app is on "phoenix" (a connect started before /config
     * arrived, e.g. a cold start from a push) must not schedule retries against the disabled
     * broker, nor switch realtime off after 3 failures: that would also stop Phoenix.
     */
    private boolean ignoreMqttCallback() {
        if (!released && currentMode().usesMqtt()) {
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
        if (!released && currentMode() == RealtimeTransportMode.PHOENIX && phoenixClient != null) {
            if (scheduledUserStatus == null || scheduledUserStatus.isDone()) {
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
    // Everything below is per QiscusPusherApi, i.e. per QiscusCore (app id).
    // ====================================================================================

    private static boolean isChannel(QChatRoom room) {
        return "channel".equals(room.getType());
    }

    /**
     * The transport in effect right now: the /config selection, degraded to MQTT when the
     * realtime url is empty or not wss://, or after Phoenix failed for this session.
     */
    RealtimeTransportMode currentMode() {
        return RealtimeTransportMode.effective(qiscusCore.getRealtimeTransportMode(),
                qiscusCore.getRealtimeUrl(), phoenixFailed);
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
        String url = qiscusCore.getRealtimeUrl();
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
                // Phoenix that fails again (e.g. websockets blocked) leaves no gap. A new comment
                // that arrives on both in the overlap is dropped by handleMessage (recent unique
                // ids); updates and notifications may still arrive twice.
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

    private synchronized ExecutorPhoenixScheduler getPhoenixScheduler() {
        if (phoenixScheduler == null) {
            phoenixScheduler = new ExecutorPhoenixScheduler();
        }
        return phoenixScheduler;
    }

    private synchronized void startPhoenix() {
        if (released || !qiscusCore.hasSetupUser() || !qiscusCore.getAndroidUtil().isNetworkAvailable()
                || !qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
            return;
        }
        // checked again under the lock: a fallback to MQTT may have happened since the caller looked
        RealtimeTransportMode mode = currentMode();
        if (!mode.receivesOnPhoenix()) {
            return;
        }
        String url = qiscusCore.getRealtimeUrl();
        QAccount account = qiscusCore.getQiscusAccount();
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
                    message -> qiscusCore.getLogger().print(TAG, "Phoenix: " + message),
                    mode == RealtimeTransportMode.BOTH);
            sink.owner = client;
            phoenixClient = client;
            phoenixClientUrl = url;
            phoenixClientToken = userToken;
            for (QChatRoom room : activeRooms.values()) {
                if (!isChannel(room)) {
                    client.joinRoom(room.getId());
                }
            }
        }
        qAccount = account;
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
        if (qiscusCore.getRealtimeTransportMode() != RealtimeTransportMode.BOTH) {
            // a client built in "both" and kept across both -> phoenix: no broker to fall back to
            // the client gave up and stopped: replace it by one that never gives up and reconnect
            qiscusCore.getLogger().print(TAG, "Phoenix give-up ignored outside \"both\": " + reason);
            stopPhoenix();
            QiscusAndroidUtil.runOnUIThread(this::restartConnection);
            return;
        }
        qiscusCore.getLogger().print(TAG, "Phoenix unavailable, falling back to MQTT: " + reason);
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
        if (released || (!force && !transportChangedByConfig)) {
            return;
        }
        transportChangedByConfig = false;
        RealtimeTransportMode mode = currentMode();
        if (mode == RealtimeTransportMode.MQTT) {
            if (isMqttConnected()) {
                listenComment();
                listenNotification();
                for (QChatRoom room : activeRooms.values()) {
                    subscribeChatRoom(room);
                }
                postMqttStatus(QiscusMqttStatusEvent.CONNECTED);
            } else {
                resubscribeRoomsOnMqtt = true;
            }
        }
        restartConnection();
        if (qiscusCore.hasSetupUser()) {
            syncFromPhoenix();
        }
    }

    /** MQTT -> "both": Phoenix receives now. Channel room comments stay on MQTT (not on the gateway). */
    private void unsubscribeMqttReceiving() {
        try {
            QAccount account = qiscusCore.getQiscusAccount();
            mqttAndroidClient.unsubscribe(account.getToken() + "/c");
            mqttAndroidClient.unsubscribe(account.getToken() + "/update");
            mqttAndroidClient.unsubscribe(account.getToken() + "/n");
            for (QChatRoom room : activeRooms.values()) {
                long roomId = room.getId();
                mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/t");
                mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/d");
                mqttAndroidClient.unsubscribe("r/" + roomId + "/+/+/r");
                mqttAndroidClient.unsubscribe("r/" + roomId + "/typing");
            }
        } catch (MqttException | RuntimeException e) {
            //Do nothing
        }
        clearMqttRoomRetry();
    }

    private void subscribeChannelCommentsOnMqtt(QChatRoom room) {
        try {
            mqttAndroidClient.subscribe(qiscusCore.getAppId() + "/" + room.getUniqueId() + "/c", 2);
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
        if (!isMqttConnected() || qAccount == null) {
            return;
        }
        try {
            MqttMessage message = new MqttMessage();
            message.setPayload("0".getBytes());
            message.setQos(1);
            message.setRetained(true);
            mqttAndroidClient.publish("u/" + qAccount.getId() + "/s", message);
        } catch (MqttException | NullPointerException | IllegalArgumentException e) {
            //Do nothing
        }
    }

    private void syncFromPhoenix() {
        if (released) {
            return;
        }
        qiscusCore.getApi().sync()
                .doOnSubscribe(() -> {
                    EventBus.getDefault().post(QiscusSyncEvent.STARTED);
                    qiscusCore.getLogger().print("Sync started...");
                })
                .doOnCompleted(() -> {
                    EventBus.getDefault().post(QiscusSyncEvent.COMPLETED);
                    qiscusCore.getLogger().print("Sync completed...");
                    if (qiscusCore.getEnableSyncEvent()) {
                        qiscusCore.getApi().synchronizeEvent(qiscusCore.getEventCache().getLastEventId())
                                .subscribeOn(Schedulers.io())
                                .subscribe(events -> {
                                }, qiscusCore.getErrorLogger()::print);
                    }
                })
                .subscribeOn(Schedulers.io())
                .subscribe(this::handleReceivedComment, throwable -> {
                    qiscusCore.getErrorLogger().print(throwable);
                    EventBus.getDefault().post(QiscusSyncEvent.FAILED);
                    qiscusCore.getLogger().print("Sync failed...");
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
                if (released || !qiscusCore.hasSetupUser()) {
                    return;
                }
                qAccount = qiscusCore.getQiscusAccount();
                String resolved = userTopicSuffix != null ? qAccount.getToken() + userTopicSuffix : topic;
                handleMessage(resolved, payload);
            } catch (Exception e) {
                qiscusCore.getErrorLogger().print(e);
            }
        });
    }

    /**
     * Reloads /config and reconciles the transport, at most once per
     * {@link #REALTIME_CONFIG_REFRESH_MIN_MS} unless forced. Covers what transport_changed alone
     * cannot: a missed event (socket closed, app in background), a failed reload, a sticky MQTT
     * fallback in "both", and a socket token answered 404 (app no longer on phoenix/both).
     * Apps configured on "mqtt" are only reloaded from here while their last /config failed
     * (see {@link #isRealtimeConfigRefreshDue}).
     */
    private void refreshRealtimeConfigIfDue(String reason, boolean force) {
        if (released || !qiscusCore.hasSetupUser()) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (this) {
            if (!isRealtimeConfigRefreshDue(qiscusCore.getRealtimeTransportMode(), force,
                    qiscusCore.isRealtimeConfigStale(), now, lastRealtimeConfigRefreshMs)) {
                return;
            }
            lastRealtimeConfigRefreshMs = now;
        }
        qiscusCore.getLogger().print(TAG, "Reloading realtime config: " + reason);
        qiscusCore.reloadRealtimeConfig(() -> QiscusAndroidUtil.runOnUIThread(() -> reconcileTransport(false)));
    }

    /**
     * Apps configured on "mqtt" are only reloaded when forced or while the last /config failed
     * (the "mqtt" may then be a default, not the app's setting); otherwise at most once per
     * {@link #REALTIME_CONFIG_REFRESH_MIN_MS} unless forced.
     */
    static boolean isRealtimeConfigRefreshDue(RealtimeTransportMode configured, boolean force,
                                              boolean configStale, long now, long lastRefreshMs) {
        if (force) {
            return true;
        }
        if (configured == RealtimeTransportMode.MQTT && !configStale) {
            return false;
        }
        return now - lastRefreshMs >= REALTIME_CONFIG_REFRESH_MIN_MS;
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
                || !qiscusCore.getEnableRealtime() || !qiscusCore.getStatusRealtimeEnableDisable()) {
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

    /** Token requests go through this core's QiscusApi (its app id and user token headers). */
    private final class PhoenixApi implements PhoenixRealtimeClient.Api {
        @Override
        public String fetchSocketToken() {
            try {
                return qiscusCore.getApi().getRealtimeToken().toBlocking().first();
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
            return qiscusCore.getApi().getRealtimeRoomToken(roomId).toBlocking().first();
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
            return released || owner == null || owner != phoenixClient;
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
            if (qiscusCore.isOnForeground()) {
                qiscusCore.getQiscusResendCommentHelper().tryResendPendingComment();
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
                    && (scheduledUserStatus == null || scheduledUserStatus.isDone())) {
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
