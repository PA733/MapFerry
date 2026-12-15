package com.ypemc.mapferry.hook;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.RoutePlan;
import java.util.List;

/** Detects passing the guider's arrival area while the route still has a substantial detour. */
final class NativeRoadArrival {
    private NativeRoadArrival() {}

    static boolean passesDestinationEarly(RoutePlan plan, double radiusMetres) {
        List<Coordinates> finalRoad = plan.steps.get(plan.steps.size() - 1).geometry;
        Coordinates end = finalRoad.get(finalRoad.size() - 1).toWgs84();
        double northPerDegree = Math.PI * 6_371_008.8 / 180;
        double eastPerDegree = northPerDegree * Math.cos(Math.toRadians(end.latitude));

        // Allow the final approach its direct distance to the endpoint plus one radius
        // of extra travel for bends. First entry from outside is one radius from the end.
        // A route which starts inside the area can already have a substantial detour.
        Coordinates start = plan.steps.get(0).geometry.get(0).toWgs84();
        double tailToSkip = radiusMetres + Math.min(radiusMetres, start.distanceMetersTo(end));
        double laterX = 0, laterY = 0;
        for (int i = plan.steps.size() - 1; i >= 0; i--) {
            List<Coordinates> road = plan.steps.get(i).geometry;
            for (int j = road.size() - 1; j >= 0; j--) {
                Coordinates point = road.get(j).toWgs84();
                double x = (point.longitude - end.longitude) * eastPerDegree;
                double y = (point.latitude - end.latitude) * northPerDegree;
                double dx = laterX - x, dy = laterY - y;
                double length = Math.hypot(dx, dy);
                if (length > tailToSkip) {
                    // Clip the edge at the boundary of the allowed tail and test its
                    // interior as well as its ends. Provider vertices can be far apart.
                    double limit = 1 - tailToSkip / length;
                    double closest = Math.max(0, Math.min(limit, -(x * dx + y * dy) / (length * length)));
                    if (Math.hypot(x + closest * dx, y + closest * dy) < radiusMetres) return true;
                }
                tailToSkip = Math.max(0, tailToSkip - length);
                laterX = x;
                laterY = y;
            }
        }
        return false;
    }
}
