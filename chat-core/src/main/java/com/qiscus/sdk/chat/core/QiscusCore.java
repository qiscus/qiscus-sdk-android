/**
 * Copyright (c) 2016 Qiscus.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.qiscus.sdk.chat.core;

import android.app.AlarmManager;
import android.app.Application;
import android.app.job.JobScheduler;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.text.format.DateUtils;

import androidx.annotation.RequiresApi;
import androidx.annotation.Nullable;
import androidx.annotation.RestrictTo;
import androidx.lifecycle.ProcessLifecycleOwner;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;

import com.google.firebase.messaging.FirebaseMessaging;
import com.google.gson.Gson;
import com.qiscus.sdk.chat.core.data.local.QiscusCacheManager;
import com.qiscus.sdk.chat.core.data.local.QiscusDataBaseHelper;
import com.qiscus.sdk.chat.core.data.local.QiscusDataStore;
import com.qiscus.sdk.chat.core.data.local.QiscusEventCache;
import com.qiscus.sdk.chat.core.data.model.QAccount;
import com.qiscus.sdk.chat.core.data.model.QMessage;
import com.qiscus.sdk.chat.core.data.model.QUser;
import com.qiscus.sdk.chat.core.data.model.QiscusAppConfig;
import com.qiscus.sdk.chat.core.data.model.QiscusCoreChatConfig;
import com.qiscus.sdk.chat.core.data.model.QiscusRefreshToken;
import com.qiscus.sdk.chat.core.data.remote.QiscusApi;
import com.qiscus.sdk.chat.core.data.remote.phoenix.RealtimeTransportMode;
import com.qiscus.sdk.chat.core.data.remote.QiscusClearCommentsHandler;
import com.qiscus.sdk.chat.core.data.remote.QiscusDeleteCommentHandler;
import com.qiscus.sdk.chat.core.data.remote.QiscusPusherApi;
import com.qiscus.sdk.chat.core.data.remote.QiscusResendCommentHelper;
import com.qiscus.sdk.chat.core.event.QiscusRefreshTokenEvent;
import com.qiscus.sdk.chat.core.event.QiscusSyncEvent;
import com.qiscus.sdk.chat.core.event.QiscusUserEvent;
import com.qiscus.sdk.chat.core.mediator.QiscusMediator;
import com.qiscus.sdk.chat.core.util.BuildVersionUtil;
import com.qiscus.sdk.chat.core.util.QiscusAndroidUtil;
import com.qiscus.sdk.chat.core.util.QiscusDateUtil;
import com.qiscus.sdk.chat.core.util.QiscusErrorLogger;
import com.qiscus.sdk.chat.core.util.QiscusFirebaseMessagingUtil;
import com.qiscus.sdk.chat.core.util.QiscusLogger;
import com.qiscus.utils.jupukdata.JupukData;

import org.greenrobot.eventbus.EventBus;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Date;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;

import rx.Observable;
import rx.Subscription;
import rx.android.schedulers.AndroidSchedulers;
import rx.functions.Action1;
import rx.schedulers.Schedulers;

/**
 * @author Yuana andhikayuana@gmail.com
 * @since Jul, Wed 25 2018 15.35
 **/
public class QiscusCore {

    private Application appInstance;
    private String appId;
    private String appServer;
    private String mqttBrokerUrl;
    private String baseURLLB;
    private Long userIsActive;
    private LocalDataManager localDataManager;
    private SetUserBuilder setUserBuilder;
    private long heartBeat;
    private long automaticHeartBeat;
    private QiscusDataStore dataStore;
    private QiscusCoreChatConfig chatConfig;
    private Handler appHandler;
    private ScheduledThreadPoolExecutor taskExecutor;
    private boolean enableMqttLB = true;
    private JSONObject customHeader;
    private Boolean enableEventReport = true;
    private Boolean enableRealtime = true;
    private QiscusMediator qiscusMediator;
    private long networkConnectionInterval;
    private Boolean enableSync = true;
    private Boolean enableSyncEvent = false;
    private static Boolean forceDisableRealtimeFromExactAlarm = false;
    private static Boolean syncServiceDisabled = false;

    private Boolean autoRefreshToken = true;
    private Boolean enableRefreshToken = false;
    private String usernameMQTT = "";
    private String paswordMQTT = "";
    private Subscription appConfigSubscription;
    // Phoenix realtime gateway, from /config (per app id)
    private volatile String realtimeTransport = "mqtt";
    private volatile String realtimeUrl = "";
    // true while the last /config of this setup failed: the transport in use is the remembered one
    // (or mqtt), so a later reload must still be allowed for apps that look like "mqtt"
    private volatile boolean realtimeConfigStale;
    private final RefreshTracker refreshTracker = new RefreshTracker();
    private final AtomicBoolean realtimeReloadInFlight = new AtomicBoolean();
    private volatile Runnable pendingRealtimeReload;
    private static final int RELOAD_CONFIG_MAX_ATTEMPTS = 3;
    private static final long RELOAD_CONFIG_RETRY_MS = 15000L;
    public QiscusCore() {
    }

    /**
     * The first method you need to be invoke to using qiscus sdk. Call this method from your Application
     * class. You can not using another qiscus feature if you not invoke this method first. Here sample
     * to call this method:
     * <pre>
     * {@code
     * public class SampleApps extends Application {
     *  public void onCreate() {
     *      super.onCreate();
     *      QiscusCore.init(this, "yourQiscusAppId");
     *  }
     * }
     * }
     * </pre>
     *
     * @param application Application instance
     * @param qiscusAppId Your qiscus application Id
     */
    @Deprecated
    public void init(Application application, String qiscusAppId, String localPrefKey) {
        initWithCustomServer(application, qiscusAppId, "https://api.qiscus.com/",
                "ssl://realtime-bali.qiscus.com:1885", true, "https://realtime-lb.qiscus.com", localPrefKey);
//        initWithCustomServer(application, qiscusAppId, BuildConfig.BASE_URL_SERVER,
//                BuildConfig.BASE_URL_MQTT_BROKER, true, BuildConfig.BASE_URL_MQTT_LB, localPrefKey);
    }

    /**
     * The first method you need to be invoke to using qiscus sdk. Call this method from your Application
     * class. You can not using another qiscus feature if you not invoke this method first. Here sample
     * to call this method:
     * <pre>
     * {@code
     * public class SampleApps extends Application {
     *  public void onCreate() {
     *      super.onCreate();
     *      QiscusCore.setup(this, "yourQiscusAppId");
     *  }
     * }
     * }
     * </pre>
     *
     * @param application Application instance
     * @param appID       Your qiscus application Id
     */
    public void setup(Application application, String appID, String localPrefKey) {
        initWithCustomServer(application, appID, BuildConfig.BASE_URL_SERVER,
                BuildConfig.BASE_URL_MQTT_BROKER, true, BuildConfig.BASE_URL_MQTT_LB, localPrefKey);
    }

    /**
     * The first method you need to be invoke to using qiscus sdk. Call this method from your Application
     * class. You can not using another qiscus feature if you not invoke this method first. Here sample
     * to call this method:
     * <pre>
     * {@code
     * public class SampleApps extends Application {
     *  public void onCreate() {
     *      super.onCreate();
     *      QiscusCore.initWithCustomServer(this, my-app-id, "http://myserver.com/", "ssl://mqtt.myserver.com:1885");
     *  }
     * }
     * }
     * </pre>
     *
     * @param application Application instance
     * @param appId       Your Qiscus App Id
     * @param baseUrl     Your qiscus chat engine base url
     * @param brokerUrl   Your Mqtt Broker url
     */
    @Deprecated
    public void initWithCustomServer(Application application, String appId, String baseUrl,
                                     String brokerUrl, String brokerLBUrl, String localPrefKey) {
        if (brokerLBUrl == null) {
            initWithCustomServer(application, appId, baseUrl, brokerUrl, false, brokerLBUrl, localPrefKey);
        } else {
            initWithCustomServer(application, appId, baseUrl, brokerUrl, true, brokerLBUrl, localPrefKey);
        }
    }

    /**
     * The first method you need to be invoke to using qiscus sdk. Call this method from your Application
     * class. You can not using another qiscus feature if you not invoke this method first. Here sample
     * to call this method:
     * <pre>
     * {@code
     * public class SampleApps extends Application {
     *  public void onCreate() {
     *      super.onCreate();
     *      QiscusCore.initWithCustomServer(this, my-app-id, "http://myserver.com/", "ssl://mqtt.myserver.com:1885");
     *  }
     * }
     * }
     * </pre>
     *
     * @param application Application instance
     * @param appId       Your Qiscus App Id
     * @param baseUrl     Your qiscus chat engine base url
     * @param brokerUrl   Your Mqtt Broker url
     */

    public void setupWithCustomServer(Application application, String appId, String baseUrl,
                                      String brokerUrl, String brokerLBUrl, String localPrefKey) {
        if (brokerLBUrl == null) {
            initWithCustomServer(application, appId, baseUrl, brokerUrl, false, brokerLBUrl, localPrefKey);
        } else {
            initWithCustomServer(application, appId, baseUrl, brokerUrl, true, brokerLBUrl, localPrefKey);
        }
    }

    /**
     * This method @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
     *
     * @param application   Application instance
     * @param qiscusAppId   Your Qiscus App Id
     * @param serverBaseUrl Your qiscus chat engine base url
     * @param mqttBrokerUrl Your Mqtt Broker url
     * @param enableMqttLB  Qiscus using own MQTT Load Balancer for get mqtt server url
     */
    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    public void initWithCustomServer(Application application, String qiscusAppId, String serverBaseUrl,
                                     String mqttBrokerUrl, boolean enableMqttLB, String baseURLLB, String localPrefKey) {

        if (qiscusMediator != null) {
            // set up again: stop the previous realtime client and sync timer, they would keep
            // running next to the new ones
            qiscusMediator.release();
        }

        appInstance = application;
        appId = qiscusAppId;
        // another server or app id: credentials and transport of the previous setup do not apply
        usernameMQTT = "";
        paswordMQTT = "";
        realtimeTransport = "mqtt";
        realtimeUrl = "";
        realtimeConfigStale = false;

        appServer = !serverBaseUrl.endsWith("/") ? serverBaseUrl + "/" : serverBaseUrl;

        chatConfig = new QiscusCoreChatConfig();

        appHandler = new Handler(getApps().getApplicationContext().getMainLooper());
        taskExecutor = new ScheduledThreadPoolExecutor(5);
        localDataManager = new LocalDataManager(localPrefKey);
        // until /config answers, use the transport this app id was on last time: an app on
        // "phoenix" has no usable MQTT broker, so a failed cold start /config must not fall back
        // to MQTT for the whole process
        realtimeTransport = storedRealtimeTransport(localDataManager.getRealtimeTransport());
        realtimeUrl = storedRealtimeUrl(localDataManager.getRealtimeUrl());
        setUserBuilder = new SetUserBuilder();
        dataStore = new QiscusDataBaseHelper(this, localPrefKey);
        qiscusMediator = new QiscusMediator();
        heartBeat = 5000;
        automaticHeartBeat = 30000;
        networkConnectionInterval = 5000;


        this.enableMqttLB = enableMqttLB;
        this.mqttBrokerUrl = mqttBrokerUrl;
        this.baseURLLB = baseURLLB;
        enableEventReport = false;
        localDataManager.setURLLB(baseURLLB);

        qiscusMediator.initAllClass(this);

        AlarmManager alarmMgr = (AlarmManager) application.getSystemService(Context.ALARM_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!alarmMgr.canScheduleExactAlarms()) {
                setForceDisableRealtimeFromExactAlarm(true);
            } else {
                setForceDisableRealtimeFromExactAlarm(false);
            }

        }

        qiscusMediator.getActivityCallback().setAppActiveOrForground();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            checkExactAlarm(application);
        }

        getAppConfig();
    }

    private void getAppConfig() {
        // a repeated setup must not let the answer of the previous /config call win
        if (appConfigSubscription != null && !appConfigSubscription.isUnsubscribed()) {
            appConfigSubscription.unsubscribe();
        }

        appConfigSubscription = getApi().getAppConfig()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(appConfig -> {
                    enableEventReport = appConfig.getEnableEventReport();
                    if (!appConfig.getBaseURL().isEmpty()) {
                        String oldAppServer = appServer;
                        String newAppServer = !appConfig.getBaseURL().endsWith("/") ?
                                appConfig.getBaseURL() + "/" : appConfig.getBaseURL();

                        if (!oldAppServer.equals(newAppServer)
                                && QiscusAndroidUtil.isValidUrl(newAppServer)) {
                            appServer = newAppServer;
                        }
                    }

                    getApi().reInitiateInstance();

                    applyBrokerConfig(appConfig);

                    if (appConfig.getSyncInterval() != 0) {
                        heartBeat = appConfig.getSyncInterval();
                    }

                    if (appConfig.getSyncOnConnect() != 0) {
                        automaticHeartBeat = appConfig.getSyncOnConnect();
                    }

                    if (appConfig.getNetworkConnectionInterval() != 0) {
                        networkConnectionInterval = appConfig.getNetworkConnectionInterval();
                    }

                    // sets enable_realtime too (see applyRealtimeTransportConfig)
                    applyRealtimeTransportConfig(appConfig);
                    enableSync = appConfig.getEnableSync();
                    enableSyncEvent = appConfig.getEnableSyncEvent();

                    //enableRefreshToken
                    setEnableRefreshToken(appConfig.getIsEnableRefreshToken());

                    // call refresh token
                    setAutoRefreshToken(appConfig.getAutoRefreshToken());
                    if (appConfig.getAutoRefreshToken()) {
                        autoRefreshToken();
                    }

                    // reconnect with the broker (and credentials) of this config
                    if (getPusherApi().isConnected()) {
                        getPusherApi().disconnect();
                    }
                    getPusherApi().initConnect(this);

                    ProcessLifecycleOwner.get().getLifecycle().addObserver(qiscusMediator.getActivityCallback());

                }, throwable -> {
                    realtimeConfigStale = true;
                    if (getPusherApi().isConnected()) {
                        getPusherApi().disconnect();
                    }
                    getErrorLogger().print(throwable);
                    getApi().reInitiateInstance();
                    setCacheMqttBrokerUrl(mqttBrokerUrl, false);
                    getPusherApi().initConnect(this);
                    autoRefreshToken();
                    ProcessLifecycleOwner.get().getLifecycle().addObserver(qiscusMediator.getActivityCallback());
                });

    }

    private void applyBrokerConfig(QiscusAppConfig appConfig) {
        if (!appConfig.getBrokerLBURL().isEmpty()
                && QiscusAndroidUtil.isValidUrl(appConfig.getBrokerLBURL())) {
            this.baseURLLB = appConfig.getBrokerLBURL();
            this.localDataManager.setURLLB(baseURLLB);
        }

        if (!appConfig.getBrokerURL().isEmpty()) {
            String oldMqttBrokerUrl = this.mqttBrokerUrl;
            String newMqttBrokerUrl = String.format("ssl://%s:1885",
                    appConfig.getBrokerURL());

            if (!oldMqttBrokerUrl.equals(newMqttBrokerUrl)) {
                this.mqttBrokerUrl = newMqttBrokerUrl;
                setCacheMqttBrokerUrl(newMqttBrokerUrl, false);
                // the credentials belong to the broker: fetch them again for the new one
                setUserNameMQTT("");
                setPasswordMQTT("");
            } else {
                setCacheMqttBrokerUrl(mqttBrokerUrl, false);
            }
        }
    }

    /**
     * Stores enable_realtime and the realtime transport fields. For an app on "phoenix" sdk-api
     * sends enable_realtime=false (so SDKs without Phoenix poll /sync instead of reaching a
     * broker); this SDK speaks Phoenix, so realtime stays on when the gateway is usable.
     */
    private void applyRealtimeTransportConfig(QiscusAppConfig appConfig) {
        boolean known = appConfig.isRealtimeTransportKnown();
        if (keepRememberedTransport(known, localDataManager.getRealtimeTransport() != null)) {
            // "unknown" (an sdk-api pod whose route table is not loaded): keep the transport this
            // app id was on, and keep trying /config (it must not overwrite a remembered
            // "phoenix" with the "mqtt" it parses to)
            realtimeConfigStale = true;
        } else {
            realtimeTransport = appConfig.getRealtimeTransport() == null ? "mqtt" : appConfig.getRealtimeTransport();
            realtimeUrl = appConfig.getRealtimeUrl() == null ? "" : appConfig.getRealtimeUrl();
            realtimeConfigStale = false;
            if (known) {
                localDataManager.setRealtimeConfig(realtimeTransport, realtimeUrl);
            }
        }
        RealtimeTransportMode configured = RealtimeTransportMode.fromConfig(realtimeTransport);
        enableRealtime = RealtimeTransportMode.realtimeEnabled(
                appConfig.getEnableRealtime(), configured, realtimeUrl);
        getPusherApi().onRealtimeConfigChanged();
    }

    /**
     * @return true when a /config answer without a known realtime_transport must not replace the
     * transport remembered for this app id
     */
    static boolean keepRememberedTransport(boolean transportKnown, boolean hasRememberedTransport) {
        return !transportKnown && hasRememberedTransport;
    }

    /**
     * Reloads /config after the realtime gateway announced {@code transport_changed}, and applies
     * only what a transport switch needs: the broker (an app coming back from "phoenix" gets its
     * real broker again), enable_realtime and the realtime transport fields. Unlike the initial
     * config load it never tears down a healthy connection when the request fails; it retries a
     * few times instead.
     *
     * <p>
     * One reload at a time per QiscusCore: a request that arrives while one is running runs right
     * after it. The answer is applied on the main thread (where the MQTT callbacks run), only
     * while a user is still logged in, and only when realtime_transport is a known value: an
     * sdk-api pod whose route table is not loaded answers "unknown" with realtime off, which must
     * not switch a working Phoenix client off (it counts as a failed attempt instead).
     *
     * @param onApplied called on the main thread once the new transport fields are stored
     */
    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public void reloadRealtimeConfig(Runnable onApplied) {
        if (!realtimeReloadInFlight.compareAndSet(false, true)) {
            pendingRealtimeReload = onApplied;
            return;
        }
        reloadRealtimeConfig(onApplied, 1);
    }

    private void reloadRealtimeConfig(Runnable onApplied, int attempt) {
        if (!hasSetupUser()) {
            finishRealtimeReload(false);
            return;
        }
        getApi().getAppConfig()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(appConfig -> {
                    if (!hasSetupUser()) {
                        finishRealtimeReload(false); // logged out meanwhile
                        return;
                    }
                    if (!appConfig.isRealtimeTransportKnown()) {
                        getLogger().print("QiscusCore", "Realtime config reload: transport not known yet");
                        retryRealtimeReload(onApplied, attempt);
                        return;
                    }
                    applyBrokerConfig(appConfig);
                    applyRealtimeTransportConfig(appConfig);
                    if (onApplied != null) {
                        onApplied.run();
                    }
                    finishRealtimeReload(true);
                }, throwable -> {
                    getErrorLogger().print(throwable);
                    retryRealtimeReload(onApplied, attempt);
                });
    }

    private void retryRealtimeReload(Runnable onApplied, int attempt) {
        if (attempt < RELOAD_CONFIG_MAX_ATTEMPTS && hasSetupUser()) {
            QiscusAndroidUtil.runOnBackgroundThread(
                    () -> reloadRealtimeConfig(onApplied, attempt + 1), RELOAD_CONFIG_RETRY_MS);
        } else {
            finishRealtimeReload(true);
        }
    }

    private void finishRealtimeReload(boolean runPending) {
        Runnable pending = pendingRealtimeReload;
        pendingRealtimeReload = null;
        realtimeReloadInFlight.set(false);
        if (runPending && pending != null && hasSetupUser()) {
            reloadRealtimeConfig(pending);
        }
    }

    /**
     * Realtime transport the server selected for this app (/config realtime_transport).
     *
     * @return the configured mode; MQTT unless the server said "both" or "phoenix"
     */
    public RealtimeTransportMode getRealtimeTransportMode() {
        return RealtimeTransportMode.fromConfig(realtimeTransport);
    }

    /**
     * @return the Phoenix gateway wss:// url from /config, empty when the server sent none
     */
    public String getRealtimeUrl() {
        return realtimeUrl;
    }

    /**
     * @return true while the last /config of this setup failed (the transport in use is the one
     * remembered from an earlier run, or mqtt)
     */
    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public boolean isRealtimeConfigStale() {
        return realtimeConfigStale;
    }

    /** A stored realtime_transport value: mqtt, both or phoenix (mqtt for anything else). */
    static String storedRealtimeTransport(String stored) {
        return RealtimeTransportMode.fromConfig(stored).name().toLowerCase(java.util.Locale.ROOT);
    }

    /** A stored realtime_url value: the wss:// url, or "" when it is missing or not wss://. */
    static String storedRealtimeUrl(String stored) {
        return RealtimeTransportMode.isValidRealtimeUrl(stored) ? stored.trim() : "";
    }

    public long getNetworkConnectionInterval(){
        return networkConnectionInterval;
    }

    /**
     * enableSync
     * Checker for enable or disable sync
     *
     * @return boolean
     */
    public boolean getEnableSync() {
        return enableSync;
    }

    public QiscusMediator getQiscusMediator() {
        return qiscusMediator;
    }

    /**
     * enableSync
     * Checker for enable or disable sync
     *
     * @return boolean
     */
    public boolean getEnableSyncEvent() {
        return enableSyncEvent;
    }



    /**
     * Use this method if we need application context instance
     *
     * @return Your application instance
     */
    public Application getApps() {
        checkAppIdSetup();
        return appInstance;
    }

    /**
     * AppId checker
     *
     * @throws RuntimeException
     */
    public void checkAppIdSetup() throws RuntimeException {
        if (appServer == null) {
            throw new RuntimeException("Please init Qiscus with your app id before!");
        }
    }

    /**
     * Accessor to get current qiscus app id
     *
     * @return Current app id
     */
    public String getAppId() {
        checkAppIdSetup();
        return appId;
    }

    /**
     * Accessor to get current qiscus app server
     *
     * @return Current qiscus app server
     */
    public String getAppServer() {
        checkAppIdSetup();
        return appServer;
    }

    /**
     * isEnableMqttLB
     * Checker for enable or disable own MQTT Load Balancer
     *
     * @return boolean
     */
    public boolean isEnableMqttLB() {
        checkAppIdSetup();
        return enableMqttLB;
    }

    /**
     * enableEventReport
     * Checker for enable or disable EventReport
     *
     * @return boolean
     */
    public boolean getEnableEventReport() {
        return enableEventReport;
    }

    /**
     * enableRealtime
     * Checker for enable or disable Realtime
     *
     * @return boolean
     */
    public boolean getEnableRealtime() {
        return enableRealtime;
    }

    /**
     * Accessor to get current mqtt broker url
     *
     * @return Current mqtt broker url
     */
    public String getMqttBrokerUrl() {
        checkAppIdSetup();

        if (localDataManager.getMqttBrokerUrl() == null) {
            localDataManager.setMqttBrokerUrl(mqttBrokerUrl);
        }

        return isEnableMqttLB() ? localDataManager.getMqttBrokerUrl() : mqttBrokerUrl;
    }

    /**
     * Accessor to get current mqtt broker url
     *
     * @return Current mqtt broker url
     */
    public String getBaseURLLB() {
        checkAppIdSetup();

        if (localDataManager.getURLLB() == null) {
            localDataManager.setURLLB(baseURLLB);
        }

        return isEnableMqttLB() ? localDataManager.getURLLB() : baseURLLB;
    }

    /**
     * this method is used if isEnableMqttLB() == true
     *
     * @param mqttBaseUrl
     */
    public void setCacheMqttBrokerUrl(String mqttBaseUrl, boolean everConnected) {
        localDataManager.setMqttBrokerUrl(mqttBaseUrl);
        localDataManager.setWillGetNewNodeMqttBrokerUrl(everConnected);
    }

    /**
     * this is mechanism used by MQTT LB
     *
     * @return boolean
     */
    public boolean willGetNewNodeMqttBrokerUrl() {
        return localDataManager.willGetNewNodeMqttBrokerUrl();
    }

    @RequiresApi(api = Build.VERSION_CODES.S)
    private void checkExactAlarm(Application application){
        PackageManager.OnChecksumsReadyListener check = ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {

            AlarmManager alarmMgr = (AlarmManager) application.getSystemService(Context.ALARM_SERVICE);
            if (!alarmMgr.canScheduleExactAlarms()) {
                forceDisableRealtimeFromExactAlarm = true;

                if (getPusherApi().isConnected()) {
                    getPusherApi().disconnect();
                }
            } else {
                forceDisableRealtimeFromExactAlarm = false;
            }
        };
    }

    public static Boolean isSyncServiceDisabledManually() {
        return syncServiceDisabled;
    }

    public static void setForceDisableRealtimeFromExactAlarm(Boolean isExactAlarmDisable){
        forceDisableRealtimeFromExactAlarm = isExactAlarmDisable;
    }

    public static boolean getForceDisableRealtimeFromExactAlarm() {
        return forceDisableRealtimeFromExactAlarm;
    }


    /**
     * Accessor to get current qiscus refresh token
     *
     * @return Current qiscus user refresh token
     */
    public String getRefreshToken() {
        checkUserSetup();
        return  getLocalDataManager()
                .getRefreshToken();
    }

    /**
     * Use this method to set new qiscus refresh token
     *
     * @param newToken the QiscusRefreshToken
     */
    public void saveRefreshToken(QiscusRefreshToken newToken) {
        checkUserSetup();
        QAccount account =  getLocalDataManager()
                .getAccountInfo();
        account.setToken(newToken.getToken());
        account.setRefreshToken(newToken.getRefreshToken());
        account.setTokenExpiresAt(newToken.getTokenExpiresAt());

        // the realtime topics contain the token: leave the old ones (the pusher still knows the
        // token it subscribed with) only now that the refresh succeeded, so a failed refresh
        // keeps realtime as it was
        getPusherApi().unsubsribeCommentAndNotification();
        getLocalDataManager()
                .saveAccountInfo(account);

        // listen on the new token, then catch up
        getPusherApi().subsribeCommentAndNotification();

        QiscusAndroidUtil.runOnBackgroundThread(() -> {
            getQiscusResendCommentHelper().cancelAll();
            getQiscusResendCommentHelper().tryResendPendingComment();
        });

        getApi().sync()
                .doOnSubscribe(() -> {
                    EventBus.getDefault().post((QiscusSyncEvent.STARTED));
                    getLogger().print("Sync started...");
                })
                .doOnCompleted(() -> {
                    EventBus.getDefault().post((QiscusSyncEvent.COMPLETED));
                    getLogger().print("Sync completed...");
                    if (getEnableSyncEvent()) {
                        getApi().synchronizeEvent(getEventCache().getLastEventId())
                                .subscribeOn(Schedulers.io())
                                .subscribe(events -> {
                                }, getErrorLogger()::print);
                    }
                })
                .subscribeOn(Schedulers.io())
                .subscribe(getPusherApi()::handleReceivedComment, throwable -> {
                    getErrorLogger().print(throwable);
                    EventBus.getDefault().post(QiscusSyncEvent.FAILED);
                    getLogger().print("Sync failed...");
                });
    }

    /**
     * all current qiscus refresh token, You can call this method when you get Unauthorized event for example.
     */

    public void refreshToken(SetRefreshTokenListener listener) {
        refreshToken(listener, null);
    }

    /**
     * Called back when a refresh failed, once no other refresh of this QiscusCore is running.
     */
    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public interface RefreshFailureListener {
        /**
         * @param refreshTokenReplaced true when the stored refresh token is no longer the one
         *                             this refresh sent (a parallel refresh saved a new one, or
         *                             the user logged out): its failure is then stale
         */
        void onRefreshFailed(Throwable throwable, boolean refreshTokenReplaced);
    }

    /**
     * Same as {@link #refreshToken(SetRefreshTokenListener)}; on failure {@code onFailure} is
     * called instead of {@code listener.onError}, after every other refresh in flight ended.
     */
    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public void refreshToken(SetRefreshTokenListener listener, @Nullable RefreshFailureListener onFailure) {
        if (hasSetupUser()) {
            QAccount account = localDataManager.getAccountInfo();
            final String sentRefreshToken = account.getRefreshToken();
            refreshTracker.begin();
            qiscusMediator.getApi().refreshToken(account.getId(), sentRefreshToken)
                    .doOnNext(this::saveRefreshToken)
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(refreshToken -> {
                        runAll(refreshTracker.end());
                        if (listener != null) listener.onSuccess(refreshToken);
                    }, throwable -> {
                        runAll(refreshTracker.end());
                        if (onFailure == null) {
                            if (listener != null) listener.onError(throwable);
                            return;
                        }
                        Runnable report = () -> onFailure.onRefreshFailed(throwable,
                                !sentRefreshTokenStillStored(sentRefreshToken));
                        if (refreshTracker.runWhenSettled(report)) {
                            report.run();
                        }
                    });
        }
    }

    private static void runAll(java.util.List<Runnable> work) {
        for (Runnable runnable : work) {
            runnable.run();
        }
    }

    private boolean sentRefreshTokenStillStored(String sentRefreshToken) {
        try {
            if (!hasSetupUser()) {
                return false;
            }
            String stored = localDataManager.getAccountInfo().getRefreshToken();
            return stored != null && stored.equals(sentRefreshToken);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void autoRefreshToken() {
        if (hasSetupUser()) {
            if (isValidToRefreshToken(localDataManager.getAccountInfo())) {
                QiscusAndroidUtil.runOnBackgroundThread(() ->
                        refreshToken(new SetRefreshTokenListener() {
                            @Override
                            public void onSuccess(QiscusRefreshToken refreshToken) {
                                qiscusMediator.getLogger().print(
                                        "AutoRefreshToken", refreshToken != null ? "success" : "failed"
                                );

                                EventBus.getDefault().post(
                                        new QiscusRefreshTokenEvent(
                                                200, "Success"
                                        )
                                );

                            }

                            @Override
                            public void onError(Throwable throwable) {
                                qiscusMediator.getErrorLogger().print(throwable);
                                //need to relogin
                                EventBus.getDefault().post(
                                        new QiscusRefreshTokenEvent(
                                                401, "Unauthorized"
                                        )
                                );

                            }
                        })
                );
            }
        }
    }

    public Boolean isAutoRefreshToken() {
        return autoRefreshToken;
    }

    public void setAutoRefreshToken(Boolean autoRefreshTokenData) {
        autoRefreshToken = autoRefreshTokenData;
    }

    public Boolean getEnableRefreshToken() {
        return enableRefreshToken;
    }

    public void setEnableRefreshToken(Boolean enableRefreshTokenData) {
        enableRefreshToken = enableRefreshTokenData;
    }

    private boolean isValidToRefreshToken(QAccount account) {
        if (account.getTokenExpiresAt().isEmpty()) {
            return false;
        }else{
            Date expiredAt = QiscusDateUtil.getDateTimeSdf(account.getTokenExpiresAt());
            return DateUtils.isToday(expiredAt.getTime())
                    || QiscusDateUtil.isBeforeADaySdf(expiredAt.getTime())
                    || QiscusDateUtil.isPassingDateTimeSdf(expiredAt.getTime());
        }

    }


    /**
     * Accessor to get current LocalDataManager
     *
     * @return current localDataManager
     */
    @Deprecated
    public LocalDataManager getLocalDataManager() {
        checkAppIdSetup();
        return localDataManager;
    }

    /**
     * Accessor to get SetUserBuilder
     *
     * @return current setUserBuider
     */
    public SetUserBuilder getSetUserBuilder() {
        return setUserBuilder;
    }

    /**
     * For checking is qiscus user has been setup
     *
     * @return true if already setup, false if not yet
     */
    public boolean hasSetupUser() {
        // setup assigns appServer before localDataManager; another thread can ask in between
        LocalDataManager ldm = localDataManager;
        return appServer != null && ldm != null && ldm.isLogged();
    }

    /**
     * Accessor to get current qiscus user account
     *
     * @return Current qiscus user account
     */
    public QAccount getQiscusAccount() {
        checkUserSetup();
        return localDataManager.getAccountInfo();
    }

    /**
     * User Checker
     *
     * @throws RuntimeException
     */
    public void checkUserSetup() throws RuntimeException {
        checkAppIdSetup();
        if (!hasSetupUser()) {
            throw new RuntimeException("Please set Qiscus user before start the chatting!");
        }
    }

    /**
     * Accessor to get current qiscus user token
     *
     * @return Current qiscus user token
     */
    public String getToken() {
        checkUserSetup();
        return localDataManager.getToken();
    }

    /**
     * Get the current qiscus heartbeat duration
     *
     * @return Heartbeat duration in milliseconds
     */
    public long getHeartBeat() {
        return heartBeat;
    }

    /**
     * Set the heartbeat of qiscus synchronization chat data. Default value is 500ms
     *
     * @param heartBeat Heartbeat duration in milliseconds
     */
    @Deprecated
    public void setHeartBeat(long heartBeat) {
        checkAppIdSetup();
        this.heartBeat = heartBeat;
    }

    /**
     * Get the current qiscus automaticheartbeat duration (default 30s)
     *
     * @return automaticHeartbeat duration in milliseconds
     */
    public long getAutomaticHeartBeat() {
        return automaticHeartBeat;
    }

    /**
     * Set the syncInterval of qiscus synchronization chat data. Default value is 500ms
     *
     * @param interval Heartbeat duration in milliseconds
     */
    public void setSyncInterval(long interval) {
        checkAppIdSetup();
        this.heartBeat = interval;
    }

    /**
     * Get current qiscus chat data store
     *
     * @return Singleton of qiscus data store
     */
    public QiscusDataStore getDataStore() {
        return dataStore;
    }

    /**
     * Use this method if you want to use your own data store implementation, e.g using Realm, your own table,
     * your own orm, etc
     *
     * @param dataStore Your own chat datastore
     */
    public void setDataStore(QiscusDataStore dataStore) {
        this.dataStore = dataStore;
    }

    /**
     * Use this method to get current qiscus chatting configuration, you can also modify it.
     *
     * @return Current qiscus chatting configuration
     */
    public QiscusCoreChatConfig getChatConfig() {
        checkAppIdSetup();
        return chatConfig;
    }

    public void sendMessage(QMessage qMessage, OnSendMessageListener onCalbackSendMessage) {
        QAccount qAccount = getQiscusAccount();
        QUser qUser = new QUser();
        qUser.setAvatarUrl(qAccount.getAvatarUrl());
        qUser.setId(qAccount.getId());
        qUser.setExtras(qAccount.getExtras());
        qUser.setName(qAccount.getName());
        qMessage.setSender(qUser);

        onCalbackSendMessage.onSending(qMessage);

        getApi().sendMessage(qMessage)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribeOn(Schedulers.io())
                .subscribe(new Action1<QMessage>() {
                    @Override
                    public void call(QMessage qMessage) {
                        onCalbackSendMessage.onSuccess(qMessage);
                    }
                }, new Action1<Throwable>() {
                    @Override
                    public void call(Throwable throwable) {
                        onCalbackSendMessage.onFailed(throwable, qMessage);
                    }
                })
        ;
    }

    public void sendFileMessage(QMessage qMessage, File file, OnProgressUploadListener onProgressUploadListener) {
        QAccount qAccount = getQiscusAccount();
        QUser qUser = new QUser();
        qUser.setAvatarUrl(qAccount.getAvatarUrl());
        qUser.setId(qAccount.getId());
        qUser.setExtras(qAccount.getExtras());
        qUser.setName(qAccount.getName());
        qMessage.setSender(qUser);

        onProgressUploadListener.onSending(qMessage);

        getApi().sendFileMessage(qMessage, file, new QiscusApi.ProgressListener() {
            @Override
            public void onProgress(long total) {
                onProgressUploadListener.onProgress(total);
            }
        })
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(new Action1<QMessage>() {
                    @Override
                    public void call(QMessage qMessage) {
                        onProgressUploadListener.onSuccess(qMessage);
                    }
                }, new Action1<Throwable>() {
                    @Override
                    public void call(Throwable throwable) {
                        onProgressUploadListener.onFailed(throwable, qMessage);
                    }
                });
    }

    /**
     * Use this method to call QiscusApi.
     *
     * @return Current QiscusApi
     */

    public QiscusApi getApi() {
        checkAppIdSetup();
        return qiscusMediator.getApi();
    }

    public QiscusLogger getLogger() {
        checkAppIdSetup();
        return qiscusMediator.getLogger();
    }

    public QiscusErrorLogger getErrorLogger() {
        checkAppIdSetup();
        return qiscusMediator.getErrorLogger();
    }

    public QiscusPusherApi getPusherApi() {
        checkAppIdSetup();
        return qiscusMediator.getPusherApi();
    }

    public QiscusAndroidUtil getAndroidUtil() {
        checkAppIdSetup();
        return qiscusMediator.getAndroidUtil();
    }

    public BackgroundForegroundListener getActivityCallback() {
        checkAppIdSetup();
        return qiscusMediator.getActivityCallback();
    }

    public QiscusResendCommentHelper getQiscusResendCommentHelper() {
        checkAppIdSetup();
        return qiscusMediator.getResendCommentHelper();
    }

    public QiscusEventCache getEventCache() {
        checkAppIdSetup();
        return qiscusMediator.getEventCache();
    }

    public QiscusDeleteCommentHandler getDeleteCommentHandler() {
        checkAppIdSetup();
        return qiscusMediator.getDeleteCommentHandler();
    }

    public QiscusFirebaseMessagingUtil getFirebaseMessagingUtil() {
        checkAppIdSetup();
        return qiscusMediator.getFirebaseMessagingUtil();
    }

    public QiscusCacheManager getCacheManager() {
        checkAppIdSetup();
        return qiscusMediator.getCacheManager();
    }

    public QiscusClearCommentsHandler getClearCommentsHandler() {
        checkAppIdSetup();
        return qiscusMediator.getClearCommentsHandler();
    }

    /**
     * Use this method set qiscus user. If user doesn't exist at your qiscus engine, He/She will be
     * registered automatically.
     *
     * @param userEmail The email or username of qiscus user
     * @param userKey   Qiscus user key
     * @return User builder
     */
    public SetUserBuilder setUser(String userEmail, String userKey) {
        return new SetUserBuilder().withAccount(userEmail, userKey);
    }

    /**
     * Use this method to set qiscus user with jwt token from your apps backend
     *
     * @param token the jwt token
     * @return observable of qiscus account
     */
    @Deprecated
    public Observable<QAccount> setUserAsObservable(String token) {
        return getApi()
                .login(token)
                .doOnNext(qiscusAccount -> {
                    if (hasSetupUser()) {
                        localDataManager.saveAccountInfo(qiscusAccount);
                        configureFcmToken();
                    } else {
                        localDataManager.saveAccountInfo(qiscusAccount);
                        configureFcmToken();
                        EventBus.getDefault().post(QiscusUserEvent.LOGIN);
                    }
                });
    }

    /**
     * Use this method to set qiscus user with jwt token from your apps backend
     *
     * @param token the jwt token
     * @return observable of qiscus account
     */
    public Observable<QAccount> setUserWithIdentityToken(String token) {
        return getApi()
                .setUserWithIdentityToken(token)
                .doOnNext(qiscusAccount -> {
                    if (hasSetupUser()) {
                        localDataManager.saveAccountInfo(qiscusAccount);
                        configureFcmToken();
                    } else {
                        localDataManager.saveAccountInfo(qiscusAccount);
                        configureFcmToken();
                        EventBus.getDefault().post(QiscusUserEvent.LOGIN);
                    }
                });
    }

    /**
     * Use this method to set qiscus user with jwt token from your apps backend
     *
     * @param token    the jwt token
     * @param listener completion listener
     */
    @Deprecated
    public void setUser(String token, SetUserListener listener) {
        setUserWithIdentityToken(token)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(listener::onSuccess, listener::onError);
    }

    /**
     * Use this method to set qiscus user with jwt token from your apps backend
     *
     * @param token    the jwt token
     * @param listener completion listener
     */
    public void setUserWithIdentityToken(String token, SetUserListener listener) {
        setUserWithIdentityToken(token)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(listener::onSuccess, listener::onError);
    }

    /**
     * Use this method to update qiscus user data such as name and avatar
     *
     * @param name      user name
     * @param avatarUrl user avatar url
     * @param extras    user extras
     * @return observable of qiscus account
     */
    public Observable<QAccount> updateUserAsObservable(String name, String avatarUrl, JSONObject extras) {
        return getApi().updateUser(name, avatarUrl, extras)
                .doOnNext(qiscusAccount -> {

                    if (qiscusAccount.getToken().isEmpty()) {
                        qiscusAccount.setToken(getQiscusAccount().getToken());
                    }
                    localDataManager
                            .saveAccountInfo(qiscusAccount);
                });

    }

    /**
     * Use this method to update qiscus user data such as name and avatar
     *
     * @param name      user name
     * @param avatarURL user avatar url
     * @param extras    user extras
     * @return observable of qiscus account
     */
    public Observable<QAccount> updateUser(String name, String avatarURL, JSONObject extras) {
        return getApi().updateUser(name, avatarURL, extras)
                .doOnNext(qiscusAccount -> {
                    if (qiscusAccount.getToken().isEmpty()) {
                        qiscusAccount.setToken(getQiscusAccount().getToken());
                    }
                    localDataManager
                            .saveAccountInfo(qiscusAccount);
                });

    }

    /**
     * Use this method to update qiscus user data such as name and avatar
     *
     * @param name      user name
     * @param avatarUrl user avatar url
     * @return observable of qiscus account
     */
    public Observable<QAccount> updateUserAsObservable(String name, String avatarUrl) {
        return updateUserAsObservable(name, avatarUrl, null);
    }

    /**
     * Use this method to update qiscus user data such as name and avatar
     *
     * @param name      user name
     * @param avatarUrl user avatar url
     * @param extras    user extras
     * @param listener  completion listener
     */
    public void updateUser(String name, String avatarUrl, JSONObject extras, SetUserListener listener) {
        checkUserSetup();
        updateUser(name, avatarUrl, extras)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(listener::onSuccess, listener::onError);
    }

    /**
     * Use this method to update qiscus user data such as name and avatar
     *
     * @param name      user name
     * @param avatarUrl user avatar url
     * @param listener  completion listener
     */
    public void updateUser(String name, String avatarUrl, SetUserListener listener) {
        updateUser(name, avatarUrl, null, listener);
    }

    /**
     * Will return the exact apps name
     *
     * @return The apps name.
     */
    public String getAppsName() {
        checkAppIdSetup();
        return appInstance.getApplicationInfo().loadLabel(appInstance.getPackageManager()).toString();
    }

    /**
     * Needed to run something at main thread handler
     *
     * @return Main thread handler
     */
    public Handler getAppsHandler() {
        checkAppIdSetup();
        return appHandler;
    }

    public JSONObject getCustomHeader() {
        return customHeader;
    }

    /**
     * Use this method to set custom header
     *
     * @param customHeader custom header
     */
    public void setCustomHeader(JSONObject customHeader) {
        this.customHeader = customHeader;
    }

    /**
     * @return current fcm token, null if not set
     */
    public String getFcmToken() {
        return localDataManager.getFcmToken();
    }

    /**
     * Set the FCM token to configure push notification with firebase cloud messaging
     *
     * @param fcmToken the token
     */
    @Deprecated
    public void setFcmToken(String fcmToken) {
        if (hasSetupUser() && getChatConfig().isEnableFcmPushNotification()) {
            getApi().registerFcmToken(fcmToken)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(aVoid -> {
                    }, throwable -> getErrorLogger().print("SetFCMToken", throwable));
        }

        // the token can be registered before setup (no local data yet)
        if (localDataManager != null) {
            localDataManager.setFcmToken(fcmToken);
        }
    }

    /**
     * Set the FCM token to configure push notification with firebase cloud messaging
     *
     * @param token the token (fcmToken)
     */
    public void registerDeviceToken(String token) {
        if (hasSetupUser() && getChatConfig().isEnableFcmPushNotification()) {
            getApi().registerDeviceToken(token)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(aVoid -> {
                    }, throwable -> getErrorLogger().print("SetFCMToken", throwable));
        }

        // the token can be registered before setup (no local data yet)
        if (localDataManager != null) {
            localDataManager.setFcmToken(token);
        }
    }

    /**
     * Set the FCM token to configure push notification with firebase cloud messaging
     *
     * @param token the token (fcmToken) & packageId
     */
    public void registerDeviceToken(String token, String packageId) {
        if (hasSetupUser() && getChatConfig().isEnableFcmPushNotification()) {
            getApi().registerDeviceToken(token, packageId)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(aVoid -> {
                    }, throwable -> getErrorLogger().print("SetFCMToken", throwable));
        }

        // the token can be registered before setup (no local data yet)
        if (localDataManager != null) {
            localDataManager.setFcmToken(token);
        }
    }



    /**
     * Remove the FCM token
     *
     * @param token the token (fcmToken)
     */
    public void removeDeviceToken(String token) {
        if (hasSetupUser()) {
            getApi().removeDeviceToken(token)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(aVoid -> {
                    }, throwable -> getErrorLogger().print("SetFCMToken", throwable));
        }

        // the token can be registered before setup (no local data yet)
        if (localDataManager != null) {
            localDataManager.setFcmToken("");
        }
    }

    private void configureFcmToken() {
        if (hasSetupUser() && getChatConfig().isEnableFcmPushNotification()) {
            String fcmToken = getFcmToken();
            if (fcmToken != null) {
                registerDeviceToken(fcmToken);
            } else {
                try {
                    FirebaseMessaging.getInstance().deleteToken();
                } catch ( IllegalStateException e) {
                    //Do nothing
                }
            }
        }
    }

    /**
     * Check is apps opened on foreground
     *
     * @return true if apps on foreground, and false if on background
     */
    public boolean isOnForeground() {
        return getActivityCallback().isForeground();
    }

    public void setAppInForeground(){
        getActivityCallback().setAppActiveOrForground();
    }

    /**
     * Needed to run something at background thread handler
     *
     * @return ScheduledExecutorService instance
     */
    public ScheduledThreadPoolExecutor getTaskExecutor() {
        checkAppIdSetup();
        return taskExecutor;
    }

    /**
     * Clear all current user qiscus data, you can call this method when user logout for example.
     */
    public void logout(LogoutListener listener) {
        if (hasSetupUser()) {
            QAccount account = localDataManager.getAccountInfo();
            getQiscusMediator().getApi().logout(account.getId(), account.getToken())
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(jsonObject -> listener.onSuccess(), listener::onError);
        }
    }

    /**
     * Accessor to get current usernameMQTT
     *
     * @return Current usernameMQTT
     */
    public String getUserNameMQTT() {
        return usernameMQTT;
    }

    /**
     * Accessor to set usernameMQTT
     *
     */
    public void setUserNameMQTT(String userNameMQTT) {
        usernameMQTT = userNameMQTT;
    }

    /**
     * Accessor to set passwordMQTT
     *
     */
    public void setPasswordMQTT(String passwordMQTT) {
        paswordMQTT = passwordMQTT;
    }

    /**
     * Accessor to get current passwordMQTT
     *
     * @return Current paswwordMQTT
     */
    public String getPasswordMQTT() {
        return paswordMQTT;
    }


    /**
     * Clear all current user qiscus data, you can call this method when user logout for example.
     */

    public void clearUser() {
        if (hasSetupUser()) {
            if (getEnableRefreshToken()) {
                QAccount account = getLocalDataManager()
                        .getAccountInfo();
                getQiscusMediator().getApi().logout(account.getId(), account.getToken())
                        .subscribeOn(Schedulers.io())
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(jsonObject -> {
                            clearData();
                        }, throwable -> {
                            clearData();
                        });
            } else {
                clearData();
            }
        }else{
            clearData();
        }
    }

    public void clearData(){
        if (BuildVersionUtil.isOreoOrHigher()) {
            JobScheduler jobScheduler = (JobScheduler) appInstance.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (jobScheduler != null) {
                jobScheduler.cancelAll();
            }
        }
        localDataManager.clearData();
        dataStore.clear();

        setUserNameMQTT("");
        setPasswordMQTT("");

        getCacheManager().clearData();
        EventBus.getDefault().post(QiscusUserEvent.LOGOUT);
    }


    /**
     * openRealtimeConnection
     * Open realtime connection (manual)
     *
     * @return boolean
     */
    public Boolean openRealtimeConnection(){
        if (hasSetupUser() && getAndroidUtil().isNetworkAvailable() && getEnableRealtime()) {
            getLocalDataManager().setEnableDisableRealtimeManually(true);
            qiscusMediator.getPusherApi().restartConnection();
            qiscusMediator.getSyncTimer().startSchedule();
            return true;
        } else {
            return false;
        }
    }

    /**
     * closeRealtimeConnection
     * Close realtime connection (manual)
     *
     * @return boolean
     */
    public Boolean closeRealtimeConnection(){
        if (hasSetupUser()) {
            qiscusMediator.getPusherApi().disconnect();
            getLocalDataManager().setEnableDisableRealtimeManually(false);
            return true;
        } else {
            return false;
        }

    }

    public Boolean getStatusRealtimeEnableDisable(){
        return getLocalDataManager().getEnableDisableRealtimeManually();
    }

    public Boolean getStatusRealtimeIsConnected(){
        if (hasSetupUser()) {
            return qiscusMediator.getPusherApi().isConnected();
        } else {
            return false;
        }
    }

    public void setEnableDisableRealtime(Boolean enableDisableRealtime){
        enableRealtime = enableDisableRealtime;
    }


    public interface OnSendMessageListener {
        void onSending(QMessage qMessage);

        void onSuccess(QMessage qMessage);

        void onFailed(Throwable throwable, QMessage qMessage);
    }

    public interface OnProgressUploadListener {
        void onSending(QMessage qMessage);

        void onProgress(long progress);

        void onSuccess(QMessage qMessage);

        void onFailed(Throwable throwable, QMessage qMessage);
    }


    public interface SetUserListener {
        /**
         * Called if saving user succeed
         *
         * @param qiscusAccount Saved qiscus account
         */
        void onSuccess(QAccount qiscusAccount);

        /**
         * Called if error happened while saving qiscus user account. e.g network error
         *
         * @param throwable The cause of error
         */
        void onError(Throwable throwable);
    }

    public interface SetRefreshTokenListener {
        /**
         * Called if refresh token succeed
         *
         * @param refreshToken Saved qiscus refresh token
         */
        void onSuccess(QiscusRefreshToken refreshToken);

        /**
         * Called if error happened while saving qiscus refresh token. e.g network error
         *
         * @param throwable The cause of error
         */
        void onError(Throwable throwable);
    }

    public interface LogoutListener {
        /**
         * Called if logout succeed
         *
         */
        void onSuccess();

        /**
         * Called if error happened while saving qiscus logout. e.g network error
         *
         * @param throwable The cause of error
         */
        void onError(Throwable throwable);
    }

    private class LocalDataManager {
        private SharedPreferences sharedPreferences;
        private final Gson gson;
        private String token;

        private String refreshToken;

        LocalDataManager(String localPrefKey) {

            SharedPreferences sharedPreferencesOld  = getApps().getSharedPreferences(getAppId() + localPrefKey + "qiscus.cfg", Context.MODE_PRIVATE);

            try {
                String sharedPrefsFile = JupukData.getFileName();
                boolean isActive = false;

                if (isActive) {
                    sharedPreferences = EncryptedSharedPreferences.create(
                            sharedPrefsFile,
                            getAppId() + localPrefKey + JupukData.getFileKey(),
                            getApps().getApplicationContext(),
                            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                    );

                } else {
                    MasterKey masterKey = new MasterKey.Builder(getApps().getApplicationContext(), getAppId() + localPrefKey +  JupukData.getFileKey())
                            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                            .build();

                    sharedPreferences = EncryptedSharedPreferences.create(getApps().getApplicationContext(),
                            sharedPrefsFile,
                            masterKey,
                            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
                }

                String dataAccount = sharedPreferencesOld.getString("cached_account", "");
                String LbUrl = sharedPreferencesOld.getString("lb_url", "");
                String brokerUrl = sharedPreferencesOld.getString("mqtt_broker_url", "");
                String fcmToken = sharedPreferencesOld.getString("fcm_token", "");


                SharedPreferences.Editor sharedPrefsEditor = sharedPreferences.edit();

                if (!dataAccount.isEmpty()) {
                    //migration to new Data
                    sharedPrefsEditor.putString("cached_account", dataAccount);
                }

                if (!LbUrl.isEmpty()) {
                    sharedPrefsEditor.putString("lb_url", LbUrl);
                }

                if (!brokerUrl.isEmpty()) {
                    sharedPrefsEditor.putString("mqtt_broker_url", brokerUrl);
                }

                if (!fcmToken.isEmpty()) {
                    sharedPrefsEditor.putString("fcm_token", fcmToken);
                }

                sharedPrefsEditor.apply();

                //remove old data
                sharedPreferencesOld.edit().clear().apply();


            } catch (GeneralSecurityException e) {
                e.printStackTrace();
                sharedPreferences = sharedPreferencesOld;
            } catch (IOException e) {
                e.printStackTrace();
                sharedPreferences = sharedPreferencesOld;
            } catch (IllegalArgumentException e) {
                e.printStackTrace();
                sharedPreferences = sharedPreferencesOld;
            } catch (SecurityException e) {
                e.printStackTrace();
                sharedPreferences = sharedPreferencesOld;
            } catch (Exception e) {
                e.printStackTrace();
                sharedPreferences = sharedPreferencesOld;
            } catch (Error e) {
                e.printStackTrace();
                sharedPreferences = sharedPreferencesOld;
            }

            gson = new Gson();
            token = isLogged() ? getAccountInfo().getToken() : "";
            refreshToken = isLogged() ? getAccountInfo().getRefreshToken() : "";
        }

        private boolean isLogged() {
            return sharedPreferences.contains("cached_account");
        }

        private void saveAccountInfo(QAccount qiscusAccount) {
            sharedPreferences.edit().putString("cached_account", gson.toJson(qiscusAccount)).apply();
            setToken(qiscusAccount.getToken());
            setRefreshToken(qiscusAccount.getRefreshToken());
        }

        private QAccount getAccountInfo() {
            return gson.fromJson(sharedPreferences.getString("cached_account", ""), QAccount.class);
        }

        private String getToken() {
            return token == null ? token = "" : token;
        }

        private void setToken(String token) {
            this.token = token;
        }

        private String getRefreshToken() {
            return refreshToken == null ? refreshToken = "" : refreshToken;
        }

        private void setRefreshToken(String refreshToken) {
            this.refreshToken = refreshToken;
        }

        private String getFcmToken() {
            return sharedPreferences.getString("fcm_token", null);
        }

        private void setFcmToken(String fcmToken) {
            sharedPreferences.edit().putString("fcm_token", fcmToken).apply();
        }

        /**
         * this is used if enableMqttLB = true
         *
         * @return mqttBrokerUrl
         */
        private String getMqttBrokerUrl() {
            return sharedPreferences.getString("mqtt_broker_url", null);
        }

        /**
         * this is used if enableMqttLB = true
         *
         * @param mqttBrokerUrl
         */
        private void setMqttBrokerUrl(String mqttBrokerUrl) {
            sharedPreferences.edit().putString("mqtt_broker_url", mqttBrokerUrl).apply();
        }

        /**
         * this is used if enableMqttLB = true
         *
         * @return UrlLB
         */
        private String getURLLB() {
            return sharedPreferences.getString("lb_url", null);
        }

        /**
         * this is used if enableMqttLB = true
         *
         * @param urlLb
         */
        private void setURLLB(String urlLb) {
            sharedPreferences.edit().putString("lb_url", urlLb).apply();
        }

        /**
         * Mechanism for MQTT LB
         *
         * @return boolean
         */
        private boolean willGetNewNodeMqttBrokerUrl() {
            return sharedPreferences.getBoolean("mqtt_will_get_new", true);
        }

        private void setWillGetNewNodeMqttBrokerUrl(boolean will) {
            sharedPreferences.edit().putBoolean("mqtt_will_get_new", will).apply();
        }

        private void setEnableDisableRealtimeManually(Boolean enableDisableRealtimeManually) {
            sharedPreferences.edit().putBoolean("realtime_enable_disable", enableDisableRealtimeManually).apply();
        }


        /**
         * save local sharedPref for enable / disable realtime (manual)
         *
         * @return mqttBrokerUrl
         */
        private Boolean getEnableDisableRealtimeManually() {
            return sharedPreferences.getBoolean("realtime_enable_disable", true);
        }


        private String getRealtimeTransport() {
            return sharedPreferences.getString("realtime_transport", null);
        }

        private String getRealtimeUrl() {
            return sharedPreferences.getString("realtime_url", null);
        }

        private void setRealtimeConfig(String transport, String url) {
            sharedPreferences.edit()
                    .putString("realtime_transport", transport)
                    .putString("realtime_url", url)
                    .apply();
        }

        private void clearData() {
            // the realtime transport belongs to the app id, not to the user: keep it
            String transport = getRealtimeTransport();
            String url = getRealtimeUrl();
            SharedPreferences.Editor editor = sharedPreferences.edit().clear();
            if (transport != null) {
                editor.putString("realtime_transport", transport);
            }
            if (url != null) {
                editor.putString("realtime_url", url);
            }
            editor.apply();
            setToken("");
            setRefreshToken("");
        }
    }

    public class SetUserBuilder {
        private String email;
        private String password;
        private String username;
        private String avatarUrl;
        private JSONObject extras;

        public SetUserBuilder() {
        }

        public SetUserBuilder withAccount(String email, String password) {
            this.email = email;
            this.password = password;
            this.username = email;
            return this;
        }

        /**
         * Set the qiscus user name, if you not call this method, the username will be the same with
         * qiscus user email
         *
         * @param username The name
         * @return builder
         */
        public SetUserBuilder withUsername(String username) {
            this.username = username;
            return this;
        }

        /**
         * Set the avatar url for the qiscus user.
         *
         * @param avatarUrl The string url of avatar
         * @return builder
         */
        public SetUserBuilder withAvatarUrl(String avatarUrl) {
            this.avatarUrl = avatarUrl;
            return this;
        }

        /**
         * Set user extras to qiscus
         *
         * @param extras JSONObject
         * @return builder
         */
        public SetUserBuilder withExtras(JSONObject extras) {
            this.extras = extras;
            return this;
        }

        /**
         * Submit to qiscus engine and save the user account
         *
         * @param listener Listener of saving user process
         */
        public void save(SetUserListener listener) {
            save().subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(listener::onSuccess, listener::onError);
        }

        /**
         * Submit to qiscus engine and save the user account with RxJava style.
         *
         * @return Observable of Qiscus account
         */
        public Observable<QAccount> save() {
            return getApi()
                    .setUser(email, password, username, avatarUrl, extras)
                    .doOnNext(qiscusAccount -> {
                        if (hasSetupUser()) {
                            localDataManager.saveAccountInfo(qiscusAccount);
                            configureFcmToken();
                        } else {
                            localDataManager.saveAccountInfo(qiscusAccount);
                            configureFcmToken();
                            EventBus.getDefault().post(QiscusUserEvent.LOGIN);
                        }
                    });
        }
    }
}
