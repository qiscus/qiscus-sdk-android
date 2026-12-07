package com.qiscus.sdk.chat.core.data.model;

import androidx.annotation.NonNull;

public class QiscusAppConfig  {

    private String baseURL;
    private String brokerLBURL;
    private String brokerURL;
    private Boolean enableEventReport;
    private Integer syncInterval;
    private Integer syncOnConnect;
    private Boolean enableRealtime;
    private Boolean enableRealtimeCheck;
    private Integer networkConnectionInterval;
    private Boolean enableSync;
    private Boolean enableSyncEvent;

    private Boolean autoRefreshToken;

    private Boolean enableRefreshToken;
    // Phoenix realtime gateway: "mqtt" (default) | "both" | "phoenix", and its wss:// url
    private String realtimeTransport = "mqtt";
    private String realtimeUrl = "";
    // false when the server sent no realtime_transport or one we do not know, e.g. "unknown"
    // from an sdk-api pod whose route table is not loaded yet
    private boolean realtimeTransportKnown;

    public QiscusAppConfig() {
        super();
    }

    @NonNull
    @Override
    public String toString() {
        return super.toString();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;

        QiscusAppConfig that = (QiscusAppConfig) o;

        if (!baseURL.equals(that.baseURL)) return false;
        if (!brokerLBURL.equals(that.brokerLBURL)) return false;
        if (!brokerURL.equals(that.brokerURL)) return false;
        if (!enableEventReport.equals(that.enableEventReport)) return false;
        if (!enableRealtime.equals(that.enableRealtime)) return false;
        if (!syncInterval.equals(that.syncInterval)) return false;
        if (!networkConnectionInterval.equals(that.networkConnectionInterval)) return false;
        if (!enableRealtimeCheck.equals(that.enableRealtimeCheck)) return false;
        if (!enableSync.equals(that.enableSync)) return false;
        if (!enableSyncEvent.equals(that.enableSyncEvent)) return false;
        if (!autoRefreshToken.equals(that.autoRefreshToken)) return false;
        if (!enableRefreshToken.equals(that.enableRefreshToken)) return false;
        if (!java.util.Objects.equals(realtimeTransport, that.realtimeTransport)) return false;
        if (!java.util.Objects.equals(realtimeUrl, that.realtimeUrl)) return false;
        return syncOnConnect.equals(that.syncOnConnect);
    }

    @Override
    public int hashCode() {
        int result = baseURL.hashCode();
        result = 31 * result + brokerLBURL.hashCode();
        result = 31 * result + brokerURL.hashCode();
        result = 31 * result + enableEventReport.hashCode();
        result = 31 * result + enableRealtime.hashCode();
        result = 31 * result + syncInterval.hashCode();
        result = 31 * result + syncOnConnect.hashCode();
        result = 31 * result + enableRealtimeCheck.hashCode();
        result = 31 * result + networkConnectionInterval.hashCode();
        result = 31 * result + enableSync.hashCode();
        result = 31 * result + enableSyncEvent.hashCode();
        result = 31 * result + autoRefreshToken.hashCode();
        result = 31 * result + enableRefreshToken.hashCode();
        result = 31 * result + java.util.Objects.hashCode(realtimeTransport);
        result = 31 * result + java.util.Objects.hashCode(realtimeUrl);
        return result;
    }

    /**
     * @return "mqtt", "both" or "phoenix"; never null, "mqtt" when the server sent nothing usable
     */
    public String getRealtimeTransport() {
        return realtimeTransport;
    }

    public void setRealtimeTransport(String realtimeTransport) {
        this.realtimeTransport = realtimeTransport;
    }

    /**
     * @return the Phoenix gateway wss:// url, or an empty string when absent or not wss://
     */
    public String getRealtimeUrl() {
        return realtimeUrl;
    }

    public void setRealtimeUrl(String realtimeUrl) {
        this.realtimeUrl = realtimeUrl;
    }

    /**
     * @return true when realtime_transport was exactly one of mqtt, both or phoenix
     */
    public boolean isRealtimeTransportKnown() {
        return realtimeTransportKnown;
    }

    public void setRealtimeTransportKnown(boolean realtimeTransportKnown) {
        this.realtimeTransportKnown = realtimeTransportKnown;
    }



    public String getBaseURL() {
        return baseURL;
    }

    public void setBaseURL(String baseURL) {
        this.baseURL = baseURL;
    }

    public String getBrokerLBURL() {
        return brokerLBURL;
    }

    public void setBrokerLBURL(String brokerLBURL) {
        this.brokerLBURL = brokerLBURL;
    }

    public String getBrokerURL() {
        return brokerURL;
    }

    public void setBrokerURL(String brokerURL) {
        this.brokerURL = brokerURL;
    }

    public Boolean getEnableEventReport() {
        return enableEventReport;
    }

    public void setEnableEventReport(Boolean enableEventReport) {
        this.enableEventReport = enableEventReport;
    }

    public Integer getSyncInterval() {
        return syncInterval;
    }

    public void setSyncInterval(Integer syncInterval) {
        this.syncInterval = syncInterval;
    }

    public Integer getSyncOnConnect() {
        return syncOnConnect;
    }

    public void setSyncOnConnect(Integer syncOnConnect) {
        this.syncOnConnect = syncOnConnect;
    }

    public Boolean getEnableRealtime() {
        return enableRealtime;
    }

    public void setEnableRealtime(Boolean enableRealtime) {
        this.enableRealtime = enableRealtime;
    }

    public Boolean getEnableRealtimeCheck() {
        return enableRealtimeCheck;
    }

    public void setEnableRealtimeCheck(Boolean enableRealtimeCheck) {
        this.enableRealtimeCheck = enableRealtimeCheck;
    }

    // refresh token
    public Boolean getAutoRefreshToken() {
        return autoRefreshToken;
    }

    public void setAutoRefreshToken(Boolean autoRefreshToken) {
        this.autoRefreshToken = autoRefreshToken;
    }

    public Boolean getIsEnableRefreshToken() {
        return enableRefreshToken;
    }

    public void setIsEnableRefreshToken(Boolean enableRefreshToken) {
        this.enableRefreshToken = enableRefreshToken;
    }

    public Integer getNetworkConnectionInterval() {
        return networkConnectionInterval;
    }

    public void setNetworkConnectionInterval(Integer networkConnectionInterval) {
        this.networkConnectionInterval = networkConnectionInterval;
    }

    public Boolean getEnableSync() {
        return enableSync;
    }

    public void setEnableSync(Boolean enableSync) {
        this.enableSync = enableSync;
    }

    public Boolean getEnableSyncEvent() {
        return enableSyncEvent;
    }

    public void setEnableSyncEvent(Boolean enableSyncEvent) {
        this.enableSyncEvent = enableSyncEvent;
    }


}
