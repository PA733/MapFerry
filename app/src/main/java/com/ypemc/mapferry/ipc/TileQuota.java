package com.ypemc.mapferry.ipc;

import java.util.EnumMap;
import java.util.Map;

import com.ypemc.mapferry.core.Provider;

/** Tile starts only. Search and navigation do not wait on this queue. */
final class TileQuota {
    // Leave headroom for the account's other requests. AMap returned 10021
    // during short bursts at 350 ms spacing on the reference device.
    private static final int AMAP_INTERVAL_MS = 510;
    private static final int BAIDU_INTERVAL_MS = 375;
    private record Pause(long version, long until) {}
    private final Map<Provider, Long> starts = new EnumMap<>(Provider.class);
    private final Map<Provider, Pause> pauses = new EnumMap<>(Provider.class);

    synchronized long reserve(Provider provider, long now) {
        long earliest = starts.getOrDefault(provider, 0L);
        if (earliest > now) return earliest - now;
        starts.put(provider, now + (provider == Provider.AMAP ? AMAP_INTERVAL_MS : BAIDU_INTERVAL_MS));
        return 0;
    }

    synchronized boolean coolingDown(Provider provider, long version, long now) {
        Pause pause = pauses.get(provider);
        return pause != null && pause.version == version && now < pause.until;
    }

    synchronized boolean reject(Provider provider, long version, long now, int code) {
        // A burst of identical unauthorized requests cannot repair a missing API permission.
        long delay = switch (code) {
            case 101, 200, 201, 202, 203, 210, 211, 220, 230, 240, 301, 302,
                    10001, 10003, 10005, 10007, 10009, 10012, 10013, 10029 -> 60_000;
            case 401, 402, 429, 10004, 10014, 10019, 10020, 10021 -> 1_250;
            default -> 0;
        };
        if (delay == 1250) {
            starts.put(provider, now + delay);
            return true;
        }
        if (delay > 0) pauses.put(provider, new Pause(version, now + delay));
        return false;
    }
}
