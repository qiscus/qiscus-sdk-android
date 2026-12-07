package com.qiscus.sdk.chat.core.data.remote;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Remembers the last {@code capacity} ids (least recently added dropped first). Used to drop a
 * comment that arrives on both realtime transports while "both" switches from MQTT to Phoenix.
 */
final class RecentIds {
    private final Map<String, Boolean> ids;

    RecentIds(final int capacity) {
        ids = new LinkedHashMap<String, Boolean>(16, 0.75f, false) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                return size() > capacity;
            }
        };
    }

    /**
     * @return true when the id was not seen yet (and remembers it), false for a repeat; a null or
     * empty id is never treated as a repeat
     */
    synchronized boolean add(String id) {
        if (id == null || id.isEmpty()) {
            return true;
        }
        return ids.put(id, Boolean.TRUE) == null;
    }
}
