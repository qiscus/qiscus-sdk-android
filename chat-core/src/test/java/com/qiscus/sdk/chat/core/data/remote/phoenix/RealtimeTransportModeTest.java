package com.qiscus.sdk.chat.core.data.remote.phoenix;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Random;

public class RealtimeTransportModeTest {
    private static final String URL = "wss://realtime.example.com/socket/websocket";

    @Test
    public void unknownMissingOrBlankValuesMeanMqtt() {
        assertEquals(RealtimeTransportMode.MQTT, RealtimeTransportMode.fromConfig(null));
        assertEquals(RealtimeTransportMode.MQTT, RealtimeTransportMode.fromConfig(""));
        assertEquals(RealtimeTransportMode.MQTT, RealtimeTransportMode.fromConfig("   "));
        assertEquals(RealtimeTransportMode.MQTT, RealtimeTransportMode.fromConfig("poll"));
        assertEquals(RealtimeTransportMode.MQTT, RealtimeTransportMode.fromConfig("websocket"));
        assertEquals(RealtimeTransportMode.MQTT, RealtimeTransportMode.fromConfig("mqtt"));
    }

    @Test
    public void knownValuesAreCaseAndWhitespaceInsensitive() {
        assertEquals(RealtimeTransportMode.BOTH, RealtimeTransportMode.fromConfig("both"));
        assertEquals(RealtimeTransportMode.BOTH, RealtimeTransportMode.fromConfig(" BOTH "));
        assertEquals(RealtimeTransportMode.PHOENIX, RealtimeTransportMode.fromConfig("phoenix"));
        assertEquals(RealtimeTransportMode.PHOENIX, RealtimeTransportMode.fromConfig("Phoenix"));
    }

    @Test
    public void onlyWssUrlsWithAHostAreValid() {
        assertTrue(RealtimeTransportMode.isValidRealtimeUrl(URL));
        assertTrue(RealtimeTransportMode.isValidRealtimeUrl("wss://realtime.example.com"));
        assertTrue(RealtimeTransportMode.isValidRealtimeUrl(" WSS://realtime.example.com:4443 "));
        assertFalse(RealtimeTransportMode.isValidRealtimeUrl(null));
        assertFalse(RealtimeTransportMode.isValidRealtimeUrl(""));
        assertFalse(RealtimeTransportMode.isValidRealtimeUrl("ws://realtime.example.com"));
        assertFalse(RealtimeTransportMode.isValidRealtimeUrl("https://realtime.example.com"));
        assertFalse(RealtimeTransportMode.isValidRealtimeUrl("realtime.example.com"));
        assertFalse(RealtimeTransportMode.isValidRealtimeUrl("wss://"));
        assertFalse(RealtimeTransportMode.isValidRealtimeUrl("wss:///socket"));
        assertFalse(RealtimeTransportMode.isValidRealtimeUrl("wss://bad host/ x"));
    }

    @Test
    public void mqttConfigStaysMqttWhatEverTheUrl() {
        assertEquals(RealtimeTransportMode.MQTT,
                RealtimeTransportMode.effective(RealtimeTransportMode.MQTT, URL, false));
        assertEquals(RealtimeTransportMode.MQTT,
                RealtimeTransportMode.effective(null, URL, false));
    }

    @Test
    public void phoenixAndBothAreHonoredWithAValidUrl() {
        assertEquals(RealtimeTransportMode.PHOENIX,
                RealtimeTransportMode.effective(RealtimeTransportMode.PHOENIX, URL, false));
        assertEquals(RealtimeTransportMode.BOTH,
                RealtimeTransportMode.effective(RealtimeTransportMode.BOTH, URL, false));
    }

    @Test
    public void fallsBackToMqttWhenUrlIsEmptyOrInvalid() {
        for (RealtimeTransportMode configured : new RealtimeTransportMode[]{
                RealtimeTransportMode.PHOENIX, RealtimeTransportMode.BOTH}) {
            assertEquals(RealtimeTransportMode.MQTT, RealtimeTransportMode.effective(configured, "", false));
            assertEquals(RealtimeTransportMode.MQTT, RealtimeTransportMode.effective(configured, null, false));
            assertEquals(RealtimeTransportMode.MQTT,
                    RealtimeTransportMode.effective(configured, "ws://insecure.example.com", false));
        }
    }

    @Test
    public void onlyBothFallsBackToMqttAfterPhoenixFailed() {
        assertEquals(RealtimeTransportMode.MQTT,
                RealtimeTransportMode.effective(RealtimeTransportMode.BOTH, URL, true));
        // "phoenix" has no broker (sdk-api disables it): a failure never turns it into MQTT
        assertEquals(RealtimeTransportMode.PHOENIX,
                RealtimeTransportMode.effective(RealtimeTransportMode.PHOENIX, URL, true));
    }

    @Test
    public void phoenixAppsStayRealtimeAlthoughTheServerSaysEnableRealtimeFalse() {
        // sdk-api realtime.go: an app on "phoenix" gets enable_realtime=false so old SDKs poll
        assertTrue(RealtimeTransportMode.realtimeEnabled(false, RealtimeTransportMode.PHOENIX, URL));
        assertTrue(RealtimeTransportMode.realtimeEnabled(true, RealtimeTransportMode.PHOENIX, URL));
    }

    @Test
    public void phoenixWithoutAUsableUrlMeansPollingNotMqtt() {
        assertFalse(RealtimeTransportMode.realtimeEnabled(false, RealtimeTransportMode.PHOENIX, ""));
        assertFalse(RealtimeTransportMode.realtimeEnabled(true, RealtimeTransportMode.PHOENIX, "ws://x.example.com"));
    }

    @Test
    public void mqttAndBothKeepTheServerValue() {
        assertTrue(RealtimeTransportMode.realtimeEnabled(true, RealtimeTransportMode.MQTT, ""));
        assertFalse(RealtimeTransportMode.realtimeEnabled(false, RealtimeTransportMode.MQTT, URL));
        assertTrue(RealtimeTransportMode.realtimeEnabled(true, RealtimeTransportMode.BOTH, URL));
        assertFalse("an app setting, not the phoenix override",
                RealtimeTransportMode.realtimeEnabled(false, RealtimeTransportMode.BOTH, URL));
        // "unknown" (route table not loaded) parses as MQTT and the server sends false: poll
        assertFalse(RealtimeTransportMode.realtimeEnabled(false, RealtimeTransportMode.fromConfig("unknown"), ""));
    }

    @Test
    public void onlyTheThreeTransportsAreKnown() {
        assertTrue(RealtimeTransportMode.isKnown("mqtt"));
        assertTrue(RealtimeTransportMode.isKnown(" Both "));
        assertTrue(RealtimeTransportMode.isKnown("phoenix"));
        // sdk-api answers "unknown" while a pod's route table is not loaded (realtime.go:131)
        assertFalse(RealtimeTransportMode.isKnown("unknown"));
        assertFalse(RealtimeTransportMode.isKnown(""));
        assertFalse(RealtimeTransportMode.isKnown(null));
    }

    @Test
    public void fallbackRetriesBackOffFromFiveMinutesToAnHour() {
        long minute = 60 * 1000L;
        assertEquals(5 * minute, RealtimeTransportMode.fallbackRetryDelayMs(0));
        assertEquals(10 * minute, RealtimeTransportMode.fallbackRetryDelayMs(1));
        assertEquals(20 * minute, RealtimeTransportMode.fallbackRetryDelayMs(2));
        assertEquals(40 * minute, RealtimeTransportMode.fallbackRetryDelayMs(3));
        assertEquals(60 * minute, RealtimeTransportMode.fallbackRetryDelayMs(4));
        assertEquals(60 * minute, RealtimeTransportMode.fallbackRetryDelayMs(50));
    }

    @Test
    public void mqttModeKeepsEverythingOnMqtt() {
        RealtimeTransportMode mode = RealtimeTransportMode.MQTT;
        assertFalse(mode.receivesOnPhoenix());
        assertTrue(mode.usesMqtt());
        assertTrue(mode.supportsPresenceAndCustomEvents());
        assertFalse(mode.publishesTypingOnPhoenix());
        assertTrue(mode.publishesTypingOnMqtt());
    }

    @Test
    public void phoenixModeReceivesAndTypesOnPhoenixOnly() {
        RealtimeTransportMode mode = RealtimeTransportMode.PHOENIX;
        assertTrue(mode.receivesOnPhoenix());
        assertFalse(mode.usesMqtt());
        assertFalse(mode.supportsPresenceAndCustomEvents());
        assertTrue(mode.publishesTypingOnPhoenix());
        assertFalse(mode.publishesTypingOnMqtt());
    }

    @Test
    public void bothModeReceivesOnPhoenixAndTypesOnBothKeepingMqttPresence() {
        RealtimeTransportMode mode = RealtimeTransportMode.BOTH;
        assertTrue(mode.receivesOnPhoenix());
        assertTrue(mode.usesMqtt());
        assertTrue(mode.supportsPresenceAndCustomEvents());
        assertTrue(mode.publishesTypingOnPhoenix());
        assertTrue(mode.publishesTypingOnMqtt());
    }

    @Test
    public void backoffStaysInsideItsWindowAndCaps() {
        PhoenixBackoff backoff = new PhoenixBackoff(new Random(42));
        for (int attempt = 0; attempt < 40; attempt++) {
            long ceiling = Math.min(PhoenixBackoff.CAP_MS, PhoenixBackoff.BASE_MS << Math.min(attempt, 20));
            for (int i = 0; i < 50; i++) {
                long delay = backoff.delayMs(attempt);
                assertTrue("attempt " + attempt + " delay " + delay, delay >= ceiling / 2 && delay <= ceiling);
            }
        }
    }

    @Test
    public void backoffGrowsWithAttempts() {
        PhoenixBackoff backoff = new PhoenixBackoff(new Random(1));
        assertTrue(backoff.delayMs(0) <= PhoenixBackoff.BASE_MS);
        assertTrue(backoff.delayMs(10) >= PhoenixBackoff.CAP_MS / 2);
    }

    @Test
    public void typingThrottleAllowsABurstOfThreeThenStaysUnderOnePerSecond() {
        assertTrue("under the gateway's 1/s", TypingThrottle.REFILL_MS > 1000);
        TypingThrottle throttle = new TypingThrottle();
        long t = 5000;
        long refill = TypingThrottle.REFILL_MS;
        assertTrue(throttle.tryAcquire(t));
        assertTrue(throttle.tryAcquire(t));
        assertTrue(throttle.tryAcquire(t));
        assertFalse(throttle.tryAcquire(t));
        assertEquals(refill, throttle.msUntilToken(t));

        assertFalse(throttle.tryAcquire(t + 1000));
        assertFalse(throttle.tryAcquire(t + refill - 1));
        assertTrue(throttle.tryAcquire(t + refill));
        assertFalse(throttle.tryAcquire(t + refill));

        // never accumulates more than the burst
        assertTrue(throttle.tryAcquire(t + 60_000));
        assertTrue(throttle.tryAcquire(t + 60_000));
        assertTrue(throttle.tryAcquire(t + 60_000));
        assertFalse(throttle.tryAcquire(t + 60_000));
    }
}
