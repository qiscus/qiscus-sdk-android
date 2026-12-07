package com.qiscus.sdk.chat.core.data.remote;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.qiscus.sdk.chat.core.data.remote.phoenix.RealtimeTransportMode;

import org.junit.Test;

public class QiscusPusherApiRealtimeRefreshTest {

    private static final long NOW = 10_000_000L;
    private static final long LONG_AGO = NOW - 6 * 60 * 1000L;
    private static final long RECENT = NOW - 60 * 1000L;

    @Test
    public void mqttAppsAreNotReloadedWhileTheirConfigIsFresh() {
        assertFalse(QiscusPusherApi.isRealtimeConfigRefreshDue(RealtimeTransportMode.MQTT, false, false, NOW, LONG_AGO));
    }

    @Test
    public void anAppWhoseLastConfigFailedIsReloadedEvenOnMqtt() {
        // a "phoenix" app whose cold start /config failed looks like "mqtt" (default)
        assertTrue(QiscusPusherApi.isRealtimeConfigRefreshDue(RealtimeTransportMode.MQTT, false, true, NOW, LONG_AGO));
        assertFalse(QiscusPusherApi.isRealtimeConfigRefreshDue(RealtimeTransportMode.MQTT, false, true, NOW, RECENT));
    }

    @Test
    public void phoenixAppsAreReloadedAtMostEveryFiveMinutesUnlessForced() {
        assertTrue(QiscusPusherApi.isRealtimeConfigRefreshDue(RealtimeTransportMode.PHOENIX, false, false, NOW, LONG_AGO));
        assertFalse(QiscusPusherApi.isRealtimeConfigRefreshDue(RealtimeTransportMode.BOTH, false, false, NOW, RECENT));
        assertTrue(QiscusPusherApi.isRealtimeConfigRefreshDue(RealtimeTransportMode.BOTH, true, false, NOW, RECENT));
        assertTrue(QiscusPusherApi.isRealtimeConfigRefreshDue(RealtimeTransportMode.MQTT, true, false, NOW, RECENT));
    }
}
