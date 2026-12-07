package com.qiscus.sdk.chat.core.data.remote.phoenix;

import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/**
 * OkHttp websocket (already a dependency of the SDK, no new library). Heartbeats are done by the
 * Phoenix protocol, so OkHttp's own ping is off and the read timeout is disabled.
 */
public final class OkHttpPhoenixTransport implements PhoenixTransport {
    private final WebSocket webSocket;

    private OkHttpPhoenixTransport(WebSocket webSocket) {
        this.webSocket = webSocket;
    }

    public static final class OkHttpFactory implements Factory {
        private final OkHttpClient client;

        public OkHttpFactory() {
            this.client = new OkHttpClient.Builder()
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(0, TimeUnit.MILLISECONDS)
                    .build();
        }

        @Override
        public PhoenixTransport open(String url, final Listener listener) {
            Request request = new Request.Builder().url(url).build();
            WebSocket socket = client.newWebSocket(request, new WebSocketListener() {
                @Override
                public void onOpen(WebSocket webSocket, Response response) {
                    listener.onOpen();
                }

                @Override
                public void onMessage(WebSocket webSocket, String text) {
                    listener.onMessage(text);
                }

                @Override
                public void onClosing(WebSocket webSocket, int code, String reason) {
                    try {
                        webSocket.close(code, reason);
                    } catch (IllegalArgumentException e) {
                        // reserved codes (1005, 1006, ...) cannot be sent back: close normally
                        webSocket.close(1000, null);
                    }
                }

                @Override
                public void onClosed(WebSocket webSocket, int code, String reason) {
                    listener.onClosed(code, reason);
                }

                @Override
                public void onFailure(WebSocket webSocket, Throwable t, Response response) {
                    listener.onFailure(t);
                }
            });
            return new OkHttpPhoenixTransport(socket);
        }
    }

    @Override
    public boolean send(String text) {
        return webSocket.send(text);
    }

    @Override
    public void close(int code, String reason) {
        webSocket.close(code, reason);
    }
}
