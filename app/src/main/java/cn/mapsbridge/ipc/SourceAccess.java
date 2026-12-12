package cn.mapsbridge.ipc;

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
import java.util.EnumSet;
import java.util.Set;

import cn.mapsbridge.ui.SearchSettings;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;

/** Read-only public provider identity. A grant on this single URI makes the module visible to Maps. */
public final class SourceAccess extends ContentProvider {
    public static final Uri CURRENT = Uri.parse("content://cn.mapsbridge.source/current");

    /** Query off the UI thread. No permission, old module or incomplete settings leave Maps in control. */
    public static boolean suggestionsEnabled(Context maps) {
        return enabled(maps, "suggestions");
    }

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
        boolean available = settings.basemapEnabled() && settings.defaultProvider() != null;
        ComponentName name = new ComponentName(module, TileService.class);
        PackageManager pm = module.getPackageManager();
        int desired = available ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
        if (pm.getComponentEnabledSetting(name) != desired) {
            pm.setComponentEnabledSetting(name, desired, PackageManager.DONT_KILL_APP);
        }
    }

    public static Provider basemapSource(Context maps) {
        try (Cursor c = maps.getContentResolver().query(CURRENT, new String[]{"source", "basemap"},
                null, null, null)) {
            if (c != null && c.moveToFirst() && c.getInt(1) == 1) {
                Provider source = Provider.valueOf(c.getString(0));
                if (source == Provider.AMAP || source == Provider.BAIDU) {
                    keepGrant(maps);
                    return source;
                }
            }
        } catch (RuntimeException unavailable) {
            // Old services, unavailable settings and revoked grants use the original map.
        }
        return null;
    }

    public static boolean routesEnabled(Context maps) {
        return enabled(maps, "routes");
    }

    public static boolean navigationEnabled(Context maps) {
        return enabled(maps, "navigation");
    }

    public static Set<RoutePlan.Mode> navigationModes(Context maps) {
        String[] columns = {"navigation", "walkingNavigation", "transitNavigation"};
        EnumSet<RoutePlan.Mode> modes = EnumSet.noneOf(RoutePlan.Mode.class);
        try (Cursor c = maps.getContentResolver().query(CURRENT, columns, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                if (c.getInt(c.getColumnIndexOrThrow(columns[0])) == 1) modes.add(RoutePlan.Mode.DRIVING);
                if (c.getInt(c.getColumnIndexOrThrow(columns[1])) == 1) modes.add(RoutePlan.Mode.WALKING);
                if (c.getInt(c.getColumnIndexOrThrow(columns[2])) == 1) modes.add(RoutePlan.Mode.TRANSIT);
            }
        } catch (RuntimeException oldOrUnavailable) {
            modes.clear();
            if (navigationEnabled(maps)) modes.add(RoutePlan.Mode.DRIVING);
        }
        return modes;
    }

    private static boolean enabled(Context maps, String column) {
        try (Cursor c = maps.getContentResolver().query(CURRENT, new String[]{column}, null, null, null)) {
            return c != null && c.moveToFirst() && c.getInt(c.getColumnIndexOrThrow(column)) == 1;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    public static void notifyChanged(Context module) {
        SearchService.sourceSettingsChanged();
        TileService.settingsChanged();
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
                "walkingNavigation", "transitNavigation", "basemap"} : projection;
        MatrixCursor result = new MatrixCursor(columns, 1);
        SearchSettings settings = new SearchSettings(getContext());
        Provider source = settings.defaultProvider();
        if (source != null) {
            MatrixCursor.RowBuilder row = result.newRow();
            Boolean hasCredentials = null;
            Set<RoutePlan.Mode> navigation = settings.navigationModes();
            for (String column : columns) {
                if ("source".equals(column)) {
                    row.add(source.name());
                } else {
                    boolean enabled = switch (column) {
                        case "basemap" -> settings.basemapEnabled();
                        case "routes" -> settings.routesEnabled();
                        case "navigation" -> navigation.contains(RoutePlan.Mode.DRIVING);
                        case "walkingNavigation" -> navigation.contains(RoutePlan.Mode.WALKING);
                        case "transitNavigation" -> navigation.contains(RoutePlan.Mode.TRANSIT);
                        case "suggestions" -> settings.suggestionsEnabled();
                        default -> throw new IllegalArgumentException("Unknown source property");
                    };
                    if (enabled && hasCredentials == null) {
                        try {
                            SearchSettings.Profile profile = settings.load(source);
                            hasCredentials = profile != null && !profile.key.isEmpty();
                        } catch (IOException unreadable) {
                            hasCredentials = false;
                        }
                    }
                    row.add(enabled && Boolean.TRUE.equals(hasCredentials) ? 1 : 0);
                }
            }
        }
        return result;
    }

    @Override public String getType(Uri uri) {
        return CURRENT.equals(uri) ? "vnd.android.cursor.item/vnd.cn.mapsbridge.source" : null;
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
    @Override public int delete(Uri uri, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
