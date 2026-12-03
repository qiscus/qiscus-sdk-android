package com.qiscus.sdk.chat.core.data.remote.phoenix;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.qiscus.sdk.chat.core.data.remote.phoenix.PhoenixTestSupport.FakeFactory;
import com.qiscus.sdk.chat.core.data.remote.phoenix.PhoenixTestSupport.FakeScheduler;
import com.qiscus.sdk.chat.core.data.remote.phoenix.PhoenixTestSupport.FakeTransport;

import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public class PhoenixRealtimeClientTest {
    private static final String BASE = "wss://realtime.example.com";

    private FakeScheduler scheduler;
    private FakeFactory factory;
    private FakeApi api;
    private RecordingSink sink;
    private PhoenixRealtimeClient client;

    static final class FakeApi implements PhoenixRealtimeClient.Api {
        int socketTokens;
        int socketTokenRequests;
        final List<Long> roomTokenRequests = new ArrayList<>();
        boolean failSocketToken;
        boolean failRoomToken;

        @Override
        public String fetchSocketToken() throws Exception {
            socketTokenRequests++;
            if (failSocketToken) {
                throw new IOException("401");
            }
            return "socket-token-" + (++socketTokens);
        }

        @Override
        public String fetchRoomToken(long roomId) throws Exception {
            roomTokenRequests.add(roomId);
            if (failRoomToken) {
                throw new IOException("500");
            }
            return "room-token-" + roomId;
        }
    }

    static final class RecordingSink implements PhoenixRealtimeClient.EventSink {
        final List<String> events = new ArrayList<>();
        int joined;
        int resync;
        final List<String> transportChanged = new ArrayList<>();
        final List<Boolean> connection = new ArrayList<>();
        final List<String> giveUps = new ArrayList<>();

        @Override
        public void onNewComment(String payload) {
            events.add("comment:" + payload);
        }

        @Override
        public void onCommentUpdated(String payload) {
            events.add("update:" + payload);
        }

        @Override
        public void onNotification(String payload) {
            events.add("notification:" + payload);
        }

        @Override
        public void onRoomStatus(long roomId, String user, boolean read, String payload) {
            events.add((read ? "read:" : "delivered:") + roomId + ":" + user + ":" + payload);
        }

        @Override
        public void onTyping(long roomId, String user, boolean typing) {
            events.add("typing:" + roomId + ":" + user + ":" + typing);
        }

        @Override
        public void onTypingAI(long roomId, String payload) {
            events.add("typingAI:" + roomId + ":" + payload);
        }

        @Override
        public void onUserChannelJoined() {
            joined++;
        }

        @Override
        public void onResync() {
            resync++;
        }

        @Override
        public void onTransportChanged(String transport) {
            transportChanged.add(String.valueOf(transport));
        }

        @Override
        public void onConnectionChanged(boolean connected) {
            connection.add(connected);
        }

        @Override
        public void onGiveUp(String reason) {
            giveUps.add(reason);
        }

        @Override
        public void onRoomLeft(long roomId) {
            roomsLeft.add(roomId);
        }

        final List<Long> roomsLeft = new ArrayList<>();
    }

    @Before
    public void setUp() {
        scheduler = new FakeScheduler();
        factory = new FakeFactory();
        api = new FakeApi();
        sink = new RecordingSink();
        // "both" mode: MQTT exists, so giving up is allowed
        client = new PhoenixRealtimeClient(BASE, api, sink, factory, scheduler, new Random(7), null, true);
    }

    /**
     * Advances time until the next reconnect opened a transport (or the backoff cap passed).
     * Never jumps a whole minute at once: a transport the fake never opens would hit the
     * connect watchdog and count as one more failed attempt.
     */
    private void nextTransport() {
        int before = factory.opened.size();
        for (long waited = 0; waited <= PhoenixBackoff.CAP_MS && factory.opened.size() == before; waited += 50) {
            scheduler.advance(50);
        }
    }

    /** Wire shape of a control event: the data is a JSON STRING inside "payload". */
    private static String controlEvent(String event, String innerJson) {
        String escaped = innerJson.replace("\\", "\\\\").replace("\"", "\\\"");
        return "[null,null,\"user:me\",\"" + event + "\",{\"payload\":\"" + escaped + "\",\"ts\":1}]";
    }

    private FakeTransport connectAndJoinUser() {
        client.connect();
        FakeTransport transport = factory.last();
        transport.serverOpen();
        transport.replyOk(transport.sentFrame("phx_join", "user:me"));
        return transport;
    }

    private static String roomEvent(String topic, String event, String body) {
        return "[\"2\",null,\"" + topic + "\",\"" + event + "\"," + body + "]";
    }

    private FakeTransport joinRoom(FakeTransport transport, long roomId) {
        assertTrue(client.joinRoom(roomId));
        PhoenixFrame join = transport.sentFrame("phx_join", "room:" + roomId);
        assertNotNull("room join frame for " + roomId, join);
        transport.replyOk(join);
        return transport;
    }

    // ------------------------------------------------------------------ connect / join

    @Test
    public void connectOpensSocketWithFreshTokenAndVsnAndJoinsUserChannel() {
        client.connect();

        assertEquals(1, factory.opened.size());
        assertEquals("wss://realtime.example.com/socket/websocket?token=socket-token-1&vsn=2.0.0",
                factory.last().url);

        factory.last().serverOpen();
        PhoenixFrame join = factory.last().sentFrame("phx_join", "user:me");
        assertNotNull(join);
        assertEquals(join.ref, join.joinRef);
        assertFalse(client.isConnected());

        factory.last().replyOk(join);

        assertTrue(client.isConnected());
        assertEquals(1, sink.joined);
        assertEquals(Boolean.TRUE, sink.connection.get(sink.connection.size() - 1));
    }

    @Test
    public void everyReconnectFetchesANewSocketToken() {
        FakeTransport first = connectAndJoinUser();
        assertEquals(1, api.socketTokens);

        first.serverClose(); // e.g. the max age close from the gateway
        assertFalse(client.isConnected());
        nextTransport();

        assertEquals(2, factory.opened.size());
        assertEquals(2, api.socketTokens);
        assertTrue(factory.last().url.contains("token=socket-token-2"));
        assertFalse(factory.opened.get(0).url.equals(factory.opened.get(1).url));
    }

    @Test
    public void everyRejoinOfTheUserChannelTriggersASync() {
        FakeTransport first = connectAndJoinUser();
        assertEquals(1, sink.joined);

        first.serverClose();
        nextTransport();
        FakeTransport second = factory.last();
        second.serverOpen();
        second.replyOk(second.sentFrame("phx_join", "user:me"));

        assertEquals(2, sink.joined);
    }

    @Test
    public void connectIsIdempotentWhileRunning() {
        client.connect();
        client.connect();
        client.connect();

        assertEquals(1, factory.opened.size());
        assertEquals(1, api.socketTokens);
    }

    // ------------------------------------------------------------------ event mapping

    @Test
    public void userEventsAreForwardedWithTheInnerPayloadStringUntouched() {
        FakeTransport transport = connectAndJoinUser();
        String json = "{\"id\":1,\"message\":\"hi\"}";
        String escaped = json.replace("\"", "\\\"");

        transport.serverSend("[null,null,\"user:me\",\"message\",{\"payload\":\"" + escaped + "\",\"ts\":1}]");
        transport.serverSend("[null,null,\"user:me\",\"message_updated\",{\"payload\":\"" + escaped + "\",\"ts\":2}]");
        transport.serverSend("[null,null,\"user:me\",\"notification\",{\"payload\":\"" + escaped + "\",\"ts\":3}]");

        assertEquals("comment:" + json, sink.events.get(0));
        assertEquals("update:" + json, sink.events.get(1));
        assertEquals("notification:" + json, sink.events.get(2));
    }

    @Test
    public void unknownUserEventsAndMissingPayloadsAreIgnored() {
        FakeTransport transport = connectAndJoinUser();

        transport.serverSend("[null,null,\"user:me\",\"something_new\",{\"payload\":\"x\"}]");
        transport.serverSend("[null,null,\"user:me\",\"message\",{\"ts\":1}]");

        assertTrue(sink.events.isEmpty());
    }

    @Test
    public void roomEventsMapToStatusTypingAndAiTyping() {
        FakeTransport transport = connectAndJoinUser();
        joinRoom(transport, 42);

        transport.serverSend(roomEvent("room:42", "delivered",
                "{\"room_id\":42,\"user\":\"a@x.com\",\"payload\":\"100:uniq-1\",\"ts\":1}"));
        transport.serverSend(roomEvent("room:42", "read",
                "{\"room_id\":42,\"user\":\"b@x.com\",\"payload\":\"101:uniq-2\",\"ts\":2}"));
        transport.serverSend(roomEvent("room:42", "typing",
                "{\"room_id\":42,\"user\":\"a@x.com\",\"payload\":\"1\",\"ts\":3}"));
        transport.serverSend(roomEvent("room:42", "typing",
                "{\"room_id\":42,\"user\":\"a@x.com\",\"payload\":\"0\",\"ts\":4}"));
        transport.serverSend(roomEvent("room:42", "room_typing",
                "{\"room_id\":42,\"user\":\"bot\",\"payload\":\"{\\\"sender_id\\\":\\\"bot\\\",\\\"status\\\":1}\",\"ts\":5}"));

        assertEquals("delivered:42:a@x.com:100:uniq-1", sink.events.get(0));
        assertEquals("read:42:b@x.com:101:uniq-2", sink.events.get(1));
        assertEquals("typing:42:a@x.com:true", sink.events.get(2));
        assertEquals("typing:42:a@x.com:false", sink.events.get(3));
        assertEquals("typingAI:42:{\"sender_id\":\"bot\",\"status\":1}", sink.events.get(4));
    }

    @Test
    public void roomEventsTolerateNumericAndObjectPayloads() {
        FakeTransport transport = connectAndJoinUser();
        joinRoom(transport, 7);

        transport.serverSend(roomEvent("room:7", "typing", "{\"room_id\":7,\"user\":\"a\",\"payload\":1}"));
        transport.serverSend(roomEvent("room:7", "typing", "{\"room_id\":7,\"user\":\"a\",\"payload\":{\"status\":0}}"));
        transport.serverSend(roomEvent("room:7", "read",
                "{\"room_id\":7,\"user\":\"a\",\"payload\":{\"comment_id\":9,\"comment_unique_id\":\"u9\"}}"));
        // room_id missing: the topic id is used
        transport.serverSend(roomEvent("room:7", "delivered", "{\"user\":\"a\",\"payload\":\"5:u5\"}"));
        // payload that is not "<id>:<unique id>" cannot be a delivered receipt
        transport.serverSend(roomEvent("room:7", "delivered", "{\"user\":\"a\",\"payload\":\"garbage\"}"));

        assertEquals("typing:7:a:true", sink.events.get(0));
        assertEquals("typing:7:a:false", sink.events.get(1));
        assertEquals("read:7:a:9:u9", sink.events.get(2));
        assertEquals("delivered:7:a:5:u5", sink.events.get(3));
        assertEquals(4, sink.events.size());
    }

    // ------------------------------------------------------------------ rooms

    @Test
    public void joinRoomFetchesARoomTokenAndSendsItInTheJoin() {
        FakeTransport transport = connectAndJoinUser();

        assertTrue(client.joinRoom(42));

        assertEquals(1, api.roomTokenRequests.size());
        PhoenixFrame join = transport.sentFrame("phx_join", "room:42");
        assertEquals("room-token-42", join.payload.getAsJsonObject().get("token").getAsString());
    }

    @Test
    public void roomsRequestedBeforeTheSocketIsUpAreJoinedAfterUserJoin() {
        assertTrue(client.joinRoom(5));
        assertTrue(client.joinRoom(6));
        assertTrue(api.roomTokenRequests.isEmpty());

        FakeTransport transport = connectAndJoinUser();

        assertNotNull(transport.sentFrame("phx_join", "room:5"));
        assertNotNull(transport.sentFrame("phx_join", "room:6"));
    }

    @Test
    public void wantedRoomsAreRejoinedWithNewTokensAfterAReconnect() {
        FakeTransport first = connectAndJoinUser();
        joinRoom(first, 42);
        first.serverFail();
        nextTransport();

        FakeTransport second = factory.last();
        second.serverOpen();
        second.replyOk(second.sentFrame("phx_join", "user:me"));

        assertNotNull(second.sentFrame("phx_join", "room:42"));
        assertEquals(2, api.roomTokenRequests.size());
    }

    @Test
    public void leaveRoomSendsPhxLeaveAndStopsRejoining() {
        FakeTransport first = connectAndJoinUser();
        joinRoom(first, 42);

        client.leaveRoom(42);

        PhoenixFrame leave = first.sentFrame("phx_leave", "room:42");
        assertNotNull(leave);
        assertFalse(client.wantedRooms().contains(42L));

        first.serverClose();
        nextTransport();
        FakeTransport second = factory.last();
        second.serverOpen();
        second.replyOk(second.sentFrame("phx_join", "user:me"));
        assertNull(second.sentFrame("phx_join", "room:42"));
    }

    @Test
    public void roomLeftIsNotRejoinedAndTheOwnerIsTold() {
        FakeTransport transport = connectAndJoinUser();
        joinRoom(transport, 42);
        PhoenixFrame join = transport.sentFrame("phx_join", "room:42");
        int tokensBefore = api.roomTokenRequests.size();

        // exact gateway shape: push(socket, "room_left", %{"room_id" => id}) then the channel stops
        transport.serverSend("[\"" + join.joinRef + "\",null,\"room:42\",\"room_left\",{\"room_id\":42}]");
        transport.serverSend("[\"" + join.joinRef + "\",\"" + join.joinRef + "\",\"room:42\",\"phx_close\",{}]");
        scheduler.advance(PhoenixBackoff.BASE_MS * 4);

        assertFalse(client.wantedRooms().contains(42L));
        assertEquals(tokensBefore, api.roomTokenRequests.size());
        assertEquals(1, sink.roomsLeft.size());
        assertEquals(Long.valueOf(42), sink.roomsLeft.get(0));

        // a reconnect must not bring it back either
        transport.serverClose();
        nextTransport();
        FakeTransport second = factory.last();
        second.serverOpen();
        second.replyOk(second.sentFrame("phx_join", "user:me"));
        assertNull(second.sentFrame("phx_join", "room:42"));
    }

    @Test
    public void aServerCloseWithoutRoomLeftAlsoForgetsTheRoom() {
        FakeTransport transport = connectAndJoinUser();
        joinRoom(transport, 42);
        PhoenixFrame join = transport.sentFrame("phx_join", "room:42");

        transport.serverSend("[\"" + join.joinRef + "\",\"" + join.joinRef + "\",\"room:42\",\"phx_close\",{}]");
        scheduler.advance(PhoenixBackoff.BASE_MS * 4);

        assertFalse(client.wantedRooms().contains(42L));
        assertEquals(1, api.roomTokenRequests.size());
        assertEquals(1, sink.roomsLeft.size());
    }

    @Test
    public void aRoomJoinTimeoutIsRetriedWithANewToken() {
        FakeTransport transport = connectAndJoinUser();
        assertTrue(client.joinRoom(42));
        PhoenixFrame first = transport.sentFrame("phx_join", "room:42");

        scheduler.advance(PhoenixSocket.JOIN_TIMEOUT_MS + PhoenixBackoff.BASE_MS + 1);

        PhoenixFrame second = transport.sentFrame("phx_join", "room:42");
        assertFalse("a new join was sent", first.ref.equals(second.ref));
        assertEquals(2, api.roomTokenRequests.size());
        assertTrue(client.wantedRooms().contains(42L));
    }

    @Test
    public void aSuccessfulRoomJoinResetsItsRetryBudget() {
        FakeTransport transport = connectAndJoinUser();
        joinRoom(transport, 42);
        // more crashes than MAX_ROOM_JOIN_ATTEMPTS, each followed by a good rejoin: never given up
        for (int i = 0; i < PhoenixRealtimeClient.MAX_ROOM_JOIN_ATTEMPTS + 2; i++) {
            PhoenixFrame join = transport.sentFrame("phx_join", "room:42");
            transport.serverSend("[\"" + join.joinRef + "\",null,\"room:42\",\"phx_error\",{}]");
            scheduler.advance(PhoenixBackoff.BASE_MS + 1);
            PhoenixFrame rejoin = transport.sentFrame("phx_join", "room:42");
            assertFalse("crash " + i + " rejoined", join.ref.equals(rejoin.ref));
            transport.replyOk(rejoin);
        }
        assertEquals(PhoenixRealtimeClient.MAX_ROOM_JOIN_ATTEMPTS + 3, api.roomTokenRequests.size());
    }

    @Test
    public void roomTokenFetchesOfADeadConnectionAreDropped() {
        FakeTransport first = connectAndJoinUser();
        api.failRoomToken = true;
        assertTrue(client.joinRoom(42));   // fails, retry scheduled with backoff
        first.serverClose();               // connection gone before the retry runs
        api.failRoomToken = false;
        int before = api.roomTokenRequests.size();

        scheduler.advance(PhoenixBackoff.BASE_MS + 1); // retry timer fires: old session, no fetch

        assertEquals(before, api.roomTokenRequests.size());
    }

    @Test
    public void aCrashedRoomChannelIsRejoinedWithANewToken() {
        FakeTransport transport = connectAndJoinUser();
        joinRoom(transport, 42);
        PhoenixFrame firstJoin = transport.sentFrame("phx_join", "room:42");

        transport.serverSend("[\"" + firstJoin.joinRef + "\",null,\"room:42\",\"phx_error\",{}]");
        scheduler.advance(PhoenixBackoff.BASE_MS + 1);

        PhoenixFrame secondJoin = transport.sentFrame("phx_join", "room:42");
        assertFalse(firstJoin.joinRef.equals(secondJoin.joinRef));
        assertEquals(2, api.roomTokenRequests.size());
    }

    @Test
    public void aRefusedRoomJoinIsNotRetriedInALoop() {
        FakeTransport transport = connectAndJoinUser();
        assertTrue(client.joinRoom(42));
        transport.replyError(transport.sentFrame("phx_join", "room:42"));
        scheduler.advance(PhoenixBackoff.BASE_MS * 4);

        assertEquals(1, api.roomTokenRequests.size());
        // still wanted: the refusal may be transient (gateway fails closed without Redis)
        assertTrue(client.wantedRooms().contains(42L));
    }

    @Test
    public void aRefusedRoomIsJoinedAgainOnTheNextReconnect() {
        FakeTransport first = connectAndJoinUser();
        assertTrue(client.joinRoom(42));
        first.replyError(first.sentFrame("phx_join", "room:42"));

        first.serverClose();
        nextTransport();
        FakeTransport second = factory.last();
        second.serverOpen();
        second.replyOk(second.sentFrame("phx_join", "user:me"));

        assertNotNull("refused room rejoined after reconnect", second.sentFrame("phx_join", "room:42"));
        assertEquals(2, api.roomTokenRequests.size());
    }

    @Test
    public void anExplicitJoinRetriesARefusedRoomOnlyAfterTheRetryInterval() {
        FakeTransport transport = connectAndJoinUser();
        assertTrue(client.joinRoom(42));
        transport.replyError(transport.sentFrame("phx_join", "room:42"));

        // the app re-subscribes right away: not retried
        assertTrue(client.joinRoom(42));
        assertEquals(1, api.roomTokenRequests.size());

        // stay below the 30 s heartbeat of the fake (never answered) as well
        scheduler.advance(PhoenixRealtimeClient.REFUSED_ROOM_RETRY_MS - 1);
        assertTrue(client.joinRoom(42));
        assertEquals(1, api.roomTokenRequests.size());

        scheduler.advance(1);
        assertTrue(client.joinRoom(42));
        assertEquals(2, api.roomTokenRequests.size());
        assertEquals(2, countJoins(transport, "room:42"));
    }

    @Test
    public void leavingOrClearingARefusedRoomDropsItsRefusal() {
        FakeTransport transport = connectAndJoinUser();
        assertTrue(client.joinRoom(42));
        transport.replyError(transport.sentFrame("phx_join", "room:42"));

        client.leaveRoom(42);
        assertTrue(client.joinRoom(42));   // reopened right away: joined, not throttled
        assertEquals(2, api.roomTokenRequests.size());

        transport.replyError(transport.sentFrame("phx_join", "room:42"));
        client.clearRooms();
        assertTrue(client.joinRoom(42));
        assertEquals(3, api.roomTokenRequests.size());
    }

    private static int countJoins(FakeTransport transport, String topic) {
        int count = 0;
        for (String text : transport.sent) {
            PhoenixFrame frame = PhoenixFrame.decode(text);
            if (frame != null && frame.event.equals("phx_join") && frame.topic.equals(topic)) {
                count++;
            }
        }
        return count;
    }

    @Test
    public void leavingARefusedRoomForgetsIt() {
        FakeTransport first = connectAndJoinUser();
        assertTrue(client.joinRoom(42));
        first.replyError(first.sentFrame("phx_join", "room:42"));
        client.leaveRoom(42);

        first.serverClose();
        nextTransport();
        FakeTransport second = factory.last();
        second.serverOpen();
        second.replyOk(second.sentFrame("phx_join", "user:me"));

        assertNull(second.sentFrame("phx_join", "room:42"));
    }

    @Test
    public void aRoomTokenFailureIsRetriedAFewTimesThenGivenUp() {
        FakeTransport transport = connectAndJoinUser();
        api.failRoomToken = true;

        assertTrue(client.joinRoom(42));
        // retries finish within a few seconds; stay below the 30 s heartbeat (the fake never answers it)
        scheduler.advance(20_000);

        assertEquals(1 + PhoenixRealtimeClient.MAX_ROOM_JOIN_ATTEMPTS, api.roomTokenRequests.size());
        assertNull(transport.sentFrame("phx_join", "room:42"));
        assertTrue(client.isConnected());
    }

    @Test
    public void atMostTwoHundredRoomsPerSocket() {
        connectAndJoinUser();
        for (long id = 1; id <= PhoenixRealtimeClient.MAX_ROOMS; id++) {
            assertTrue("room " + id, client.joinRoom(id));
        }

        assertFalse(client.joinRoom(PhoenixRealtimeClient.MAX_ROOMS + 1));
        assertTrue("an already wanted room is not a new room", client.joinRoom(5));
        assertEquals(PhoenixRealtimeClient.MAX_ROOMS, client.wantedRooms().size());
    }

    // ------------------------------------------------------------------ typing

    @Test
    public void typingIsPublishedOnTheRoomChannelAsStatusZeroOrOne() {
        FakeTransport transport = connectAndJoinUser();
        joinRoom(transport, 42);

        client.publishTyping(42, true);
        PhoenixFrame start = transport.sentFrame("typing", "room:42");
        assertEquals(1, start.payload.getAsJsonObject().get("status").getAsInt());

        client.publishTyping(42, false);
        PhoenixFrame stop = transport.sentFrame("typing", "room:42");
        assertEquals(0, stop.payload.getAsJsonObject().get("status").getAsInt());
    }

    @Test
    public void typingBeforeTheRoomIsJoinedIsDropped() {
        FakeTransport transport = connectAndJoinUser();

        client.publishTyping(42, true);

        assertNull(transport.sentFrame("typing", "room:42"));
    }

    @Test
    public void typingIsThrottledAndTheLatestStateIsStillDelivered() {
        FakeTransport transport = connectAndJoinUser();
        joinRoom(transport, 42);

        for (int i = 0; i < 3; i++) {
            client.publishTyping(42, true);
        }
        int sentInBurst = countSent(transport, "typing");
        assertEquals(3, sentInBurst);

        client.publishTyping(42, true);   // over the burst: held back
        client.publishTyping(42, false);  // the stop must not be lost
        assertEquals(3, countSent(transport, "typing"));

        scheduler.advance(1100);

        assertEquals(4, countSent(transport, "typing"));
        PhoenixFrame last = transport.sentFrame("typing", "room:42");
        assertEquals(0, last.payload.getAsJsonObject().get("status").getAsInt());
    }

    private static int countSent(FakeTransport transport, String event) {
        int count = 0;
        for (String text : transport.sent) {
            PhoenixFrame frame = PhoenixFrame.decode(text);
            if (frame != null && frame.event.equals(event)) {
                count++;
            }
        }
        return count;
    }

    // ------------------------------------------------------------------ gateway control events

    @Test
    public void resyncReadsJitterFromTheInnerPayloadStringAndSyncsOnce() {
        FakeTransport transport = connectAndJoinUser();
        // Random(7) never yields exactly 0 here; the wait is somewhere in 0..2000 ms
        transport.serverSend(controlEvent("resync", "{\"reason\":\"feed_reconnected\",\"jitter_ms\":2000}"));
        assertEquals("not synchronously", 0, sink.resync);

        scheduler.advance(2001);

        assertEquals(1, sink.resync);
    }

    @Test
    public void resyncJitterIsHonoredNotIgnored() {
        // a jitter of one hour: with the seeded random the sync must not happen in the first
        // second (it would if jitter_ms were read from the wrong place and defaulted to 0)
        FakeTransport transport = connectAndJoinUser();
        transport.serverSend(controlEvent("resync", "{\"reason\":\"events_lost\",\"jitter_ms\":3600000}"));

        scheduler.advance(1000);
        assertEquals(0, sink.resync);

        scheduler.advance(3_600_000);
        assertEquals(1, sink.resync);
    }

    @Test
    public void resyncWithoutJitterSyncsRightAway() {
        FakeTransport transport = connectAndJoinUser();

        transport.serverSend(controlEvent("resync", "{\"reason\":\"events_lost\"}"));
        scheduler.advance(1);

        assertEquals(1, sink.resync);
    }

    @Test
    public void transportChangedReadsTheTransportFromTheInnerPayloadString() {
        FakeTransport transport = connectAndJoinUser();

        // exact sdk-api shape (realtimeAnnounceTransport): no jitter, so the client's own window applies
        transport.serverSend(controlEvent("transport_changed",
                "{\"previous\":\"both\",\"realtime_url\":\"\",\"transport\":\"mqtt\"}"));
        assertTrue(sink.transportChanged.isEmpty());
        scheduler.advance(PhoenixRealtimeClient.DEFAULT_TRANSPORT_CHANGED_JITTER_MS + 1);

        assertEquals(1, sink.transportChanged.size());
        assertEquals("mqtt", sink.transportChanged.get(0));
    }

    @Test
    public void transportChangedWithAnUnreadablePayloadStillReloads() {
        FakeTransport transport = connectAndJoinUser();

        transport.serverSend("[null,null,\"user:me\",\"transport_changed\",{\"payload\":\"not json\",\"ts\":1}]");
        scheduler.advance(PhoenixRealtimeClient.DEFAULT_TRANSPORT_CHANGED_JITTER_MS + 1);

        assertEquals(1, sink.transportChanged.size());
        assertEquals("null", sink.transportChanged.get(0));
    }

    @Test
    public void aClosedUserChannelReconnectsTheSocket() {
        FakeTransport transport = connectAndJoinUser();

        PhoenixFrame join = transport.sentFrame("phx_join", "user:me");
        transport.serverSend("[\"" + join.joinRef + "\",null,\"user:me\",\"phx_close\",{}]");

        assertFalse(client.isConnected());
        nextTransport();
        assertEquals(2, factory.opened.size());
    }

    // ------------------------------------------------------------------ fallback to MQTT

    @Test
    public void givesUpAfterThreeTokenFailuresBeforeTheFirstJoinAndNeverRetriesAfterwards() {
        api.failSocketToken = true;

        client.connect();
        scheduler.advance(PhoenixBackoff.CAP_MS * 5);

        assertEquals(1, sink.giveUps.size());
        assertEquals(0, factory.opened.size());
        assertEquals("exactly three attempts, not one, not more",
                PhoenixRealtimeClient.MAX_FAILURES_BEFORE_FIRST_JOIN, api.socketTokenRequests);

        api.failSocketToken = false;
        scheduler.advance(PhoenixBackoff.CAP_MS * 5);
        assertEquals(0, factory.opened.size());
        assertEquals(PhoenixRealtimeClient.MAX_FAILURES_BEFORE_FIRST_JOIN, api.socketTokenRequests);
    }

    @Test
    public void inPhoenixOnlyModeItNeverGivesUpAndKeepsRetrying() {
        // "phoenix": sdk-api disables the MQTT broker for the app, there is nothing to fall back to
        client = new PhoenixRealtimeClient(BASE, api, sink, factory, scheduler, new Random(7), null, false);
        api.failSocketToken = true;

        client.connect();
        scheduler.advance(PhoenixBackoff.CAP_MS * 10);

        assertTrue(sink.giveUps.isEmpty());
        assertTrue("still retrying: " + api.socketTokenRequests, api.socketTokenRequests > 5);

        api.failSocketToken = false;
        nextTransport();
        assertEquals(1, factory.opened.size());
    }

    @Test
    public void givesUpAfterThreeSocketFailuresBeforeTheFirstJoin() {
        client.connect();
        for (int i = 0; i < 3; i++) {
            FakeTransport transport = factory.last();
            transport.serverFail();
            nextTransport();
        }

        assertEquals(1, sink.giveUps.size());
        assertEquals(3, factory.opened.size());
    }

    @Test
    public void aRefusedUserJoinCountsAsAFailure() {
        client.connect();
        for (int i = 0; i < 3; i++) {
            FakeTransport transport = factory.last();
            transport.serverOpen();
            transport.replyError(transport.sentFrame("phx_join", "user:me"));
            nextTransport();
        }

        assertEquals(1, sink.giveUps.size());
        assertEquals(0, sink.joined);
    }

    @Test
    public void neverFallsBackOnceTheFirstJoinSucceeded() {
        FakeTransport transport = connectAndJoinUser();
        api.failSocketToken = true;

        int before = api.socketTokenRequests;
        transport.serverClose();
        scheduler.advance(PhoenixBackoff.CAP_MS * 20);

        assertTrue(sink.giveUps.isEmpty());
        assertTrue("keeps retrying with backoff", api.socketTokenRequests >= before + 5);
        assertTrue(scheduler.pendingTimers() > 0);
    }

    @Test
    public void aJoinThatIsDroppedRightAwayDoesNotResetTheBackoff() {
        // join ok, then the server drops the socket at once, again and again: the delay before
        // each new attempt must keep growing instead of staying at ~1 s
        client.connect();
        long previousWait = 0;
        for (int round = 0; round < 5; round++) {
            FakeTransport transport = factory.last();
            transport.serverOpen();
            transport.replyOk(transport.sentFrame("phx_join", "user:me"));
            transport.serverClose();
            int opened = factory.opened.size();
            long wait = 0;
            while (factory.opened.size() == opened) {
                scheduler.advance(100);
                wait += 100;
                assertTrue(wait <= PhoenixBackoff.CAP_MS + 100);
            }
            if (round >= 1) {
                assertTrue("round " + round + ": " + wait + " after " + previousWait, wait >= previousWait - 100);
            }
            previousWait = wait;
        }
        assertTrue("backoff grew to " + previousWait, previousWait >= 8000);
    }

    @Test
    public void aConnectionThatStayedUpResetsTheBackoff() {
        // grow the backoff with a few failures first
        client.connect();
        for (int i = 0; i < 2; i++) {
            factory.last().serverFail();
            nextTransport();
        }
        FakeTransport transport = factory.last();
        transport.serverOpen();
        transport.replyOk(transport.sentFrame("phx_join", "user:me"));
        // stay joined past the stable window, answering heartbeats
        long stayed = 0;
        while (stayed <= PhoenixRealtimeClient.STABLE_CONNECTION_MS) {
            scheduler.advance(PhoenixSocket.HEARTBEAT_MS);
            stayed += PhoenixSocket.HEARTBEAT_MS;
            PhoenixFrame heartbeat = transport.sentFrame("heartbeat", "phoenix");
            transport.serverSend("[null,\"" + heartbeat.ref + "\",\"phoenix\",\"phx_reply\",{\"status\":\"ok\",\"response\":{}}]");
        }
        int opened = factory.opened.size();
        transport.serverClose();

        scheduler.advance(PhoenixBackoff.BASE_MS);

        assertEquals("first attempt after a stable connection waits at most BASE_MS", opened + 1, factory.opened.size());
    }

    @Test
    public void aSuccessfulJoinEndsTheGiveUpAccounting() {
        client.connect();
        factory.last().serverFail();
        nextTransport();
        factory.last().serverFail();
        nextTransport();

        FakeTransport transport = factory.last();
        transport.serverOpen();
        transport.replyOk(transport.sentFrame("phx_join", "user:me"));
        transport.serverClose();
        // the third failure in a row would give up if the join had not counted
        nextTransport();
        factory.last().serverFail();
        nextTransport();
        factory.last().serverFail();
        nextTransport();

        assertTrue(sink.giveUps.isEmpty());
    }

    @Test
    public void leavingARoomDropsItsThrottledTyping() {
        FakeTransport transport = connectAndJoinUser();
        joinRoom(transport, 42);
        for (int i = 0; i < 3; i++) {
            client.publishTyping(42, true);
        }
        client.publishTyping(42, false); // throttled, pending

        client.leaveRoom(42);
        scheduler.advance(2000);

        assertEquals(3, countSent(transport, "typing"));
    }

    // ------------------------------------------------------------------ disconnect

    @Test
    public void disconnectClosesTheSocketStopsReconnectingAndKeepsWantedRooms() {
        FakeTransport transport = connectAndJoinUser();
        joinRoom(transport, 42);

        client.disconnect();
        scheduler.advance(PhoenixBackoff.CAP_MS * 5);

        assertTrue(transport.closed);
        assertFalse(client.isConnected());
        assertEquals(1, factory.opened.size());
        assertTrue(client.wantedRooms().contains(42L));
    }

    @Test
    public void clearRoomsForgetsEveryWantedRoom() {
        FakeTransport transport = connectAndJoinUser();
        joinRoom(transport, 42);

        client.clearRooms();

        assertTrue(client.wantedRooms().isEmpty());
        assertNotNull(transport.sentFrame("phx_leave", "room:42"));
    }

    @Test
    public void connectAfterDisconnectStartsAFreshSessionWithItsOwnFailureCount() {
        api.failSocketToken = true;
        client.connect();
        scheduler.advance(PhoenixBackoff.CAP_MS * 5);
        assertEquals(1, sink.giveUps.size());

        api.failSocketToken = false;
        client.disconnect();
        client.connect();

        assertEquals(1, factory.opened.size());
    }
}
