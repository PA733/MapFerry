package com.ypemc.mapferry.core;

public enum Provider {
    AMAP, BAIDU, OSM;

    public boolean needsKey() {
        return this == AMAP || this == BAIDU;
    }

    public boolean supportsNavigation() {
        return this == AMAP || this == BAIDU;
    }

    public static boolean online(Provider source) {
        return source != null;
    }

    public static Provider onlineNamed(String name) {
        for (Provider source : values()) {
            if (source.name().equals(name)) return source;
        }
        return null;
    }
}
