package com.ypemc.mapferry.core;

import java.io.IOException;
import java.util.List;

/** Read a saved public Baidu response through the production URL builder and response parser. */
public final class BaiduDrivingSamples {
    private BaiduDrivingSamples() {}

    public static List<RoutePlan> decode(String response, Coordinates origin, Coordinates destination) throws IOException {
        RoutePlanner planner = new RoutePlanner(url -> {
            if (!"/api_navigate/v1/route_plan".equals(url.getPath())) throw new IOException("Unexpected test endpoint");
            return response;
        });
        return planner.planNavigation(Provider.BAIDU, RoutePlan.Mode.DRIVING, origin, destination, "fixture", null, () -> true);
    }
}
