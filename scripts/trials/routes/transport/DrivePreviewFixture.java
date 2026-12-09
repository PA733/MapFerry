package cn.mapsbridge.hook;

import android.content.Context;
import java.lang.reflect.Field;
import java.util.List;
import cn.mapsbridge.ipc.SearchClient;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.RoutePlan;

/** Tests the Preview callback with distinct visible, group and storage indices. */
public final class DrivePreviewFixture implements NativeRouteTransport.Delegate {
    public record Trip(String id) { public String M() { return id; } }
    public static class Model {
        public final Trip ac;
        Model(Trip trip) { ac = trip; }
    }
    public static class Item {
        final List<Trip> order;
        Item(Trip first, Trip second) { order = List.of(first, second); }
        public Model b(int index, Context context) { return new Model(order.get(index)); }
    }
    public static class Group {
        final List<Trip> items;
        Item storage;
        Group(Trip first, Trip second) {
            items = List.of(first, second);
            storage = new Item(second, first);
        }
        public Integer M(Trip trip) { return items.contains(trip) ? items.indexOf(trip) + 4 : null; }
        public Integer E(int index) { return 5 - index; }
        public Item z(Context context) { return storage; }
    }
    public static class Launcher {
        public final Launcher b = this;
        public final Context a = null;
        public final Object d = new Object();
        public Launcher a() { return this; }
        Trip opened;
        public void cJ(Object writer, Item storage, int index, int step) {
            if (writer != d || step != 0) throw new AssertionError("Incorrect preview arguments");
            opened = storage.order.get(index);
        }
    }
    public static class Controller {
        public final Launcher e = new Launcher();
        public void g(Object trigger, Group group, Trip selected, Object click) {}
    }

    private final Controller controller = new Controller();
    private final HostHooks hooks = new HostHooks();
    private boolean enabled = true;

    private DrivePreviewFixture() throws Exception {
        ClassLoader aliases = new ClassLoader(getClass().getClassLoader()) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return switch (name) {
                    case "wjv", "bfvk", "crko" -> Launcher.class;
                    case "xba" -> Controller.class;
                    case "xaa" -> Group.class;
                    case "crhu" -> Trip.class;
                    case "yij" -> Model.class;
                    case "yhs" -> Item.class;
                    case "ayzp", "aydt", "bdor" -> Object.class;
                    default -> super.loadClass(name);
                };
            }
        };
        NativeDrivePreview.install(hooks, new HostSymbols(aliases), this);
    }

    @Override public boolean enabled() { return enabled; }
    @Override public Coordinates currentMainlandFix() { throw new AssertionError("Requested location"); }
    @Override public Runnable plan(List<RoutePlan.Mode> modes, Coordinates start, Coordinates end,
            SearchClient.RouteListener listener) { throw new AssertionError("Requested new route"); }

    private void check(Group group, Trip clicked, boolean local) {
        controller.e.opened = null;
        Object original = new Object();
        Object result = hooks.drivePreview.apply(new HostHooks.Chain(controller,
                new Object[]{null, group, clicked, null}, () -> original));
        if (local ? result != null || controller.e.opened != clicked
                : result != original || controller.e.opened != null) throw new AssertionError(clicked);
    }

    public static void main(String[] args) throws Exception {
        DrivePreviewFixture fixture = new DrivePreviewFixture();
        Field prefix = NativeRouteResponse.class.getDeclaredField("DRIVE_ID_PREFIX");
        prefix.setAccessible(true);
        Trip first = new Trip(prefix.get(null) + "AMAP/route-0");
        Trip second = new Trip(prefix.get(null) + "BAIDU/route-1");
        Group group = new Group(first, second);
        fixture.check(group, first, true);
        fixture.check(group, second, true);
        fixture.check(group, new Trip(prefix.get(null) + "BAIDU/expired-trip"), false);
        Trip google = new Trip("unrelated-host-id");
        fixture.check(new Group(first, google), google, false);
        group.storage = new Item(first, second); // Stale storage points at a different alternative.
        fixture.check(group, second, false);
        fixture.enabled = false;
        fixture.check(new Group(first, second), second, false);
        System.out.println("OK drive-preview");
    }
}
