package com.ypemc.mapferry.hook;

import com.ypemc.mapferry.core.Coordinates;

/** Public Guangzhou routes used by the foreground navigation tests. */
final class NavigationTrialArea {
    static final Coordinates ORIGIN = Coordinates.wgs84(23.1085, 113.3190);
    static final Coordinates STADIUM_APPROACH = Coordinates.wgs84(23.1439495, 113.3223623);
    static final Coordinates STADIUM = Coordinates.wgs84(23.1406, 113.3199);
    static final Coordinates ROAD_JUNCTION = Coordinates.wgs84(23.108270, 113.310870);

    static boolean startsAtPublicOrigin(Coordinates origin, Coordinates destination) {
        return (origin.distanceMetersTo(ORIGIN) < 100 && knownDestination(destination))
                || (origin.distanceMetersTo(STADIUM_APPROACH) < 100 && destination.distanceMetersTo(STADIUM) < 20);
    }

    static boolean allowsReroute(Coordinates fix, Coordinates destination) {
        return knownDestination(destination) && fix.distanceMetersTo(ORIGIN) <= 7000
                && fix.distanceMetersTo(destination) <= 7000;
    }

    private static boolean knownDestination(Coordinates destination) {
        return destination.distanceMetersTo(STADIUM) < 100 || destination.distanceMetersTo(ROAD_JUNCTION) < 100;
    }

    private NavigationTrialArea() {}
}
