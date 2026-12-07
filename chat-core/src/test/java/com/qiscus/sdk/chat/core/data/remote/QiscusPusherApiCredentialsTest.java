package com.qiscus.sdk.chat.core.data.remote;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.qiscus.sdk.chat.core.QiscusCore;
import com.qiscus.sdk.chat.core.data.model.QiscusMQTT;

import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttException;
import org.junit.Test;

public class QiscusPusherApiCredentialsTest {

    @Test
    public void cachesTheFetchedCredentialsNotThePreviousOnes() {
        QiscusCore core = new QiscusCore();
        // nothing cached yet: connect() fetches the credentials
        assertEquals("", core.getUserNameMQTT());
        assertEquals("", core.getPasswordMQTT());

        QiscusPusherApi.cacheMqttCredentials(core, new QiscusMQTT("user-a", "secret-a"));

        assertEquals("user-a", core.getUserNameMQTT());
        assertEquals("secret-a", core.getPasswordMQTT());
    }

    @Test
    public void cachedCredentialsBelongToTheirOwnCore() {
        QiscusCore appA = new QiscusCore();
        QiscusCore appB = new QiscusCore();

        QiscusPusherApi.cacheMqttCredentials(appA, new QiscusMQTT("user-a", "secret-a"));
        QiscusPusherApi.cacheMqttCredentials(appB, new QiscusMQTT("user-b", "secret-b"));

        assertEquals("user-a", appA.getUserNameMQTT());
        assertEquals("secret-a", appA.getPasswordMQTT());
        assertEquals("user-b", appB.getUserNameMQTT());
        assertEquals("secret-b", appB.getPasswordMQTT());
    }

    @Test
    public void missingFetchedCredentialsAreCachedAsEmpty() {
        QiscusCore core = new QiscusCore();

        QiscusPusherApi.cacheMqttCredentials(core, new QiscusMQTT(null, null));

        assertEquals("", core.getUserNameMQTT());
        assertEquals("", core.getPasswordMQTT());
    }

    @Test
    public void appliesPresentCredentials() {
        MqttConnectOptions options = new MqttConnectOptions();

        QiscusPusherApi.applyCredentials(options, "user-a", "secret-a");

        assertEquals("user-a", options.getUserName());
        assertArrayEquals("secret-a".toCharArray(), options.getPassword());
    }

    @Test
    public void leavesEmptyOrNullCredentialsUnset() {
        MqttConnectOptions empty = new MqttConnectOptions();
        QiscusPusherApi.applyCredentials(empty, "", "");
        assertNull(empty.getUserName());
        assertNull(empty.getPassword());

        MqttConnectOptions nulls = new MqttConnectOptions();
        QiscusPusherApi.applyCredentials(nulls, null, null);
        assertNull(nulls.getUserName());
        assertNull(nulls.getPassword());
    }

    @Test
    public void toStringNeverPrintsTheCredentials() {
        String text = new QiscusMQTT("user-a", "secret-a").toString();

        assertFalse(text.contains("user-a"));
        assertFalse(text.contains("secret-a"));
    }

    @Test
    public void onlyRefusedCredentialsCountAsAuthFailure() {
        assertTrue(QiscusPusherApi.isAuthFailure(new MqttException(MqttException.REASON_CODE_FAILED_AUTHENTICATION)));
        assertTrue(QiscusPusherApi.isAuthFailure(new MqttException(MqttException.REASON_CODE_NOT_AUTHORIZED)));
        assertFalse(QiscusPusherApi.isAuthFailure(new MqttException(MqttException.REASON_CODE_SERVER_CONNECT_ERROR)));
        assertFalse(QiscusPusherApi.isAuthFailure(new RuntimeException("timeout")));
        assertFalse(QiscusPusherApi.isAuthFailure(null));
    }
}
