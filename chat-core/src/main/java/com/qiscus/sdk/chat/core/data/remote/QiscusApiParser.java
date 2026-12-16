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

import androidx.core.util.Pair;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.qiscus.sdk.chat.core.QiscusCore;
import com.qiscus.sdk.chat.core.data.model.QUserPresence;
import com.qiscus.sdk.chat.core.data.model.QiscusAccount;
import com.qiscus.sdk.chat.core.data.model.QiscusAppConfig;
import com.qiscus.sdk.chat.core.data.model.QiscusChannels;
import com.qiscus.sdk.chat.core.data.model.QiscusChatRoom;
import com.qiscus.sdk.chat.core.data.model.QiscusComment;
import com.qiscus.sdk.chat.core.data.model.QiscusMQTT;
import com.qiscus.sdk.chat.core.data.model.QiscusNonce;
import com.qiscus.sdk.chat.core.data.model.QiscusRealtimeStatus;
import com.qiscus.sdk.chat.core.data.model.QiscusRefreshToken;
import com.qiscus.sdk.chat.core.data.model.QiscusRoomMember;
import com.qiscus.sdk.chat.core.data.remote.phoenix.RealtimeTransportMode;
import com.qiscus.sdk.chat.core.util.QiscusTextUtil;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;

/**
 * Created on : February 02, 2017
 * Author     : zetbaitsu
 * Name       : Zetra
 * GitHub     : https://github.com/zetbaitsu
 */
final class QiscusApiParser {

    private static final String RESULTS = "results";
    // token params
    private static final String TOKEN = "token";
    private static final String REFRESH_TOKEN = "refresh_token";
    private static final String TOKEN_EXPIRES_AT = "token_expires_at";

    static QiscusNonce parseNonce(JsonElement jsonElement) {
        JsonObject result = jsonElement.getAsJsonObject().get("results").getAsJsonObject();
        return new QiscusNonce(new Date(result.get("expired_at").getAsLong() * 1000L),
                result.get("nonce").getAsString());
    }

    static QiscusMQTT parseMQTT(JsonElement jsonElement) {
        QiscusMQTT mqtt = readMQTT(jsonElement);
        if (jsonElement != null && jsonElement.getAsJsonObject().has("results")
                && mqtt.getRealtimeId().isEmpty()) {
            // a shared login (mode "old") is stored as before; a per-user login belongs to the
            // token it was asked with, so QiscusPusherApi stores it only if that token is current
            QiscusCore.storeSharedMqttConfigLogin(mqtt);
        }
        return mqtt;
    }

    /**
     * The MQTT login of mqtt_config, without storing it. Mode "old": the app's shared account and no
     * realtime_id. Mode "both" / "new": a realtime_id for the user topics, and in "new" a login of the
     * user's own (Halodoc MQTT per-user login).
     */
    static QiscusMQTT readMQTT(JsonElement jsonElement) {
        if (jsonElement != null && jsonElement.getAsJsonObject().has("results")) {

            JsonObject result = jsonElement.getAsJsonObject().get("results").getAsJsonObject();

            String username = "" ;
            String password = "" ;
            String realtimeId = "";

            if (result.has("username")) {
                username = result.get("username").getAsString();
            }

            if (result.has("password")) {
                password = result.get("password").getAsString();
            }

            JsonElement id = result.get("realtime_id");
            if (id != null && id.isJsonPrimitive()) {
                realtimeId = id.getAsString().trim();
            }

            return new QiscusMQTT(username, password, realtimeId);
        }else{
            return new QiscusMQTT("",
                    "");
        }

    }

    static QiscusAccount parseQiscusAccount(JsonElement jsonElement) {
        JSONObject jsonAccount = null;
        try {
            jsonAccount = new JSONObject(jsonElement.getAsJsonObject().get("results")
                    .getAsJsonObject().get("user").getAsJsonObject().toString());
        } catch (JSONException e) {
            e.printStackTrace();
        }
        return parseQiscusAccount(jsonAccount, true);
    }

    static QiscusAccount parseQiscusAccountWithoutToken(JsonElement jsonElement) {
        JSONObject jsonAccount = null;
        try {
            jsonAccount = new JSONObject(jsonElement.getAsJsonObject().get("results")
                    .getAsJsonObject().get("user").getAsJsonObject().toString());
        } catch (JSONException e) {
            e.printStackTrace();
        }
        return parseQiscusAccount(jsonAccount, false);
    }

    static QiscusAccount parseQiscusAccount(JSONObject jsonAccount, Boolean isSelf) {
        QiscusAccount qiscusAccount = new QiscusAccount();
        qiscusAccount.setId(jsonAccount.optInt("id"));
        qiscusAccount.setUsername(jsonAccount.optString("username"));
        qiscusAccount.setEmail(jsonAccount.optString("email"));
        qiscusAccount.setAvatar(jsonAccount.optString("avatar_url"));

        try {
            qiscusAccount.setExtras(jsonAccount.optJSONObject("extras"));
        } catch (Exception ignored) {
            //Do nothing
        }
        if (isSelf) {
            qiscusAccount.setRefreshToken(jsonAccount.optString("refresh_token"));
            qiscusAccount.setTokenExpiresAt(jsonAccount.optString("token_expires_at"));
            qiscusAccount.setToken(jsonAccount.optString("token"));
        }
        return qiscusAccount;
    }

    static QiscusChatRoom parseQiscusChatRoom(JsonElement jsonElement) {
        if (jsonElement != null) {
            JsonObject jsonChatRoom = jsonElement.getAsJsonObject().get("results").getAsJsonObject().get("room").getAsJsonObject();
            QiscusChatRoom qiscusChatRoom = new QiscusChatRoom();
            qiscusChatRoom.setId(jsonChatRoom.get("id").getAsLong());
            qiscusChatRoom.setGroup(!"single".equals(jsonChatRoom.get("chat_type").getAsString()));
            qiscusChatRoom.setName(jsonChatRoom.get("room_name").getAsString());

            if (qiscusChatRoom.isGroup()) {
                qiscusChatRoom.setDistinctId(jsonChatRoom.get("unique_id").getAsString());
            } else {
                qiscusChatRoom.setDistinctId(jsonChatRoom.get("raw_room_name").getAsString());
            }

            qiscusChatRoom.setUniqueId(jsonChatRoom.get("unique_id").getAsString());
            try {
                qiscusChatRoom.setOptions(jsonChatRoom.get("options").isJsonNull() ? null :
                        new JSONObject(jsonChatRoom.get("options").getAsString()));
            } catch (JSONException ignored) {
                //Do nothing
            }
            qiscusChatRoom.setAvatarUrl(jsonChatRoom.get("avatar_url").getAsString());

            if (jsonChatRoom.has("is_public_channel")) {
                qiscusChatRoom.setChannel(jsonChatRoom.get("is_public_channel").getAsBoolean());
            }

            if (jsonChatRoom.has("room_total_participants")) {
                qiscusChatRoom.setMemberCount(jsonChatRoom.get("room_total_participants").getAsInt());
            }

            JsonElement participants = jsonChatRoom.get("participants");
            List<QiscusRoomMember> members = new ArrayList<>();
            if (participants.isJsonArray()) {
                JsonArray jsonMembers = participants.getAsJsonArray();
                for (JsonElement jsonMember : jsonMembers) {
                    members.add(parseQiscusRoomMember(jsonMember.getAsJsonObject()));
                }
            }
            qiscusChatRoom.setMember(members);

            JsonArray comments = jsonElement.getAsJsonObject().get("results")
                    .getAsJsonObject().get("comments").getAsJsonArray();

            if (comments.size() > 0) {
                QiscusComment latestComment = parseQiscusComment(comments.get(0), qiscusChatRoom.getId());
                qiscusChatRoom.setLastComment(latestComment);
            }
            return qiscusChatRoom;
        }

        return null;
    }

    static QiscusRoomMember parseQiscusRoomMember(JsonObject jsonMember) {
        QiscusRoomMember member = new QiscusRoomMember();
        member.setEmail(jsonMember.get("email").getAsString());
        member.setUsername(jsonMember.get("username").getAsString());
        if (jsonMember.has("avatar_url")) {
            member.setAvatar(jsonMember.get("avatar_url").getAsString());
        }

        try {
            if (jsonMember.has("extras")) {
                member.setExtras(new JSONObject(jsonMember.get("extras").getAsJsonObject().toString()));
            }
        } catch (JSONException ignored) {
            //Do nothing
        }

        if (jsonMember.getAsJsonObject().has("last_comment_received_id")) {
            member.setLastDeliveredCommentId(jsonMember.getAsJsonObject().get("last_comment_received_id").getAsInt());
        }
        if (jsonMember.getAsJsonObject().has("last_comment_read_id")) {
            member.setLastReadCommentId(jsonMember.getAsJsonObject().get("last_comment_read_id").getAsInt());
        }
        return member;
    }

    static List<QiscusChatRoom> parseQiscusChatRoomInfo(JsonElement jsonElement) {
        List<QiscusChatRoom> qiscusChatRooms = new ArrayList<>();
        if (jsonElement != null) {
            JsonArray jsonRoomInfo = jsonElement.getAsJsonObject()
                    .get("results").getAsJsonObject().get("rooms_info").getAsJsonArray();
            for (JsonElement item : jsonRoomInfo) {
                JsonObject jsonChatRoom = item.getAsJsonObject();
                QiscusChatRoom qiscusChatRoom = new QiscusChatRoom();
                qiscusChatRoom.setId(jsonChatRoom.get("id").getAsLong());
                qiscusChatRoom.setGroup(!"single".equals(jsonChatRoom.get("chat_type").getAsString()));
                qiscusChatRoom.setName(jsonChatRoom.get("room_name").getAsString());

                if (qiscusChatRoom.isGroup()) {
                    qiscusChatRoom.setDistinctId(jsonChatRoom.get("unique_id").getAsString());
                } else {
                    qiscusChatRoom.setDistinctId(jsonChatRoom.get("raw_room_name").getAsString());
                }

                qiscusChatRoom.setUniqueId(jsonChatRoom.get("unique_id").getAsString());
                try {
                    qiscusChatRoom.setOptions(jsonChatRoom.get("options").isJsonNull() ? null :
                            new JSONObject(jsonChatRoom.get("options").getAsString()));
                } catch (JSONException ignored) {
                    //Do nothing
                }
                qiscusChatRoom.setAvatarUrl(jsonChatRoom.get("avatar_url").getAsString());
                qiscusChatRoom.setUnreadCount(jsonChatRoom.get("unread_count").getAsInt());

                if (jsonChatRoom.has("is_public_channel")) {
                    qiscusChatRoom.setChannel(jsonChatRoom.get("is_public_channel").getAsBoolean());
                }

                if (jsonChatRoom.has("room_total_participants")) {
                    qiscusChatRoom.setMemberCount(jsonChatRoom.get("room_total_participants").getAsInt());
                }

                List<QiscusRoomMember> members = new ArrayList<>();
                if (jsonChatRoom.has("participants") && jsonChatRoom.get("participants").isJsonArray()) {
                    JsonArray jsonMembers = jsonChatRoom.get("participants").getAsJsonArray();
                    for (JsonElement jsonMember : jsonMembers) {
                        QiscusRoomMember member = new QiscusRoomMember();
                        member.setEmail(jsonMember.getAsJsonObject().get("email").getAsString());
                        member.setAvatar(jsonMember.getAsJsonObject().get("avatar_url").getAsString());
                        member.setUsername(jsonMember.getAsJsonObject().get("username").getAsString());

                        try {
                            if (jsonMember.getAsJsonObject().has("extras")) {
                                member.setExtras(new JSONObject(jsonMember.getAsJsonObject()
                                        .get("extras").toString()));
                            }
                        } catch (JSONException ignored) {
                            //Do nothing
                        }
                        if (jsonMember.getAsJsonObject().has("last_comment_received_id")) {
                            member.setLastDeliveredCommentId(jsonMember.getAsJsonObject().get("last_comment_received_id").getAsLong());
                        }
                        if (jsonMember.getAsJsonObject().has("last_comment_read_id")) {
                            member.setLastReadCommentId(jsonMember.getAsJsonObject().get("last_comment_read_id").getAsLong());
                        }
                        members.add(member);
                    }
                }
                qiscusChatRoom.setMember(members);

                QiscusComment latestComment = parseQiscusComment(jsonChatRoom.get("last_comment"), qiscusChatRoom.getId());
                qiscusChatRoom.setLastComment(latestComment);

                qiscusChatRooms.add(qiscusChatRoom);
            }
            return qiscusChatRooms;
        }
        return qiscusChatRooms;
    }

    static Pair<QiscusChatRoom, List<QiscusComment>> parseQiscusChatRoomWithComments(JsonElement jsonElement) {
        if (jsonElement != null) {
            QiscusChatRoom qiscusChatRoom = parseQiscusChatRoom(jsonElement);

            JsonArray comments = jsonElement.getAsJsonObject().get("results").getAsJsonObject().get("comments").getAsJsonArray();
            List<QiscusComment> qiscusComments = new ArrayList<>();
            for (JsonElement jsonComment : comments) {
                qiscusComments.add(parseQiscusComment(jsonComment, qiscusChatRoom.getId()));
            }

            return Pair.create(qiscusChatRoom, qiscusComments);
        }

        return null;
    }

    static List<QiscusComment> parseFileListAndSearchMessage(JsonElement jsonElement) {
        if (jsonElement != null) {
            JsonArray comments = jsonElement.getAsJsonObject().get("results").getAsJsonObject().get("comments").getAsJsonArray();
            List<QiscusComment> qiscusComments = new ArrayList<>();
            for (JsonElement jsonComment : comments) {
                qiscusComments.add(parseFileListAndSearch(jsonComment));
            }

            return qiscusComments;
        }

        return null;
    }

    static QiscusComment parseFileListAndSearch(JsonElement jsonElement) {
        QiscusComment qiscusComment = new QiscusComment();
        JsonObject jsonComment = jsonElement.getAsJsonObject();

        if (jsonComment.has("room_id")) {
            qiscusComment.setRoomId(jsonComment.get("room_id").getAsLong());
        }

        qiscusComment.setId(jsonComment.get("id").getAsLong());
        qiscusComment.setCommentBeforeId(jsonComment.get("comment_before_id").getAsLong());
        qiscusComment.setMessage(jsonComment.get("message").getAsString());
        qiscusComment.setSender(jsonComment.get("username").getAsString());
        qiscusComment.setSenderEmail(jsonComment.get("email").getAsString());
        qiscusComment.setSenderAvatar(jsonComment.get("user_avatar_url").getAsString());
        determineCommentState(qiscusComment, jsonComment.get("status").getAsString());

        //timestamp is in nano seconds format, convert it to milliseconds by divide it
        long timestamp = jsonComment.get("unix_nano_timestamp").getAsLong() / 1000000L;
        qiscusComment.setTime(new Date(timestamp));

        if (jsonComment.has("is_deleted")) {
            qiscusComment.setDeleted(jsonComment.get("is_deleted").getAsBoolean());
        }

        if (jsonComment.has("room_name")) {
            qiscusComment.setRoomName(jsonComment.get("room_name").getAsString());
        }

        if (jsonComment.has("room_avatar")) {
            qiscusComment.setRoomAvatar(jsonComment.get("room_avatar").getAsString());
        }

        if (jsonComment.has("room_type")) {
            qiscusComment.setGroupMessage(!"single".equals(jsonComment.get("room_type").getAsString()));
        }

        if (jsonComment.has("unique_id")) {
            qiscusComment.setUniqueId(jsonComment.get("unique_id").getAsString());
        } else if (jsonComment.has("unique_temp_id")) {
            qiscusComment.setUniqueId(jsonComment.get("unique_temp_id").getAsString());
        } else {
            qiscusComment.setUniqueId(String.valueOf(qiscusComment.getId()));
        }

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

        return qiscusComment;
    }

    static QiscusComment parseQiscusComment(JsonElement jsonElement, long roomId) {
        QiscusComment qiscusComment = new QiscusComment();
        JsonObject jsonComment = jsonElement.getAsJsonObject();
        qiscusComment.setRoomId(roomId);
        qiscusComment.setId(jsonComment.get("id").getAsLong());
        qiscusComment.setCommentBeforeId(jsonComment.get("comment_before_id").getAsLong());
        qiscusComment.setMessage(jsonComment.get("message").getAsString());
        qiscusComment.setSender(jsonComment.get("username").getAsString());
        qiscusComment.setSenderEmail(jsonComment.get("email").getAsString());
        qiscusComment.setSenderAvatar(jsonComment.get("user_avatar_url").getAsString());
        determineCommentState(qiscusComment, jsonComment.get("status").getAsString());

        //timestamp is in nano seconds format, convert it to milliseconds by divide it
        long timestamp = jsonComment.get("unix_nano_timestamp").getAsLong() / 1000000L;
        qiscusComment.setTime(new Date(timestamp));

        if (jsonComment.has("is_deleted")) {
            qiscusComment.setDeleted(jsonComment.get("is_deleted").getAsBoolean());
        }

        if (jsonComment.has("room_name")) {
            qiscusComment.setRoomName(jsonComment.get("room_name").getAsString());
        }

        if (jsonComment.has("room_type")) {
            qiscusComment.setGroupMessage(!"single".equals(jsonComment.get("room_type").getAsString()));
        }

        if (jsonComment.has("unique_id")) {
            qiscusComment.setUniqueId(jsonComment.get("unique_id").getAsString());
        } else if (jsonComment.has("unique_temp_id")) {
            qiscusComment.setUniqueId(jsonComment.get("unique_temp_id").getAsString());
        } else {
            qiscusComment.setUniqueId(String.valueOf(qiscusComment.getId()));
        }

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

        return qiscusComment;
    }

    private static void determineCommentState(QiscusComment qiscusComment, String status) {
        qiscusComment.setState(QiscusComment.STATE_ON_QISCUS);
        if (status != null && !status.isEmpty()) {
            switch (status) {
                case "sent":
                    qiscusComment.setState(QiscusComment.STATE_ON_QISCUS);
                    break;
                case "delivered":
                    qiscusComment.setState(QiscusComment.STATE_DELIVERED);
                    break;
                case "read":
                    qiscusComment.setState(QiscusComment.STATE_READ);
                    break;
            }
        }
    }

    public static HashMap<String, List<QiscusRoomMember>> parseQiscusCommentInfo(JsonObject jsonResults) {
        HashMap<String, List<QiscusRoomMember>> commentInfo = new HashMap<>();
        List<QiscusRoomMember> listDeliveredTo = new ArrayList<>();
        List<QiscusRoomMember> listPending = new ArrayList<>();
        List<QiscusRoomMember> listReadBy = new ArrayList<>();

        JsonArray arrDeliveredTo = jsonResults.getAsJsonArray("delivered_to");
        JsonArray arrPending = jsonResults.getAsJsonArray("pending");
        JsonArray arrReadBy = jsonResults.getAsJsonArray("read_by");

        parseMemberAndAddToList(listDeliveredTo, arrDeliveredTo);
        parseMemberAndAddToList(listDeliveredTo, arrPending);
        parseMemberAndAddToList(listDeliveredTo, arrReadBy);

        commentInfo.put("delivered_to", listDeliveredTo);
        commentInfo.put("sent", listPending); // karena pending yang dimaksud sudah masuk server qiscus
        commentInfo.put("read_by", listReadBy);

        return commentInfo;
    }

    private static void parseMemberAndAddToList(List<QiscusRoomMember> memberList, JsonArray arr) {
        if (arr == null) {
            return;
        }
        for (JsonElement el : arr) {
            memberList.add(parseQiscusRoomMember(el.getAsJsonObject().getAsJsonObject("user")));
        }
    }

    static QiscusAppConfig parseQiscusAppConfig(JsonElement jsonElement) {
        if (jsonElement != null) {
            QiscusAppConfig appConfig = new QiscusAppConfig();
            JsonObject jsonObject = jsonElement.getAsJsonObject();
            JsonObject results = jsonObject.getAsJsonObject("results");


            if (results.has("base_url")) {
                appConfig.setBaseURL(results.get("base_url").getAsString());
            } else {
                appConfig.setBaseURL("");
            }

            if (results.has("broker_lb_url")) {
                appConfig.setBrokerLBURL(results.get("broker_lb_url").getAsString());
            } else {
                appConfig.setBrokerLBURL("");
            }

            if (results.has("broker_url")) {
                appConfig.setBrokerURL(results.get("broker_url").getAsString());
            } else {
                appConfig.setBrokerURL("");
            }

            if (results.has("enable_event_report")) {
                appConfig.setEnableEventReport(results.get("enable_event_report").getAsBoolean());
            } else {
                appConfig.setEnableEventReport(false);
            }

            if (results.has("enable_realtime")) {
                appConfig.setEnableRealtime(results.get("enable_realtime").getAsBoolean());
            } else {
                appConfig.setEnableRealtime(true);
            }

            if (results.has("enable_sync")) {
                appConfig.setEnableSync(results.get("enable_sync").getAsBoolean());
            } else {
                appConfig.setEnableSync(true);
            }

            if (results.has("enable_sync_event")) {
                appConfig.setEnableSyncEvent(results.get("enable_sync_event").getAsBoolean());
            } else {
                appConfig.setEnableSyncEvent(false);
            }

            if (results.has("sync_interval")) {
                appConfig.setSyncInterval(results.get("sync_interval").getAsInt());
            } else {
                appConfig.setSyncInterval(0);
            }

            if (results.has("sync_on_connect")) {
                appConfig.setSyncOnConnect(results.get("sync_on_connect").getAsInt());
            } else {
                appConfig.setSyncOnConnect(0);
            }

            if (results.has("network_connection_interval")) {
                appConfig.setNetworkConnectionInterval(results.get("network_connection_interval").getAsInt());
            } else {
                appConfig.setNetworkConnectionInterval(0);
            }

            if (results.has("enable_realtime_check")) {
                appConfig.setEnableRealtimeCheck(results.get("enable_realtime_check").getAsBoolean());
            } else {
                appConfig.setEnableRealtimeCheck(false);
            }

            // refresh token
            if (results.has("auto_refresh_token")) {
                appConfig.setAutoRefreshToken(results.get("auto_refresh_token").getAsBoolean());
            } else {
                appConfig.setAutoRefreshToken(false);
            }

            // enable refresh token
            if (results.has("enable_refresh_token")) {
                appConfig.setIsEnableRefreshToken(results.get("enable_refresh_token").getAsBoolean());
            } else {
                appConfig.setIsEnableRefreshToken(false);
            }

            // realtime gateway (Phoenix): anything unknown means MQTT, only wss:// urls are accepted
            String rawTransport = optString(results, "realtime_transport");
            appConfig.setRealtimeTransport(RealtimeTransportMode
                    .fromConfig(rawTransport)
                    .name().toLowerCase(java.util.Locale.ROOT));
            appConfig.setRealtimeTransportKnown(RealtimeTransportMode.isKnown(rawTransport));
            String realtimeUrl = optString(results, "realtime_url");
            appConfig.setRealtimeUrl(RealtimeTransportMode.isValidRealtimeUrl(realtimeUrl)
                    ? realtimeUrl.trim() : "");

            return appConfig;

        } else {
            return null;
        }
    }

    private static String optString(JsonObject object, String name) {
        JsonElement element = object.get(name);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            return null;
        }
        return element.getAsString();
    }

    /**
     * Reads the one-time token of GET api/v2/mobile/realtime_token and realtime_room_token.
     * <p>
     * sdk-api answers {@code {"status":200,"results":{"token":..,"expires_at":..}}}
     * (api/sdk/v2/realtime.go GetRealtimeToken / GetRealtimeRoomToken); results.token is read
     * first, the other places are a tolerant fallback.
     *
     * @return the token, or null when none was found
     */
    static String parseRealtimeToken(JsonElement jsonElement) {
        if (jsonElement == null || !jsonElement.isJsonObject()) {
            return null;
        }
        JsonObject root = jsonElement.getAsJsonObject();
        String[] keys = {"token", "realtime_token", "room_token"};
        String[] containers = {"results", "data", null};
        for (String container : containers) {
            JsonObject scope = root;
            if (container != null) {
                JsonElement inner = root.get(container);
                if (inner == null || !inner.isJsonObject()) {
                    continue;
                }
                scope = inner.getAsJsonObject();
            }
            for (String key : keys) {
                String token = optString(scope, key);
                if (token != null && !token.trim().isEmpty()) {
                    return token.trim();
                }
            }
        }
        return null;
    }

    static QiscusRealtimeStatus parseQiscusRealtimeStatus(JsonElement jsonElement) {
        if (jsonElement != null) {
            QiscusRealtimeStatus realtimeStatus = new QiscusRealtimeStatus();
            JsonObject jsonObject = jsonElement.getAsJsonObject();
            JsonObject results = jsonObject.getAsJsonObject("results");


            if (results.has("status")) {
                realtimeStatus.setRealtimeStatus(results.get("status").getAsBoolean());
            } else {
                realtimeStatus.setRealtimeStatus(false);
            }

            return realtimeStatus;
        } else {
            return null;
        }
    }

    static List<QiscusChannels> parseQiscusChannels(JsonElement jsonElement) {
        if (jsonElement != null) {

            JsonArray channels = jsonElement.getAsJsonObject().get("results").getAsJsonObject().get("channels").getAsJsonArray();
            List<QiscusChannels> qiscusChannels = new ArrayList<>();
            if (channels.isJsonArray()) {
                for (JsonElement channel : channels) {
                    qiscusChannels.add(parseQiscusChannel(channel.getAsJsonObject()));
                }
            }

            return qiscusChannels;
        } else {
            return null;
        }
    }

    static QiscusChannels parseQiscusChannel(JsonObject jsonChannel) {
        QiscusChannels channel = new QiscusChannels();
        if (jsonChannel.has("avatar_url")) {
            channel.setAvatarUrl(jsonChannel.get("avatar_url").getAsString());
        }

        if (jsonChannel.has("created_at")) {
            channel.setCreatedAt(jsonChannel.get("created_at").getAsString());
        }

        try {
            if (jsonChannel.has("extras")) {
                channel.setExtras(new JSONObject(jsonChannel.get("extras").getAsJsonObject().toString()));
            }
        } catch (JSONException ignored) {
            //Do nothing
        }

        if (jsonChannel.has("is_joined")) {
            channel.setJoined(jsonChannel.get("is_joined").getAsBoolean());
        }

        if (jsonChannel.has("name")) {
            channel.setName(jsonChannel.get("name").getAsString());
        }

        if (jsonChannel.has("unique_id")) {
            channel.setUniqueId(jsonChannel.get("unique_id").getAsString());
        }

        if (jsonChannel.has("id")) {
            channel.setRoomId(jsonChannel.get("id").getAsLong());
        }


        return channel;
    }

    static List<QUserPresence> parseQiscusUserPresence(JsonElement jsonElement) {
        if (jsonElement != null) {

            JsonArray usersStatus = jsonElement.getAsJsonObject().get("results").getAsJsonObject().get("user_status").getAsJsonArray();
            List<QUserPresence> userPresence = new ArrayList<>();
            if (usersStatus.isJsonArray()) {
                for (JsonElement userStatus : usersStatus) {
                    userPresence.add(parseQUserPresence(userStatus.getAsJsonObject()));
                }
            }

            return userPresence;
        } else {
            return null;
        }
    }

    static QUserPresence parseQUserPresence(JsonObject jsonUserStatus) {
        QUserPresence userPresence = new QUserPresence();
        if (jsonUserStatus.has("email")) {
            userPresence.setUserId(jsonUserStatus.get("email").getAsString());
        }

        if (jsonUserStatus.has("status")) {
            int value = jsonUserStatus.get("status").getAsInt();
            if (value == 0) {
                userPresence.setStatus(false);
            } else {
                userPresence.setStatus(true);
            }
        }

        if (jsonUserStatus.has("timestamp")) {
            long timestamp = jsonUserStatus.get("timestamp").getAsLong() * 1000;
            userPresence.setTimestamp(new Date(timestamp));
        }

        return userPresence;
    }

    public static QiscusRefreshToken parseRefreshToken(JsonObject jsonRefreshToken) {
        QiscusRefreshToken refreshToken = new QiscusRefreshToken();
        if (jsonRefreshToken.has(RESULTS)) {
            JsonObject jsonResult = jsonRefreshToken.get(RESULTS).getAsJsonObject();

            if (jsonResult.has(TOKEN)) {
                refreshToken.setToken(jsonResult.get(TOKEN).getAsString());
            }
            if (jsonResult.has(REFRESH_TOKEN)) {
                refreshToken.setRefreshToken(jsonResult.get(REFRESH_TOKEN).getAsString());
            }
            if (jsonResult.has(TOKEN_EXPIRES_AT)) {
                refreshToken.setTokenExpiresAt(jsonResult.get(TOKEN_EXPIRES_AT).getAsString());
            }
        }
        return refreshToken;
    }

}
