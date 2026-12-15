package com.ypemc.mapferry.ipc;

import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

import java.io.IOException;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Set;

import com.ypemc.mapferry.ui.SearchSettings;
import com.ypemc.mapferry.ui.SearchSettings.Engine;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Read-only public provider identity. A grant on this single URI makes the module visible to Maps. */
public final class SourceAccess extends ContentProvider {
    public static final Uri CURRENT = Uri.parse("content://com.ypemc.mapferry.source/current");

    // The GeoXP factory starts before the first Activity is resumed. Check the explicit
    // component here, without starting the module or waiting for Keystore on Maps' main
    // thread. The actual source and every load still require a separate authorization.
    public static boolean hasBasemapService(Context maps) {
        try {
            Intent target = new Intent().setClassName(SearchWire.MODULE, TileWire.SERVICE);
            return maps.getPackageManager().resolveService(target, 0) != null;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static void publishBasemap(Context module) {
        SearchSettings settings = new SearchSettings(module);
        boolean available = settings.engines().basemap();
        ComponentName name = new ComponentName(module, TileService.class);
        PackageManager pm = module.getPackageManager();
        int desired = available ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
        if (pm.getComponentEnabledSetting(name) != desired) {
            pm.setComponentEnabledSetting(name, desired, PackageManager.DONT_KILL_APP);
        }
    }

    public record MapChoice(Provider source, boolean followTrip, Provider markers, long generation) {}

    public record Selection(boolean search, boolean suggestions, Provider routes, Set<RoutePlan.Mode> navigation,
                            MapChoice map) {}

    /** Read all role grants from a single atomic snapshot off the Maps UI thread. */
    public static Selection selection(Context maps) {
        String[] columns = {"search", "suggestions", "routeSource", "navigation", "walkingNavigation",
                "transitNavigation", "mapSource", "followTrip", "mapPlaces", "mapGeneration"};
        try (Cursor c = maps.getContentResolver().query(CURRENT, columns, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                boolean search = c.getInt(c.getColumnIndexOrThrow("search")) == 1;
                boolean suggestions = c.getInt(c.getColumnIndexOrThrow("suggestions")) == 1;
                Provider route = Provider.onlineNamed(c.getString(c.getColumnIndexOrThrow("routeSource")));
                Provider map = Provider.onlineNamed(c.getString(c.getColumnIndexOrThrow("mapSource")));
                Provider markers = Provider.onlineNamed(c.getString(c.getColumnIndexOrThrow("mapPlaces")));
                long generation = c.getLong(c.getColumnIndexOrThrow("mapGeneration"));
                boolean follow = c.getInt(c.getColumnIndexOrThrow("followTrip")) == 1;
                EnumSet<RoutePlan.Mode> modes = EnumSet.noneOf(RoutePlan.Mode.class);
                if (route != null && route.supportsNavigation()) {
                    if (c.getInt(c.getColumnIndexOrThrow("navigation")) == 1) modes.add(RoutePlan.Mode.DRIVING);
                    if (c.getInt(c.getColumnIndexOrThrow("walkingNavigation")) == 1) modes.add(RoutePlan.Mode.WALKING);
                    if (c.getInt(c.getColumnIndexOrThrow("transitNavigation")) == 1) modes.add(RoutePlan.Mode.TRANSIT);
                }
                // Search and routes also need this grant before their first service bind.
                keepGrant(maps);
                return new Selection(search, search && suggestions, route, modes,
                        map == null ? null : new MapChoice(map, follow, search ? markers : null, generation));
            }
        } catch (RuntimeException unavailable) {
            // Unrecognized columns, unavailable settings and revoked grants use the host flows.
        }
        return new Selection(false, false, null, EnumSet.noneOf(RoutePlan.Mode.class), null);
    }

    public static void notifyChanged(Context module, SearchSettings.Engines before) {
        SearchSettings.Engines after = new SearchSettings(module).engines();
        if (!before.sameSearch(after)) SearchService.sourceSettingsChanged();
        if (!before.sameRoutes(after)) SearchService.routeSettingsChanged();
        if (!before.sameMap(after)) TileService.settingsChanged();
        publishBasemap(module);
        module.getContentResolver().notifyChange(CURRENT, null);
    }

    public static void grantToMaps(Context context) {
        context.grantUriPermission(SearchWire.MAPS, CURRENT,
                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
    }

    // A map-only session might never bind the search service. Keep the one
    // read grant that makes the module visible to Maps across device restarts.
    static void keepGrant(Context maps) {
        try {
            maps.getContentResolver().takePersistableUriPermission(CURRENT, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException notGranted) {
            // Some hosts can already bind directly.
        }
    }

    @Override public boolean onCreate() { return true; }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        if (!CURRENT.equals(uri)) throw new IllegalArgumentException("Unknown source URI");
        if (!SearchWire.MAPS.equals(getCallingPackage())) throw new SecurityException("Maps access only");
        String[] columns = projection == null ? new String[]{"source", "suggestions", "routes", "navigation",
                "walkingNavigation", "transitNavigation", "basemap", "search", "routeSource", "mapSource",
                "followTrip", "mapPlaces", "mapGeneration"} : projection;
        MatrixCursor result = new MatrixCursor(columns, 1);
        SearchSettings settings = new SearchSettings(getContext());
        SearchSettings.Engines engines = settings.engines();
        Provider search = engines.search(), route = engines.selected(Engine.ROUTES), map = engines.selected(Engine.BASEMAP);
        if (search == null && !engines.routes() && !engines.basemap()) return result;
        MatrixCursor.RowBuilder row = result.newRow();
        Set<RoutePlan.Mode> navigation = engines.navigation();
        EnumMap<Provider, Boolean> usable = new EnumMap<>(Provider.class);
        for (String column : columns) {
            switch (column) {
                case "source" -> row.add(search == null ? null : search.name());
                case "mapPlaces" -> row.add(engines.markers() != null && canUse(settings, usable, search)
                        ? search.name() : null);
                case "mapGeneration" -> row.add(TileService.generation());
                case "mapSource" -> row.add(engines.basemap() && canUse(settings, usable, map) ? map.name() : null);
                case "routeSource" -> row.add(engines.routes() && canUse(settings, usable, route) ? route.name() : null);
                case "followTrip" -> row.add(engines.followTrip() ? 1 : 0);
                default -> {
                    boolean enabled = switch (column) {
                        case "search" -> engines.searching() && canUse(settings, usable, search);
                        case "basemap" -> engines.basemap() && canUse(settings, usable, map);
                        case "routes" -> engines.routes() && canUse(settings, usable, route);
                        case "navigation" -> navigation.contains(RoutePlan.Mode.DRIVING) && canUse(settings, usable, route);
                        case "walkingNavigation" -> navigation.contains(RoutePlan.Mode.WALKING) && canUse(settings, usable, route);
                        case "transitNavigation" -> navigation.contains(RoutePlan.Mode.TRANSIT) && canUse(settings, usable, route);
                        case "suggestions" -> engines.suggestions() && canUse(settings, usable, search);
                        default -> throw new IllegalArgumentException("Unknown source property");
                    };
                    row.add(enabled ? 1 : 0);
                }
            }
        }
        return result;
    }

    private static boolean canUse(SearchSettings settings, EnumMap<Provider, Boolean> available, Provider source) {
        if (source == Provider.OSM) return true;
        return available.computeIfAbsent(source, selected -> {
            try {
                SearchSettings.Profile profile = settings.load(selected);
                return profile != null && !profile.key.isEmpty();
            } catch (IOException unreadable) {
                return false;
            }
        });
    }

    @Override public String getType(Uri uri) {
        return CURRENT.equals(uri) ? "vnd.android.cursor.item/vnd.com.ypemc.mapferry.source" : null;
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
    @Override public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
