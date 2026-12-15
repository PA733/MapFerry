package com.ypemc.mapferry.core;

import java.io.IOException;
import java.util.List;

/** Replay previously obtained public Guangzhou route responses with the production parser. */
public final class TransitNavigationSamples {
    public static List<RoutePlan> decode(Provider provider, String sample, Coordinates origin, Coordinates goal)
            throws IOException {
        return new RoutePlanner(url -> {
            if (url.getPath().endsWith("/geocode/regeo")) return "{\"status\":\"1\",\"infocode\":\"10000\","
                    + "\"regeocode\":{\"addressComponent\":{\"adcode\":\"440106\",\"city\":\"广州市\",\"citycode\":\"020\"}}}";
            if (url.getPath().endsWith("/transit/integrated") || url.getPath().endsWith("/transit")) return sample;
            throw new IOException("Unexpected provider API in transit fixture");
        }).planNavigation(provider, RoutePlan.Mode.TRANSIT, origin, goal, "fixture", null, () -> true);
    }

    private TransitNavigationSamples() {}
}
