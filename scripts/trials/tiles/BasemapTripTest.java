package com.ypemc.mapferry.hook;

import android.app.Activity;
import android.os.Handler;

import java.lang.reflect.Field;
import java.util.function.Predicate;
import java.util.concurrent.atomic.AtomicInteger;

import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;

/** The real trip selector and session-bound IDs, with a headless dashboard and a recording renderer. */
public final class BasemapTripTest {
    public enum Event { ON_PAUSE, ON_DESTROY }
    public interface Listener {}
    public interface Callback extends Listener { void a(Pane owner, Event event); }
    public static final class Lifecycle {
        Callback observer;
        public void c(Listener callback) { check(observer == null); observer = (Callback) callback; }
        public void d(Listener callback) { check(observer == callback); observer = null; }
    }
    public static class Pane {
        final Lifecycle lifecycle = new Lifecycle();
        public Lifecycle T() { return lifecycle; }
        public boolean az() { return true; }
        void destroy() { lifecycle.observer.a(this, Event.ON_DESTROY); }
    }
    public static class Owner extends Activity {
        Pane pane;
        public Pane S() { return pane; }
    }
    public static final class Model { public String ac; }
    public static final class Progress { public Model b = new Model(); }
    public static final class Guide extends Pane {
        public Progress progress = new Progress();
        public Progress aQ() { return progress; }
    }
    public static class Snapshot extends Pane { String selected; }
    public static final class Arrival extends Snapshot {}
    public static final class Transit extends Snapshot {}
    public static class Directions extends Pane {
        public Tracker ay = new Tracker();
        String option;
        public Group r() { return new Group(option); }
    }
    public record Group(String x) {}
    public static class Tracker {
        String following;
        public boolean A(String trip) { return trip.equals(following); }
    }

    private static final ClassLoader HOST = new ClassLoader(BasemapTripTest.class.getClassLoader()) {
        @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
            return switch (name) {
                case "oaf" -> Owner.class;
                case "ai" -> Pane.class;
                case "gmt" -> Lifecycle.class;
                case "gna" -> Listener.class;
                case "gmz" -> Callback.class;
                case "gmr" -> Event.class;
                case "aorb" -> Guide.class;
                case "bmdm" -> Progress.class;
                case "yij" -> Model.class;
                case "aoeq" -> Arrival.class;
                case "ybr" -> Transit.class;
                case "wez" -> Directions.class;
                case "xaa" -> Group.class;
                case "xus" -> Tracker.class;
                case "crhu" -> String.class;
                default -> super.loadClass(name);
            };
        }
    };

    private static String id(Provider provider, RoutePlan.Mode mode) throws Exception {
        String name = switch (mode) {
            case TRANSIT -> "TRANSIT";
            case DRIVING -> "DRIVE";
            case WALKING -> "WALK";
        };
        Field prefix = NativeRouteResponse.class.getDeclaredField(name + "_ID_PREFIX");
        prefix.setAccessible(true);
        return prefix.get(null) + provider.name() + "/guidance/sample";
    }

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError("Trip or raster lifetime");
    }

    private static void advance(long delta) throws Exception {
        Handler.class.getMethod("advance", long.class).invoke(null, delta);
    }

    private static void test(Provider source, RoutePlan.Mode mode) throws Exception {
        String id = id(source, mode);
        Predicate<String> selection = id::equals;
        NativeResultPins pins = new NativeResultPins();
        AtomicInteger refresh = new AtomicInteger();
        BasemapTrip trip = new BasemapTrip(new HostSymbols(HOST), refresh::incrementAndGet);
        Owner owner = new Owner();
        owner.pane = new Pane();
        trip.observe(owner, selection);
        check(!trip.visible() && trip.provider() == null);

        boolean road = mode != RoutePlan.Mode.TRANSIT;
        if (road) {
            Guide guide = new Guide();
            owner.pane = guide;
            guide.progress.b.ac = id + "-not-issued";
            trip.observe(owner, selection);
            trip.showRaster(owner, pins);
            check(trip.provider() == null && !GuidanceRaster.present);
            guide.progress.b.ac = id;
        } else {
            Directions transit = new Directions();
            transit.option = id;
            owner.pane = transit;
            trip.observe(owner, selection);
            check(!trip.visible() && trip.provider() == null);
            transit.ay.following = id;
        }
        trip.observe(owner, selection);
        trip.showRaster(owner, pins);
        check(trip.provider() == source && trip.mode() == mode && GuidanceRaster.present == road);
        owner.pane.lifecycle.observer.a(owner.pane, Event.ON_PAUSE);
        trip.observe(owner, null); // Switching the default retires the old route adapter.
        check(trip.provider() == source && trip.mode() == mode);

        owner.pane.destroy();
        check(!trip.visible() && trip.provider() == null && refresh.get() == 1);
        advance(200);
        check(GuidanceRaster.present == road);
        Snapshot arrival = road ? new Arrival() : new Transit();
        arrival.selected = id;
        owner.pane = arrival;
        trip.observe(owner, null);
        trip.showRaster(owner, pins);
        advance(1000);
        check(trip.provider() == source && GuidanceRaster.present);
        arrival.destroy();
        advance(1100);
        check(!GuidanceRaster.present);
        check(refresh.get() == 2);
        Guide other = new Guide();
        other.progress.b.ac = id;
        owner.pane = other;
        trip.observe(owner, selection);
        trip.showRaster(owner, pins);
        trip.revoke();
        check(trip.provider() == null && !GuidanceRaster.present);
        other.destroy();
    }

    public static void main(String[] args) throws Exception {
        for (Provider provider : new Provider[]{Provider.AMAP, Provider.BAIDU}) {
            for (RoutePlan.Mode mode : RoutePlan.Mode.values()) test(provider, mode);
        }
        System.out.println("OK trip map ownership and arrival handoff (6)");
    }
}

final class DashboardTrips {
    DashboardTrips(HostSymbols symbols) {}
    String id(Object trip) { return (String) trip; }
    String dashboardTrip(Object pane) { return ((BasemapTripTest.Snapshot) pane).selected; }
}

final class GuidanceRaster {
    static boolean present;
    GuidanceRaster(HostSymbols symbols) {}
    boolean attached() { return present; }
    void attach(Activity owner, Object controller) { present = true; }
    void close() { present = false; }
}

final class NativeResultPins {
    boolean usesRoadCoordinates(Activity owner) { return true; }
    Object layerController(Activity owner) { return this; }
}
