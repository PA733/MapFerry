package com.ypemc.mapferry.hook;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import com.ypemc.mapferry.core.RoutePlan;
import com.ypemc.mapferry.core.TransitPalette;

/** One palette for the whole response, shared by map geometry, line badges and alternatives. */
final class NativeRouteColors {
    private final Map<String, Integer> colors = new TreeMap<>();

    NativeRouteColors(List<RoutePlan> plans) {
        Set<Integer> used = new HashSet<>();
        for (RoutePlan plan : plans) {
            for (RoutePlan.Step step : plan.steps) {
                if (step.mode != RoutePlan.Mode.TRANSIT) continue;
                String key = key(step);
                if (step.lineColorRgb >= 0) {
                    colors.put(key, step.lineColorRgb);
                    used.add(step.lineColorRgb);
                } else {
                    colors.putIfAbsent(key, -1);
                }
            }
        }
        for (Map.Entry<String, Integer> entry : colors.entrySet()) {
            if (entry.getValue() >= 0) continue;
            int color = TransitPalette.choose(entry.getKey(), used::contains);
            entry.setValue(color);
            used.add(color);
        }
    }

    int rgb(RoutePlan.Step step) {
        return step.lineColorRgb >= 0 ? step.lineColorRgb : colors.get(key(step));
    }

    private static String key(RoutePlan.Step step) {
        return step.vehicle.name() + "/" + step.lineName;
    }

    static String hex(int rgb) {
        return String.format(Locale.ROOT, "#%06X", rgb);
    }

    static String foreground(int rgb) {
        double luminance = 0.2126 * linear(rgb >>> 16) + 0.7152 * linear(rgb >>> 8) + 0.0722 * linear(rgb);
        return luminance > 0.179 ? "#000000" : "#FFFFFF";
    }

    private static double linear(int channel) {
        double c = (channel & 255) / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }
}
