package com.ypemc.mapferry.hook;

import java.util.Objects;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Coordinates.Crs;

/** Coordinate provenance at the boundary between Maps route models and geographic IPC. */
final class RouteCoordinates {
    // Maps 26.49 creates new point objects on swap/refresh, using the last resolved
    // waypoint numbers rather than the original search result. Keep only this preview's
    // fixed endpoints. Never match a nearby position or retain a live location.
    private record FixedPoint(Coordinates projected, Coordinates original, String feature) {
        static FixedPoint of(Coordinates point, byte[] waypoint) {
            if (!NativeRouteRequest.fixedWaypoint(waypoint)) return null;
            return new FixedPoint(point.toGcj02(), point, NativeRouteRequest.waypointFeature(waypoint));
        }

        boolean matches(Coordinates value, byte[] waypoint) {
            return projected.latitude == value.latitude && projected.longitude == value.longitude
                    && Objects.equals(feature, NativeRouteRequest.waypointFeature(waypoint));
        }
    }

    private FixedPoint start, end;

    void clear() {
        start = end = null;
    }

    void delivered(NativeRouteRequest request, Crs crs) {
        start = crs == Crs.GCJ02 ? FixedPoint.of(request.origin, request.originWaypoint) : null;
        end = crs == Crs.GCJ02 ? FixedPoint.of(request.destination, request.destinationWaypoint) : null;
    }

    NativeRouteRequest preview(NativeRouteRequest request) {
        if (start == null && end == null) return request;
        return request.resolved(restore(request.origin, request.originWaypoint),
                restore(request.destination, request.destinationWaypoint));
    }

    private Coordinates restore(Coordinates value, byte[] waypoint) {
        if (NativeRouteRequest.fixedWaypoint(waypoint)) {
            if (start != null && start.matches(value, waypoint)) return start.original;
            if (end != null && end.matches(value, waypoint)) return end.original;
        }
        return value;
    }

    static NativeRouteRequest reroute(NativeRouteRequest request, Crs crs) {
        // Ownership and raw waypoint/fix agreement are checked before either endpoint
        // is reinterpreted. A background reroute has no current Activity or map layer.
        if (crs == Crs.WGS84) return request;
        return request.resolved(Coordinates.gcj02(request.origin.latitude, request.origin.longitude),
                Coordinates.gcj02(request.destination.latitude, request.destination.longitude));
    }
}
