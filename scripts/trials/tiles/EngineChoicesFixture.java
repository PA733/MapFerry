package com.ypemc.mapferry.ui;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.EnumSet;

import android.content.Context;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan.Mode;
import com.ypemc.mapferry.ui.SearchSettings.Engine;
import com.ypemc.mapferry.ui.SearchSettings.Preference;

/** Isolated app_process settings. No Android credentials, installed profiles or user data. */
public final class EngineChoicesFixture {
    public static void check(Context context) throws IOException {
        SearchSettings settings = new SearchSettings(context);
        File file = new File(context.getNoBackupFilesDir(), "search-profiles-v1");
        require(settings.engines().followTrip() && !settings.engines().searching());
        settings.select(Engine.BASEMAP, Provider.OSM);
        require(!settings.mayLoadTiles(Provider.OSM, null));
        settings.setEnabled(Preference.BASEMAP, true);
        require(settings.engines().markers() == null);
        require(settings.defaultProvider() == null && settings.mayLoadTiles(Provider.OSM, null));
        require(!settings.routesEnabled() && !settings.suggestionsEnabled() && !settings.nearbyEnabled());
        settings.select(Engine.ROUTES, Provider.OSM);
        settings.setEnabled(Preference.ROUTES, true);
        require(settings.routeProvider() == Provider.OSM && settings.routesEnabled());
        require(settings.navigationModes().isEmpty() && !settings.navigationEnabled());
        for (Provider source : new Provider[]{Provider.AMAP, Provider.BAIDU}) {
            try {
                settings.select(Engine.ROUTES, source);
                throw new AssertionError("Accepted unavailable source");
            } catch (IOException expected) { }
        }
        require(new SearchSettings(context).routeProvider() == Provider.OSM);
        require(settings.load(Provider.OSM) == null && settings.routeProfile(Provider.OSM).key.isEmpty());

        // Legacy settings files with obsolete sub-switches upgrade seamlessly; map markers are on by default.
        String legacy = "default=AMAP\nAMAP=fixture\nBAIDU=fixture\nproviderRoutes=true\n"
                + "providerBasemap=true\nwalkingNavigation=true\nproviderSuggestions=false\nnearby=false\nmapPlaces=false\n";
        Files.write(file.toPath(), (legacy + "mapSource=OSM\n").getBytes());
        var marked = settings.engines();
        require(marked.markers() == Provider.AMAP
                && marked.allowsMarkers(Provider.OSM, Provider.AMAP)
                && !marked.allowsMarkers(Provider.OSM, Provider.BAIDU)
                && !marked.allowsMarkers(Provider.AMAP, Provider.AMAP)
                && settings.suggestionsEnabled() && settings.nearbyEnabled());
        String savedMarkers = new String(Files.readAllBytes(file.toPath()));
        Files.write(file.toPath(), savedMarkers.replace("default=AMAP", "default=BAIDU").getBytes());
        require(!settings.engines().sameMap(marked) && settings.engines().allowsMarkers(Provider.OSM, Provider.BAIDU));
        settings.setEnabled(Preference.SEARCH, false);
        require(settings.engines().markers() == null && settings.engines().basemap()
                && !settings.suggestionsEnabled() && !settings.nearbyEnabled());
        String cleaned = new String(Files.readAllBytes(file.toPath()));
        require(!cleaned.contains("mapPlaces") && !cleaned.contains("providerSuggestions")
                && !cleaned.contains("walkingNavigation") && !cleaned.contains("nearby"));
        settings.setEnabled(Preference.SEARCH, true);
        settings.setEnabled(Preference.BASEMAP, false);
        require(settings.engines().markers() == null && settings.engines().searching());
        settings.forget(Provider.BAIDU);
        require(settings.defaultProvider() == null && settings.engines().markers() == null);

        // Choosing the same provider explicitly must survive a later search change.
        for (Engine pinned : Engine.values()) {
            Files.write(file.toPath(), legacy.getBytes());
            settings.select(pinned, Provider.AMAP);
            Engine following = pinned == Engine.ROUTES ? Engine.BASEMAP : Engine.ROUTES;
            require(!settings.engines().follows(pinned) && settings.engines().follows(following));
            String saved = new String(Files.readAllBytes(file.toPath()));
            Files.write(file.toPath(), saved.replace("default=AMAP", "default=BAIDU").getBytes());
            var reopened = new SearchSettings(context).engines();
            require(reopened.selected(pinned) == Provider.AMAP && reopened.selected(following) == Provider.BAIDU);
            require(reopened.routes() && reopened.basemap() && !reopened.followTrip());
            settings.select(pinned, null);
            require(settings.engines().followTrip() && settings.engines().selected(pinned) == Provider.BAIDU);
        }

        Files.write(file.toPath(), legacy.getBytes());
        require(settings.engines().searching() && settings.engines().suggestions()
                && settings.nearbyEnabled() && settings.engines().followTrip());
        require(settings.navigationModes().equals(EnumSet.allOf(Mode.class)));
        require(settings.routeProvider() == Provider.AMAP && settings.mayLoadTiles(Provider.AMAP, null));
        require(settings.mayLoadTiles(Provider.BAIDU, Mode.DRIVING) && settings.mayLoadTiles(Provider.BAIDU, Mode.WALKING));
        var bound = settings.engines();
        settings.select(Engine.ROUTES, Provider.BAIDU);
        require(settings.engines().sameSearch(bound) && !settings.engines().sameRoutes(bound));
        require(settings.navigationEnabled(Mode.WALKING) && settings.navigationEnabled(Mode.DRIVING)
                && settings.navigationEnabled(Mode.TRANSIT) && !settings.engines().followTrip());
        require(!settings.mayLoadTiles(Provider.BAIDU, Mode.WALKING));
        var customRoute = settings.engines();
        settings.select(Engine.BASEMAP, Provider.OSM);
        require(!settings.engines().sameMap(customRoute) && settings.engines().sameRoutes(customRoute)
                && settings.engines().sameSearch(customRoute));
        var customMap = settings.engines();
        require(customMap.markers() == Provider.AMAP);
        settings.setEnabled(Preference.SEARCH, false);
        require(!settings.engines().sameMap(customMap) && settings.engines().sameRoutes(customMap)
                && !settings.engines().sameSearch(customMap));
        var noMarkersMap = settings.engines();
        settings.select(Engine.ROUTES, Provider.OSM);
        require(settings.engines().sameMap(noMarkersMap) && !settings.engines().sameRoutes(noMarkersMap));
        settings.select(Engine.ROUTES, Provider.BAIDU);
        require(!settings.engines().suggestions() && !settings.nearbyEnabled() && settings.defaultProvider() == Provider.AMAP);
        require(settings.mayLoadTiles(Provider.OSM, null) && !settings.mayLoadTiles(Provider.AMAP, null));
        require(!settings.mayLoadTiles(Provider.BAIDU, Mode.WALKING) && settings.routeProvider() == Provider.BAIDU);
        settings.forget(Provider.AMAP);
        require(settings.defaultProvider() == null && settings.routeProvider() == Provider.BAIDU);
        require(settings.mayLoadTiles(Provider.OSM, null) && settings.routesEnabled());
        settings.forget(Provider.BAIDU);
        require(!settings.routesEnabled() && settings.navigationModes().isEmpty());
        require(settings.mayLoadTiles(Provider.OSM, null));
        settings.select(Engine.BASEMAP, null);
        require(!settings.engines().basemap() && settings.engines().follows(Engine.BASEMAP));
        Files.write(file.toPath(), (legacy + "mapSource=UNKNOWN\nrouteSource=SAMPLE\n").getBytes());
        require(!settings.engines().basemap() && !settings.routesEnabled());
        require(!settings.mayLoadTiles(Provider.AMAP, Mode.WALKING));
        Files.write(file.toPath(), ("default=OSM\nOSM=fixture\nproviderRoutes=true\nproviderBasemap=true\n"
                + "mapSource=OSM\nrouteSource=OSM\n").getBytes());
        require(settings.engines().markers() == null && settings.navigationModes().isEmpty());
        settings.forget(Provider.OSM);
        require(settings.defaultProvider() == null && settings.routesEnabled() && settings.mayLoadTiles(Provider.OSM, null));
        Files.delete(file.toPath());
    }

    private static void require(boolean value) {
        if (!value) throw new AssertionError("Unexpected engine selection");
    }
}
