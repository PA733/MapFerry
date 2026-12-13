package dev.mapsbridge.core;

public enum Provider {
    SAMPLE, AMAP, BAIDU, OSM;

    public boolean needsKey() {
        return this == AMAP || this == BAIDU;
    }

    public boolean supportsNavigation() {
        return this == AMAP || this == BAIDU;
    }

    public static boolean online(Provider source) {
        return source != null && source != SAMPLE;
    }

    /** Settings and IPC never accept the offline demo as a Maps engine. */
    public static Provider onlineNamed(String name) {
        for (Provider source : values()) {
            if (online(source) && source.name().equals(name)) return source;
        }
        return null;
    }
}
