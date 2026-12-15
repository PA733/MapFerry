package com.ypemc.mapferry.core;

import java.io.IOException;
import java.util.List;

/** Parses a saved public response without making a network request. */
public final class WalkingNavigationSamples {
    private WalkingNavigationSamples() {}

    public static List<RoutePlan> decode(Provider provider, String sample, Coordinates start, Coordinates goal)
            throws IOException {
        String path = provider == Provider.AMAP ? "/v5/direction/walking" : "/direction/v2/walking";
        RoutePlanner planner = new RoutePlanner(url -> {
            if (!path.equals(url.getPath())) throw new IOException("Unexpected walking service");
            return sample;
        });
        return planner.planNavigation(provider, RoutePlan.Mode.WALKING, start, goal, "fixture", null, () -> true);
    }
}
