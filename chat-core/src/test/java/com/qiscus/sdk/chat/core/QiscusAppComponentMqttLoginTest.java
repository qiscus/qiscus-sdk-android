package com.qiscus.sdk.chat.core;

import com.qiscus.sdk.chat.core.data.model.QiscusMQTT;

import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Which MQTT login the SDK may forget (Halodoc per-user login, mqtt_config realtime_id). */
public class QiscusAppComponentMqttLoginTest {

    private QiscusAppComponent component;

    @Before
    public void setUp() {
        component = QiscusAppComponent.create();
    }

    @Test
    public void perUserLoginIsForgottenWhenTheTokenChanges() {
        component.setMqttConfigLogin("user-a", "secret-a", "rt-a");

        assertTrue(component.clearMqttConfigLogin(true));
        QiscusMQTT login = component.getMqttLogin();
        assertEquals("", login.getUsernameMQTT());
        assertEquals("", login.getPasswordMQTT());
        assertEquals("", login.getRealtimeId());
    }

    @Test
    public void sharedLoginFromMqttConfigIsKeptOnTokenChangeButForgottenWhenRefused() {
        component.setMqttConfigLogin("shared", "shared-secret", "");

        assertFalse(component.clearMqttConfigLogin(true));
        assertEquals("shared", component.getMqttLogin().getUsernameMQTT());

        assertTrue(component.clearMqttConfigLogin(false));
        assertEquals("", component.getMqttLogin().getUsernameMQTT());
    }

    @Test
    public void loginSetByTheAppIsNeverForgotten() {
        component.setMqttConfigLogin("user-a", "secret-a", "rt-a");
        component.setUsernameMQTT("app-user");
        component.setPaswwordMQTT("app-secret");
        component.setMqttLoginFromApp();

        assertFalse(component.clearMqttConfigLogin(true));
        assertFalse(component.clearMqttConfigLogin(false));
        QiscusMQTT login = component.getMqttLogin();
        assertEquals("app-user", login.getUsernameMQTT());
        assertEquals("app-secret", login.getPasswordMQTT());
        assertEquals("", login.getRealtimeId()); // token topics with the app's login
    }

    @Test
    public void nothingToForgetWhenNoLogin() {
        assertFalse(component.clearMqttConfigLogin(true));
        assertFalse(component.clearMqttConfigLogin(false));
    }
}
