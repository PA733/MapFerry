package com.ypemc.mapferry.hook;

import java.lang.reflect.Field;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** Replay controller publication and the online-only callback chain on the verified transport. */
public final class RerouteOwnerFixture {
    public enum Reason { NEW_DIRECTIONS, TRIP_UPDATE, REROUTE }
    public record Trip(String M) {}
    public static final class Point {
        public final double a, b;
        Point(double a, double b) { this.a = a; this.b = b; }
        public Point v() { return this; }
    }
    public record Location(Point q) {}
    public record Waypoint(Point m) {}
    public record Shape(List<Point> vertices) {
        public int g() { return vertices.size(); }
        public Point n(int index) { return vertices.get(index); }
    }
    public static final class Step { public int h; }
    public static final class State { public Step d = new Step(); }
    public static final class Driver {
        public Model d;
        public State a = new State();
        public Object h(Location fix, boolean active) { return null; }
    }
    public static final class Model {
        public final Trip ac;
        public boolean Q = true;
        public Shape k;
        public int count = 2;
        public Point goal = new Point(23.1406, 113.3199);
        Model(String id) { ac = new Trip(id); }
        public int n() { return count; }
        public Waypoint w() { return new Waypoint(goal); }
    }
    public static final class Guiders {
        Model model;
        public Model c() { return model; }
    }
    public static final class Controller {
        public CompletableFuture<Object> s;
        public final Guiders D = new Guiders();
        Model e() { return D.c(); }
        public void G(Location loc, Object reason, boolean one, boolean two, boolean three, int four) {}
    }
    public static final class Packet {
        public final Object a;
        public final Object c;
        final Task job;
        Packet(Task task, int kind) { this(task, kind, task.r); }
        Packet(Task task, int kind, Object payload) { job = task; a = payload; c = new Wrapper(new Delivery(new Callback(task, kind))); }
    }
    private record Wrapper(Object a) {}
    private record Delivery(Object e) {}
    private record Callback(Object a, int $cid) {}
    public static final class Online {
        public Object aq(Packet packet) { return null; }
    }
    public static final class Task {
        private final Model q;
        private final Reason t;
        private final Object r = new Object();
        private Object k;
        private boolean B;
        private Location G = new Location(new Point(23.1090, 113.3200));
        private final Online O = new Online();
        private final CompletableFuture<Object> K = new CompletableFuture<>();
        Task(Model model, Reason reason) { q = model; t = reason; }
    }

    private final HostHooks hooks = new HostHooks();
    private final Controller controller = new Controller();
    private final RerouteObservation owner;
    private final NativeRouteTransport transport;
    private final String prefix;
    private final Provider source;
    private final RoutePlan.Mode mode;

    private RerouteOwnerFixture(Provider source, RoutePlan.Mode mode) throws Exception {
        this.source = source;
        this.mode = mode;
        Field marker = NativeRouteResponse.class.getDeclaredField(mode == RoutePlan.Mode.DRIVING ? "DRIVE_ID_PREFIX" : "WALK_ID_PREFIX");
        marker.setAccessible(true);
        prefix = (String) marker.get(null);
        controller.D.model = new Model(issuedId("selected-2"));
        ClassLoader aliases = new ClassLoader(getClass().getClassLoader()) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return switch (name) {
                    case "bmkr" -> Controller.class;
                    case "xsj" -> Wrapper.class;
                    case "bmlx" -> Delivery.class;
                    case "aylz" -> Callback.class;
                    case "bmmc" -> Task.class;
                    case "bmkf" -> Guiders.class;
                    case "yij" -> Model.class;
                    case "crhu" -> Trip.class;
                    case "caud" -> Online.class;
                    case "xsi" -> Packet.class;
                    case "bmlz" -> Reason.class;
                    case "yjm" -> Waypoint.class;
                    case "ajua" -> Location.class;
                    case "bkaz", "bkas" -> Point.class;
                    case "bkbe" -> Shape.class;
                    case "bmdm" -> State.class;
                    case "bmdh" -> Driver.class;
                    case "yja" -> Step.class;
                    case "cqzl", "aipo", "azyb" -> Object.class;
                    default -> super.loadClass(name);
                };
            }
        };
        HostSymbols symbols = new HostSymbols(aliases);
        RerouteOwner sessions = new RerouteOwner(symbols, id ->
                id.equals(issuedId("selected-2")) && Boolean.getBoolean("mapsbridge.rerouteTrial"),
                NavigationTrialArea::allowsReroute);
        owner = RerouteObservation.install(hooks, symbols, sessions);
        transport = RouteTransportFixture.transportWithOwner(owner);
        check(hooks.rerouteHooks.size() == 3); // Only the test-only observers.
    }

    private String issuedId(String localId) {
        return prefix + source.name() + "/guidance/nav-trial/" + localId;
    }

    private Object hook(String name, Object receiver, Object arguments, Supplier<Object> next) {
        return hooks.rerouteHooks.get("trial-reroute-" + name).apply(new HostHooks.Chain(receiver, arguments, next));
    }

    private Object starting(Task task, Supplier<Object> beforePublication) {
        if (controller.s != null && controller.s != task.K) controller.s.cancel(false);
        task.B = true;
        return hooks.rerouteHooks.get("trial-reroute-controller").apply(new HostHooks.Chain(
                controller, new Object[]{task.G, null, false, false, false, 0}, () -> {
                    Object result = beforePublication.get();
                    controller.s = task.K;
                    return result;
                }));
    }

    private void submit(Task task, boolean explicit) {
        if (explicit) starting(task, () -> null);
    }

    private Packet dispatch(Task task, boolean online) {
        return dispatch(new Packet(task, online ? 19 : 18), task.O);
    }

    private Packet dispatch(Packet packet, Object network) {
        Object handle = new Object();
        synchronized (packet.job) {
            try {
                var publication = transport.sending(network, ((Wrapper) packet.c).a, packet.a);
                if (publication != null) publication.accept(handle);
            } catch (ReflectiveOperationException changed) {
                throw new AssertionError(changed);
            }
            if (packet.job.B && network == packet.job.O && packet.a == packet.job.r) packet.job.k = handle;
        }
        return packet;
    }

    private RerouteObservation.Ticket fresh(Task task) {
        submit(task, true);
        Packet packet = dispatch(task, true);
        check(owner.take(new Object()) == null);
        RerouteObservation.Ticket result = owner.take(packet.a);
        check(result != null && result.provider() == source && result.mode() == mode && result.isCurrent() && owner.take(packet.a) == null);
        check(result.origin().latitude == task.G.q.a && result.destination().longitude == task.q.goal.b);
        return result;
    }

    public static void main(String[] args) throws Exception {
        System.setProperty("mapsbridge.rerouteTrial", "true");
        for (Provider source : List.of(Provider.AMAP, Provider.BAIDU)) {
            for (RoutePlan.Mode mode : List.of(RoutePlan.Mode.DRIVING, RoutePlan.Mode.WALKING)) {
                verifySource(new RerouteOwnerFixture(source, mode));
            }
        }
        System.out.println("OK reroute-owner");
    }

    private static void verifySource(RerouteOwnerFixture f) throws Exception {
        Model selected = f.controller.e();
        NativeRouteTransport transport = f.transport;
        Task immediate = new Task(selected, Reason.REROUTE);
        Packet early = (Packet) f.starting(immediate, () -> f.dispatch(immediate, true));
        check(f.owner.take(early.a).isCurrent());
        check(f.owner.take(f.dispatch(new Packet(immediate, 19), new Online()).a) == null);
        Task sibling = new Task(selected, Reason.REROUTE);
        f.starting(immediate, () -> {
            check(f.owner.take(f.dispatch(sibling, true).a) == null);
            return null;
        });
        Task unclaimed = new Task(selected, Reason.REROUTE);
        f.submit(unclaimed, true);
        Packet pending = f.dispatch(unclaimed, true);
        System.setProperty("mapsbridge.rerouteTrial", "false");
        transport.clear();
        System.setProperty("mapsbridge.rerouteTrial", "true");
        check(f.owner.take(pending.a) == null);

        Task active = new Task(selected, Reason.REROUTE);
        f.submit(active, true);
        Packet inFlight = f.dispatch(active, true);
        transport.clearPreviews();
        RerouteObservation.Ticket stillUsable = f.owner.take(inFlight.a);
        check(stillUsable != null && stillUsable.isCurrent() && stillUsable.provider() == f.source);

        Task a = new Task(selected, Reason.REROUTE);
        f.submit(a, false);
        check(f.owner.take(f.dispatch(a, true).a) == null);
        f.submit(a, true);
        check(f.owner.take(f.dispatch(a, false).a) == null);
        a.k = null;
        check(f.owner.take(f.dispatch(new Packet(a, 19, new Object()), a.O).a) == null);
        Task newer = new Task(selected, Reason.REROUTE);
        RerouteObservation.Ticket ticket = f.fresh(a);
        f.submit(newer, true);
        check(!ticket.isCurrent() && f.owner.take(f.dispatch(a, true).a) == null);
        ticket = f.fresh(newer);
        check(!ticket.hostFinished());
        newer.K.complete("offline wins");
        check(!ticket.isCurrent() && ticket.hostFinished());

        for (Reason reason : Reason.values()) {
            Task other = new Task(new Model(f.issuedId("unselected")), reason);
            f.submit(other, true);
            check(f.owner.take(f.dispatch(other, true).a) == null);
        }
        for (Reason reason : new Reason[]{Reason.TRIP_UPDATE, Reason.NEW_DIRECTIONS}) {
            Task other = new Task(selected, reason);
            f.submit(other, true);
            check(f.owner.take(f.dispatch(other, true).a) == null);
        }

        selected.count = 3;
        f.reject(new Task(selected, Reason.REROUTE));
        selected.count = 2;
        selected.Q = false;
        f.reject(new Task(selected, Reason.REROUTE));
        selected.Q = true;
        Point goal = selected.goal;
        selected.goal = new Point(22.3, 114.1);
        f.reject(new Task(selected, Reason.REROUTE));
        selected.goal = goal;
        Task far = new Task(selected, Reason.REROUTE);
        far.G = new Location(new Point(30.0, 113.0));
        f.reject(far);

        ticket = f.fresh(new Task(selected, Reason.REROUTE));
        Model adopted = new Model("Google route");
        f.controller.D.model = adopted;
        f.hook("actual-route", f.controller.D, null, () -> adopted);
        check(!ticket.isCurrent());
        Task google = new Task(adopted, Reason.REROUTE);
        f.submit(google, true);
        check(f.owner.take(f.dispatch(google, true).a) == null);
        f.controller.D.model = selected;
        check(!ticket.isCurrent());
        for (String id : List.of(f.prefix + "nav-trial/legacy", f.prefix + "OTHER/guidance/nav-trial/unrecognized",
                "other-process/" + f.source.name() + "/guidance/nav-trial/forged", f.prefix + f.source.name() + "/nav-trial/preview-only")) {
            f.controller.D.model = new Model(id);
            f.reject(new Task(f.controller.D.model, Reason.REROUTE));
        }
        f.controller.D.model = new Model(f.issuedId("unissued"));
        f.reject(new Task(f.controller.D.model, Reason.REROUTE));
        f.controller.D.model = selected;
        ticket = f.fresh(new Task(selected, Reason.REROUTE));
        System.setProperty("mapsbridge.rerouteTrial", "false");
        check(!ticket.isCurrent());
        System.setProperty("mapsbridge.rerouteTrial", "true");
        f.verifyGeometryAndProgress(selected);
    }

    private void reject(Task task) {
        submit(task, true);
        check(owner.take(dispatch(task, true).a) == null);
    }

    private void verifyGeometryAndProgress(Model initial) throws ReflectiveOperationException {
        Coordinates a = Coordinates.wgs84(23.109, 113.320);
        Coordinates b = Coordinates.wgs84(23.112, 113.324);
        RoutePlan.Step road = new RoutePlan.Step(mode, "路线", List.of(a.toGcj02(), b.toGcj02()), 150);
        RoutePlan plan = new RoutePlan(source, mode, 150, 15, List.of(road));
        String id = issuedId("new");
        Provider other = source == Provider.AMAP ? Provider.BAIDU : Provider.AMAP;
        String otherId = prefix + other.name() + "/guidance/nav-trial/new";
        RoutePlan otherPlan = new RoutePlan(other, plan.mode, plan.distanceMeters, plan.durationSeconds, plan.steps);
        Field adopted = RerouteObservation.Ticket.class.getDeclaredField("adopted");
        adopted.setAccessible(true);
        for (String issued : List.of(id, otherId)) {
            RerouteObservation.Ticket invalid = fresh(new Task(initial, Reason.REROUTE));
            invalid.issued(issued, issued.equals(id) ? otherPlan : plan);
            Model candidate = new Model(issued);
            candidate.k = new Shape(List.of(new Point(a.latitude, a.longitude), new Point(b.latitude, b.longitude)));
            controller.D.model = candidate;
            hook("actual-route", controller.D, null, () -> candidate);
            check(((WeakReference<?>) adopted.get(invalid)).get() == null);
            controller.D.model = initial;
        }
        RoutePlan.Mode otherMode = mode == RoutePlan.Mode.WALKING ? RoutePlan.Mode.DRIVING : RoutePlan.Mode.WALKING;
        Field otherPrefix = NativeRouteResponse.class.getDeclaredField(otherMode == RoutePlan.Mode.DRIVING ? "DRIVE_ID_PREFIX" : "WALK_ID_PREFIX");
        otherPrefix.setAccessible(true);
        String otherModeId = otherPrefix.get(null) + source.name() + "/guidance/nav-trial/new";
        var otherRoad = new RoutePlan.Step(otherMode, "路线", road.geometry, 150);
        var otherModePlan = new RoutePlan(source, otherMode, 150, 15, List.of(otherRoad));
        for (String candidateId : List.of(id, otherModeId)) {
            RerouteObservation.Ticket wrongMode = fresh(new Task(initial, Reason.REROUTE));
            wrongMode.issued(candidateId, candidateId.equals(id) ? otherModePlan : plan);
            Model candidate = new Model(candidateId);
            candidate.k = new Shape(List.of(new Point(a.latitude, a.longitude), new Point(b.latitude, b.longitude)));
            controller.D.model = candidate;
            hook("actual-route", controller.D, null, () -> candidate);
            check(((WeakReference<?>) adopted.get(wrongMode)).get() == null);
            controller.D.model = initial;
        }
        RerouteObservation.Ticket ticket = fresh(new Task(initial, Reason.REROUTE));
        ticket.issued(id, plan);
        Model next = new Model(id);
        next.k = new Shape(List.of(new Point(a.latitude, a.longitude), new Point(b.latitude, b.longitude)));
        controller.D.model = next;
        hook("actual-route", controller.D, null, () -> next);
        check(((WeakReference<?>) adopted.get(ticket)).get() == next && !ticket.isCurrent());
        Driver driver = new Driver();
        driver.d = next;
        driver.a.d.h = 2;
        hook("step", driver, null, () -> null);
        Field step = ticket.getClass().getDeclaredField("lastStep");
        step.setAccessible(true);
        check(step.getInt(ticket) == 2);
        Model wrong = new Model(id);
        wrong.k = new Shape(List.of(new Point(b.latitude, b.longitude), new Point(a.latitude, a.longitude)));
        controller.D.model = wrong;
        hook("actual-route", controller.D, null, () -> wrong);
        check(((WeakReference<?>) adopted.get(ticket)).get() == null);
    }

    private static void check(boolean valid) { if (!valid) throw new AssertionError(); }
}
