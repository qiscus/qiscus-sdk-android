package com.qiscus.sdk.chat.core.data.remote;

/**
 * Emitted by {@link QiscusApi#sendMessage} / {@link QiscusApi#postComment} for a reply to a
 * system_event message, which the server does not accept. Not retryable: a pending message that
 * fails with it is marked failed instead of being resent.
 */
public class QiscusReplyNotAllowedException extends IllegalArgumentException {
    public QiscusReplyNotAllowedException(String message) {
        super(message);
    }
}
