package com.ypemc.mapferry.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** City-scoped line colors from the bundled metro maps. Never guess a city from proximity. */
public final class MetroColorCatalog {
    public static final String ASSET = "transit/metro-colors.tsv";
    private static final Pattern AD_CODE = Pattern.compile("[0-9]{6}");
    private static final Pattern RGB = Pattern.compile("[0-9A-Fa-f]{6}");

    private static final class City {
        final String name;
        final Map<String, Integer> lineColors = new HashMap<>();
        final Map<String, Integer> amapIds = new HashMap<>();

        City(String name) { this.name = name; }
    }

    private final Map<String, City> cities = new HashMap<>();
    private final Map<String, Integer> amapIds = new HashMap<>();

    private MetroColorCatalog() {}

    /** Each UTF-8 row contains city adcode, city name, line name, hex color, optional AMap IDs. */
    public static MetroColorCatalog read(InputStream stream) throws IOException {
        MetroColorCatalog catalog = new MetroColorCatalog();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) continue;
                String[] fields = line.split("\t", -1);
                if ((fields.length != 4 && fields.length != 5) || !AD_CODE.matcher(fields[0]).matches()
                        || !RGB.matcher(fields[3]).matches()) throw new IOException("Invalid metro catalog row");
                String cityName = TransitLineIdentity.city(fields[1]);
                String lineName = TransitLineIdentity.name(fields[2], cityName, RoutePlan.Vehicle.METRO);
                if (cityName.isEmpty() || lineName.isEmpty()) throw new IOException("Missing metro line name");
                City city = catalog.cities.computeIfAbsent(fields[0], code -> new City(cityName));
                City byName = catalog.cities.putIfAbsent(cityName, city);
                if (!city.name.equals(cityName) || byName != null && byName != city)
                    throw new IOException("Conflicting metro catalog cities");
                int color = Integer.parseInt(fields[3], 16);
                add(city.lineColors, lineName, color);
                if (fields.length == 5 && !fields[4].isEmpty()) {
                    for (String id : fields[4].split("\\|", -1)) {
                        if (id.isEmpty()) throw new IOException("Missing metro line ID");
                        add(city.amapIds, id, color);
                        add(catalog.amapIds, id, color);
                    }
                }
            }
        }
        return catalog;
    }

    private static void add(Map<String, Integer> colors, String key, int color) {
        // An alias can occur in multiple records; conflicting evidence is never settled by file order.
        colors.merge(key, color, (previous, next) -> previous.equals(next) ? previous : -1);
    }

    /** -1 means there is no unambiguous evidence of this metro line's color. */
    public int rgb(Provider provider, RoutePlan.Step step) {
        if (step.mode != RoutePlan.Mode.TRANSIT) return -1;
        boolean rail = step.vehicle == RoutePlan.Vehicle.METRO || step.vehicle == RoutePlan.Vehicle.TRAM
                || step.vehicle == RoutePlan.Vehicle.TRAIN;
        if (!rail && step.vehicle != RoutePlan.Vehicle.UNKNOWN) return -1;
        City city = cities.get(TransitLineIdentity.city(step.lineCity));
        if (provider == Provider.AMAP && !step.lineId.isEmpty()) {
            Integer byId = city == null ? null : city.amapIds.get(step.lineId);
            if (byId == null) byId = amapIds.get(step.lineId);
            if (byId != null) return byId;
        }
        if (!rail || city == null) return -1;
        String name = TransitLineIdentity.name(step.lineName, city.name, step.vehicle);
        Integer exact = city.lineColors.get(name);
        if (exact != null) return exact;
        // Beijing publishes these two through services as a single line each
        // (Beijing Transport Commission, rail line standard names 01 and 04).
        if (city.name.equals("北京")) {
            if (name.equals("1号线") || name.equals("八通线")) name = "1号线八通线";
            if (name.equals("4号线") || name.equals("大兴线")) name = "4号线大兴线";
        }
        return city.lineColors.getOrDefault(name, -1);
    }
}
