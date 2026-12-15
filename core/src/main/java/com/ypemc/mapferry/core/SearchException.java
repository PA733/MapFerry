package com.ypemc.mapferry.core;

import java.io.IOException;

/** Safe to present to the user. Does not include URLs, key values or remote error descriptions. */
public final class SearchException extends IOException {
    /** Positive numeric status from the provider, or zero when none was supplied. */
    public final int providerCode;

    SearchException(String message) {
        this(message, 0);
    }

    SearchException(String message, int providerCode) {
        super(message);
        this.providerCode = providerCode;
    }

    static int numericCode(String rawCode) {
        return rawCode != null && rawCode.matches("[0-9]{1,6}") ? Integer.parseInt(rawCode) : 0;
    }

    static SearchException providerFailure(String message, String rawCode) {
        int code = numericCode(rawCode);
        return new SearchException(message + (code > 0 ? "（错误码 " + rawCode + "）。" : "。"), code);
    }

    public static SearchException routeFailure(Provider provider, String rawCode) {
        return providerFailure((provider == Provider.AMAP ? "高德" : "百度") + "未能完成路线查询", rawCode);
    }
}
