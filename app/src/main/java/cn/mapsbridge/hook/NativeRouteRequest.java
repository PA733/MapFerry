package cn.mapsbridge.hook;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.RoutePlan;
import dev.mapsbridge.core.RoutePlanner;

/** Reads the TactileDirectionsRequestProto at the verified GetDirections transport boundary. */
final class NativeRouteRequest {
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

    /** Bounded views of individual protobuf messages. Parse only the nested types used above. */
    private static final class Message {
        private static final Message EMPTY = new Message(ByteBuffer.allocate(0));
        final List<Field> fields = new ArrayList<>();

        Message(ByteBuffer in) {
            while (in.hasRemaining()) {
                long tag = varint(in);
                if (fields.size() >= 256 || tag < 8 || tag > 0xffffffffL) throw new IllegalArgumentException();
                int number = (int) (tag >>> 3);
                int type = (int) tag & 7;
                if (type == 0) {
                    fields.add(new Field(number, type, varint(in), null));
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
                fields.add(new Field(number, type, 0, bytes));
                in.position(in.position() + (int) size);
            }
        }

        List<Field> all(int number) {
            List<Field> matches = new ArrayList<>();
            for (Field field : fields) if (field.number == number) matches.add(field);
            return matches;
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

        Field(int number, int type, long value, ByteBuffer data) {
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
