package cn.mapsbridge.hook;

import java.util.List;

import cn.mapsbridge.ipc.SearchClient;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.RoutePlan;

/** Replays the observed placesheet click and its synchronous prefetch predicate. */
public final class PlacePreviewFixture implements NativeRouteTransport.Delegate {
    enum Detail { SUMMARY, MIXED }
    public static class Point {
        public final double a = 39.907316, b = 116.391247;
    }
    public static class Stop {
        public Point m() { return new Point(); }
    }
    public static class State {
        public final RouteTransportFixture.Proto f = new RouteTransportFixture.Request(RouteRequestFixture.samplePlacePrefetch());
        public Detail detail = Detail.MIXED;
        public Detail d() { return detail; }
    }
    public static class Cache {
        final State state = new State();
        public State b() { return state; }
    }
    public static class Card {
        public final Cache j = new Cache();
        public final Stop i = new Stop();
        public Object b, l, o;
        boolean editing;
        public boolean l(boolean explicit) { return true; }
        public boolean n() { return editing; }
    }
    public static class Button {
        public Card d = new Card();
        public void d(Object source) {}
    }

    private final HostHooks hooks = new HostHooks();
    private final Button button = new Button();
    private boolean enabled = true;

    private PlacePreviewFixture() throws Exception {
        ClassLoader names = new ClassLoader(getClass().getClassLoader()) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return switch (name) {
                    case "aveb" -> Button.class;
                    case "bdor" -> Object.class;
                    case "anix" -> Card.class;
                    case "vyo" -> Cache.class;
                    case "wdw" -> State.class;
                    case "cjqq" -> Detail.class;
                    case "yjm" -> Stop.class;
                    case "bkas" -> Point.class;
                    case "cnrh" -> RouteTransportFixture.Proto.class;
                    default -> super.loadClass(name);
                };
            }
        };
        PlaceDirectionsPreview.install(hooks, new HostSymbols(names), this);
    }

    @Override public boolean enabled() { return enabled; }
    @Override public Coordinates currentMainlandFix() { return Coordinates.wgs84(39.901434, 116.421122); }
    @Override public Runnable plan(List<RoutePlan.Mode> modes, Coordinates start, Coordinates end,
                                   SearchClient.RouteListener listener) {
        throw new AssertionError("A cache check initiated a provider request");
    }

    private boolean valid(Card owner, boolean explicit) {
        return (boolean) hooks.placeCache.apply(new HostHooks.Chain(owner, explicit, () -> true));
    }

    private boolean clicked(Card owner, boolean explicit) {
        return (boolean) hooks.placeClick.apply(new HostHooks.Chain(button, null, () -> valid(owner, explicit)));
    }

    private static void check(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
    }

    public static void main(String[] args) throws Exception {
        PlacePreviewFixture f = new PlacePreviewFixture();
        Card card = f.button.d;
        check(!f.clicked(card, true), "ordinary click refreshes a matching cached route");
        check(f.valid(card, true), "cache remains eligible outside the click");
        check(f.clicked(card, false), "background prefetch remains eligible");
        check(f.clicked(new Card(), true), "another card retains its cache");
        card.b = new Object();
        check(f.clicked(card, true), "explicit options keep the host choice");
        card.b = null;
        card.j.state.detail = Detail.SUMMARY;
        check(f.clicked(card, true), "Maps itself refreshes summary-only previews");
        card.j.state.detail = Detail.MIXED;
        card.editing = true;
        check(f.clicked(card, true), "editing a waypoint keeps the host choice");
        card.editing = false;
        f.enabled = false;
        check(f.clicked(card, true), "disabled route source keeps the host choice");
        System.out.println("OK place-preview");
    }
}
