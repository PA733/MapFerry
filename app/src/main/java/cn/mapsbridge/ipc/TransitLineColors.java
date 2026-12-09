package cn.mapsbridge.ipc;

import android.content.Context;
import android.database.sqlite.SQLiteException;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import dev.mapsbridge.core.MetroColorCatalog;
import dev.mapsbridge.core.RoutePlan;
import dev.mapsbridge.core.TransitLineIdentity;
import dev.mapsbridge.core.TransitPalette;

final class TransitLineColors {
    private static boolean catalogLoaded;
    private static MetroColorCatalog catalog;

    private TransitLineColors() {}

    /** Only immutable public reference data is shared across binds to the module service. */
    static synchronized MetroColorCatalog catalog(Context module) {
        if (!catalogLoaded) {
            try (InputStream input = module.getAssets().open(MetroColorCatalog.ASSET)) {
                catalog = MetroColorCatalog.read(input);
            } catch (IOException unavailable) {
                Log.w("MapsBridgeRoute", "Metro colour catalog unavailable");
            }
            catalogLoaded = true;
        }
        return catalog;
    }

    static List<RoutePlan> apply(Context module, List<RoutePlan> routes) {
        if (routes.stream().noneMatch(route -> route.mode == RoutePlan.Mode.TRANSIT)) return routes;
        return apply(new File(module.getNoBackupFilesDir(), "transit-line-colors.db"), catalog(module), routes);
    }

    static List<RoutePlan> apply(File file, MetroColorCatalog reference, List<RoutePlan> routes) {
        Map<RoutePlan.Step, String> keys = new IdentityHashMap<>();
        Map<RoutePlan.Step, Integer> unkeyed = new IdentityHashMap<>();
        Map<String, Integer> observed = new HashMap<>();
        Map<String, Integer> catalogColors = new HashMap<>();
        Map<String, String> providerAliases = new HashMap<>();
        Set<Integer> reserved = new HashSet<>();
        for (RoutePlan route : routes) {
            for (RoutePlan.Step step : route.steps) {
                if (step.mode != RoutePlan.Mode.TRANSIT) continue;
                String key = TransitLineIdentity.key(route.provider, step);
                if (key != null) {
                    keys.put(step, key);
                    String alias = TransitLineIdentity.providerKey(route.provider, step);
                    if (alias != null && !alias.equals(key)) {
                        if (!providerAliases.containsKey(alias)) providerAliases.put(alias, key);
                        else if (!key.equals(providerAliases.get(alias))) providerAliases.put(alias, null);
                    }
                }
                int catalogColor = reference == null ? -1 : reference.rgb(route.provider, step);
                int color = catalogColor >= 0 ? catalogColor : step.lineColorRgb;
                if (color >= 0) {
                    reserved.add(color);
                    if (key == null) unkeyed.put(step, color);
                    else if (catalogColor >= 0) catalogColors.put(key, color);
                    else observed.putIfAbsent(key, color);
                }
            }
        }
        // An exact directory match on one alternative applies to the same identified line
        // elsewhere in this batch, including a response that supplied a different RGB.
        observed.putAll(catalogColors);
        Map<String, Integer> assigned = observed;
        if (!keys.isEmpty()) {
            Set<String> identities = new TreeSet<>(keys.values());
            try (TransitColorStore store = new TransitColorStore(file)) {
                assigned = store.assign(identities, observed, reserved, providerAliases);
            } catch (SQLiteException unavailable) {
                // A temporarily inaccessible store must not interrupt the route or overwrite saved colours.
                Log.w("MapsBridgeRoute", "Transit colour store unavailable");
                for (String key : identities) {
                    if (!assigned.containsKey(key)) {
                        int rgb = TransitPalette.choose(TransitColorStore.digest(key), reserved::contains);
                        assigned.put(key, rgb);
                        reserved.add(rgb);
                    }
                }
            }
        }
        List<RoutePlan> result = new ArrayList<>(routes.size());
        for (RoutePlan route : routes) {
            List<RoutePlan.Step> steps = null;
            for (int i = 0; i < route.steps.size(); i++) {
                RoutePlan.Step step = route.steps.get(i);
                String key = keys.get(step);
                Integer color = key == null ? unkeyed.get(step) : assigned.get(key);
                if (color != null && color != step.lineColorRgb) {
                    if (steps == null) steps = new ArrayList<>(route.steps);
                    steps.set(i, step.withLineColor(color));
                }
            }
            result.add(steps == null ? route
                    : new RoutePlan(route.provider, route.mode, route.distanceMeters, route.durationSeconds, steps,
                            route.arrivalConfirmed));
        }
        return result;
    }
}
