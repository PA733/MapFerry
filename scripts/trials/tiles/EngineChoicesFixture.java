package com.ypemc.mapferry.ui;

import java.io.IOException;
import java.io.File;
import java.nio.file.Files;

import android.content.Context;
import com.ypemc.mapferry.ui.SearchSettings.Engine;
import com.ypemc.mapferry.ui.SearchSettings.Preference;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan.Mode;

/** Isolated app_process settings. No Android credentials, installed profiles or user data. */
public final class EngineChoicesFixture {
    public static void check(Context context) throws IOException {
        SearchSettings settings = new SearchSettings(context);
        File file = new File(context.getNoBackupFilesDir(), "search-profiles-v1");
        require(settings.engines().followTrip() && !settings.engines().searching());
        settings.select(Engine.BASEMAP, Provider.OSM);
        require(!settings.mayLoadTiles(Provider.OSM, null));
        settings.setEnabled(Preference.BASEMAP, true);
        settings.setEnabled(Preference.MAP_PLACES, true);
        require(settings.engines().markers() == null && !settings.isEnabled(Preference.MAP_PLACES));
        require(settings.defaultProvider() == null && settings.mayLoadTiles(Provider.OSM, null));
        require(!settings.routesEnabled() && !settings.suggestionsEnabled() && !settings.nearbyEnabled());
        settings.select(Engine.ROUTES, Provider.OSM);
        settings.setEnabled(Preference.ROUTES, true);
        settings.setEnabled(Preference.NAVIGATION, true);
        require(settings.routeProvider() == Provider.OSM && settings.routesEnabled());
        require(settings.navigationModes().isEmpty() && !settings.isEnabled(Preference.NAVIGATION));
        for (Provider source : new Provider[]{Provider.AMAP, Provider.BAIDU}) {
            try {
                settings.select(Engine.ROUTES, source);
                throw new AssertionError("Accepted unavailable source");
            } catch (IOException expected) { }
        }
        require(new SearchSettings(context).routeProvider() == Provider.OSM);
        require(settings.load(Provider.OSM) == null && settings.routeProfile(Provider.OSM).key.isEmpty());

        // A v0.14.0 file had no role overrides and implicit search when configured.
        String legacy = "default=AMAP\nAMAP=fixture\nBAIDU=fixture\nproviderRoutes=true\n"
                + "providerBasemap=true\nwalkingNavigation=true\nproviderSuggestions=true\n";
        Files.write(file.toPath(), (legacy + "mapSource=OSM\n").getBytes());
        var original = settings.engines();
        require(original.markers() == null);
        settings.setEnabled(Preference.MAP_PLACES, true);
        var marked = settings.engines();
        require(marked.allowsMarkers(Provider.OSM, Provider.AMAP) && !marked.allowsMarkers(Provider.OSM, Provider.BAIDU)
                && !marked.allowsMarkers(Provider.AMAP, Provider.AMAP) && !marked.sameMap(original)
                && marked.sameSearch(original) && marked.sameRoutes(original) && !settings.nearbyEnabled());
        String savedMarkers = new String(Files.readAllBytes(file.toPath()));
        Files.write(file.toPath(), savedMarkers.replace("default=AMAP", "default=BAIDU").getBytes());
        require(!settings.engines().sameMap(marked) && settings.engines().allowsMarkers(Provider.OSM, Provider.BAIDU));
        settings.setEnabled(Preference.SEARCH, false);
        require(settings.engines().markers() == null && settings.engines().basemap());
        settings.setEnabled(Preference.SEARCH, true);
        settings.setEnabled(Preference.BASEMAP, false);
        require(settings.engines().markers() == null && settings.engines().searching());
        settings.forget(Provider.BAIDU);
        require(!settings.isEnabled(Preference.MAP_PLACES));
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
        require(settings.engines().searching() && settings.engines().suggestions() && settings.engines().followTrip());
        require(settings.routeProvider() == Provider.AMAP && settings.mayLoadTiles(Provider.AMAP, null));
        var bound = settings.engines();
        settings.select(Engine.ROUTES, Provider.BAIDU);
        require(settings.engines().sameSearch(bound) && !settings.engines().sameRoutes(bound));
        require(settings.navigationEnabled(Mode.WALKING) && !settings.engines().followTrip());
        require(!settings.mayLoadTiles(Provider.BAIDU, Mode.WALKING));
        var customRoute = settings.engines();
        settings.select(Engine.BASEMAP, Provider.OSM);
        require(!settings.engines().sameMap(customRoute) && settings.engines().sameRoutes(customRoute)
                && settings.engines().sameSearch(customRoute));
        var customMap = settings.engines();
        settings.setEnabled(Preference.SEARCH, false);
        require(settings.engines().sameMap(customMap) && settings.engines().sameRoutes(customMap)
                && !settings.engines().sameSearch(customMap));
        require(!settings.engines().suggestions() && settings.defaultProvider() == Provider.AMAP);
        require(settings.mayLoadTiles(Provider.OSM, null) && !settings.mayLoadTiles(Provider.AMAP, null));
        require(!settings.mayLoadTiles(Provider.BAIDU, Mode.WALKING) && settings.routeProvider() == Provider.BAIDU);
        settings.forget(Provider.AMAP);
        require(settings.defaultProvider() == null && settings.routeProvider() == Provider.BAIDU);
        require(settings.mayLoadTiles(Provider.OSM, null) && settings.routesEnabled());
        settings.forget(Provider.BAIDU);
        require(!settings.routesEnabled() && !settings.isEnabled(Preference.WALKING_NAVIGATION));
        require(settings.mayLoadTiles(Provider.OSM, null));
        settings.select(Engine.BASEMAP, null);
        require(!settings.engines().basemap() && settings.engines().follows(Engine.BASEMAP));
        Files.write(file.toPath(), (legacy + "mapSource=UNKNOWN\nrouteSource=SAMPLE\n").getBytes());
        require(!settings.engines().basemap() && !settings.routesEnabled());
        require(!settings.mayLoadTiles(Provider.AMAP, Mode.WALKING));
        Files.write(file.toPath(), ("default=OSM\nOSM=fixture\nproviderRoutes=true\nproviderBasemap=true\n"
                + "mapSource=OSM\nrouteSource=OSM\n").getBytes());
        settings.setEnabled(Preference.MAP_PLACES, true);
        require(settings.engines().markers() == null);
        settings.forget(Provider.OSM);
        require(settings.defaultProvider() == null && settings.routesEnabled() && settings.mayLoadTiles(Provider.OSM, null));
        Files.delete(file.toPath());
    }

    private static void require(boolean value) {
        if (!value) throw new AssertionError("Unexpected engine selection");
    }
}
