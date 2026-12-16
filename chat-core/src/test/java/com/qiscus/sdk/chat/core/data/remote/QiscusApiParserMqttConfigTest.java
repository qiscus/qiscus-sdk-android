package com.qiscus.sdk.chat.core.data.remote;

import static org.junit.Assert.assertEquals;

import com.google.gson.JsonParser;
import com.qiscus.sdk.chat.core.data.model.QiscusMQTT;

import org.junit.Test;

/**
 * mqtt_config in the three server modes (Halodoc MQTT per-user login, sdk-api 16 Dec 2026):
 * "old" sends the shared login only, "both" adds realtime_id, "new" sends realtime_id and the
 * user's own login.
 */
public class QiscusApiParserMqttConfigTest {

    private static QiscusMQTT read(String resultsJson) {
        return QiscusApiParser.readMQTT(JsonParser.parseString("{\"results\":" + resultsJson + "}"));
    }

    @Test
    public void oldModeHasNoRealtimeId() {
        QiscusMQTT mqtt = read("{\"url\":\"ssl://mqtt.example.com:1885\",\"username\":\"shared\",\"password\":\"p1\"}");

        assertEquals("shared", mqtt.getUsernameMQTT());
        assertEquals("p1", mqtt.getPasswordMQTT());
        assertEquals("", mqtt.getRealtimeId());
    }

    @Test
    public void bothAndNewModesCarryRealtimeId() {
        QiscusMQTT both = read("{\"url\":\"ssl://mqtt.example.com:1885\",\"username\":\"shared\",\"password\":\"p1\"," +
                "\"realtime_id\":\"0b6f1c2e-7d4a-4c1e-9a55-2f0e8d1b3c77\"}");
        assertEquals("shared", both.getUsernameMQTT());
        assertEquals("0b6f1c2e-7d4a-4c1e-9a55-2f0e8d1b3c77", both.getRealtimeId());

        QiscusMQTT fresh = read("{\"url\":\"ssl://mqtt.example.com:1885\",\"realtime_id\":\"rt-42\"," +
                "\"username\":\"user-login\",\"password\":\"user-secret\"}");
        assertEquals("user-login", fresh.getUsernameMQTT());
        assertEquals("user-secret", fresh.getPasswordMQTT());
        assertEquals("rt-42", fresh.getRealtimeId());
    }

    @Test
    public void nullOrWrongTypedRealtimeIdIsIgnored() {
        assertEquals("", read("{\"username\":\"u\",\"password\":\"p\",\"realtime_id\":null}").getRealtimeId());
        assertEquals("", read("{\"username\":\"u\",\"password\":\"p\",\"realtime_id\":{\"a\":1}}").getRealtimeId());
        assertEquals("", read("{\"username\":\"u\",\"password\":\"p\",\"realtime_id\":\"  \"}").getRealtimeId());
    }

    @Test
    public void noResultsMeansNoLogin() {
        QiscusMQTT mqtt = QiscusApiParser.readMQTT(JsonParser.parseString("{}"));

        assertEquals("", mqtt.getUsernameMQTT());
        assertEquals("", mqtt.getRealtimeId());
    }

    @Test
    public void toStringNeverPrintsThePassword() {
        String text = read("{\"username\":\"u\",\"password\":\"user-secret\",\"realtime_id\":\"rt-1\"}").toString();

        assertEquals(-1, text.indexOf("user-secret"));
    }
}
