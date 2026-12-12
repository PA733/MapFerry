package cn.mapsbridge.ipc;

import android.os.Bundle;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;

/** Negotiated Messenger payload. All versions use named modes and GCJ-02 E7 pairs. */
final class RoutePayload {
    private static final String[] FORMAT_KEYS = {SearchWire.ROUTES, SearchWire.STYLED_ROUTES,
            SearchWire.DETAILED_ROUTES, SearchWire.MANEUVER_ROUTES, SearchWire.ARRIVAL_ROUTES,
            SearchWire.PROVIDER_ARRIVAL_ROUTES, SearchWire.GUIDED_ROUTES, SearchWire.TRANSFER_POINT_ROUTES,
            SearchWire.SPARSE_STATION_ROUTES};
    static final int CURRENT_FORMAT = FORMAT_KEYS.length;
    // The Binder transaction buffer is shared with other transactions in flight.
    static final int MAX_BYTES = 240 * 1024;
    private static final int MAX_STEPS = 2048;
    private static final int MAX_INSTRUCTION_CHARS = 2048;
    private static final int MAX_STOP_CHARS = 256;
    private static final double E7 = 10_000_000.0;

    static void writeReply(Bundle reply, Bundle request, List<RoutePlan> routes) throws IOException {
        // A running Maps process may still have the old module classes after an APK update.
        int format = Math.min(request.getInt(SearchWire.MAX_ROUTE_FORMAT, 1), CURRENT_FORMAT);
        require(format >= 1);
        if (format < 8) routes = legacyAlternatives(reply, routes);
        reply.putByteArray(FORMAT_KEYS[format - 1], encode(routes, format));
    }

    // Older readers need a line for every step and support only three alternatives per mode.
    private static List<RoutePlan> legacyAlternatives(Bundle reply, List<RoutePlan> routes) throws IOException {
        List<RoutePlan> compatible = new ArrayList<>(routes.size());
        int transitCount = 0;
        boolean hasAmapTransit = false;
        for (RoutePlan route : routes) {
            if (route.provider == Provider.AMAP && route.mode == RoutePlan.Mode.TRANSIT) {
                hasAmapTransit = true;
                if (transitCount == RoutePlan.MAX_ALTERNATIVES
                        || route.steps.stream().anyMatch(step -> step.geometry.size() == 1)) continue;
                transitCount++;
            }
            compatible.add(route);
        }
        if (hasAmapTransit && transitCount == 0) {
            // A mode with only unrepresentable alternatives is a delivery failure.
            int[] outcomes = reply.getIntArray(SearchWire.ROUTE_OUTCOMES);
            String[] modes = reply.getStringArray(SearchWire.ROUTE_MODES);
            require(outcomes != null && modes != null && outcomes.length == modes.length);
            int index = Arrays.asList(modes).indexOf(RoutePlan.Mode.TRANSIT.name());
            require(index >= 0 && outcomes[index] == SearchWire.ROUTE_AVAILABLE);
            outcomes[index] = SearchWire.ROUTE_QUERY_FAILED;
        }
        return compatible;
    }

    static List<RoutePlan> readReply(Bundle reply, List<RoutePlan.Mode> expectedModes) throws IOException {
        int format = 0;
        for (int i = 0; i < FORMAT_KEYS.length; i++) {
            if (reply.containsKey(FORMAT_KEYS[i])) {
                require(format == 0);
                format = i + 1;
            }
        }
        require(format != 0);
        return decode(reply.getByteArray(FORMAT_KEYS[format - 1]), expectedModes, format);
    }

    private static byte[] encode(List<RoutePlan> routes, int format) throws IOException {
        require(routes.size() <= maxRoutes(format, Arrays.asList(RoutePlan.Mode.values())));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeByte(routes.size());
        for (RoutePlan route : routes) {
            require(route.steps.size() <= MAX_STEPS);
            out.writeUTF(route.provider.name());
            out.writeUTF(route.mode.name());
            out.writeInt(route.distanceMeters);
            out.writeInt(route.durationSeconds);
            if (format >= 7 && route.mode == RoutePlan.Mode.TRANSIT) out.writeLong(route.estimatedArrivalEpochSeconds);
            if (hasArrivalFlag(format, route.mode)) {
                // A v5 client accepts arrival confirmation only for an AMap driving plan.
                out.writeBoolean(route.arrivalConfirmed && (format >= 6 || route.provider == Provider.AMAP));
            }
            out.writeShort(route.steps.size());
            for (RoutePlan.Step step : route.steps) {
                out.writeUTF(step.mode.name());
                out.writeInt(step.distanceMeters);
                writeText(out, step.instruction, MAX_INSTRUCTION_CHARS);
                writeText(out, step.lineName, MAX_STOP_CHARS);
                writeText(out, step.departureStop, MAX_STOP_CHARS);
                writeText(out, step.arrivalStop, MAX_STOP_CHARS);
                if (format >= 2) {
                    out.writeInt(step.durationSeconds);
                    if (step.mode == RoutePlan.Mode.TRANSIT) {
                        out.writeUTF(step.vehicle.name());
                        out.writeInt(step.lineColorRgb);
                        writeText(out, step.headsign, MAX_STOP_CHARS);
                        out.writeInt(step.stopCount);
                    }
                }
                if (format >= 3) {
                    out.writeInt(step.durationContributionSeconds);
                    if (step.mode == RoutePlan.Mode.TRANSIT) {
                        List<RoutePlan.Stop> stations = step.viaStops;
                        // Earlier readers require a complete name and position for every row.
                        // Retain their previous count-only representation when the list has gaps.
                        if (format < 9 && (step.stopCount != stations.size() + 1
                                || stations.stream().anyMatch(stop -> stop.location == null || stop.name.isEmpty()))) {
                            stations = Collections.emptyList();
                        }
                        require(stations.size() <= RoutePlan.MAX_VIA_STOPS);
                        out.writeShort(stations.size());
                        for (RoutePlan.Stop stop : stations) {
                            writeText(out, stop.name, MAX_STOP_CHARS);
                            if (format >= 9) out.writeBoolean(stop.location != null);
                            if (stop.location != null) writePoint(out, stop.location);
                        }
                    }
                }
                if (hasTurn(format, route.mode, step.mode)) {
                    RoutePlan.Turn turn = step.turn;
                    if (format < 6 && turn == RoutePlan.Turn.U_TURN) turn = RoutePlan.Turn.UNKNOWN;
                    out.writeUTF(turn.name());
                    if (hasEnteringInstruction(format, route.provider, route.mode, step.mode)) {
                        writeText(out, step.enteringInstruction, MAX_INSTRUCTION_CHARS);
                    }
                }
                out.writeInt(step.geometry.size());
                require(bytes.size() + 8L * step.geometry.size() <= MAX_BYTES);
                for (Coordinates point : step.geometry) {
                    writePoint(out, point);
                }
                if (format >= 8 && step.geometry.size() == 1) {
                    // The instruction and its enclosing walk can have different reported lengths.
                    out.writeInt(step.distanceContributionMeters);
                }
            }
        }
        require(bytes.size() <= MAX_BYTES);
        return bytes.toByteArray();
    }

    private static List<RoutePlan> decode(byte[] payload, List<RoutePlan.Mode> expectedModes, int format) throws IOException {
        require(payload != null && payload.length <= MAX_BYTES);
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload));
        int count = in.readUnsignedByte();
        require(!expectedModes.isEmpty() && count <= maxRoutes(format, expectedModes));
        int modeIndex = -1, countInMode = 0;
        List<RoutePlan> routes = new ArrayList<>(count);
        try {
            for (int i = 0; i < count; i++) {
                Provider provider = Provider.valueOf(in.readUTF());
                RoutePlan.Mode mode = RoutePlan.Mode.valueOf(in.readUTF());
                int index = expectedModes.indexOf(mode);
                require(index >= 0 && index >= modeIndex);
                if (index != modeIndex) {
                    modeIndex = index;
                    countInMode = 0;
                }
                countInMode++;
                int limit = format >= 8 ? RoutePlan.maxAlternatives(provider, mode) : RoutePlan.MAX_ALTERNATIVES;
                require(countInMode <= limit);
                int meters = in.readInt();
                int seconds = in.readInt();
                long estimatedArrival = format >= 7 && mode == RoutePlan.Mode.TRANSIT ? in.readLong() : 0;
                int arrivalFlag = hasArrivalFlag(format, mode) ? in.readUnsignedByte() : 0;
                require(arrivalFlag <= 1 && (arrivalFlag == 0 || format >= 6 || provider == Provider.AMAP));
                int stepCount = in.readUnsignedShort();
                require(provider != Provider.SAMPLE && meters >= 0 && seconds >= 0
                        && stepCount > 0 && stepCount <= MAX_STEPS);
                require(routes.isEmpty() || routes.get(0).provider == provider);
                List<RoutePlan.Step> steps = new ArrayList<>(stepCount);
                for (int s = 0; s < stepCount; s++) {
                    RoutePlan.Mode stepMode = RoutePlan.Mode.valueOf(in.readUTF());
                    int stepMeters = in.readInt();
                    require(stepMeters >= -1);
                    String instruction = readText(in, MAX_INSTRUCTION_CHARS);
                    String line = readText(in, MAX_STOP_CHARS);
                    String departure = readText(in, MAX_STOP_CHARS);
                    String arrival = readText(in, MAX_STOP_CHARS);
                    int stepSeconds = format >= 2 ? in.readInt() : -1;
                    RoutePlan.Vehicle vehicle = RoutePlan.Vehicle.UNKNOWN;
                    int color = -1, stops = -1;
                    String headsign = "";
                    if (format >= 2 && stepMode == RoutePlan.Mode.TRANSIT) {
                        vehicle = RoutePlan.Vehicle.valueOf(in.readUTF());
                        color = in.readInt();
                        headsign = readText(in, MAX_STOP_CHARS);
                        stops = in.readInt();
                    }
                    require(stepSeconds >= -1 && stops >= -1 && color >= -1 && color <= 0xffffff);
                    int contribution = format >= 3 ? in.readInt() : stepSeconds;
                    require(contribution >= -1);
                    List<RoutePlan.Stop> via = Collections.emptyList();
                    if (format >= 3 && stepMode == RoutePlan.Mode.TRANSIT) {
                        int countVia = in.readUnsignedShort();
                        require(countVia <= RoutePlan.MAX_VIA_STOPS);
                        via = new ArrayList<>(countVia);
                        for (int v = 0; v < countVia; v++) {
                            String name = readText(in, MAX_STOP_CHARS);
                            int present = format < 9 ? 1 : in.readUnsignedByte();
                            require(present <= 1);
                            via.add(new RoutePlan.Stop(name, present == 1 ? readPoint(in) : null));
                        }
                    }
                    RoutePlan.Turn turn = hasTurn(format, mode, stepMode)
                            ? RoutePlan.Turn.valueOf(in.readUTF()) : RoutePlan.Turn.UNKNOWN;
                    String entering = hasEnteringInstruction(format, provider, mode, stepMode)
                            ? readText(in, MAX_INSTRUCTION_CHARS) : "";
                    int points = in.readInt();
                    require(points >= (format >= 8 ? 1 : 2) && points <= in.available() / 8);
                    List<Coordinates> geometry = new ArrayList<>(points);
                    for (int p = 0; p < points; p++) {
                        geometry.add(readPoint(in));
                    }
                    RoutePlan.Step step = new RoutePlan.Step(stepMode, instruction, geometry, line, departure, arrival,
                            stepMeters, stepSeconds, vehicle, color, headsign, stops, contribution, via);
                    if (step.geometry.size() == 1) {
                        require(format >= 8 && points == 1 && provider == Provider.AMAP
                                && mode == RoutePlan.Mode.TRANSIT && stepMode == RoutePlan.Mode.WALKING);
                        int walkingBlockMeters = in.readInt();
                        require(walkingBlockMeters >= -1);
                        step = step.withDistanceContribution(walkingBlockMeters);
                    }
                    steps.add(step.withTurn(turn).withEnteringInstruction(entering));
                }
                routes.add(new RoutePlan(provider, mode, meters, seconds, steps, arrivalFlag == 1, estimatedArrival));
            }
        } catch (IllegalArgumentException invalidValue) {
            throw new IOException("Invalid route payload");
        }
        require(in.available() == 0);
        return routes;
    }

    private static int maxRoutes(int format, List<RoutePlan.Mode> modes) {
        if (format < 8) return RoutePlan.MAX_ALTERNATIVES * modes.size();
        int total = 0;
        for (RoutePlan.Mode mode : modes) total += RoutePlan.maxAlternatives(Provider.AMAP, mode);
        return total;
    }

    private static Coordinates readPoint(DataInputStream in) throws IOException {
        return Coordinates.gcj02(in.readInt() / E7, in.readInt() / E7);
    }

    private static boolean hasArrivalFlag(int format, RoutePlan.Mode mode) {
        return (format >= 5 && mode == RoutePlan.Mode.DRIVING) || (format >= 7 && mode == RoutePlan.Mode.WALKING);
    }

    private static boolean hasTurn(int format, RoutePlan.Mode mode, RoutePlan.Mode stepMode) {
        return (format >= 4 && stepMode == RoutePlan.Mode.DRIVING)
                || (format >= 7 && mode == RoutePlan.Mode.WALKING && stepMode == RoutePlan.Mode.WALKING);
    }

    private static boolean hasEnteringInstruction(int format, Provider provider, RoutePlan.Mode mode,
                                                  RoutePlan.Mode stepMode) {
        return (format >= 6 && provider == Provider.BAIDU && stepMode == RoutePlan.Mode.DRIVING)
                || (format >= 7 && mode == RoutePlan.Mode.WALKING && stepMode == RoutePlan.Mode.WALKING);
    }

    private static void writePoint(DataOutputStream out, Coordinates point) throws IOException {
        require(point.crs == Coordinates.Crs.GCJ02);
        out.writeInt((int) Math.round(point.latitude * E7));
        out.writeInt((int) Math.round(point.longitude * E7));
    }

    private static String readText(DataInputStream in, int limit) throws IOException {
        String value = in.readUTF();
        require(value.length() <= limit);
        return value;
    }

    private static void writeText(DataOutputStream out, String value, int limit) throws IOException {
        require(value.length() <= limit);
        out.writeUTF(value);
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("Unsupported route payload");
    }
}
