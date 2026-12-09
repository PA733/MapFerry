package cn.mapsbridge.ipc;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

import java.io.IOException;

import cn.mapsbridge.ui.SearchSettings;
import dev.mapsbridge.core.Provider;

/** Read-only public provider identity. A grant on this single URI makes the module visible to Maps. */
public final class SourceAccess extends ContentProvider {
    public static final Uri CURRENT = Uri.parse("content://cn.mapsbridge.source/current");

    /** Query off the UI thread. No permission, old module or incomplete settings leave Maps in control. */
    public static boolean suggestionsEnabled(Context maps) {
        return enabled(maps, "suggestions");
    }

    public static boolean routesEnabled(Context maps) {
        return enabled(maps, "routes");
    }

    public static boolean navigationEnabled(Context maps) {
        return enabled(maps, "navigation");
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
        module.getContentResolver().notifyChange(CURRENT, null);
    }

    public static void grantToMaps(Context context) {
        context.grantUriPermission(SearchWire.MAPS, CURRENT,
                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
    }

    @Override public boolean onCreate() { return true; }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        if (!CURRENT.equals(uri)) throw new IllegalArgumentException("Unknown source URI");
        if (!SearchWire.MAPS.equals(getCallingPackage())) throw new SecurityException("Maps access only");
        String[] columns = projection == null ? new String[]{"source", "suggestions", "routes", "navigation"} : projection;
        MatrixCursor result = new MatrixCursor(columns, 1);
        SearchSettings settings = new SearchSettings(getContext());
        Provider source = settings.defaultProvider();
        if (source != null) {
            MatrixCursor.RowBuilder row = result.newRow();
            for (String column : columns) {
                if ("source".equals(column)) {
                    row.add(source.name());
                } else if ("suggestions".equals(column) || "routes".equals(column) || "navigation".equals(column)) {
                    boolean enabled = switch (column) {
                        case "routes" -> settings.routesEnabled();
                        case "navigation" -> settings.navigationEnabled();
                        default -> settings.suggestionsEnabled();
                    };
                    if (enabled) {
                        try {
                            SearchSettings.Profile profile = settings.load(source);
                            enabled = profile != null && !profile.key.isEmpty();
                        } catch (IOException unreadable) {
                            enabled = false;
                        }
                    }
                    row.add(enabled ? 1 : 0);
                } else {
                    throw new IllegalArgumentException("Unknown source property");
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
