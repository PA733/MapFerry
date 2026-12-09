package dev.mapsbridge.core;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Identity of a named transport service, independent of the stops used by a particular rider. */
public final class TransitLineIdentity {
    // Mainland passenger train numbers: also accept legacy four-digit and L-series timetables.
    private static final Pattern NATIONAL_TRAIN = Pattern.compile("([XGDCZTKYLSNV][1-9][0-9]{0,3}|[1-8][0-9]{3})(?:次(?:列车)?)?");
    private static final Pattern SPACE = Pattern.compile("\\s+");
    private static final Pattern GENERIC = Pattern.compile("公交|公交车|公共汽车|地铁|轻轨|火车|列车|轮渡|铁路|轨道交通|有轨电车|BUS|METRO|TRAIN|FERRY|TRAM");

    private TransitLineIdentity() {}

    /** Null means neither a scoped line name nor a provider-issued line ID identifies this ride. */
    public static String key(Provider provider, RoutePlan.Step step) {
        if (step.mode != RoutePlan.Mode.TRANSIT || provider == null || provider == Provider.SAMPLE) return null;
        String city = city(step.lineCity);
        String name = name(step.lineName, city, step.vehicle);
        if (step.vehicle == RoutePlan.Vehicle.TRAIN) {
            Matcher train = NATIONAL_TRAIN.matcher(name);
            if (train.matches()) return "train\u0000" + train.group(1);
        }
        if (!city.isEmpty() && !name.isEmpty() && !GENERIC.matcher(name).matches()) {
            return "city\u0000" + city + "\u0000" + step.vehicle.name() + "\u0000" + name;
        }
        return providerKey(provider, step);
    }

    /** When both a city-scoped name and a provider ID are present, the store can learn that alias. */
    public static String providerKey(Provider provider, RoutePlan.Step step) {
        if (step.mode != RoutePlan.Mode.TRANSIT || provider == null || provider == Provider.SAMPLE) return null;
        String id = step.lineId.trim();
        return valid(id) ? "id\u0000" + provider.name() + "\u0000" + id : null;
    }

    static String city(String value) {
        String normalized = normalize(value);
        if (normalized.equals("香港特别行政区") || normalized.equals("香港特別行政區")) return "香港";
        if (normalized.equals("澳门特别行政区") || normalized.equals("澳門特別行政區") || normalized.equals("澳門")) return "澳门";
        if (normalized.endsWith("市")) normalized = normalized.substring(0, normalized.length() - 1);
        return normalized;
    }

    static String name(String value, String city, RoutePlan.Vehicle vehicle) {
        String result = normalize(value);
        // Providers append a direction to an official name. A branch/express/loop designation
        // is part of the identity and must survive bracket and case normalization.
        int open = result.lastIndexOf('(');
        if (open > 0 && result.endsWith(")")) {
            String suffix = result.substring(open + 1, result.length() - 1);
            if (suffix.contains("--") || suffix.contains("→") || suffix.endsWith("方向")) {
                result = result.substring(0, open).trim();
            }
        }
        if (vehicle == RoutePlan.Vehicle.METRO) {
            result = result.replace('線', '线').replace('綫', '线').replace('號', '号').replace('鐵', '铁');
            if (!city.isEmpty() && (result.startsWith(city + "地铁") || result.startsWith(city + "轨道交通"))) {
                result = result.substring(city.length());
            }
            if (result.startsWith("地铁")) result = result.substring("地铁".length()).trim();
            else if (result.startsWith("轨道交通")) result = result.substring("轨道交通".length()).trim();
            else if (city.equals("香港") && result.startsWith("港铁")) result = result.substring(2).trim();
        }
        return result;
    }

    private static String normalize(String value) {
        if (value == null || !valid(value)) return "";
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).trim();
        return SPACE.matcher(normalized).replaceAll(" ").toUpperCase(Locale.ROOT);
    }

    private static boolean valid(String value) {
        if (value.isEmpty()) return false;
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) return false;
        }
        return true;
    }
}
