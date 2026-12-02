package com.qiscus.sdk.chat.core.data.remote.phoenix;

import java.net.URI;
import java.util.Locale;

/**
 * Per app realtime transport selected from the /config {@code realtime_transport} value.
 * MQTT is the default and the fallback for anything unknown.
 */
public enum RealtimeTransportMode {
    MQTT, BOTH, PHOENIX;

    /**
     * @return the mode for the config value; {@link #MQTT} for null, blank or unknown values
     */
    /**
     * @return true for exactly mqtt, both or phoenix (case and whitespace insensitive). sdk-api
     * answers "unknown" while its route table is not loaded.
     */
    public static boolean isKnown(String value) {
        if (value == null) {
            return false;
        }
        String v = value.trim().toLowerCase(Locale.ROOT);
        return "mqtt".equals(v) || "both".equals(v) || "phoenix".equals(v);
    }

    /**
     * "both" after a fallback to MQTT: delay before Phoenix is tried again, growing 5, 10, 20, 40
     * minutes, then every 60 minutes, so devices on networks that block websockets do not keep
     * paying a /config + socket tokens + /sync every few minutes.
     */
    public static long fallbackRetryDelayMs(int retriesSoFar) {
        long base = 5 * 60 * 1000L;
        long cap = 60 * 60 * 1000L;
        int shift = Math.max(0, Math.min(retriesSoFar, 10));
        return Math.min(cap, base << shift);
    }

    public static RealtimeTransportMode fromConfig(String value) {
        if (value == null) {
            return MQTT;
        }
        switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "both":
                return BOTH;
            case "phoenix":
                return PHOENIX;
            default:
                return MQTT;
        }
    }

    /**
     * Only wss:// URLs with a host are accepted: socket tokens must never travel in clear text.
     */
    public static boolean isValidRealtimeUrl(String url) {
        if (url == null) {
            return false;
        }
        String trimmed = url.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        try {
            URI uri = new URI(trimmed);
            return "wss".equalsIgnoreCase(uri.getScheme())
                    && uri.getHost() != null && !uri.getHost().isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Effective transport after the safety rules: PHOENIX/BOTH degrade to MQTT when the
     * realtime url is empty/invalid or Phoenix already failed for this session.
     */
    public static RealtimeTransportMode effective(RealtimeTransportMode configured, String realtimeUrl,
                                                  boolean phoenixFailed) {
        if (configured == null || configured == MQTT) {
            return MQTT;
        }
        if (configured == PHOENIX) {
            // no broker for a "phoenix" app (sdk-api disables it): never MQTT. An invalid url
            // means no realtime at all, which realtimeEnabled() decides.
            return isValidRealtimeUrl(realtimeUrl) ? PHOENIX : MQTT;
        }
        if (phoenixFailed || !isValidRealtimeUrl(realtimeUrl)) {
            return MQTT;
        }
        return configured;
    }

    /**
     * Realtime on/off for this SDK. sdk-api answers enable_realtime=false for an app on "phoenix"
     * (with broker_url "realtime-disabled.invalid") so that SDKs WITHOUT Phoenix poll /sync; an
     * SDK that speaks Phoenix keeps realtime on as long as the gateway url is usable. In "mqtt"
     * and "both" the server's value is the app setting and is kept as is; "unknown" (server route
     * table not loaded) parses as MQTT and keeps the server's value (false: poll).
     */
    public static boolean realtimeEnabled(boolean serverEnableRealtime, RealtimeTransportMode configured,
                                          String realtimeUrl) {
        if (configured == PHOENIX) {
            return isValidRealtimeUrl(realtimeUrl);
        }
        return serverEnableRealtime;
    }

    public boolean receivesOnPhoenix() {
        return this == PHOENIX || this == BOTH;
    }

    public boolean usesMqtt() {
        return this == MQTT || this == BOTH;
    }

    /** Presence, custom events and online status stay on MQTT only. */
    public boolean supportsPresenceAndCustomEvents() {
        return usesMqtt();
    }

    public boolean publishesTypingOnPhoenix() {
        return receivesOnPhoenix();
    }

    public boolean publishesTypingOnMqtt() {
        return usesMqtt();
    }
}
