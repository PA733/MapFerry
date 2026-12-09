package cn.mapsbridge.hook;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.RoutePlan;
import dev.mapsbridge.core.RoutePlanner;

/** Reads the TactileDirectionsRequestProto at the verified GetDirections transport boundary. */
final class NativeRouteRequest {
    private static final Pattern COORDINATE_LABEL = Pattern.compile(
            "^[+−\\-()\\s\\p{Nd}.,，°º′″'\"NSEW北南东西]+$", Pattern.CASE_INSENSITIVE);
    private static final Pattern FEATURE_ID = Pattern.compile("0[xX][0-9a-fA-F]{1,16}:0[xX][0-9a-fA-F]{1,16}");
    final List<RoutePlan.Mode> modes;
    // The mixed response metadata is indexed by the original list, including unsupported tabs.
    final List<Integer> tabModes;
    final int selectedTab;
    final Coordinates origin, destination;
    // Echo the original Maps waypoints into the local Maps response. Never put these in IPC.
    final byte[] originWaypoint, destinationWaypoint;
    private final int locationIndex;

    private NativeRouteRequest(List<RoutePlan.Mode> modes, List<Integer> tabModes, int selectedTab,
                               Coordinates origin, Coordinates destination,
                               byte[] originWaypoint, byte[] destinationWaypoint, int locationIndex) {
        this.modes = modes;
        this.tabModes = tabModes;
        this.selectedTab = selectedTab;
        this.origin = origin;
        this.destination = destination;
        this.originWaypoint = originWaypoint;
        this.destinationWaypoint = destinationWaypoint;
        this.locationIndex = locationIndex;
    }

    static NativeRouteRequest parse(byte[] proto) {
        return parse(proto, false);
    }

    /** Structural diagnostics for an already owner-bound trial request. Never format field payloads. */
    static String rerouteShape(byte[] proto) {
        if (proto == null || proto.length > 256 * 1024) return "unavailable";
        try {
            Message body = new Message(ByteBuffer.wrap(proto)).message(1);
            Message context = body.message(34);
            Message options = body.message(6);
            List<Field> points = body.all(1);
            StringBuilder summary = new StringBuilder("body=").append(body.schema())
                    .append(" options=").append(options.schema())
                    .append(" context=").append(context.enumCode(1)).append('/').append(context.enumCode(2))
                    .append(" detail=").append(body.enumCode(5))
                    .append(" mode=").append(options.message(17).enumCode(1))
                    .append(" waypoints=").append(points.size());
            for (int i = 0; i < Math.min(2, points.size()); i++) {
                Message point = new Message(points.get(i).bytes(2));
                summary.append(" w").append(i).append('=').append(point.schema())
                        .append('/').append(point.enumCode(5)).append('/').append(point.enumCode(6));
            }
            return summary.toString();
        } catch (IllegalArgumentException | BufferUnderflowException malformed) {
            return "unavailable";
        }
    }

    /** Decode only after the online attempt has been bound to a current, owned REROUTE job. */
    static NativeRouteRequest parseReroute(byte[] proto, Coordinates fix, Coordinates previousDestination) {
        return parseReroute(proto, fix, previousDestination, RoutePlan.Mode.DRIVING, ignored -> {});
    }

    static NativeRouteRequest parseReroute(byte[] proto, Coordinates fix, Coordinates previousDestination,
                                          RoutePlan.Mode ownedMode, Consumer<String> rejection) {
        if (proto == null || proto.length > 256 * 1024 || fix == null || previousDestination == null
                || fix.crs != Coordinates.Crs.WGS84 || previousDestination.crs != Coordinates.Crs.WGS84
                || !RoutePlanner.isMainlandEndpoint(fix) || !RoutePlanner.isMainlandEndpoint(previousDestination)) {
            rejection.accept("invalid-endpoints");
            return null;
        }
        try {
            Message packet = new Message(ByteBuffer.wrap(proto));
            Message body = packet.message(1);
            Message context = body.message(34);
            Message options = body.message(6);
            // bmkr.G and Live Trips' yao.j both request alternatives from the new location.
            // Keep the separate road and transit contexts paired with their exact owner.
            boolean ownerContext = ownedMode == RoutePlan.Mode.TRANSIT
                    ? !context.hasAny(1) && context.integer(2, -1) == 21
                    : context.integer(1, -1) == 11 && context.integer(2, -1) == 4;
            if (!ownerContext || body.integer(5, -1) != 4
                    || body.message(19).integer(1, -1) != 5) {
                rejection.accept("other-context");
                return null;
            }
            RoutePlan.Mode requestedMode = mode(options.message(17).integer(1, -1));
            if (requestedMode == null || requestedMode != ownedMode || !supportsOptions(options, requestedMode)) {
                rejection.accept("unsupported-options");
                return null;
            }
            List<Field> stops = body.all(1);
            if (stops.size() != 2 || body.hasAny(9)) {
                rejection.accept("remaining-waypoints");
                return null;
            }
            // bmmj.b resolves a coordinate-less MY_LOCATION from cqzl.f/coei.f/coeg
            // before building the replacement group. Compare that same recorded fix
            // with this job's own navigation sample before sending a provider query.
            Message recorded = packet.message(6).message(5);
            Coordinates packetFix = recorded.fields.isEmpty() ? null
                    : Coordinates.wgs84(recorded.signedE7(1), recorded.signedE7(2));
            if ((ownedMode == RoutePlan.Mode.TRANSIT && packetFix == null)
                    || (packetFix != null && (!RoutePlanner.isMainlandEndpoint(packetFix)
                    || packetFix.distanceMetersTo(fix) > 5))) {
                rejection.accept("fix-mismatch");
                return null;
            }
            byte[] origin = matchingWaypoint(stops.get(0), fix, packetFix != null);
            byte[] destination = matchingWaypoint(stops.get(1), previousDestination, false);
            if (origin == null || destination == null) {
                rejection.accept(origin == null ? "origin-mismatch" : "destination-mismatch");
                return null;
            }
            return new NativeRouteRequest(Collections.singletonList(requestedMode), Collections.emptyList(),
                    -1, fix, previousDestination, origin, destination, -1);
        } catch (IllegalArgumentException | BufferUnderflowException malformed) {
            rejection.accept("malformed");
            return null;
        }
    }

    private static byte[] matchingWaypoint(Field field, Coordinates expected, boolean allowMyLocation) {
        ByteBuffer encoded = field.bytes(2);
        Message waypoint = new Message(encoded.duplicate());
        Message point = waypoint.message(3);
        boolean myLocation = waypoint.integer(5, -1) == 0 && waypoint.integer(6, -1) == 4;
        if (myLocation && !allowMyLocation) return null;
        if (point.fields.isEmpty()) {
            if (!allowMyLocation || !myLocation) return null;
        } else {
            Coordinates geographic = Coordinates.wgs84(point.coordinate(3), point.coordinate(4));
            if (!RoutePlanner.isMainlandEndpoint(geographic) || geographic.distanceMetersTo(expected) > 5) return null;
        }
        byte[] original = new byte[encoded.remaining()];
        encoded.get(original);
        return original;
    }

    /** Only used to decide whether the clicked place's cached preview can be refreshed. */
    static boolean matchesPlacePrefetch(byte[] proto, Coordinates currentFix, Coordinates clickedPlace) {
        if (currentFix == null || clickedPlace == null || !RoutePlanner.isMainlandEndpoint(clickedPlace)) return false;
        NativeRouteRequest cached = parse(proto, true);
        return cached != null && cached.locationIndex == 0 && cached.withCurrentLocation(currentFix) != null
                && cached.destination.distanceMetersTo(clickedPlace) <= 5;
    }

    private static NativeRouteRequest parse(byte[] proto, boolean inspectingPlacePrefetch) {
        if (proto == null || proto.length > 256 * 1024) return null;
        try {
            Message body = new Message(ByteBuffer.wrap(proto)).message(1);
            Message context = body.message(34);
            long purpose = context.integer(2, -1);
            // wul.b(wuh) explicitly marks preview and refresh requests. Navigation, prefetch,
            // mode alternates, and unknown contexts can share this exact same transport.
            if (inspectingPlacePrefetch ? purpose != 3 : (purpose != 2 && purpose != 11)) return null;
            if (body.hasAny(9, 13, 26, 27, 28, 33, 41)) return null; // Via points, selected trip, nav token.
            Message options = body.message(6);
            Message modeOptions = options.message(17);
            long number = modeOptions.integer(1, -1);
            Message tabs = number == 6 ? modeOptions.message(13) : Message.EMPTY;
            List<Integer> tabModes = new ArrayList<>();
            for (Field entry : tabs.all(1)) {
                Message tab = new Message(entry.bytes(2));
                // A deprecated/recommended tab uses a separate oneof arm. Retain its index.
                long tabMode = tab.hasAny(2) ? -1 : tab.message(1).integer(1, -1);
                if (tabMode < -1 || tabMode > Integer.MAX_VALUE) return null;
                tabModes.add((int) tabMode);
            }
            long active = tabs.integer(3, -1);
            if (number == 6 && (active < 0 || active >= tabModes.size())) return null;
            List<RoutePlan.Mode> modes = requestedModes(options, number, tabModes, (int) active);
            if (modes.isEmpty()) return null;

            List<Field> points = body.all(1);
            if (points.size() != 2) return null;
            Coordinates[] coords = new Coordinates[2];
            byte[][] original = new byte[2][];
            int locationIndex = -1;
            for (int i = 0; i < points.size(); i++) {
                ByteBuffer encoded = points.get(i).bytes(2);
                Message point = new Message(encoded.duplicate());
                long entity = point.integer(5, -1);
                long kind = point.integer(6, -1);
                Message latLng = point.message(3);
                if (!latLng.fields.isEmpty()) {
                    coords[i] = Coordinates.wgs84(latLng.coordinate(3), latLng.coordinate(4));
                    if (!RoutePlanner.isMainlandEndpoint(coords[i])) return null;
                }
                if (entity == 0 && kind == 4) { // bgxn.av -> ENTITY_TYPE_MY_LOCATION
                    if (locationIndex != -1) return null;
                    locationIndex = i;
                } else if (entity == 0 || coords[i] == null) {
                    return null;
                }
                original[i] = new byte[encoded.remaining()];
                encoded.get(original[i]);
            }
            return new NativeRouteRequest(modes, Collections.unmodifiableList(tabModes), (int) active,
                    coords[0], coords[1], original[0], original[1], locationIndex);
        } catch (IllegalArgumentException | BufferUnderflowException malformed) {
            return null;
        }
    }

    boolean needsCurrentLocation() {
        return locationIndex >= 0;
    }

    static String displayName(String candidate) {
        if (candidate == null) return null;
        String name = candidate.trim();
        if (name.isEmpty() || name.length() > 256) return null;
        if (name.chars().anyMatch(Character::isDigit) && COORDINATE_LABEL.matcher(name).matches()
                && (name.contains(",") || name.contains("，") || name.contains("°"))) return null;
        return name;
    }

    static String waypointName(byte[] waypoint) {
        String title = waypointTitle(waypoint);
        return title == null ? displayName(waypointText(waypoint, 1)) : title;
    }

    static String waypointTitle(byte[] waypoint) {
        return displayName(waypointText(waypoint, 4));
    }

    static String waypointFeature(byte[] waypoint) {
        String feature = waypointText(waypoint, 2);
        return validFeature(feature) ? feature : null;
    }

    static boolean validFeature(String feature) {
        return feature != null && FEATURE_ID.matcher(feature).matches() && !feature.equalsIgnoreCase("0x0:0x0");
    }

    static String waypointText(byte[] waypoint, int number) {
        if (waypoint == null) return null;
        try {
            Message point = new Message(ByteBuffer.wrap(waypoint));
            if (point.integer(5, -1) == 0 && point.integer(6, -1) == 4) return null;
            Field field = point.single(number);
            if (field == null) return null;
            ByteBuffer data = field.bytes(2);
            if (data.remaining() > 1024) return null;
            return StandardCharsets.UTF_8.newDecoder().decode(data).toString();
        } catch (java.nio.charset.CharacterCodingException | IllegalArgumentException | BufferUnderflowException changed) {
            return null;
        }
    }

    NativeRouteRequest withDestinationName(String name) {
        if (locationIndex == 1 || displayName(name) == null) return this;
        return new NativeRouteRequest(modes, tabModes, selectedTab, origin, destination, originWaypoint,
                NativeRouteResponse.namedWaypoint(destinationWaypoint, name), locationIndex);
    }

    NativeRouteRequest withoutDestinationTitle() {
        NativePlaceResponse.Wire clean = new NativePlaceResponse.Wire();
        copyWithoutWaypointText(destinationWaypoint, 4, clean);
        return new NativeRouteRequest(modes, tabModes, selectedTab, origin, destination, originWaypoint,
                clean.toByteArray(), locationIndex);
    }

    RoutePlan.Mode selectedMode() {
        return tabModes.isEmpty() ? modes.get(0) : mode(tabModes.get(selectedTab));
    }

    NativeRouteRequest withCurrentLocation(Coordinates fix) {
        if (!needsCurrentLocation()) return this;
        if (fix == null || fix.crs != Coordinates.Crs.WGS84 || !RoutePlanner.isMainlandEndpoint(fix)) return null;
        Coordinates supplied = locationIndex == 0 ? origin : destination;
        // Maps can retain an older endpoint. A materially different live fix changes the route.
        if (supplied != null && supplied.distanceMetersTo(fix) > 100) return null;
        return new NativeRouteRequest(modes, tabModes, selectedTab, locationIndex == 0 ? fix : origin,
                locationIndex == 1 ? fix : destination, originWaypoint, destinationWaypoint, -1);
    }

    private static List<RoutePlan.Mode> requestedModes(Message options, long modeNumber,
                                                       List<Integer> tabModes, int active) {
        if (modeNumber != 6) {
            RoutePlan.Mode mode = mode(modeNumber);
            return mode != null && supportsOptions(options, mode)
                    ? Collections.singletonList(mode) : Collections.emptyList();
        }
        // Maps 26.49 packages the visible mode tabs together. wvi.b writes the active tab
        // as an index into the cjtr.c list. Never reinterpret an explicitly selected other tab.
        List<RoutePlan.Mode> requested = new ArrayList<>(3);
        for (int i = 0; i < tabModes.size(); i++) {
            RoutePlan.Mode kind = mode(tabModes.get(i));
            if (kind == null) {
                if (i == active) return Collections.emptyList();
                continue;
            }
            if (!supportsOptions(options, kind)) return Collections.emptyList();
            if (!requested.contains(kind)) requested.add(kind);
        }
        return Collections.unmodifiableList(requested);
    }

    private static RoutePlan.Mode mode(long number) {
        if (number == 0) return RoutePlan.Mode.DRIVING;
        if (number == 2) return RoutePlan.Mode.WALKING;
        if (number == 3) return RoutePlan.Mode.TRANSIT;
        return null;
    }

    private static boolean supportsOptions(Message options, RoutePlan.Mode mode) {
        if (options.integer(7, 0) != 0) return false; // Avoid ferries.
        Message time = options.message(23);
        if (time.hasAny(3) || time.integer(1, 0) != 0) return false; // Scheduled departure/arrival.
        if (mode == RoutePlan.Mode.DRIVING) {
            Message drive = options.message(2);
            return drive.integer(1, 0) == 0 && drive.integer(2, 0) == 0 // Avoid highways/tolls.
                    && drive.integer(41, 0) == 0; // HOV preference.
        }
        Message walk = options.message(68); // Accessible and shaded paths.
        if (walk.integer(1, 0) != 0 || walk.integer(2, 0) != 0) return false;
        if (mode == RoutePlan.Mode.TRANSIT) {
            Message transit = options.message(1);
            long anchor = transit.integer(1, 1000);
            long pattern = transit.integer(8, 1);
            return (anchor == 1000 || anchor == 0 || anchor == 3) && !transit.hasAny(3, 10)
                    && defaultTransitPreferences(transit)
                    && (pattern == 0 || pattern == 1 || pattern == 3 || pattern == 6);
        }
        return true;
    }

    private static boolean defaultTransitPreferences(Message transit) {
        // yli.p populates the default order [2, 1] even with untouched transit settings.
        List<Field> preferences = transit.all(14);
        return preferences.isEmpty() || (preferences.size() == 2
                && new Message(preferences.get(0).bytes(2)).integer(1, -1) == 2
                && new Message(preferences.get(1).bytes(2)).integer(1, -1) == 1);
    }

    static void copyWithoutWaypointText(byte[] waypoint, int tag, NativePlaceResponse.Wire output) {
        int from = 0;
        for (Field title : new Message(ByteBuffer.wrap(waypoint)).all(tag)) {
            if (title.type != 2) continue;
            output.write(waypoint, from, title.offset - from);
            from = title.data.arrayOffset() + title.data.limit();
        }
        output.write(waypoint, from, waypoint.length - from);
    }

    /** Bounded views of individual protobuf messages. Parse only the nested types used above. */
    private static final class Message {
        private static final Message EMPTY = new Message(ByteBuffer.allocate(0));
        final List<Field> fields = new ArrayList<>();

        Message(ByteBuffer in) {
            while (in.hasRemaining()) {
                int offset = in.position();
                long tag = varint(in);
                if (fields.size() >= 256 || tag < 8 || tag > 0xffffffffL) throw new IllegalArgumentException();
                int number = (int) (tag >>> 3);
                int type = (int) tag & 7;
                if (type == 0) {
                    fields.add(new Field(number, type, varint(in), null, offset));
                    continue;
                }
                long size;
                switch (type) {
                    case 1: size = 8; break;
                    case 2: size = varint(in); break;
                    case 5: size = 4; break;
                    default: throw new IllegalArgumentException();
                }
                if (size < 0 || size > in.remaining()) throw new IllegalArgumentException();
                ByteBuffer bytes = in.slice();
                bytes.limit((int) size);
                fields.add(new Field(number, type, 0, bytes, offset));
                in.position(in.position() + (int) size);
            }
        }

        List<Field> all(int number) {
            List<Field> matches = new ArrayList<>();
            for (Field field : fields) if (field.number == number) matches.add(field);
            return matches;
        }

        private String enumCode(int number) {
            Field field = single(number);
            if (field == null) return "-";
            return field.type == 0 && field.value >= 0 && field.value < 64 ? Long.toString(field.value) : "?";
        }

        private String schema() {
            StringBuilder result = new StringBuilder();
            long seen = 0;
            for (Field field : fields) {
                if (field.number > 63 || (seen & (1L << field.number)) != 0) continue;
                if (Long.bitCount(seen) == 16) { result.append('+'); break; }
                seen |= 1L << field.number;
                if (result.length() > 0) result.append(',');
                result.append(field.number).append(':').append(field.type);
            }
            return result.toString();
        }

        boolean hasAny(int... numbers) {
            for (Field field : fields) {
                for (int number : numbers) if (field.number == number) return true;
            }
            return false;
        }

        Field single(int number) {
            Field found = null;
            for (Field field : fields) {
                if (field.number != number) continue;
                if (found != null) throw new IllegalArgumentException();
                found = field;
            }
            return found;
        }

        Message message(int number) {
            Field field = single(number);
            return field == null ? EMPTY : new Message(field.bytes(2));
        }

        long integer(int number, long missing) {
            Field field = single(number);
            if (field == null) return missing;
            if (field.type != 0) throw new IllegalArgumentException();
            return field.value;
        }

        double coordinate(int number) {
            Field field = single(number);
            if (field == null) throw new IllegalArgumentException();
            return field.bytes(1).order(ByteOrder.LITTLE_ENDIAN).getDouble();
        }

        double signedE7(int number) {
            Field field = single(number);
            if (field == null) throw new IllegalArgumentException();
            return field.bytes(5).order(ByteOrder.LITTLE_ENDIAN).getInt() * 1e-7;
        }

        private static long varint(ByteBuffer in) {
            long value = 0;
            for (int shift = 0; shift < 64; shift += 7) {
                int b = in.get() & 255;
                if (shift == 63 && b > 1) throw new IllegalArgumentException();
                value |= (long) (b & 127) << shift;
                if (b < 128) return value;
            }
            throw new IllegalArgumentException();
        }
    }

    private static final class Field {
        final int number, type;
        final long value;
        final ByteBuffer data;

        final int offset;

        Field(int number, int type, long value, ByteBuffer data, int offset) {
            this.offset = offset;
            this.number = number;
            this.type = type;
            this.value = value;
            this.data = data;
        }

        ByteBuffer bytes(int expectedType) {
            if (type != expectedType) throw new IllegalArgumentException();
            return data.duplicate();
        }
    }
}
