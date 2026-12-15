package com.ypemc.mapferry.ipc;

import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Parcel;
import android.os.RemoteException;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;
import com.ypemc.mapferry.core.SearchException;

/** Run on ART in an isolated shell process. All route points identify public Beijing landmarks. */
public final class RouteClientFixture extends ContextWrapper implements SearchClient.RouteListener {
    private enum Case { WALK, DRIVE, TRANSIT, LEGACY_REPLY, V2_REPLY, V3_REPLY, EMPTY, FAIL, WRONG_MODE, TRUNCATED, CANCEL, SILENT, MIXED,
        MIXED_EMPTY_SLOT, MIXED_ALL_EMPTY, MIXED_MISSING, MIXED_DUPLICATE, MIXED_OUT_OF_ORDER, MIXED_TOO_MANY,
        MIXED_OUTCOMES, MIXED_ALL_ISSUES, MIXED_OUTCOME_COUNT, MIXED_UNKNOWN_OUTCOME, MIXED_OVERSIZED_CODE,
        MIXED_ROUTE_WITH_ERROR, MIXED_SUCCESS_WITHOUT_ROUTE,
        MIXED_FAIL, MIXED_WRONG_SOURCE, MIXED_CANCEL, NAVIGATION, MIXED_GUIDED, TRANSIT_GUIDED,
        REROUTE(Provider.AMAP, RoutePlan.Mode.DRIVING), REROUTE_WRONG_SOURCE(Provider.AMAP, RoutePlan.Mode.DRIVING),
        REROUTE_UNEXPECTED_OUTCOMES(Provider.AMAP, RoutePlan.Mode.DRIVING),
        BAIDU_REROUTE(Provider.BAIDU, RoutePlan.Mode.DRIVING), BAIDU_REROUTE_WRONG_SOURCE(Provider.BAIDU, RoutePlan.Mode.DRIVING),
        AMAP_WALK(Provider.AMAP, RoutePlan.Mode.WALKING), BAIDU_WALK(Provider.BAIDU, RoutePlan.Mode.WALKING),
        AMAP_TRANSIT(Provider.AMAP, RoutePlan.Mode.TRANSIT), BAIDU_TRANSIT(Provider.BAIDU, RoutePlan.Mode.TRANSIT),
        WALK_WRONG_SOURCE(Provider.AMAP, RoutePlan.Mode.WALKING), TRANSIT_WRONG_SOURCE(Provider.BAIDU, RoutePlan.Mode.TRANSIT),
        WALK_WRONG_MODE(Provider.AMAP, RoutePlan.Mode.WALKING);

        final Provider rerouteSource;
        final RoutePlan.Mode rerouteMode;
        Case() { this(null, null); }
        Case(Provider source, RoutePlan.Mode mode) { rerouteSource = source; rerouteMode = mode; }
    }
    private static final Coordinates START = Coordinates.wgs84(39.9087, 116.3975);
    private static final Coordinates END = Coordinates.wgs84(39.9025, 116.4272);
    private final Handler main = new Handler(Looper.getMainLooper(), this::receive);
    private final Case scenario;
    private final RoutePlan.Mode mode;
    private Runnable cancel;
    private int requests, releases, notifications, cancellations;

    private RouteClientFixture(Case scenario) {
        super(null);
        this.scenario = scenario;
        this.mode = rerouting() ? scenario.rerouteMode : scenario == Case.DRIVE || scenario == Case.NAVIGATION || scenario == Case.V3_REPLY ? RoutePlan.Mode.DRIVING :
                scenario == Case.TRANSIT || scenario == Case.TRANSIT_GUIDED || scenario == Case.LEGACY_REPLY || scenario == Case.V2_REPLY
                        ? RoutePlan.Mode.TRANSIT : RoutePlan.Mode.WALKING;
    }

    @Override public Context getApplicationContext() { return this; }
    @Override public ContentResolver getContentResolver() { throw new SecurityException("fixture"); }
    @Override public boolean bindService(Intent intent, ServiceConnection connection, int flags) {
        ComponentName target = new ComponentName(SearchWire.MODULE, SearchWire.SERVICE);
        check(target.equals(intent.getComponent()));
        main.post(() -> connection.onServiceConnected(target, new Messenger(main).getBinder()));
        return true;
    }

    @Override public void unbindService(ServiceConnection connection) { releases++; }

    private List<RoutePlan.Mode> requestedModes() {
        return scenario.name().startsWith("MIXED") ?
                Arrays.asList(RoutePlan.Mode.TRANSIT, RoutePlan.Mode.WALKING, RoutePlan.Mode.DRIVING) :
                Collections.singletonList(mode);
    }

    private boolean cancelled() { return scenario == Case.CANCEL || scenario == Case.MIXED_CANCEL; }

    private boolean rerouting() { return scenario.rerouteSource != null; }

    private static RoutePlan route(RoutePlan.Mode mode) {
        List<Coordinates> shape = Arrays.asList(START.toGcj02(), END.toGcj02());
        List<RoutePlan.Stop> via = Arrays.asList(new RoutePlan.Stop("王府井", Coordinates.gcj02(39.9083, 116.4177)),
                new RoutePlan.Stop("东单", Coordinates.gcj02(39.9083, 116.4261)));
        RoutePlan.Step step = mode == RoutePlan.Mode.TRANSIT ?
                new RoutePlan.Step(mode, "乘车", shape, "示例 1 号线", "天安门东", "北京站前街", 3033, 600,
                        RoutePlan.Vehicle.METRO, 0x3377bb, "示例方向", 3, 600, via, "北京", "module-only") :
                new RoutePlan.Step(mode, "前行", shape, "", "", "", 3100);
        if (mode == RoutePlan.Mode.DRIVING) step = step.withTurn(RoutePlan.Turn.SLIGHT_RIGHT);
        List<RoutePlan.Step> steps = mode == RoutePlan.Mode.TRANSIT ?
                Arrays.asList(new RoutePlan.Step(RoutePlan.Mode.WALKING, "步行至车站", shape, "", "", "", -1, -1,
                        RoutePlan.Vehicle.UNKNOWN, -1, "", -1, 95, Collections.emptyList()), step) :
                Collections.singletonList(step);
        return new RoutePlan(Provider.AMAP, mode, 3100, 800, steps, mode == RoutePlan.Mode.DRIVING);
    }

    private static Bundle roundTrip(Bundle data) {
        Parcel parcel = Parcel.obtain();
        try {
            parcel.writeBundle(data);
            parcel.setDataPosition(0);
            return parcel.readBundle();
        } finally {
            parcel.recycle();
        }
    }

    public static List<RoutePlan> roundTripDriving(List<RoutePlan> plans) throws java.io.IOException {
        return roundTripRoad(plans, RoutePlan.Mode.DRIVING);
    }

    public static List<RoutePlan> roundTripRoad(List<RoutePlan> plans, RoutePlan.Mode mode) throws java.io.IOException {
        Bundle request = new Bundle(), reply = new Bundle();
        request.putInt(SearchWire.MAX_ROUTE_FORMAT, RoutePayload.CURRENT_FORMAT);
        RoutePayload.writeReply(reply, request, plans);
        return RoutePayload.readReply(roundTrip(reply), Collections.singletonList(mode));
    }

    private boolean receive(Message request) {
        if (request.what == SearchWire.CANCEL) {
            cancellations++;
            return true;
        }
        boolean explicitGuidance = scenario == Case.MIXED_GUIDED || scenario == Case.TRANSIT_GUIDED;
        if (rerouting()) {
            check(SearchWire.rerouteProvider(request.what) == scenario.rerouteSource);
            boolean originalDrivingOperation = request.what == SearchWire.REROUTE_AMAP_DRIVING
                    || request.what == SearchWire.REROUTE_BAIDU_DRIVING;
            check(originalDrivingOperation == (mode == RoutePlan.Mode.DRIVING));
        } else if (explicitGuidance) check(request.what == SearchWire.PLAN_GUIDED_ROUTES);
        else check(request.what == (scenario == Case.NAVIGATION ? SearchWire.PLAN_NAVIGATION : SearchWire.PLAN_ROUTE));
        requests++;
        Bundle args = roundTrip(request.getData());
        List<RoutePlan.Mode> requested = requestedModes();
        String[] names = args.getStringArray(SearchWire.ROUTE_MODES);
        check(args.getBoolean(SearchWire.WANT_ROUTE_OUTCOMES) == !rerouting());
        check(args.size() == (rerouting() ? 3 : explicitGuidance ? 5 : 4) && args.getInt(SearchWire.MAX_ROUTE_FORMAT) == RoutePayload.CURRENT_FORMAT
                && names != null && names.length == requested.size());
        if (explicitGuidance) {
            String guided = scenario == Case.MIXED_GUIDED ? "WALKING" : "TRANSIT";
            check(Arrays.equals(args.getStringArray(SearchWire.NAVIGATION_MODES), new String[]{guided}));
        }
        for (int i = 0; i < names.length; i++) check(names[i].equals(requested.get(i).name()));
        check(Arrays.equals(args.getDoubleArray(SearchWire.ROUTE_ENDPOINTS),
                new double[]{START.latitude, START.longitude, END.latitude, END.longitude}));
        if (scenario == Case.SILENT) return true;
        int kind = scenario == Case.FAIL || scenario == Case.MIXED_FAIL ? SearchWire.ERROR : SearchWire.ROUTE_PLANS;
        Message reply = Message.obtain(null, kind, request.arg1, 0);
        try {
            List<RoutePlan> payload = new ArrayList<>();
            for (RoutePlan.Mode option : requested) {
                if (scenario == Case.EMPTY || scenario == Case.MIXED_ALL_EMPTY
                        || scenario == Case.MIXED_ALL_ISSUES
                        || scenario == Case.MIXED_OUTCOMES && option != RoutePlan.Mode.TRANSIT
                        || option == RoutePlan.Mode.TRANSIT && (scenario == Case.MIXED_SUCCESS_WITHOUT_ROUTE
                                || scenario == Case.MIXED_UNKNOWN_OUTCOME || scenario == Case.MIXED_OVERSIZED_CODE)
                        || scenario == Case.MIXED_EMPTY_SLOT && option == RoutePlan.Mode.WALKING) continue;
                RoutePlan row = route(scenario == Case.WRONG_MODE || scenario == Case.WALK_WRONG_MODE
                        ? RoutePlan.Mode.DRIVING : option);
                if (rerouting()) {
                    Provider provider = scenario.rerouteSource;
                    if (scenario.name().endsWith("WRONG_SOURCE")) {
                        provider = provider == Provider.AMAP ? Provider.BAIDU : Provider.AMAP;
                    }
                    row = new RoutePlan(provider, row.mode, row.distanceMeters, row.durationSeconds, row.steps, row.arrivalConfirmed);
                } else if (scenario == Case.MIXED_WRONG_SOURCE && option == RoutePlan.Mode.DRIVING) {
                    row = new RoutePlan(Provider.BAIDU, row.mode, row.distanceMeters, row.durationSeconds, row.steps);
                }
                payload.add(row);
                if (scenario == Case.MIXED_TOO_MANY && option == RoutePlan.Mode.WALKING)
                    payload.addAll(Collections.nCopies(RoutePlan.MAX_ALTERNATIVES, row));
            }
            if (scenario == Case.MIXED_OUT_OF_ORDER) Collections.swap(payload, 1, 2);
            Bundle data = new Bundle();
            String[] completed = names.clone();
            if (scenario == Case.MIXED_MISSING) completed = Arrays.copyOf(names, names.length - 1);
            if (scenario == Case.MIXED_DUPLICATE) completed[1] = completed[0];
            data.putStringArray(SearchWire.ROUTE_MODES, completed);
            int[] outcomes = switch (scenario) {
                case MIXED_OUTCOMES -> new int[]{0, 20803, SearchWire.ROUTE_QUERY_FAILED};
                case MIXED_ALL_ISSUES -> new int[]{SearchWire.ROUTE_NO_ROUTES, 20803, 20803};
                case MIXED_OUTCOME_COUNT -> new int[]{0, 0};
                case MIXED_UNKNOWN_OUTCOME -> new int[]{-3, 0, 0};
                case MIXED_OVERSIZED_CODE -> new int[]{1_000_000, 0, 0};
                case MIXED_ROUTE_WITH_ERROR -> new int[]{20803, 0, 0};
                case MIXED_SUCCESS_WITHOUT_ROUTE, MIXED_CANCEL, MIXED_GUIDED -> new int[]{0, 0, 0};
                case REROUTE_UNEXPECTED_OUTCOMES -> new int[]{0};
                default -> null; // Legacy service without per-mode outcomes.
            };
            if (outcomes != null) data.putIntArray(SearchWire.ROUTE_OUTCOMES, outcomes);
            if (scenario == Case.V2_REPLY) args.putInt(SearchWire.MAX_ROUTE_FORMAT, 2);
            if (scenario == Case.V3_REPLY) args.putInt(SearchWire.MAX_ROUTE_FORMAT, 3);
            RoutePayload.writeReply(data, scenario == Case.LEGACY_REPLY ? new Bundle() : args, payload);
            if (scenario == Case.TRUNCATED) {
                byte[] bytes = data.getByteArray(SearchWire.SPARSE_STATION_ROUTES);
                data.putByteArray(SearchWire.SPARSE_STATION_ROUTES, Arrays.copyOf(bytes, bytes.length - 1));
            }
            reply.setData(roundTrip(data));
            if (cancelled()) cancel.run();
            request.replyTo.send(reply);
            if (scenario == Case.MIXED_OUTCOMES) {
                Message duplicate = Message.obtain(null, kind, request.arg1, 0);
                duplicate.setData(roundTrip(data));
                request.replyTo.send(duplicate);
            }
        } catch (IOException | RemoteException failure) {
            throw new AssertionError(failure);
        }
        return true;
    }

    @Override public void onRoutes(List<RoutePlan> routes, Map<RoutePlan.Mode, Integer> issues) {
        notifications++;
        switch (scenario) {
            case MIXED_OUTCOMES -> {
                check(routes.size() == 1 && routes.get(0).mode == RoutePlan.Mode.TRANSIT);
                check(issues.equals(Map.of(RoutePlan.Mode.WALKING, 20803,
                        RoutePlan.Mode.DRIVING, SearchWire.ROUTE_QUERY_FAILED)));
            }
            case MIXED_ALL_ISSUES -> {
                check(routes.isEmpty());
                check(issues.equals(Map.of(RoutePlan.Mode.TRANSIT, SearchWire.ROUTE_NO_ROUTES,
                        RoutePlan.Mode.WALKING, 20803, RoutePlan.Mode.DRIVING, 20803)));
            }
            case MIXED_GUIDED -> {
                check(issues.isEmpty() && routes.size() == 3);
                for (int i = 0; i < routes.size(); i++) check(routes.get(i).mode == requestedModes().get(i));
            }
            default -> throw new AssertionError("Unexpected per-mode callback for " + scenario);
        }
    }

    @Override public void onRoutes(List<RoutePlan> routes) {
        notifications++;
        check(scenario != Case.REROUTE_UNEXPECTED_OUTCOMES);
        if (scenario == Case.MIXED) {
            check(routes.size() == 3);
            for (int i = 0; i < 3; i++) check(routes.get(i).mode == requestedModes().get(i));
            return;
        }
        if (scenario == Case.MIXED_EMPTY_SLOT) {
            check(routes.size() == 2 && routes.get(0).mode == RoutePlan.Mode.TRANSIT
                    && routes.get(1).mode == RoutePlan.Mode.DRIVING);
            return;
        }
        if (scenario == Case.EMPTY || scenario == Case.MIXED_ALL_EMPTY) {
            check(routes.isEmpty());
            return;
        }
        check(scenario == Case.DRIVE || scenario == Case.NAVIGATION || rerouting() || scenario == Case.TRANSIT_GUIDED
                || scenario == Case.WALK || scenario == Case.TRANSIT
                || scenario == Case.LEGACY_REPLY || scenario == Case.V2_REPLY || scenario == Case.V3_REPLY);
        check(routes.size() == 1);
        RoutePlan expected = route(mode);
        RoutePlan actual = routes.get(0);
        check(actual.provider == (rerouting() ? scenario.rerouteSource : expected.provider)
                && actual.mode == mode && actual.distanceMeters == 3100
                && actual.durationSeconds == 800 && actual.steps.size() == expected.steps.size());
        check(actual.arrivalConfirmed == (expected.arrivalConfirmed && scenario != Case.V3_REPLY));
        for (int i = 0; i < actual.steps.size(); i++) {
            RoutePlan.Step step = actual.steps.get(i);
            check(step.mode == expected.steps.get(i).mode && step.instruction.equals(expected.steps.get(i).instruction));
            check(step.distanceMeters == expected.steps.get(i).distanceMeters);
            check(step.lineName.equals(expected.steps.get(i).lineName)
                    && step.departureStop.equals(expected.steps.get(i).departureStop)
                    && step.arrivalStop.equals(expected.steps.get(i).arrivalStop));
            RoutePlan.Step sent = expected.steps.get(i);
            check(step.turn == (scenario == Case.V3_REPLY ? RoutePlan.Turn.UNKNOWN : sent.turn));
            boolean legacy = scenario == Case.LEGACY_REPLY;
            check(step.durationSeconds == (legacy ? -1 : sent.durationSeconds));
            check(step.vehicle == (legacy ? RoutePlan.Vehicle.UNKNOWN : sent.vehicle));
            check(step.lineColorRgb == (legacy ? -1 : sent.lineColorRgb));
            check(step.headsign.equals(legacy ? "" : sent.headsign));
            check(step.stopCount == (legacy ? -1 : sent.stopCount));
            boolean detailed = !legacy && scenario != Case.V2_REPLY;
            check(step.durationContributionSeconds == (detailed ? sent.durationContributionSeconds : step.durationSeconds));
            check(step.lineCity.isEmpty() && step.lineId.isEmpty());
            check(step.viaStops.size() == (detailed ? sent.viaStops.size() : 0));
            for (int v = 0; v < step.viaStops.size(); v++) {
                RoutePlan.Stop received = step.viaStops.get(v), original = sent.viaStops.get(v);
                check(received.name.equals(original.name) && received.location.distanceMetersTo(original.location) < 0.02);
            }
            check(step.geometry.size() == 2 && step.geometry.get(0).distanceMetersTo(START.toGcj02()) < 0.02
                    && step.geometry.get(1).distanceMetersTo(END.toGcj02()) < 0.02);
        }
    }

    @Override public void onUnavailable() {
        notifications++;
        check(scenario == Case.FAIL || scenario == Case.WRONG_MODE || scenario == Case.TRUNCATED || scenario == Case.SILENT
                || scenario == Case.MIXED_MISSING || scenario == Case.MIXED_DUPLICATE || scenario == Case.MIXED_OUT_OF_ORDER
                || scenario == Case.MIXED_TOO_MANY || scenario == Case.MIXED_FAIL || scenario == Case.MIXED_WRONG_SOURCE
                || scenario == Case.MIXED_OUTCOME_COUNT || scenario == Case.MIXED_UNKNOWN_OUTCOME
                || scenario == Case.MIXED_OVERSIZED_CODE || scenario == Case.MIXED_ROUTE_WITH_ERROR
                || scenario == Case.MIXED_SUCCESS_WITHOUT_ROUTE || scenario == Case.REROUTE_UNEXPECTED_OUTCOMES
                || scenario.name().endsWith("WRONG_SOURCE") || scenario == Case.WALK_WRONG_MODE);
    }

    private static void oversized() {
        List<Coordinates> points = new ArrayList<>();
        Coordinates a = START.toGcj02(), b = END.toGcj02();
        for (int i = 0; i < RoutePayload.MAX_BYTES / 8; i++) points.add((i & 1) == 0 ? a : b);
        RoutePlan.Step large = new RoutePlan.Step(RoutePlan.Mode.DRIVING, "驾车", points);
        try {
            Bundle args = new Bundle();
            args.putInt(SearchWire.MAX_ROUTE_FORMAT, RoutePayload.CURRENT_FORMAT);
            RoutePayload.writeReply(new Bundle(), args, Collections.singletonList(new RoutePlan(
                    Provider.BAIDU, RoutePlan.Mode.DRIVING, 123, 10, Collections.singletonList(large))));
            throw new AssertionError("Oversized response was accepted");
        } catch (IOException expected) {
            // Must fall back with the original preview, never truncate the polyline.
        }
    }

    /** A pre-upgrade host asks without a version and reads this exact V1 layout. */
    private static void legacyPayload() throws IOException {
        List<Coordinates> geometry = Arrays.asList(Coordinates.gcj02(39.9, 116.4), Coordinates.gcj02(39.9001, 116.4002));
        RoutePlan.Step step = new RoutePlan.Step(RoutePlan.Mode.TRANSIT, "ride", geometry,
                "M1", "A", "B", 720, 45, RoutePlan.Vehicle.METRO, 0, "C", 1);
        RoutePlan route = new RoutePlan(Provider.AMAP, RoutePlan.Mode.TRANSIT, 998, 123, Collections.singletonList(step));
        Bundle reply = new Bundle();
        RoutePayload.writeReply(reply, new Bundle(), Collections.singletonList(route));
        byte[] expected = Base64.getDecoder().decode(
                "AQAEQU1BUAAHVFJBTlNJVAAAA+YAAAB7AAEAB1RSQU5TSVQAAALQAARyaWRlAAJNMQABQQABQgAAAAIXyEHARWE7ABfIRahFYULQ");
        check(reply.size() == 1 && Arrays.equals(expected, reply.getByteArray(SearchWire.ROUTES)));
        Bundle v2Client = new Bundle(), v2Reply = new Bundle();
        v2Client.putInt(SearchWire.MAX_ROUTE_FORMAT, 2);
        RoutePayload.writeReply(v2Reply, v2Client, Collections.singletonList(route));
        byte[] expectedV2 = Base64.getDecoder().decode(
                "AQAEQU1BUAAHVFJBTlNJVAAAA+YAAAB7AAEAB1RSQU5TSVQAAALQAARyaWRlAAJNMQABQQABQgAAAC0ABU1FVFJPAAAAAAABQwAAAAEAAAACF8hBwEVhOwAXyEWoRWFC0A==");
        check(v2Reply.size() == 1 && Arrays.equals(expectedV2, v2Reply.getByteArray(SearchWire.STYLED_ROUTES)));
    }

    private static void arrivalPayload() throws IOException {
        RoutePlan marked = route(RoutePlan.Mode.DRIVING);
        RoutePlan plain = new RoutePlan(marked.provider, marked.mode, marked.distanceMeters, marked.durationSeconds,
                marked.steps);
        List<RoutePlan> plans = Arrays.asList(marked, plain);
        for (int version = 1; version <= RoutePayload.CURRENT_FORMAT; version++) {
            Bundle request = new Bundle(), reply = new Bundle();
            request.putInt(SearchWire.MAX_ROUTE_FORMAT, version);
            RoutePayload.writeReply(reply, request, plans);
            List<RoutePlan> result = RoutePayload.readReply(roundTrip(reply), Collections.singletonList(marked.mode));
            check(result.size() == 2 && result.get(0).arrivalConfirmed == (version >= 5)
                    && !result.get(1).arrivalConfirmed);
            RoutePlan.Step turn = marked.steps.get(0).withTurn(RoutePlan.Turn.U_TURN).withEnteringInstruction("调头");
            RoutePlan baidu = new RoutePlan(Provider.BAIDU, marked.mode, marked.distanceMeters,
                    marked.durationSeconds, Collections.singletonList(turn), true);
            Bundle baiduReply = new Bundle();
            RoutePayload.writeReply(baiduReply, request, Collections.singletonList(baidu));
            RoutePlan decoded = RoutePayload.readReply(roundTrip(baiduReply), List.of(marked.mode)).get(0);
            check(decoded.provider == Provider.BAIDU && decoded.arrivalConfirmed == (version >= 6));
            check(decoded.steps.get(0).turn == (version >= 6 ? RoutePlan.Turn.U_TURN : RoutePlan.Turn.UNKNOWN));
            check(decoded.steps.get(0).enteringInstruction.equals(version >= 6 ? "调头" : ""));
        }
    }

    private static void walkingPayload() throws IOException {
        List<Coordinates> shape = Arrays.asList(Coordinates.gcj02(39.9, 116.4), Coordinates.gcj02(39.9001, 116.4002));
        RoutePlan.Step step = new RoutePlan.Step(RoutePlan.Mode.WALKING, "walk", shape, "", "", "", 23, 19,
                RoutePlan.Vehicle.UNKNOWN, -1, "", -1).withTurn(RoutePlan.Turn.RIGHT).withEnteringInstruction("向右走");
        byte[] legacyV6 = Base64.getDecoder().decode(
                "AQAFQkFJRFUAB1dBTEtJTkcAAAAXAAAAEwABAAdXQUxLSU5HAAAAFwAEd2FsawAAAAAAAAAAABMAAAATAAAAAhfIQcBFYTsAF8hFqEVhQtA=");
        for (Provider provider : new Provider[]{Provider.AMAP, Provider.BAIDU}) {
            RoutePlan walk = new RoutePlan(provider, RoutePlan.Mode.WALKING, 23, 19, List.of(step), true);
            for (int format = 1; format <= RoutePayload.CURRENT_FORMAT; format++) {
                Bundle request = new Bundle(), response = new Bundle();
                request.putInt(SearchWire.MAX_ROUTE_FORMAT, format);
                RoutePayload.writeReply(response, request, List.of(walk));
                if (provider == Provider.BAIDU && format == 6) {
                    check(Arrays.equals(legacyV6, response.getByteArray(SearchWire.PROVIDER_ARRIVAL_ROUTES)));
                }
                RoutePlan result = RoutePayload.readReply(roundTrip(response), List.of(walk.mode)).get(0);
                check(result.provider == provider && result.arrivalConfirmed == (format >= 7));
                RoutePlan.Step restored = result.steps.get(0);
                check(restored.turn == (format >= 7 ? RoutePlan.Turn.RIGHT : RoutePlan.Turn.UNKNOWN));
                check(restored.enteringInstruction.equals(format >= 7 ? "向右走" : ""));
            }
        }
    }

    private static void transitArrivalPayload() throws IOException {
        // Keep the provider's absolute estimate after waiting for or persisting the route.
        long arrival = 1_800_000_000L;
        RoutePlan plain = route(RoutePlan.Mode.TRANSIT);
        RoutePlan marked = plain.withEstimatedArrival(arrival);
        for (int format = 1; format <= RoutePayload.CURRENT_FORMAT; format++) {
            Bundle request = new Bundle(), response = new Bundle();
            request.putInt(SearchWire.MAX_ROUTE_FORMAT, format);
            RoutePayload.writeReply(response, request, List.of(marked, plain));
            List<RoutePlan> restored = RoutePayload.readReply(roundTrip(response), List.of(RoutePlan.Mode.TRANSIT));
            check(restored.get(0).estimatedArrivalEpochSeconds == (format >= 7 ? arrival : 0));
            check(restored.get(1).estimatedArrivalEpochSeconds == 0);
            if (format == 7) {
                byte[] bytes = response.getByteArray(SearchWire.GUIDED_ROUTES);
                DataInputStream cursor = new DataInputStream(new ByteArrayInputStream(bytes));
                check(cursor.readUnsignedByte() == 2);
                cursor.readUTF(); // provider
                cursor.readUTF(); // mode
                cursor.readInt(); // distance
                cursor.readInt(); // duration
                int offset = bytes.length - cursor.available();
                check(cursor.readLong() == arrival);
                ByteBuffer.wrap(bytes).putLong(offset, -1);
                response.putByteArray(SearchWire.GUIDED_ROUTES, bytes);
                try {
                    RoutePayload.readReply(roundTrip(response), List.of(RoutePlan.Mode.TRANSIT));
                    throw new AssertionError("Invalid absolute arrival time accepted");
                } catch (IOException expected) {
                    // Zero is the representation for an unknown time.
                }
            }
        }
    }

    private static void partialStationPayload() throws IOException {
        RoutePlan base = route(RoutePlan.Mode.TRANSIT);
        RoutePlan.Step ride = base.steps.get(1);
        List<RoutePlan.Stop> stops = List.of(new RoutePlan.Stop("East Gate", null),
                new RoutePlan.Stop("", ride.viaStops.get(0).location), new RoutePlan.Stop("", null),
                ride.viaStops.get(1));
        RoutePlan.Step sparse = new RoutePlan.Step(ride.mode, ride.instruction, ride.geometry, ride.lineName,
                ride.departureStop, ride.arrivalStop, ride.distanceMeters, ride.durationSeconds, ride.vehicle,
                ride.lineColorRgb, ride.headsign, 6, ride.durationSeconds, stops);
        RoutePlan plan = base.withSteps(List.of(sparse));
        for (int format = 1; format <= RoutePayload.CURRENT_FORMAT; format++) {
            Bundle request = new Bundle(), reply = new Bundle();
            request.putInt(SearchWire.MAX_ROUTE_FORMAT, format);
            RoutePayload.writeReply(reply, request, List.of(plan));
            RoutePlan.Step decoded = RoutePayload.readReply(roundTrip(reply), List.of(plan.mode)).get(0).steps.get(0);
            check(decoded.stopCount == (format == 1 ? -1 : 6));
            if (format < 9) {
                check(decoded.viaStops.isEmpty());
            } else {
                check(decoded.viaStops.size() == stops.size());
                for (int i = 0; i < stops.size(); i++) {
                    RoutePlan.Stop actual = decoded.viaStops.get(i), expected = stops.get(i);
                    check(actual.name.equals(expected.name));
                    check(expected.location == null ? actual.location == null
                            : expected.location.distanceMetersTo(actual.location) < 0.02);
                }
                if (format == 9) {
                    byte[] bytes = reply.getByteArray(SearchWire.SPARSE_STATION_ROUTES);
                    String octets = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
                    int index = octets.indexOf("East Gate");
                    check(index >= 0);
                    int flag = index + "East Gate".length();
                    check(bytes[flag] == 0);
                    bytes[flag] = 2;
                    reply.putByteArray(SearchWire.SPARSE_STATION_ROUTES, bytes);
                    expectInvalidRoutes(reply, plan.mode);
                }
            }
        }
    }

    private static void transitAlternativesPayload() throws IOException {
        RoutePlan transit = route(RoutePlan.Mode.TRANSIT);
        RoutePlan.Step transfer = new RoutePlan.Step(RoutePlan.Mode.WALKING, "步行换乘",
                List.of(START.toGcj02()), 1, 3).withDistanceContribution(52);
        RoutePlan.Step secondInstruction = new RoutePlan.Step(RoutePlan.Mode.WALKING, "进站",
                List.of(START.toGcj02()), 2, 4).withDistanceContribution(0);
        RoutePlan compact = transit.withSteps(List.of(transfer, secondInstruction, transit.steps.get(1)));
        RoutePlan drive = route(RoutePlan.Mode.DRIVING), walk = route(RoutePlan.Mode.WALKING);
        List<RoutePlan.Mode> modes = List.of(drive.mode, transit.mode, walk.mode);
        List<RoutePlan> mixed = new ArrayList<>(Collections.nCopies(3, drive));
        mixed.add(compact);
        for (int i = 1; i < 5; i++) mixed.add(transit.withEstimatedArrival(1_800_000_000L + i));
        mixed.addAll(Collections.nCopies(3, walk));

        // A v7 host receives three fully representable alternatives in source order. A v8
        // host can read all eleven routes, including the anchored instruction with no line.
        for (int format = 7; format <= RoutePayload.CURRENT_FORMAT; format++) {
            Bundle request = new Bundle(), reply = new Bundle();
            request.putInt(SearchWire.MAX_ROUTE_FORMAT, format);
            RoutePayload.writeReply(reply, request, mixed);
            List<RoutePlan> actual = RoutePayload.readReply(roundTrip(reply), modes);
            check(actual.size() == (format == 7 ? 9 : 11));
            int firstNormal = 3;
            if (format >= 8) {
                RoutePlan.Step point = actual.get(3).steps.get(0);
                check(point.geometry.size() == 1 && point.geometry.get(0).distanceMetersTo(START.toGcj02()) < 0.02
                        && point.distanceMeters == 1 && point.distanceContributionMeters == 52
                        && point.durationSeconds == 3 && "步行换乘".equals(point.instruction));
                RoutePlan.Step next = actual.get(3).steps.get(1);
                check(next.distanceMeters == 2 && next.distanceContributionMeters == 0);
                check(actual.get(3).steps.get(2).distanceContributionMeters == -1);
                firstNormal++;
            }
            for (int i = firstNormal; i < actual.size() - 3; i++)
                check(actual.get(i).estimatedArrivalEpochSeconds == 1_800_000_001L + i - firstNormal);
        }
        Bundle v8 = new Bundle(), transferReply = new Bundle();
        v8.putInt(SearchWire.MAX_ROUTE_FORMAT, 8);
        RoutePayload.writeReply(transferReply, v8, List.of(compact));
        Bundle wrongVersion = new Bundle();
        wrongVersion.putByteArray(SearchWire.GUIDED_ROUTES, transferReply.getByteArray(SearchWire.TRANSFER_POINT_ROUTES));
        expectInvalidRoutes(wrongVersion, transit.mode);
        // At the end of a point step, -1 means the enclosing walk supplied no separate length.
        Bundle finalTransfer = new Bundle();
        RoutePayload.writeReply(finalTransfer, v8, List.of(transit.withSteps(
                List.of(transit.steps.get(1), transfer.withDistanceContribution(-1)))));
        RoutePlan.Step restored = RoutePayload.readReply(roundTrip(finalTransfer), List.of(transit.mode)).get(0).steps.get(1);
        check(restored.distanceMeters == 1 && restored.distanceContributionMeters == -1);
        byte[] bytes = finalTransfer.getByteArray(SearchWire.TRANSFER_POINT_ROUTES);
        ByteBuffer.wrap(bytes).putInt(bytes.length - Integer.BYTES, -2);
        finalTransfer.putByteArray(SearchWire.TRANSFER_POINT_ROUTES, bytes);
        expectInvalidRoutes(finalTransfer, transit.mode);
        RoutePlan baidu = new RoutePlan(Provider.BAIDU, transit.mode, transit.distanceMeters,
                transit.durationSeconds, transit.steps);
        for (List<RoutePlan> excessive : List.of(Collections.nCopies(4, baidu), Collections.nCopies(6, transit))) {
            Bundle reply = new Bundle();
            RoutePayload.writeReply(reply, v8, excessive);
            expectInvalidRoutes(reply, transit.mode);
        }
        Bundle v7 = new Bundle(), partial = new Bundle();
        v7.putInt(SearchWire.MAX_ROUTE_FORMAT, 7);
        partial.putStringArray(SearchWire.ROUTE_MODES, new String[]{"DRIVING", "TRANSIT"});
        partial.putIntArray(SearchWire.ROUTE_OUTCOMES, new int[]{SearchWire.ROUTE_AVAILABLE, SearchWire.ROUTE_AVAILABLE});
        RoutePayload.writeReply(partial, v7, List.of(drive, compact));
        check(Arrays.equals(partial.getIntArray(SearchWire.ROUTE_OUTCOMES),
                new int[]{SearchWire.ROUTE_AVAILABLE, SearchWire.ROUTE_QUERY_FAILED}));
        check(RoutePayload.readReply(roundTrip(partial), List.of(drive.mode, transit.mode)).size() == 1);
        try {
            RoutePayload.writeReply(new Bundle(), v7, List.of(compact));
            throw new AssertionError("An incompatible route was acknowledged by the legacy protocol");
        } catch (IOException expected) {
            // A host without per-mode outcomes receives its original fallback.
        }
    }

    private static void expectInvalidRoutes(Bundle reply, RoutePlan.Mode mode) throws IOException {
        try {
            RoutePayload.readReply(roundTrip(reply), List.of(mode));
            throw new AssertionError("Invalid alternatives accepted");
        } catch (IOException expected) {
            // Receiver enforces the negotiated geometry and per-mode limits.
        }
    }

    private static void guidanceScopes() {
        List<RoutePlan.Mode> all = Arrays.asList(RoutePlan.Mode.TRANSIT, RoutePlan.Mode.WALKING, RoutePlan.Mode.DRIVING);
        Bundle input = new Bundle();
        input.putStringArray(SearchWire.NAVIGATION_MODES, new String[]{"WALKING"});
        check(SearchService.guidedModes(SearchWire.PLAN_ROUTE, all, input).isEmpty());
        check(SearchService.guidedModes(SearchWire.PLAN_NAVIGATION, all, input).equals(EnumSet.of(RoutePlan.Mode.DRIVING)));
        check(SearchService.guidedModes(SearchWire.PLAN_GUIDED_ROUTES, all, input).equals(EnumSet.of(RoutePlan.Mode.WALKING)));
        List<RoutePlan.Mode> walking = List.of(RoutePlan.Mode.WALKING);
        for (String[] malformed : new String[][]{null, {}, {null}, {"WALKING", "WALKING"}, {"FLYING"}}) {
            input.putStringArray(SearchWire.NAVIGATION_MODES, malformed);
            expectInvalidScope(SearchWire.PLAN_GUIDED_ROUTES, all, input);
        }
        input.putStringArray(SearchWire.NAVIGATION_MODES, new String[]{"TRANSIT"});
        expectInvalidScope(SearchWire.PLAN_GUIDED_ROUTES, walking, input);
        for (int operation : new int[]{SearchWire.REROUTE_AMAP_NON_DRIVING, SearchWire.REROUTE_BAIDU_NON_DRIVING}) {
            for (RoutePlan.Mode mode : List.of(RoutePlan.Mode.TRANSIT, RoutePlan.Mode.WALKING)) {
                check(SearchService.guidedModes(operation, List.of(mode), input).equals(EnumSet.of(mode)));
            }
            expectInvalidScope(operation, List.of(RoutePlan.Mode.DRIVING), input);
            expectInvalidScope(operation, List.of(RoutePlan.Mode.TRANSIT, RoutePlan.Mode.WALKING), input);
        }
        expectInvalidScope(SearchWire.REROUTE_AMAP_DRIVING, walking, input);
        expectInvalidScope(SearchWire.REROUTE_BAIDU_DRIVING, List.of(RoutePlan.Mode.TRANSIT), input);
    }

    private static void expectInvalidScope(int operation, List<RoutePlan.Mode> modes, Bundle input) {
        try {
            SearchService.guidedModes(operation, modes, input);
            throw new AssertionError("Invalid guidance scope accepted");
        } catch (IllegalArgumentException expected) {
            // Invalid mode requests must be rejected before a provider receives any location.
        }
    }

    private static void parallelBatch() throws Exception {
        List<RoutePlan.Mode> modes = Arrays.asList(RoutePlan.Mode.WALKING, RoutePlan.Mode.TRANSIT, RoutePlan.Mode.DRIVING);
        ExecutorService workers = Executors.newFixedThreadPool(3);
        try {
            CountDownLatch allStarted = new CountDownLatch(3);
            RouteBatch.Result complete = RouteBatch.query(workers, modes, 5000, true, option -> {
                allStarted.countDown();
                try {
                    check(allStarted.await(3, TimeUnit.SECONDS));
                } catch (InterruptedException unexpected) {
                    throw new AssertionError(unexpected);
                }
                return Collections.singletonList(route(option));
            });
            for (int i = 0; i < 3; i++) check(complete.routes.get(i).mode == modes.get(i));
            check(Arrays.equals(complete.outcomes, new int[]{0, 0, 0}));

            RouteBatch.Result partial = RouteBatch.query(workers, modes, 3000, true, option -> option == RoutePlan.Mode.TRANSIT ?
                    Collections.emptyList() : Collections.singletonList(route(option)));
            check(partial.routes.size() == 2 && partial.routes.get(0).mode == modes.get(0) && partial.routes.get(1).mode == modes.get(2));
            check(Arrays.equals(partial.outcomes, new int[]{0, SearchWire.ROUTE_NO_ROUTES, 0}));
            RouteBatch.Result unavailable = RouteBatch.query(workers, modes, 3000, true, option -> {
                if (option == RoutePlan.Mode.WALKING) throw SearchException.routeFailure(Provider.AMAP, "20803");
                if (option == RoutePlan.Mode.DRIVING) throw new IOException("Provider failure");
                return Collections.emptyList();
            });
            check(unavailable.routes.isEmpty());
            check(Arrays.equals(unavailable.outcomes, new int[]{20803, SearchWire.ROUTE_NO_ROUTES, SearchWire.ROUTE_QUERY_FAILED}));

            RouteBatch.Result usable = RouteBatch.query(workers, modes, 3000, true, option -> {
                if (option == RoutePlan.Mode.TRANSIT) return List.of(route(option));
                throw SearchException.routeFailure(Provider.AMAP, "20803");
            });
            check(usable.routes.size() == 1 && usable.routes.get(0).mode == RoutePlan.Mode.TRANSIT);
            check(Arrays.equals(usable.outcomes, new int[]{20803, 0, 20803}));
            try {
                RouteBatch.query(workers, modes, 3000, false, option -> {
                    if (option == RoutePlan.Mode.TRANSIT) throw new IOException("Provider failure");
                    return Collections.singletonList(route(option));
                });
                throw new AssertionError("Provider failure was treated as an empty mode");
            } catch (IOException expected) {
                // A failed mode does not acknowledge a completed batch.
            }

            CountDownLatch canceled = new CountDownLatch(3);
            CountDownLatch begun = new CountDownLatch(3);
            try {
                RouteBatch.query(workers, modes, 500, true, blockingPlan(begun, canceled));
                throw new AssertionError("Mixed preview exceeded the shared deadline");
            } catch (IOException timeout) {
                check(begun.getCount() == 0 && canceled.await(3, TimeUnit.SECONDS));
            }

            CountDownLatch oldStarted = new CountDownLatch(3);
            CountDownLatch oldCanceled = new CountDownLatch(3);
            AtomicBoolean abandoned = new AtomicBoolean();
            Thread coordinator = new Thread(() -> {
                try {
                    RouteBatch.query(workers, modes, 30_000, true, blockingPlan(oldStarted, oldCanceled));
                } catch (IOException expected) {
                    abandoned.set(Thread.currentThread().isInterrupted());
                }
            });
            coordinator.start();
            check(oldStarted.await(3, TimeUnit.SECONDS));
            coordinator.interrupt(); // SearchService.cancelActive does this for a route request.
            coordinator.join(3000);
            check(!coordinator.isAlive() && abandoned.get() && oldCanceled.await(3, TimeUnit.SECONDS));
            check(RouteBatch.query(workers, modes, 3000, false, option -> Collections.singletonList(route(option))).routes.size() == 3);
        } finally {
            workers.shutdownNow();
        }
    }

    private static RouteBatch.Lookup blockingPlan(CountDownLatch started, CountDownLatch canceled) {
        return option -> {
            started.countDown();
            try {
                Thread.sleep(5000);
            } catch (InterruptedException expected) {
                canceled.countDown();
            }
            return Collections.singletonList(route(option));
        };
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Route IPC fixture failed");
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        for (RoutePlan.Mode mode : List.of(RoutePlan.Mode.DRIVING, RoutePlan.Mode.WALKING)) {
            var step = new RoutePlan.Step(mode, "向左前方转弯", List.of(START.toGcj02(), END.toGcj02()),
                    1800, 360).withTurn(RoutePlan.Turn.SLIGHT_LEFT);
            var plan = new RoutePlan(Provider.OSM, mode, 1800, 360, List.of(step));
            var decoded = roundTripRoad(List.of(plan), mode).get(0);
            check(decoded.provider == Provider.OSM && decoded.mode == mode && !decoded.arrivalConfirmed);
            check(decoded.steps.get(0).turn == step.turn && decoded.steps.get(0).instruction.equals(step.instruction));
            check(decoded.steps.get(0).geometry.get(0).toWgs84().distanceMetersTo(START) < .02);
        }
        legacyPayload();
        arrivalPayload();
        walkingPayload();
        transitArrivalPayload();
        partialStationPayload();
        transitAlternativesPayload();
        guidanceScopes();
        oversized();
        parallelBatch();
        List<RouteClientFixture> peers = new ArrayList<>();
        for (Case scenario : Case.values()) {
            RouteClientFixture peer = new RouteClientFixture(scenario);
            peers.add(peer);
            if (peer.rerouting()) {
                peer.cancel = peer.mode == RoutePlan.Mode.DRIVING
                        ? SearchClient.rerouteDrive(peer, scenario.rerouteSource, START, END, peer)
                        : SearchClient.reroute(peer, scenario.rerouteSource, peer.mode, START, END, peer);
                continue;
            }
            if (scenario == Case.TRANSIT_GUIDED || scenario == Case.MIXED_GUIDED) {
                // The mixed request still plans all tabs, but only walking may receive native guidance.
                RoutePlan.Mode guided = scenario == Case.MIXED_GUIDED ? RoutePlan.Mode.WALKING : RoutePlan.Mode.TRANSIT;
                peer.cancel = SearchClient.planRoutes(peer, peer.requestedModes(), START, END, EnumSet.of(guided), peer);
                continue;
            }
            if (scenario == Case.NAVIGATION) {
                peer.cancel = SearchClient.planRoutes(peer, peer.requestedModes(), START, END, true, peer);
                continue;
            }
            peer.cancel = scenario.name().startsWith("MIXED") ?
                    SearchClient.planRoutes(peer, peer.requestedModes(), START, END, peer) :
                    SearchClient.planRoute(peer, peer.mode, START, END, peer);
        }
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            for (RouteClientFixture peer : peers) {
                check(peer.requests == 1 && peer.releases == 1);
                check(peer.notifications == (peer.cancelled() ? 0 : 1));
                check(peer.cancellations == (peer.cancelled() || peer.scenario == Case.SILENT ? 1 : 0));
            }
            System.out.println("OK route-ipc");
            System.exit(0);
        }, SearchWire.ROUTE_TIMEOUT_MS + 1000L);
        Looper.loop();
    }
}
