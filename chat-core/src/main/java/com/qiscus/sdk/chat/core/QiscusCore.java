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
import androidx.annotation.RestrictTo;
import androidx.lifecycle.ProcessLifecycleOwner;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;

import com.google.firebase.messaging.FirebaseMessaging;
import com.google.gson.Gson;
import com.qiscus.sdk.chat.core.data.local.QiscusCacheManager;
import com.qiscus.sdk.chat.core.data.local.QiscusDataStore;
import com.qiscus.sdk.chat.core.data.local.QiscusEventCache;
import com.qiscus.sdk.chat.core.data.model.QiscusAccount;
import com.qiscus.sdk.chat.core.data.model.QiscusAppConfig;
import com.qiscus.sdk.chat.core.data.model.QiscusCoreChatConfig;
import com.qiscus.sdk.chat.core.data.model.QiscusMQTT;
import com.qiscus.sdk.chat.core.data.model.QiscusRefreshToken;
import com.qiscus.sdk.chat.core.data.remote.QiscusApi;
import com.qiscus.sdk.chat.core.data.remote.QiscusPusherApi;
import com.qiscus.sdk.chat.core.data.remote.QiscusResendCommentHelper;
import com.qiscus.sdk.chat.core.data.remote.phoenix.RealtimeTransportMode;
import com.qiscus.sdk.chat.core.event.QiscusInitWithCustomServerEvent;
import com.qiscus.sdk.chat.core.event.QiscusRefreshTokenEvent;
import com.qiscus.sdk.chat.core.event.QiscusSyncEvent;
import com.qiscus.sdk.chat.core.event.QiscusUserEvent;
import com.qiscus.sdk.chat.core.service.QiscusNetworkCheckerJobService;
import com.qiscus.sdk.chat.core.service.QiscusSyncJobService;
import com.qiscus.sdk.chat.core.service.QiscusSyncService;
import com.qiscus.sdk.chat.core.util.BuildVersionUtil;
import com.qiscus.sdk.chat.core.util.QiscusAndroidUtil;
import com.qiscus.sdk.chat.core.util.QiscusDateUtil;
import com.qiscus.sdk.chat.core.util.QiscusErrorLogger;
import com.qiscus.sdk.chat.core.util.QiscusLogger;
import com.qiscus.sdk.chat.core.util.QiscusServiceUtil;
import com.qiscus.utils.jupukdata.JupukData;

import org.greenrobot.eventbus.EventBus;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Date;
import java.util.concurrent.ScheduledThreadPoolExecutor;

import rx.Observable;
import rx.Subscription;
import rx.android.schedulers.AndroidSchedulers;
import rx.schedulers.Schedulers;

/**
 * @author Yuana andhikayuana@gmail.com
 * @since Jul, Wed 25 2018 15.35
 **/
public class QiscusCore {
    private static JSONObject customHeader;
    private static QiscusCoreChatConfig config = QiscusCoreChatConfig.getInstance();
    private static QiscusAppComponent appComponent = QiscusAppComponent.create();
    
    private QiscusCore() {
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
    public static void init(Application application, String qiscusAppId) {
        initWithCustomServer(application, qiscusAppId, BuildConfig.BASE_URL_SERVER,
                BuildConfig.BASE_URL_MQTT_BROKER, true, BuildConfig.BASE_URL_MQTT_LB);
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
    public static void setup(Application application, String appID) {
        initWithCustomServer(application, appID, BuildConfig.BASE_URL_SERVER,
                BuildConfig.BASE_URL_MQTT_BROKER, true, BuildConfig.BASE_URL_MQTT_LB);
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
    public static void initWithCustomServer(Application application, String appId, String baseUrl,
                                            String brokerUrl, String brokerLBUrl) {
        if (brokerLBUrl == null) {
            initWithCustomServer(application, appId, baseUrl, brokerUrl, false, brokerLBUrl);
        } else {
            initWithCustomServer(application, appId, baseUrl, brokerUrl, true, brokerLBUrl);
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

    public static void setupWithCustomServer(Application application, String appId, String baseUrl,
                                             String brokerUrl, String brokerLBUrl) {
        if (brokerLBUrl == null) {
            initWithCustomServer(application, appId, baseUrl, brokerUrl, false, brokerLBUrl);
        } else {
            initWithCustomServer(application, appId, baseUrl, brokerUrl, true, brokerLBUrl);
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
    public static void initWithCustomServer(Application application, String qiscusAppId, String serverBaseUrl,
                                            String mqttBrokerUrl, boolean enableMqttLB, String baseURLLB) {

        appComponent.setup(application, qiscusAppId, serverBaseUrl);
        appComponent.setEnableMqttLB(enableMqttLB);
        appComponent.setMqttBrokerUrl(mqttBrokerUrl);
        appComponent.setBaseURLLB(baseURLLB);
        appComponent.setEnableEventReport(false);

        appComponent.getLocalDataManager()
                .setURLLB(baseURLLB);

        // QiscusApi's Retrofit client is only rebuilt inside getAppConfig()'s
        // async response handler. Without rebuilding it here too, a repeated
        // setup call still dispatches its /config request through the
        // previous call's resolved baseUrl instead of this call's raw one.
        QiscusApi.getInstance().reInitiateInstance();

        AlarmManager alarmMgr = (AlarmManager) application.getSystemService(Context.ALARM_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!alarmMgr.canScheduleExactAlarms()) {
                appComponent.setForceDisableRealtimeFromExactAlarm(true);
            } else {
                appComponent.setForceDisableRealtimeFromExactAlarm(false);
            }

        }
       // QiscusActivityCallback.INSTANCE.setAppActiveOrForground();
        BackgroundForegroundListener.INSTANCE.setAppActiveOrForground();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            checkExactAlarm(application);
        }

        getAppConfig();
        //configureFcmToken();
    }


    @RequiresApi(api = Build.VERSION_CODES.S)
    private static void checkExactAlarm(Application application){
        PackageManager.OnChecksumsReadyListener check = ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {

            AlarmManager alarmMgr = (AlarmManager) application.getSystemService(Context.ALARM_SERVICE);
            if (!alarmMgr.canScheduleExactAlarms()) {
                appComponent.setForceDisableRealtimeFromExactAlarm(true);

                if (QiscusPusherApi.getInstance().isConnected()) {
                    QiscusPusherApi.getInstance().disconnect();
                }
            } else {
                appComponent.setForceDisableRealtimeFromExactAlarm(false);
            }
        };
    }

    public static void isBuiltIn(Boolean isBuiltInSDK) {
        appComponent.setIsBuiltIn(isBuiltInSDK);
    }

    private static Subscription appConfigSubscription;

    private static void getAppConfig() {
        if (appConfigSubscription != null && !appConfigSubscription.isUnsubscribed()) {
            appConfigSubscription.unsubscribe();
        }

        appConfigSubscription = QiscusApi.getInstance()
                .getAppConfig()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(appConfig -> {
                    appComponent.setEnableEventReport(appConfig.getEnableEventReport());
                    if (!appConfig.getBaseURL().isEmpty()) {
                        String oldAppServer = appComponent.getAppServer();
                        String newAppServer = !appConfig.getBaseURL().endsWith("/") ?
                                appConfig.getBaseURL() + "/" : appConfig.getBaseURL();

                        if (!oldAppServer.equals(newAppServer) &&
                                QiscusServiceUtil.isValidUrl(newAppServer)) {
                            appComponent.setAppServer(
                                    newAppServer
                            );
                        }
                    }

                    QiscusApi.getInstance().reInitiateInstance();

                    applyBrokerConfig(appConfig);

                    if (appConfig.getSyncInterval() != 0) {
                        appComponent.setHeartBeat(appConfig.getSyncInterval());
                    }

                    if (appConfig.getSyncOnConnect() != 0) {
                        appComponent.setAutomaticHeartBeat(appConfig.getSyncOnConnect());
                    }

                    if (appConfig.getNetworkConnectionInterval() != 0) {
                        appComponent.setNetworkConnectionInterval(appConfig.getNetworkConnectionInterval());
                    }

                    // sets enable_realtime too (see applyRealtimeTransportConfig)
                    applyRealtimeTransportConfig(appConfig);
                    appComponent.setEnableSync(appConfig.getEnableSync());
                    appComponent.setEnableSyncEvent(appConfig.getEnableSyncEvent());

                    //enableRefreshToken
                    appComponent.setEnableRefreshToken(appConfig.getIsEnableRefreshToken());

                    // call refresh token
                    appComponent.setAutoRefreshToken(appConfig.getAutoRefreshToken());
                    if (appConfig.getAutoRefreshToken()) {
                        autoRefreshToken();
                    }

                    if (QiscusPusherApi.getInstance().isConnected()){
                        QiscusPusherApi.getInstance().disconnect();
                    }

                    startSyncService();
                    startNetworkCheckerService();
                    //ProcessLifecycleOwner.get().getLifecycle().addObserver(QiscusActivityCallback.INSTANCE);
                    ProcessLifecycleOwner.get().getLifecycle().addObserver(BackgroundForegroundListener.INSTANCE);
                }, throwable -> {
                    if (QiscusPusherApi.getInstance().isConnected()){
                        QiscusPusherApi.getInstance().disconnect();
                    }

                    QiscusErrorLogger.print(throwable);
                    QiscusApi.getInstance().reInitiateInstance();

                    // call refresh token
                    autoRefreshToken();

                    QiscusCore.setCacheMqttBrokerUrl(appComponent.getMqttBrokerUrl(), false);
                    startSyncService();
                    startNetworkCheckerService();
                    //ProcessLifecycleOwner.get().getLifecycle().addObserver(QiscusActivityCallback.INSTANCE);
                    ProcessLifecycleOwner.get().getLifecycle().addObserver(BackgroundForegroundListener.INSTANCE);
                });

    }

    private static void applyBrokerConfig(QiscusAppConfig appConfig) {
        if (!appConfig.getBrokerLBURL().isEmpty() &&
                QiscusServiceUtil.isValidUrl(appConfig.getBrokerLBURL())) {
            appComponent.setBaseURLLB(appConfig.getBrokerLBURL());
            appComponent.getLocalDataManager()
                    .setURLLB(appConfig.getBrokerLBURL());
        }

        if (!appConfig.getBrokerURL().isEmpty()) {

            String oldMqttBrokerUrl = appComponent.getMqttBrokerUrl();
            String newMqttBrokerUrl = String.format("ssl://%s:1885",
                    appConfig.getBrokerURL());

            if (!oldMqttBrokerUrl.equals(newMqttBrokerUrl)) {
                appComponent.setMqttBrokerUrl(newMqttBrokerUrl);
                QiscusCore.setCacheMqttBrokerUrl(newMqttBrokerUrl, false);
            } else {
                QiscusCore.setCacheMqttBrokerUrl(appComponent.getMqttBrokerUrl(), false);
            }
        }
    }

    /**
     * Stores enable_realtime and the realtime transport fields. For an app on "phoenix" sdk-api
     * sends enable_realtime=false (so SDKs without Phoenix poll /sync instead of reaching a
     * broker); this SDK speaks Phoenix, so realtime stays on when the gateway is usable.
     */
    private static void applyRealtimeTransportConfig(QiscusAppConfig appConfig) {
        RealtimeTransportMode configured = RealtimeTransportMode.fromConfig(appConfig.getRealtimeTransport());
        appComponent.setEnableRealtime(RealtimeTransportMode.realtimeEnabled(
                appConfig.getEnableRealtime(), configured, appConfig.getRealtimeUrl()));
        appComponent.setRealtimeTransport(appConfig.getRealtimeTransport());
        appComponent.setRealtimeUrl(appConfig.getRealtimeUrl());
        QiscusPusherApi.getInstance().onRealtimeConfigChanged();
    }

    private static final int RELOAD_CONFIG_MAX_ATTEMPTS = 3;
    private static final long RELOAD_CONFIG_RETRY_MS = 15000L;

    /**
     * Reloads /config after the realtime gateway announced {@code transport_changed}, and applies
     * only what a transport switch needs: the broker (an app coming back from "phoenix" gets its
     * real broker again), enable_realtime and the realtime transport fields. Unlike the initial
     * config load it never tears down a healthy connection when the request fails; it retries a
     * few times instead.
     *
     * <p>
     * One reload at a time: a request that arrives while one is running runs right after it.
     * The answer is applied on the main thread (where the MQTT callbacks run), only while a user
     * is still logged in, and only when realtime_transport is a known value: an sdk-api pod whose
     * route table is not loaded answers "unknown" with realtime off, which must not switch a
     * working Phoenix client off (it counts as a failed attempt instead).
     *
     * @param onApplied called on the main thread once the new transport fields are stored
     */
    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public static void reloadRealtimeConfig(Runnable onApplied) {
        if (!realtimeReloadInFlight.compareAndSet(false, true)) {
            pendingRealtimeReload = onApplied;
            return;
        }
        reloadRealtimeConfig(onApplied, 1);
    }

    private static final java.util.concurrent.atomic.AtomicBoolean realtimeReloadInFlight =
            new java.util.concurrent.atomic.AtomicBoolean();
    private static volatile Runnable pendingRealtimeReload;

    private static void reloadRealtimeConfig(Runnable onApplied, int attempt) {
        if (!hasSetupUser()) {
            finishRealtimeReload(false);
            return;
        }
        QiscusApi.getInstance()
                .getAppConfig()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(appConfig -> {
                    if (!hasSetupUser()) {
                        finishRealtimeReload(false); // logged out meanwhile
                        return;
                    }
                    if (!appConfig.isRealtimeTransportKnown()) {
                        QiscusLogger.print("QiscusCore", "Realtime config reload: transport not known yet");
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
                    QiscusErrorLogger.print(throwable);
                    retryRealtimeReload(onApplied, attempt);
                });
    }

    private static void retryRealtimeReload(Runnable onApplied, int attempt) {
        if (attempt < RELOAD_CONFIG_MAX_ATTEMPTS && hasSetupUser()) {
            QiscusAndroidUtil.runOnBackgroundThread(
                    () -> reloadRealtimeConfig(onApplied, attempt + 1), RELOAD_CONFIG_RETRY_MS);
        } else {
            finishRealtimeReload(true);
        }
    }

    private static void finishRealtimeReload(boolean runPending) {
        Runnable pending = pendingRealtimeReload;
        pendingRealtimeReload = null;
        realtimeReloadInFlight.set(false);
        if (runPending && pending != null && hasSetupUser()) {
            reloadRealtimeConfig(pending);
        }
    }

    /**
     * Use this method to start sync service from qiscus
     */

    public static void startSyncService() {
        appComponent.setSyncServiceDisabled(false);
        checkAppIdSetup();
        Application appInstance = QiscusCore.getApps();
        if (BuildVersionUtil.isOreoLower()) {
            try {
                appInstance.getApplicationContext()
                        .startService(new Intent(appInstance.getApplicationContext(), QiscusSyncService.class));
            } catch (IllegalStateException e) {
                //Prevent crash because trying to start service while application on background
                QiscusErrorLogger.print(e);
            } catch (RuntimeException e) {
                //Prevent crash because trying to start service while application on background
                QiscusErrorLogger.print(e);
            }
        } else {
            try {
                appInstance.getApplicationContext()
                        .startService(new Intent(appInstance.getApplicationContext(), QiscusSyncJobService.class));
            } catch (IllegalStateException e) {
                //Prevent crash because trying to start service while application on background
                QiscusErrorLogger.print(e);
            } catch (RuntimeException e) {
                //Prevent crash because trying to start service while application on background
                QiscusErrorLogger.print(e);
            }
        }
    }

    /**
     * Use this method to stop sync service from qiscus
     *
     * @WARNING : when this method used, we can't restart mqtt automatically if there
     * are any problem, and we can't get message from sync if mqtt down
     */

    public static void stopSyncService() {
        appComponent.setSyncServiceDisabled(true);
        if (BuildVersionUtil.isOreoLower()) {
            try {
                getApps().getApplicationContext()
                        .stopService(new Intent(getApps().getApplicationContext(), QiscusSyncService.class));
            } catch (RuntimeException e) {
                //Prevent runtime crash because trying to stop service
                appComponent.setSyncServiceDisabled(false);
                QiscusErrorLogger.print(e);
            }
            catch (Exception e) {
                //Prevent crash because trying to stop service
                appComponent.setSyncServiceDisabled(false);
                QiscusErrorLogger.print(e);
            }
        } else {
            try {
                getApps().getApplicationContext()
                        .stopService(new Intent(getApps().getApplicationContext(), QiscusSyncJobService.class));
            } catch (RuntimeException e) {
                //Prevent runtime crash because trying to stop service
                appComponent.setSyncServiceDisabled(false);
                QiscusErrorLogger.print(e);
            } catch (Exception e) {
                //Prevent crash because trying to stop service
                appComponent.setSyncServiceDisabled(false);
                QiscusErrorLogger.print(e);
            }
        }
    }

    /**
     * start network checker job service if in oreo or higher
     */
    private static void startNetworkCheckerService() {
        if (appComponent.getAppServer() != null) {
            if (BuildVersionUtil.isOreoOrHigher()) {
                QiscusNetworkCheckerJobService.scheduleJob(getApps());
            }
        }else{
            EventBus.getDefault().post((QiscusInitWithCustomServerEvent.notSetup));
        }
    }

    /**
     * Use this method if we need application context instance
     *
     * @return Your application instance
     */
    public static Application getApps() {
        checkAppIdSetup();
        return appComponent.getApplication();
    }

    /**
     * AppId checker
     *
     * @throws RuntimeException
     */
    public static void checkAppIdSetup() throws RuntimeException {
        if (appComponent.getAppServer() == null) {
            throw new RuntimeException("Please init Qiscus with your app id before!");
        }
    }

    /**
     * Accessor to get current qiscus app id
     *
     * @return Current app id
     */
    public static String getAppId() {
        checkAppIdSetup();
        return appComponent.getAppId();
    }

    /**
     * Accessor to get current VersionSDK
     *
     * @return Current VersionSDK
     */
    public static Boolean getIsBuiltIn() {
        return appComponent.getIsBuiltIn();
    }

    /**
     * Accessor to get current qiscus app server
     *
     * @return Current qiscus app server
     */
    public static String getAppServer() {
        checkAppIdSetup();
        return appComponent.getAppServer();
    }

    /**
     * isEnableMqttLB
     * Checker for enable or disable own MQTT Load Balancer
     *
     * @return boolean
     */
    public static boolean isEnableMqttLB() {
        checkAppIdSetup();
        return appComponent.getEnableMqttLB();
    }

    /**
     * enableEventReport
     * Checker for enable or disable EventReport
     *
     * @return boolean
     */
    public static boolean getEnableEventReport() {
        return appComponent.getEnableEventReport();
    }

    /**
     * enableRealtime
     * Checker for enable or disable Realtime
     *
     * @return boolean
     */
    public static boolean getEnableRealtime() {
        return appComponent.getEnableRealtime();
    }

    /**
     * Realtime transport the server selected for this app (/config realtime_transport).
     *
     * @return the configured mode; MQTT unless the server said "both" or "phoenix"
     */
    public static RealtimeTransportMode getRealtimeTransportMode() {
        return RealtimeTransportMode.fromConfig(appComponent.getRealtimeTransport());
    }

    /**
     * @return the Phoenix gateway wss:// url from /config, empty when the server sent none
     */
    public static String getRealtimeUrl() {
        return appComponent.getRealtimeUrl();
    }

    public static void setEnableDisableRealtime(Boolean enableDisableRealtime){
        appComponent.setEnableRealtime(enableDisableRealtime);
    }

    /**
     * enableSync
     * Checker for enable or disable sync
     *
     * @return boolean
     */
    public static boolean getEnableSync() {
        return appComponent.getEnableSync();
    }

    /**
     * enableSync
     * Checker for enable or disable sync
     *
     * @return boolean
     */
    public static boolean getEnableSyncEvent() {
        return appComponent.getEnableSyncEvent();
    }

    /**
     * syncServiceDisabled
     * Checker for know if we force stop the sync service
     *
     * @return boolean
     */

    public static Boolean isSyncServiceDisabledManually() {
        return appComponent.getSyncServiceDisabled();
    }


    /**
     * autoRefreshToken
     *
     * @return boolean
     */

    public static Boolean isAutoRefreshToken() {
        return appComponent.getAutoRefreshToken();
    }

    /**
     * openRealtimeConnection
     * Open realtime connection (manual)
     *
     * @return boolean
     */
    public static Boolean openRealtimeConnection(){
        if (QiscusCore.hasSetupUser() && QiscusAndroidUtil.isNetworkAvailable() && QiscusCore.getEnableRealtime()) {
            getLocalDataManager().setEnableDisableRealtimeManually(true);
            QiscusPusherApi.getInstance().restartConnection();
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
    public static Boolean closeRealtimeConnection(){
        if (QiscusCore.hasSetupUser()) {
            QiscusPusherApi.getInstance().disconnect();
            getLocalDataManager().setEnableDisableRealtimeManually(false);
            return true;
        } else {
            return false;
        }

    }

    public static Boolean getStatusRealtimeEnableDisable(){
        return getLocalDataManager().getEnableDisableRealtimeManually();
    }

    /**
     * Accessor to get current mqtt broker url
     *
     * @return Current mqtt broker url
     */
    public static String getMqttBrokerUrl() {
        checkAppIdSetup();
        appComponent.getLocalDataManager()
                .setMqttBrokerUrl(appComponent.getMqttBrokerUrl());

        return isEnableMqttLB() ?  appComponent.getLocalDataManager()
                .getMqttBrokerUrl() : appComponent.getMqttBrokerUrl();
    }

    /**
     * Accessor to get current usernameMQTT
     *
     * @return Current usernameMQTT
     */
    public static String getUserNameMQTT() {
        return appComponent.getUsernameMQTT();
    }

    /**
     * Accessor to set usernameMQTT
     *
     */
    public static void setUserNameMQTT(String userNameMQTT) {
         appComponent.setUsernameMQTT(userNameMQTT);
         appComponent.setMqttLoginFromApp();
    }

    /**
     * Accessor to set passwordMQTT
     *
     */
    public static void setPasswordMQTT(String passwordMQTT) {
        appComponent.setPaswwordMQTT(passwordMQTT);
        appComponent.setMqttLoginFromApp();
    }

    /**
     * Accessor to get current passwordMQTT
     *
     * @return Current paswwordMQTT
     */
    public static String getPasswordMQTT() {
        return appComponent.getPasswordMQTT();
    }

    /**
     * The user's MQTT topic id from mqtt_config (realtime_id): the user topics are
     * {@code <realtime_id>/c}, {@code /n} and {@code /update} instead of {@code <token>/...}.
     * Empty when the server sends none (mode "old"): the user topics keep the token.
     *
     * @return Current realtime id, or empty
     */
    public static String getRealtimeIdMQTT() {
        return appComponent.getRealtimeIdMQTT();
    }

    /**
     * Sets the user's MQTT topic id (realtime_id). Only the SDK sets it, together with the
     * mqtt_config login it came with.
     */
    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public static void setRealtimeIdMQTT(String realtimeIdMQTT) {
        appComponent.setRealtimeIdMQTT(realtimeIdMQTT);
    }

    // the user token and the per-user MQTT login change together under this lock
    private static final Object MQTT_LOGIN_LOCK = new Object();

    /**
     * The MQTT login (username, password, realtime_id) read together.
     */
    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public static QiscusMQTT getMqttLogin() {
        return appComponent.getMqttLogin();
    }

    /**
     * Stores the mqtt_config login of a shared account (no realtime_id, mode "old"). Not tied to
     * a user token, so it is stored as the answer arrives, as before.
     */
    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public static void storeSharedMqttConfigLogin(QiscusMQTT mqtt) {
        appComponent.setMqttConfigLogin(mqtt.getUsernameMQTT(), mqtt.getPasswordMQTT(), "");
    }

    /**
     * Stores a per-user mqtt_config login (it has a realtime_id) only while the user token is still
     * the one mqtt_config was asked with: an answer for an older token would log in and subscribe
     * with a login and realtime_id the broker no longer accepts.
     *
     * @return false when the token changed meanwhile (nothing stored)
     */
    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public static boolean storePerUserMqttConfigLogin(QiscusMQTT mqtt, String requestToken) {
        synchronized (MQTT_LOGIN_LOCK) {
            if (!hasSetupUser() || requestToken == null || !requestToken.equals(getToken())) {
                return false;
            }
            appComponent.setMqttConfigLogin(mqtt.getUsernameMQTT(), mqtt.getPasswordMQTT(),
                    mqtt.getRealtimeId());
            return true;
        }
    }

    /**
     * Forgets an MQTT login that belongs to one user token (mqtt_config sent a realtime_id), so the
     * next connect asks mqtt_config again: after the token changes the broker refuses the old login
     * and realtime_id changes too. A login without realtime_id (mode "old": the app's shared
     * account, or one the app set itself) is kept, as before.
     *
     * @return true when a per-user login was forgotten
     */
    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public static boolean clearPerUserMqttLogin() {
        return appComponent != null && appComponent.clearMqttConfigLogin(true);
    }

    /**
     * The broker refused the login: forgets it when it came from mqtt_config (per-user, or the
     * shared account of mode "old", which may have been rotated or switched to mode "new"), so the
     * next connect asks mqtt_config again. A login the app set itself is kept.
     *
     * @return true when a login was forgotten
     */
    @RestrictTo(RestrictTo.Scope.LIBRARY)
    public static boolean clearRefusedMqttLogin() {
        return appComponent != null && appComponent.clearMqttConfigLogin(false);
    }

    /**
     * Accessor to get current mqtt broker url
     *
     * @return Current mqtt broker url
     */
    public static String getBaseURLLB() {
        checkAppIdSetup();

        if ( appComponent.getLocalDataManager()
                .getURLLB() == null) {
            appComponent.getLocalDataManager()
                    .setURLLB(appComponent.getBaseURLLB());
        }

        return isEnableMqttLB() ?  appComponent.getLocalDataManager()
                .getURLLB() : appComponent.getBaseURLLB();
    }

    /**
     * this method is used if isEnableMqttLB() == true
     *
     * @param mqttBaseUrl
     */
    public static void setCacheMqttBrokerUrl(String mqttBaseUrl, boolean everConnected) {
        appComponent.getLocalDataManager()
                .setMqttBrokerUrl(mqttBaseUrl);
        appComponent.getLocalDataManager()
                .setWillGetNewNodeMqttBrokerUrl(everConnected);

    }

    /**
     * this is mechanism used by MQTT LB
     *
     * @return boolean
     */
    public static boolean willGetNewNodeMqttBrokerUrl() {
        return  appComponent.getLocalDataManager()
                .willGetNewNodeMqttBrokerUrl();
    }

    public static void setWillGetNewNodeMqttBrokerUrl(Boolean set) {
        appComponent.getLocalDataManager()
                .setWillGetNewNodeMqttBrokerUrl(set);
    }


    /**
     * Accessor to get current LocalDataManager
     *
     * @return current localDataManager
     */
    @Deprecated
    public static LocalDataManager getLocalDataManager() {
        checkAppIdSetup();
        return appComponent.getLocalDataManager();
    }

    /**
     * For checking is qiscus user has been setup
     *1
     * @return true if already setup, false if not yet
     */
    public static boolean hasSetupUser() {
        try {
            // ✅ Non-blocking reads
            String server = appComponent.getAppServer();
            if (server == null || server.isEmpty()) {
                return false;
            }

            QiscusCore.LocalDataManager ldm = appComponent.getLocalDataManager();
            return ldm != null && ldm.isLogged();

        } catch (IllegalArgumentException e) {
            return false;
        } catch (Exception e) {
            QiscusErrorLogger.print("Error checking user setup", e);
            return false;
        }

    }

    /**
     * For checking is client has been setupAppID
     *
     * @return true if already hasSetupAppID, false if not yet
     */
    public static boolean hasSetupAppID() {
        try {
            // ✅ Non-blocking read from volatile field
            String appServer = appComponent.getAppServer();
            return appServer != null && !appServer.isEmpty();

        } catch (IllegalArgumentException e) {
            // Component not initialized
            return false;
        } catch (Exception e) {
            QiscusErrorLogger.print("Error checking app setup", e);
            return false;
        }
    }

    /**
     * Accessor to get current qiscus user account
     *
     * @return Current qiscus user account
     */
    public static QiscusAccount getQiscusAccount() {
        checkUserSetup();
        return  appComponent.getLocalDataManager()
                .getAccountInfo();
    }

    /**
     * User Checker
     *
     * @throws RuntimeException
     */
    public static void checkUserSetup() throws RuntimeException {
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
    public static String getToken() {
        checkUserSetup();
        return  appComponent.getLocalDataManager()
                .getToken();
    }

    /**
     * Accessor to get current qiscus refresh token
     *
     * @return Current qiscus user refresh token
     */
    public static String getRefreshToken() {
        checkUserSetup();
        return  appComponent.getLocalDataManager()
                .getRefreshToken();
    }

    /**
     * Use this method to set new qiscus refresh token
     *
     * @param newToken the QiscusRefreshToken
     */
    public static void saveRefreshToken(QiscusRefreshToken newToken) {
        checkUserSetup();
        QiscusAccount account =  appComponent.getLocalDataManager()
                .getAccountInfo();
        account.setToken(newToken.getToken());
        account.setRefreshToken(newToken.getRefreshToken());
        account.setTokenExpiresAt(newToken.getTokenExpiresAt());
        appComponent.getLocalDataManager()
                .saveAccountInfo(account);

        QiscusPusherApi.getInstance().subsribeCommentAndNotification();

        QiscusAndroidUtil.runOnBackgroundThread(() -> {
            QiscusResendCommentHelper.cancelAll();
            QiscusResendCommentHelper.tryResendPendingComment();
        });

        QiscusApi.getInstance().sync()
                .doOnSubscribe(() -> {
                    EventBus.getDefault().post((QiscusSyncEvent.STARTED));
                    QiscusLogger.print("Sync started...");
                })
                .doOnCompleted(() -> {
                    EventBus.getDefault().post((QiscusSyncEvent.COMPLETED));
                    QiscusLogger.print("Sync completed...");
                    if (QiscusCore.getEnableSyncEvent()){
                        QiscusApi.getInstance().synchronizeEvent(QiscusEventCache.getInstance().getLastEventId())
                                .subscribeOn(Schedulers.io())
                                .subscribe(events -> {
                                }, QiscusErrorLogger::print);
                    }

                })
                .subscribeOn(Schedulers.io())
                .subscribe(QiscusPusherApi::handleReceivedComment, throwable -> {
                    QiscusErrorLogger.print(throwable);
                    EventBus.getDefault().post(QiscusSyncEvent.FAILED);
                    QiscusLogger.print("Sync failed...");
                });
    }

    /**
     * Get the current qiscus heartbeat duration
     *
     * @return Heartbeat duration in milliseconds
     */
    public static long getHeartBeat() {
        return  appComponent.getHeartBeat();
    }

    /**
     * Set the heartbeat of qiscus synchronization chat data. Default value is 500ms
     *
     * @param heartBeat Heartbeat duration in milliseconds
     */
    @Deprecated
    public static void setHeartBeat(long heartBeat) {
        checkAppIdSetup();
        appComponent.setHeartBeat((int) heartBeat);

    }

    /**
     * Get the current qiscus automaticheartbeat duration (default 30s)
     *
     * @return automaticHeartbeat duration in milliseconds
     */
    public static long getAutomaticHeartBeat() {
        return  appComponent.getAutomaticHeartBeat();
    }

    public static long getNetworkConnectionInterval(){
        return  appComponent.getNetworkConnectionInterval();
    }

    /**
     * Set the syncInterval of qiscus synchronization chat data. Default value is 500ms
     *
     * @param interval Heartbeat duration in milliseconds
     */
    public static void setSyncInterval(long interval) {
        checkAppIdSetup();
        appComponent.setHeartBeat((int) interval);
    }

    /**
     * Get current qiscus chat data store
     *
     * @return Singleton of qiscus data store
     */
    public static QiscusDataStore getDataStore() {
        return  appComponent.getDataStore();
    }

    /**
     * Use this method if you want to use your own data store implementation, e.g using Realm, your own table,
     * your own orm, etc
     *
     * @param dataStore Your own chat datastore
     */
    public static void setDataStore(QiscusDataStore dataStore) {
        //TODO ARIEF
        //QiscusCore.dataStore = dataStore;
        appComponent.setDataStore(dataStore);
    }

    /**
     * Use this method to get current qiscus chatting configuration, you can also modify it.
     *
     * @return Current qiscus chatting configuration
     */
    public static QiscusCoreChatConfig getChatConfig() {
        return config;
    }

    /**
     * Use this method set qiscus user. If user doesn't exist at your qiscus engine, He/She will be
     * registered automatically.
     *
     * @param userEmail The email or username of qiscus user
     * @param userKey   Qiscus user key
     * @return User builder
     */
    public static SetUserBuilder setUser(String userEmail, String userKey) {
        return new SetUserBuilder(userEmail, userKey);
    }

    /**
     * Use this method to set qiscus user with jwt token from your apps backend
     *
     * @param token the jwt token
     * @return observable of qiscus account
     */
    @Deprecated
    public static Observable<QiscusAccount> setUserAsObservable(String token) {
        return QiscusApi.getInstance()
                .login(token)
                .doOnNext(qiscusAccount -> {
                    if (QiscusCore.hasSetupUser()) {
                        appComponent.getLocalDataManager().saveAccountInfo(qiscusAccount);
                        configureFcmToken();
                    } else {
                        appComponent.getLocalDataManager().saveAccountInfo(qiscusAccount);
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
    public static Observable<QiscusAccount> setUserWithIdentityToken(String token) {
        return QiscusApi.getInstance()
                .setUserWithIdentityToken(token)
                .doOnNext(qiscusAccount -> {
                    if (QiscusCore.hasSetupUser()) {
                        appComponent.getLocalDataManager()
                                .saveAccountInfo(qiscusAccount);

                        configureFcmToken();
                    } else {
                        appComponent.getLocalDataManager()
                                .saveAccountInfo(qiscusAccount);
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
    public static void setUser(String token, SetUserListener listener) {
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
    public static void setUserWithIdentityToken(String token, SetUserListener listener) {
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
    public static Observable<QiscusAccount> updateUserAsObservable(String name, String avatarUrl, JSONObject extras) {
        return QiscusApi.getInstance().updateUser(name, avatarUrl, extras)
                .doOnNext(qiscusAccount -> {

                    if (qiscusAccount.getToken().isEmpty()) {
                        qiscusAccount.setToken(getQiscusAccount().getToken());
                    }
                    appComponent.getLocalDataManager()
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
    public static Observable<QiscusAccount> updateUser(String name, String avatarURL, JSONObject extras) {
        return QiscusApi.getInstance().updateUser(name, avatarURL, extras)
                .doOnNext(qiscusAccount -> {
                    if (qiscusAccount.getToken().isEmpty()) {
                        qiscusAccount.setToken(getQiscusAccount().getToken());
                    }
                    appComponent.getLocalDataManager()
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
    public static Observable<QiscusAccount> updateUserAsObservable(String name, String avatarUrl) {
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
    public static void updateUser(String name, String avatarUrl, JSONObject extras, SetUserListener listener) {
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
    public static void updateUser(String name, String avatarUrl, SetUserListener listener) {
        updateUser(name, avatarUrl, null, listener);
    }

    /**
     * Will return the exact apps name
     *
     * @return The apps name.
     */
    public static String getAppsName() {
        checkAppIdSetup();
        return appComponent.getApplication()
                .getApplicationInfo().loadLabel(
                        appComponent.getApplication().getPackageManager()
                ).toString();
    }

    /**
     * Needed to run something at main thread handler
     *
     * @return Main thread handler
     */
    public static Handler getAppsHandler() {
        checkAppIdSetup();
        return appComponent.getAppHandler();
    }

    public static JSONObject getCustomHeader() {
        return customHeader;
//        return appComponent.getCustomHeader();
    }

    /**
     * Use this method to set custom header
     *
     * @param customHeader custom header
     */
    public static void setCustomHeader(JSONObject customHeader) {
        QiscusCore.customHeader = customHeader;
        //appComponent.setCustomHeader(customHeader);
    }

    /**
     * @return current fcm token, null if not set
     */
    public static String getFcmToken() {
        return appComponent.getLocalDataManager().getFcmToken();
    }

    /**
     * Set the FCM token to configure push notification with firebase cloud messaging
     *
     * @param fcmToken the token
     */
    @Deprecated
    public static void setFcmToken(String fcmToken) {
        if (hasSetupUser() && getChatConfig().isEnableFcmPushNotification()) {
            QiscusApi.getInstance().registerFcmToken(fcmToken)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(aVoid -> {
                    }, throwable -> QiscusErrorLogger.print("SetFCMToken", throwable));
        }

        appComponent.getLocalDataManager()
                .setFcmToken(fcmToken);
    }

    /**
     * Set the FCM token to configure push notification with firebase cloud messaging
     *
     * @param token the token (fcmToken)
     */
    public static void registerDeviceToken(String token) {
        if (hasSetupUser() && getChatConfig().isEnableFcmPushNotification()) {
            QiscusApi.getInstance().registerDeviceToken(token)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(aVoid -> {
                    }, throwable -> QiscusErrorLogger.print("SetFCMToken", throwable));
        }

        QiscusCore.LocalDataManager localDataManager = appComponent.getLocalDataManager();
        if (localDataManager != null) {
            localDataManager.setFcmToken(token);
        }
    }

    /**
     * Set the FCM token to configure push notification with firebase cloud messaging
     *
     * @param token the token (fcmToken) & packageId
     */
    public static void registerDeviceToken(String token, String packageId) {
        if (hasSetupUser() && getChatConfig().isEnableFcmPushNotification()) {
            QiscusApi.getInstance().registerDeviceToken(token, packageId)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(aVoid -> {
                    }, throwable -> QiscusErrorLogger.print("SetFCMToken", throwable));
        }

        QiscusCore.LocalDataManager localDataManager = appComponent.getLocalDataManager();
        if (localDataManager != null) {
            localDataManager.setFcmToken(token);
        }
    }

    /**
     * Remove the FCM token
     *
     * @param token the token (fcmToken)
     */
    public static void removeDeviceToken(String token) {
        if (hasSetupUser()) {
            QiscusApi.getInstance().removeDeviceToken(token)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(aVoid -> {
                    }, throwable -> QiscusErrorLogger.print("SetFCMToken", throwable));
        }

        appComponent.getLocalDataManager()
                .setFcmToken(null);
    }

    private static void configureFcmToken() {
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
    public static boolean isOnForeground() {
      //  return QiscusActivityCallback.INSTANCE.isForeground();
        return BackgroundForegroundListener.INSTANCE.isForeground();
    }

    public static void setAppInForeground(){
        //QiscusActivityCallback.INSTANCE.setAppActiveOrForground();
        BackgroundForegroundListener.INSTANCE.setAppActiveOrForground();
    }

    /**
     * Needed to run something at background thread handler
     *
     * @return ScheduledExecutorService instance
     */
    public static ScheduledThreadPoolExecutor getTaskExecutor() {
        checkAppIdSetup();
        return appComponent.getTaskExecutor();
    }

    /**
     * all current qiscus refresh token, You can call this method when you get Unauthorized event for example.
     */

    public static void refreshToken(SetRefreshTokenListener listener) {
        if (hasSetupUser()) {
            QiscusPusherApi.getInstance().unsubsribeCommentAndNotification();

            QiscusAccount account = appComponent.getLocalDataManager()
                    .getAccountInfo();
            QiscusApi.getInstance().refreshToken(account.getEmail(), account.getRefreshToken())
                    .doOnNext(QiscusCore::saveRefreshToken)
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(refreshToken -> {
                        if (listener != null) listener.onSuccess(refreshToken);
                    }, throwable -> {
                        if (listener != null) listener.onError(throwable);
                    });
        }
    }

    private static void autoRefreshToken() {
        if (isValidToRefreshToken(
                appComponent.getLocalDataManager()
                        .getAccountInfo())
        ) {
            QiscusAndroidUtil.runOnBackgroundThread(() ->
                    refreshToken(new SetRefreshTokenListener() {
                        @Override
                        public void onSuccess(QiscusRefreshToken refreshToken) {
                            QiscusLogger.print(
                                    "AutoRefreshToken", refreshToken != null ? "success" : "failed"
                            );
                        }

                        @Override
                        public void onError(Throwable throwable) {
                            QiscusErrorLogger.print(throwable);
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

    private static boolean isValidToRefreshToken(QiscusAccount account) {
        if (account.getTokenExpiresAt().isEmpty()) {
            return false;
        }else{
            Date expiredAt = QiscusDateUtil.getDateTimeSdf(account.getTokenExpiresAt());
            return DateUtils.isToday(expiredAt.getTime())
                    || QiscusDateUtil.isBeforeADaySdf(expiredAt.getTime())
                    || QiscusDateUtil.isPassingDateTimeSdf(expiredAt.getTime());
        }
    }

    public static void clearUser() {
        if (hasSetupUser()) {
            if (appComponent.getEnableRefreshToken()) {
                QiscusAccount account = appComponent.getLocalDataManager()
                        .getAccountInfo();
                QiscusApi.getInstance().logout(account.getEmail(), account.getToken())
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

    public static void clearData(){
        QiscusCore.setUserNameMQTT("");
        QiscusCore.setPasswordMQTT("");
        QiscusCore.setRealtimeIdMQTT("");
        if (BuildVersionUtil.isOreoOrHigher()) {
            JobScheduler jobScheduler = (JobScheduler) appComponent.getApplication()
                    .getSystemService(Context.JOB_SCHEDULER_SERVICE);

            if (jobScheduler != null) {
                jobScheduler.cancelAll();
            }
        }
        appComponent.getLocalDataManager().clearData();
        appComponent.getDataStore().clear();

        QiscusCacheManager.getInstance().clearData();
        EventBus.getDefault().post(QiscusUserEvent.LOGOUT);
    }

    /**
     * Set the custom key for the database.
     * The key length must be at least 8 characters.
     *
     * @param key The custom key for the database
     */
    public static void setCustomKey(String key) {
        appComponent.setCustomKey(key);
    }

    public interface SetUserListener {
        /**
         * Called if saving user succeed
         *
         * @param qiscusAccount Saved qiscus account
         */
        void onSuccess(QiscusAccount qiscusAccount);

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

    public static class LocalDataManager {
        private SharedPreferences sharedPreferences;
        private final Gson gson;
        private String token;
        private String refreshToken;

        public LocalDataManager(Application application) {
            SharedPreferences sharedPreferencesOld  = application.getSharedPreferences("qiscus.cfg", Context.MODE_PRIVATE);

            try {
                String sharedPrefsFile = JupukData.getFileName();
                boolean isActive = false;

                if (isActive) {
                    sharedPreferences = EncryptedSharedPreferences.create(
                            sharedPrefsFile,
                            JupukData.getFileKey(),
                            application.getApplicationContext(),
                            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                    );

                } else {
                    MasterKey masterKey = new MasterKey.Builder(application.getApplicationContext(), JupukData.getFileKey())
                            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                            .build();

                    sharedPreferences = EncryptedSharedPreferences.create(application.getApplicationContext(),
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

        private void saveAccountInfo(QiscusAccount qiscusAccount) {
            try {
                JSONObject data = new JSONObject(qiscusAccount.toString().substring(13));
                sharedPreferences.edit().putString("cached_account", data.toString()).apply();
            } catch (JSONException e) {
                sharedPreferences.edit().putString("cached_account", gson.toJson(qiscusAccount)).apply();
                e.printStackTrace();
            }

            synchronized (MQTT_LOGIN_LOCK) {
                String oldToken = getToken();
                String newToken = qiscusAccount.getToken();
                setToken(newToken);
                // also from "" (login after logout): a late answer for the previous user's
                // token may have stored that user's login while it was logging out
                if (newToken != null && !newToken.equals(oldToken)) {
                    // a new user token (login, refresh): its MQTT login and realtime_id are new
                    // too. Cleared after setToken, so a mqtt_config answer for the old token that
                    // lands meanwhile is either refused (token changed) or cleared here.
                    clearPerUserMqttLogin();
                }
            }
            setRefreshToken(qiscusAccount.getRefreshToken());
        }

        private QiscusAccount getAccountInfo() {
            QiscusAccount qiscusAccount = new QiscusAccount();
            try {
                JSONObject jsonObject = new JSONObject(sharedPreferences.getString("cached_account", ""));
                if (jsonObject.has("avatar")) {
                    qiscusAccount.setAvatar(jsonObject.optString("avatar", ""));
                }
                if (jsonObject.has("email")) {
                    qiscusAccount.setEmail(jsonObject.optString("email", ""));
                }
                if (jsonObject.has("id")) {
                    qiscusAccount.setId(jsonObject.optInt("id", 0));
                }
                if (jsonObject.has("token")) {
                    qiscusAccount.setToken(jsonObject.optString("token", ""));
                }
                if (jsonObject.has("refresh_token")) {
                    qiscusAccount.setRefreshToken(jsonObject.optString("refresh_token", ""));
                }
                if (jsonObject.has("token_expires_at")) {
                    qiscusAccount.setTokenExpiresAt(jsonObject.optString("token_expires_at", ""));
                }
                if (jsonObject.has("username")) {
                    qiscusAccount.setUsername(jsonObject.optString("username", ""));
                }

                if (jsonObject.has("extras")) {
                    if (jsonObject.optJSONObject("extras").toString().contains("nameValuePairs")) {
                        //migration from latest
                        qiscusAccount.setExtras(jsonObject.optJSONObject("extras").getJSONObject("nameValuePairs"));
                    } else {
                        qiscusAccount.setExtras(jsonObject.optJSONObject("extras"));
                    }
                }
            } catch (JSONException e) {
                e.printStackTrace();
            }
            return qiscusAccount;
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

        private void clearData() {
            sharedPreferences.edit().clear().apply();
            setToken("");
            setRefreshToken("");
        }
    }

    public static class SetUserBuilder {
        private String email;
        private String password;
        private String username;
        private String avatarUrl;
        private JSONObject extras;

        private SetUserBuilder(String email, String password) {
            this.email = email;
            this.password = password;
            this.username = email;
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
        public Observable<QiscusAccount> save() {
            return QiscusApi.getInstance()
                    .setUser(email, password, username, avatarUrl, extras)
                    .doOnNext(qiscusAccount -> {
                        if (QiscusCore.hasSetupUser()) {
                            appComponent.getLocalDataManager()
                                    .saveAccountInfo(qiscusAccount);

                            configureFcmToken();
                        } else {
                            appComponent.getLocalDataManager()
                                    .saveAccountInfo(qiscusAccount);
                            configureFcmToken();
                            EventBus.getDefault().post(QiscusUserEvent.LOGIN);
                        }
                    });
        }
    }
}