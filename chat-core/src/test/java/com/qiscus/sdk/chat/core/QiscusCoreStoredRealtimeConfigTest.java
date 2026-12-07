package com.qiscus.sdk.chat.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class QiscusCoreStoredRealtimeConfigTest {

    @Test
    public void storedTransportIsUsedWhenKnown() {
        assertEquals("phoenix", QiscusCore.storedRealtimeTransport("phoenix"));
        assertEquals("both", QiscusCore.storedRealtimeTransport("both"));
        assertEquals("mqtt", QiscusCore.storedRealtimeTransport("mqtt"));
    }

    @Test
    public void nothingStoredOrGarbageMeansMqtt() {
        assertEquals("mqtt", QiscusCore.storedRealtimeTransport(null));
        assertEquals("mqtt", QiscusCore.storedRealtimeTransport("unknown"));
    }

    @Test
    public void onlyAStoredWssUrlIsUsed() {
        assertEquals("wss://rt.example.com", QiscusCore.storedRealtimeUrl("wss://rt.example.com"));
        assertEquals("", QiscusCore.storedRealtimeUrl(null));
        assertEquals("", QiscusCore.storedRealtimeUrl("ws://rt.example.com"));
    }

    @Test
    public void anUnknownTransportKeepsTheRememberedOne() {
        org.junit.Assert.assertTrue(QiscusCore.keepRememberedTransport(false, true));
        // nothing remembered (first run, or a server without realtime_transport): apply as is
        org.junit.Assert.assertFalse(QiscusCore.keepRememberedTransport(false, false));
        org.junit.Assert.assertFalse(QiscusCore.keepRememberedTransport(true, true));
    }
}
