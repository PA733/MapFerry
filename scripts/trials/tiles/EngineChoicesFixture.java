package cn.mapsbridge.ui;

import java.io.IOException;
import java.io.File;
import java.nio.file.Files;

import android.content.Context;
import cn.mapsbridge.ui.SearchSettings.Engine;
import cn.mapsbridge.ui.SearchSettings.Preference;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan.Mode;

/** Isolated app_process settings. No Android credentials, installed profiles or user data. */
public final class EngineChoicesFixture {
    public static void check(Context context) throws IOException {
        SearchSettings settings = new SearchSettings(context);
        File file = new File(context.getNoBackupFilesDir(), "search-profiles-v1");
        require(settings.engines().followTrip() && !settings.engines().searching());
        settings.select(Engine.BASEMAP, Provider.OSM);
        require(!settings.mayLoadTiles(Provider.OSM, null));
        settings.setEnabled(Preference.BASEMAP, true);
        require(settings.defaultProvider() == null && settings.mayLoadTiles(Provider.OSM, null));
        require(!settings.routesEnabled() && !settings.suggestionsEnabled() && !settings.nearbyEnabled());
        settings.select(Engine.ROUTES, Provider.OSM);
        settings.setEnabled(Preference.ROUTES, true);
        settings.setEnabled(Preference.NAVIGATION, true);
        require(settings.routeProvider() == Provider.OSM && settings.routesEnabled());
        require(settings.navigationModes().isEmpty() && !settings.isEnabled(Preference.NAVIGATION));
        for (Provider source : new Provider[]{Provider.SAMPLE, Provider.AMAP, Provider.BAIDU}) {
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
        settings.forget(Provider.OSM);
        require(settings.defaultProvider() == null && settings.routesEnabled() && settings.mayLoadTiles(Provider.OSM, null));
        Files.delete(file.toPath());
    }

    private static void require(boolean value) {
        if (!value) throw new AssertionError("Unexpected engine selection");
    }
}
