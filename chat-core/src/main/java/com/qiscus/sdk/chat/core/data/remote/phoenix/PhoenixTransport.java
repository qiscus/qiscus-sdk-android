package com.qiscus.sdk.chat.core.data.remote.phoenix;

/**
 * One websocket connection. Implemented over OkHttp in production and by a fake in tests.
 */
public interface PhoenixTransport {

    interface Listener {
        void onOpen();

        void onMessage(String text);

        /** Closed by either side (normal close, or max age close from the server). */
        void onClosed(int code, String reason);

        void onFailure(Throwable t);
    }

    interface Factory {
        /**
         * Opens a websocket to {@code url}. No Origin header is sent: the gateway checks Origin
         * against its allow list and mobile clients are not browsers.
         */
        PhoenixTransport open(String url, Listener listener);
    }

    boolean send(String text);

    void close(int code, String reason);
}
