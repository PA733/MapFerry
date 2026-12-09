package cn.mapsbridge.ipc;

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

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;

/** Run on ART in an isolated shell process. All route points identify public Beijing landmarks. */
public final class RouteClientFixture extends ContextWrapper implements SearchClient.RouteListener {
    private enum Case { WALK, DRIVE, TRANSIT, LEGACY_REPLY, V2_REPLY, V3_REPLY, EMPTY, FAIL, WRONG_MODE, TRUNCATED, CANCEL, SILENT, MIXED,
        MIXED_EMPTY_SLOT, MIXED_ALL_EMPTY, MIXED_MISSING, MIXED_DUPLICATE, MIXED_OUT_OF_ORDER, MIXED_TOO_MANY,
        MIXED_FAIL, MIXED_WRONG_SOURCE, MIXED_CANCEL }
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
        this.mode = scenario == Case.DRIVE || scenario == Case.V3_REPLY ? RoutePlan.Mode.DRIVING :
                scenario == Case.TRANSIT || scenario == Case.LEGACY_REPLY || scenario == Case.V2_REPLY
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
        return new RoutePlan(Provider.AMAP, mode, 3100, 800, steps);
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

    private boolean receive(Message request) {
        if (request.what == SearchWire.CANCEL) {
            cancellations++;
            return true;
        }
        check(request.what == SearchWire.PLAN_ROUTE);
        requests++;
        Bundle args = roundTrip(request.getData());
        List<RoutePlan.Mode> requested = requestedModes();
        String[] names = args.getStringArray(SearchWire.ROUTE_MODES);
        check(args.size() == 3 && args.getInt(SearchWire.MAX_ROUTE_FORMAT) == 4
                && names != null && names.length == requested.size());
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
                        || scenario == Case.MIXED_EMPTY_SLOT && option == RoutePlan.Mode.WALKING) continue;
                RoutePlan row = route(scenario == Case.WRONG_MODE ? RoutePlan.Mode.DRIVING : option);
                if (scenario == Case.MIXED_WRONG_SOURCE && option == RoutePlan.Mode.DRIVING)
                    row = new RoutePlan(Provider.BAIDU, row.mode, row.distanceMeters, row.durationSeconds, row.steps);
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
            if (scenario == Case.V2_REPLY) args.putInt(SearchWire.MAX_ROUTE_FORMAT, 2);
            if (scenario == Case.V3_REPLY) args.putInt(SearchWire.MAX_ROUTE_FORMAT, 3);
            RoutePayload.writeReply(data, scenario == Case.LEGACY_REPLY ? new Bundle() : args, payload);
            if (scenario == Case.TRUNCATED) {
                byte[] bytes = data.getByteArray(SearchWire.MANEUVER_ROUTES);
                data.putByteArray(SearchWire.MANEUVER_ROUTES, Arrays.copyOf(bytes, bytes.length - 1));
            }
            reply.setData(roundTrip(data));
            if (cancelled()) cancel.run();
            request.replyTo.send(reply);
        } catch (IOException | RemoteException failure) {
            throw new AssertionError(failure);
        }
        return true;
    }

    @Override public void onRoutes(List<RoutePlan> routes) {
        notifications++;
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
        check(scenario == Case.DRIVE || scenario == Case.WALK || scenario == Case.TRANSIT
                || scenario == Case.LEGACY_REPLY || scenario == Case.V2_REPLY || scenario == Case.V3_REPLY);
        check(routes.size() == 1);
        RoutePlan expected = route(mode);
        RoutePlan actual = routes.get(0);
        check(actual.provider == expected.provider && actual.mode == mode && actual.distanceMeters == 3100
                && actual.durationSeconds == 800 && actual.steps.size() == expected.steps.size());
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
                || scenario == Case.MIXED_TOO_MANY || scenario == Case.MIXED_FAIL || scenario == Case.MIXED_WRONG_SOURCE);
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

    private static void parallelBatch() throws Exception {
        List<RoutePlan.Mode> modes = Arrays.asList(RoutePlan.Mode.WALKING, RoutePlan.Mode.TRANSIT, RoutePlan.Mode.DRIVING);
        ExecutorService workers = Executors.newFixedThreadPool(3);
        try {
            CountDownLatch allStarted = new CountDownLatch(3);
            List<RoutePlan> rows = RouteBatch.query(workers, modes, 5000, option -> {
                allStarted.countDown();
                try {
                    check(allStarted.await(3, TimeUnit.SECONDS));
                } catch (InterruptedException unexpected) {
                    throw new AssertionError(unexpected);
                }
                return Collections.singletonList(route(option));
            });
            for (int i = 0; i < 3; i++) check(rows.get(i).mode == modes.get(i));

            List<RoutePlan> partial = RouteBatch.query(workers, modes, 3000, option -> option == RoutePlan.Mode.TRANSIT ?
                    Collections.emptyList() : Collections.singletonList(route(option)));
            check(partial.size() == 2 && partial.get(0).mode == modes.get(0) && partial.get(1).mode == modes.get(2));
            check(RouteBatch.query(workers, modes, 3000, option -> Collections.emptyList()).isEmpty());
            try {
                RouteBatch.query(workers, modes, 3000, option -> {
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
                RouteBatch.query(workers, modes, 500, blockingPlan(begun, canceled));
                throw new AssertionError("Mixed preview exceeded the shared deadline");
            } catch (IOException timeout) {
                check(begun.getCount() == 0 && canceled.await(3, TimeUnit.SECONDS));
            }

            CountDownLatch oldStarted = new CountDownLatch(3);
            CountDownLatch oldCanceled = new CountDownLatch(3);
            AtomicBoolean abandoned = new AtomicBoolean();
            Thread coordinator = new Thread(() -> {
                try {
                    RouteBatch.query(workers, modes, 30_000, blockingPlan(oldStarted, oldCanceled));
                } catch (IOException expected) {
                    abandoned.set(Thread.currentThread().isInterrupted());
                }
            });
            coordinator.start();
            check(oldStarted.await(3, TimeUnit.SECONDS));
            coordinator.interrupt(); // SearchService.cancelActive does this for a route request.
            coordinator.join(3000);
            check(!coordinator.isAlive() && abandoned.get() && oldCanceled.await(3, TimeUnit.SECONDS));
            check(RouteBatch.query(workers, modes, 3000, option -> Collections.singletonList(route(option))).size() == 3);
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
        legacyPayload();
        oversized();
        parallelBatch();
        List<RouteClientFixture> peers = new ArrayList<>();
        for (Case scenario : Case.values()) {
            RouteClientFixture peer = new RouteClientFixture(scenario);
            peers.add(peer);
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
