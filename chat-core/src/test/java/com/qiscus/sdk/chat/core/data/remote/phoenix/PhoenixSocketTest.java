package com.qiscus.sdk.chat.core.data.remote.phoenix;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.qiscus.sdk.chat.core.data.remote.phoenix.PhoenixTestSupport.FakeFactory;
import com.qiscus.sdk.chat.core.data.remote.phoenix.PhoenixTestSupport.FakeScheduler;
import com.qiscus.sdk.chat.core.data.remote.phoenix.PhoenixTestSupport.FakeTransport;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public class PhoenixSocketTest {
    private FakeScheduler scheduler;
    private FakeFactory factory;
    private PhoenixSocket socket;
    private int tokens;
    private boolean tokenFails;
    private final List<String> listenerLog = new ArrayList<>();
    private final List<String> channelLog = new ArrayList<>();

    private final PhoenixSocket.ChannelHandler handler = new PhoenixSocket.ChannelHandler() {
        @Override
        public void onJoinReply(String status, JsonObject response) {
            channelLog.add("join:" + status);
        }

        @Override
        public void onEvent(String event, JsonElement payload) {
            channelLog.add("event:" + event);
        }

        @Override
        public void onChannelClosed(boolean error) {
            channelLog.add("closed:" + error);
        }
    };

    @Before
    public void setUp() {
        scheduler = new FakeScheduler();
        factory = new FakeFactory();
        socket = new PhoenixSocket("wss://rt.example.com", () -> {
            if (tokenFails) {
                throw new java.io.IOException("down");
            }
            return "tok" + (++tokens);
        }, factory, scheduler, new Random(3), new PhoenixSocket.Listener() {
            @Override
            public void onSocketOpen() {
                listenerLog.add("open");
            }

            @Override
            public void onSocketDown(boolean wasOpen, String reason) {
                listenerLog.add("down:" + wasOpen);
            }

            @Override
            public void onTokenFailure(Throwable t) {
                listenerLog.add("token-failure");
            }
        });
    }

    /** Advances time until the next reconnect opened a transport (or the backoff cap passed). */
    private void nextTransport() {
        int before = factory.opened.size();
        for (long waited = 0; waited <= PhoenixBackoff.CAP_MS && factory.opened.size() == before; waited += 50) {
            scheduler.advance(50);
        }
    }

    private FakeTransport openSocket() {
        socket.connect();
        FakeTransport transport = factory.last();
        transport.serverOpen();
        return transport;
    }

    // ------------------------------------------------------------------ url

    @Test
    public void buildUrlAddsDefaultPathTokenAndVsn() {
        assertEquals("wss://h.example.com/socket/websocket?token=abc&vsn=2.0.0",
                PhoenixSocket.buildUrl("wss://h.example.com", "abc"));
        assertEquals("wss://h.example.com/socket/websocket?token=abc&vsn=2.0.0",
                PhoenixSocket.buildUrl("wss://h.example.com/", "abc"));
    }

    @Test
    public void buildUrlKeepsAnExplicitPathAndExistingQuery() {
        assertEquals("wss://h.example.com/socket/websocket?token=abc&vsn=2.0.0",
                PhoenixSocket.buildUrl("wss://h.example.com/socket/websocket", "abc"));
        assertEquals("wss://h.example.com/rt/ws?app=1&token=abc&vsn=2.0.0",
                PhoenixSocket.buildUrl("wss://h.example.com/rt/ws?app=1", "abc"));
    }

    @Test
    public void buildUrlCompletesAPhoenixJsStyleSocketPath() {
        assertEquals("wss://h.example.com/socket/websocket?token=abc&vsn=2.0.0",
                PhoenixSocket.buildUrl("wss://h.example.com/socket", "abc"));
        assertEquals("wss://h.example.com/socket/websocket?token=abc&vsn=2.0.0",
                PhoenixSocket.buildUrl("wss://h.example.com/socket/", "abc"));
    }

    @Test
    public void buildUrlEncodesTheToken() {
        assertEquals("wss://h.example.com/socket/websocket?token=a%2Bb%3D%3D%26c&vsn=2.0.0",
                PhoenixSocket.buildUrl("wss://h.example.com", "a+b==&c"));
    }

    // ------------------------------------------------------------------ lifecycle

    @Test
    public void connectFetchesATokenOpensTheTransportAndReportsOpen() {
        socket.connect();

        assertEquals(1, factory.opened.size());
        assertTrue(factory.last().url.contains("token=tok1"));
        assertFalse(socket.isOpen());

        factory.last().serverOpen();

        assertTrue(socket.isOpen());
        assertEquals("open", listenerLog.get(0));
    }

    @Test
    public void everyAttemptUsesAFreshToken() {
        FakeTransport first = openSocket();
        first.serverClose();
        nextTransport();
        factory.last().serverOpen();
        factory.last().serverClose();
        nextTransport();

        assertEquals(3, factory.opened.size());
        assertEquals(3, tokens);
        assertTrue(factory.opened.get(0).url.contains("token=tok1"));
        assertTrue(factory.opened.get(1).url.contains("token=tok2"));
        assertTrue(factory.opened.get(2).url.contains("token=tok3"));
    }

    @Test
    public void aTokenFailureIsReportedAndRetriedWithBackoff() {
        tokenFails = true;
        socket.connect();

        assertEquals("token-failure", listenerLog.get(0));
        assertEquals(0, factory.opened.size());

        tokenFails = false;
        scheduler.advance(PhoenixBackoff.BASE_MS);

        assertEquals(1, factory.opened.size());
    }

    @Test
    public void reconnectDelaysGrowWhileFailuresContinue() {
        tokenFails = true;
        socket.connect();
        int reports = listenerLog.size();
        long waited = 0;
        long previousGap = 0;
        for (int round = 0; round < 6; round++) {
            long step = 0;
            while (listenerLog.size() == reports) {
                scheduler.advance(100);
                step += 100;
                assertTrue("gave up waiting", step < 120_000);
            }
            reports = listenerLog.size();
            waited += step;
            if (round >= 1 && round <= 4) {
                assertTrue("gap " + step + " vs " + previousGap, step >= previousGap - 100);
            }
            previousGap = step;
        }
        assertTrue(waited > 10_000);
    }

    @Test
    public void anOpenThatThrowsCountsAsAFailedAttemptAndIsRetried() {
        PhoenixSocket throwing = new PhoenixSocket("wss://rt.example.com", () -> "tok",
                (url, listener) -> {
                    throw new IllegalArgumentException("bad url");
                }, scheduler, new Random(3), new PhoenixSocket.Listener() {
            @Override
            public void onSocketOpen() {
                listenerLog.add("open");
            }

            @Override
            public void onSocketDown(boolean wasOpen, String reason) {
                listenerLog.add("down:" + wasOpen);
            }

            @Override
            public void onTokenFailure(Throwable t) {
                listenerLog.add("token-failure");
            }
        });

        throwing.connect();
        assertEquals("down:false", listenerLog.get(0));

        scheduler.advance(PhoenixBackoff.BASE_MS);
        assertEquals("retried instead of getting stuck", 2, listenerLog.size());
    }

    @Test
    public void aListenerThatThrowsDoesNotStopTheReconnects() {
        PhoenixSocket fragile = new PhoenixSocket("wss://rt.example.com", () -> "tok", factory, scheduler,
                new Random(3), new PhoenixSocket.Listener() {
            @Override
            public void onSocketOpen() {
                throw new IllegalStateException("owner bug");
            }

            @Override
            public void onSocketDown(boolean wasOpen, String reason) {
                throw new IllegalStateException("owner bug");
            }

            @Override
            public void onTokenFailure(Throwable t) {
                throw new IllegalStateException("owner bug");
            }
        });

        fragile.connect();
        factory.last().serverOpen();
        assertTrue("open despite the throwing listener", fragile.isOpen());
        factory.last().serverClose();

        nextTransport();
        assertEquals("reconnect still scheduled", 2, factory.opened.size());
    }

    @Test
    public void aConnectThatNeverAnswersTimesOutAndRetries() {
        socket.connect();
        FakeTransport silent = factory.last();

        scheduler.advance(PhoenixSocket.CONNECT_TIMEOUT_MS);

        assertTrue(silent.closed);
        assertEquals("down:false", listenerLog.get(0));
        scheduler.advance(PhoenixBackoff.BASE_MS);
        assertEquals(2, factory.opened.size());
    }

    @Test
    public void anOpenedSocketHasNoConnectTimeout() {
        FakeTransport transport = openSocket();
        transport.serverSend("[null,\"x\",\"phoenix\",\"phx_reply\",{}]");

        scheduler.advance(PhoenixSocket.CONNECT_TIMEOUT_MS + 1);

        assertTrue(socket.isOpen());
        assertFalse(transport.closed);
    }

    @Test
    public void disconnectStopsEverythingWithoutCallbacks() {
        FakeTransport transport = openSocket();
        listenerLog.clear();

        socket.disconnect();
        scheduler.advance(PhoenixBackoff.CAP_MS * 3);

        assertTrue(transport.closed);
        assertFalse(socket.isOpen());
        assertTrue(listenerLog.isEmpty());
        assertEquals(1, factory.opened.size());
    }

    @Test
    public void connectIsIdempotent() {
        socket.connect();
        socket.connect();
        factory.last().serverOpen();
        socket.connect();

        assertEquals(1, factory.opened.size());
    }

    @Test
    public void eventsOfAClosedTransportAreIgnored() {
        FakeTransport first = openSocket();
        first.serverClose();
        listenerLog.clear();

        first.serverClose();
        first.serverFail();

        assertTrue(listenerLog.isEmpty());
    }

    // ------------------------------------------------------------------ heartbeat

    @Test
    public void sendsAPhoenixHeartbeatEveryThirtySecondsWithoutJoinRef() {
        FakeTransport transport = openSocket();

        scheduler.advance(PhoenixSocket.HEARTBEAT_MS);

        PhoenixFrame heartbeat = transport.lastSent();
        assertEquals("phoenix", heartbeat.topic);
        assertEquals("heartbeat", heartbeat.event);
        assertNull(heartbeat.joinRef);
        assertNotNull(heartbeat.ref);

        transport.serverSend("[null,\"" + heartbeat.ref + "\",\"phoenix\",\"phx_reply\",{\"status\":\"ok\",\"response\":{}}]");
        scheduler.advance(PhoenixSocket.HEARTBEAT_MS);

        assertEquals(2, transport.sent.size());
        assertTrue(socket.isOpen());
    }

    @Test
    public void aMissingHeartbeatReplyDropsTheConnectionAndReconnects() {
        FakeTransport transport = openSocket();

        scheduler.advance(PhoenixSocket.HEARTBEAT_MS);   // heartbeat sent, never answered
        scheduler.advance(PhoenixSocket.HEARTBEAT_MS);   // next tick finds it unanswered

        assertTrue(transport.closed);
        assertEquals("down:true", listenerLog.get(listenerLog.size() - 1));
        nextTransport();
        assertEquals(2, factory.opened.size());
    }

    // ------------------------------------------------------------------ channels

    @Test
    public void joinUsesTheSameRefAsJoinRefAndRefsIncrease() {
        FakeTransport transport = openSocket();

        socket.join("user:me", new JsonObject(), handler);
        socket.join("room:1", new JsonObject(), handler);

        PhoenixFrame first = transport.sentFrame("phx_join", "user:me");
        PhoenixFrame second = transport.sentFrame("phx_join", "room:1");
        assertEquals(first.ref, first.joinRef);
        assertEquals(second.ref, second.joinRef);
        assertTrue(Long.parseLong(second.ref) > Long.parseLong(first.ref));
    }

    @Test
    public void joinReplyIsDeliveredToTheChannel() {
        FakeTransport transport = openSocket();
        socket.join("user:me", new JsonObject(), handler);

        transport.replyOk(transport.sentFrame("phx_join", "user:me"));

        assertEquals("join:ok", channelLog.get(0));
    }

    @Test
    public void aJoinWithoutReplyTimesOut() {
        openSocket();
        socket.join("user:me", new JsonObject(), handler);

        scheduler.advance(PhoenixSocket.JOIN_TIMEOUT_MS + 1);

        assertEquals("join:timeout", channelLog.get(0));
    }

    @Test
    public void aReplyCancelsTheJoinTimeout() {
        FakeTransport transport = openSocket();
        socket.join("user:me", new JsonObject(), handler);
        transport.replyOk(transport.sentFrame("phx_join", "user:me"));

        scheduler.advance(PhoenixSocket.JOIN_TIMEOUT_MS * 2);

        assertEquals(1, channelLog.size());
    }

    @Test
    public void pushedEventsReachTheChannelAndStaleJoinRefsAreIgnored() {
        FakeTransport transport = openSocket();
        socket.join("room:1", new JsonObject(), handler);
        PhoenixFrame join = transport.sentFrame("phx_join", "room:1");
        transport.replyOk(join);
        channelLog.clear();

        transport.serverSend("[\"" + join.joinRef + "\",null,\"room:1\",\"typing\",{}]");
        transport.serverSend("[null,null,\"room:1\",\"typing\",{}]");
        transport.serverSend("[\"999\",null,\"room:1\",\"typing\",{}]");
        transport.serverSend("[null,null,\"room:2\",\"typing\",{}]");

        assertEquals(2, channelLog.size());
        assertEquals("event:typing", channelLog.get(0));
    }

    @Test
    public void phxCloseAndPhxErrorAreReportedWithTheirKind() {
        FakeTransport transport = openSocket();
        socket.join("room:1", new JsonObject(), handler);
        socket.join("room:2", new JsonObject(), handler);
        channelLog.clear();

        transport.serverSend("[null,null,\"room:1\",\"phx_close\",{}]");
        transport.serverSend("[null,null,\"room:2\",\"phx_error\",{}]");

        assertEquals("closed:false", channelLog.get(0));
        assertEquals("closed:true", channelLog.get(1));
    }

    @Test
    public void pushOnlyGoesOutOnAJoinedChannel() {
        FakeTransport transport = openSocket();
        socket.join("room:1", new JsonObject(), handler);

        JsonObject payload = new JsonObject();
        payload.addProperty("status", 1);
        socket.push("room:1", "typing", payload);
        assertNull("not joined yet", transport.sentFrame("typing", "room:1"));

        transport.replyOk(transport.sentFrame("phx_join", "room:1"));
        socket.push("room:1", "typing", payload);
        PhoenixFrame sent = transport.sentFrame("typing", "room:1");
        assertNotNull(sent);
        assertEquals(transport.sentFrame("phx_join", "room:1").joinRef, sent.joinRef);
    }

    @Test
    public void leaveSendsPhxLeaveWithTheJoinRefAndForgetsTheChannel() {
        FakeTransport transport = openSocket();
        socket.join("room:1", new JsonObject(), handler);
        PhoenixFrame join = transport.sentFrame("phx_join", "room:1");
        transport.replyOk(join);

        socket.leave("room:1");

        PhoenixFrame leave = transport.sentFrame("phx_leave", "room:1");
        assertEquals(join.joinRef, leave.joinRef);
        channelLog.clear();
        transport.serverSend("[null,null,\"room:1\",\"typing\",{}]");
        assertTrue(channelLog.isEmpty());
    }

    @Test
    public void channelsAreDroppedWhenTheSocketGoesDown() {
        FakeTransport transport = openSocket();
        socket.join("room:1", new JsonObject(), handler);
        transport.replyOk(transport.sentFrame("phx_join", "room:1"));

        transport.serverClose();
        nextTransport();
        FakeTransport second = factory.last();
        second.serverOpen();

        JsonObject payload = new JsonObject();
        socket.push("room:1", "typing", payload);
        assertNull("owner must rejoin after a reconnect", second.sentFrame("typing", "room:1"));
    }
}
