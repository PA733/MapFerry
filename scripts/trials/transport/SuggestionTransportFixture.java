package com.ypemc.mapferry.hook;

import android.os.Handler;
import android.widget.TextView;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executor;

import com.ypemc.mapferry.ipc.SearchClient;
import com.ypemc.mapferry.core.Coordinates;

/** Exercise the real suggestion request adapter, complete response templates and cancellation. */
final class SuggestionTransportFixture implements NativeSuggestions.Delegate {
    enum Mode { SEARCH, START_LOCATION, END_LOCATION, VIA_LOCATION }
    enum Icon { PLACE_PIN; public int getNumber() { return 9; } }
    static class Body {}
    static class Code {}
    static class Page { public List<Row> b; }
    static class Point {}
    static class Template { Point anchor = new Point(); }
    static class Response extends Proto {
        public static final Response a = new Response();
        public Page c = new Page();
    }
    static class Row {
        Template template = new Template();
        final NativeProto.Message candidate;
        Row(NativeProto.Message candidate) { this.candidate = candidate; }
    }
    static class Proto {
        public static Proto parseFrom(Proto prototype, byte[] bytes) {
            var input = new NativeProto.Message(ByteBuffer.wrap(bytes)).message(1);
            var value = new Response();
            value.c.b = input.all(1).stream().map(f -> new Row(new NativeProto.Message(f.bytes(2)))).toList();
            return value;
        }
    }

    interface Start { void c(); }
    interface Policy { boolean q(); }
    static class Delayed implements Start {
        final Start c;
        Delayed(Start handle) { c = handle; }
        public void c() { c.c(); }
    }
    static class Model {
        final Mode b;
        Model(Mode mode) { b = mode; }
        String text;
        List<Row> rows;
        public String h() { return text; }
    }
    static class Query extends Model { final Body a = new Body(); Query(Mode mode) { super(mode); } }
    static class Manager {
        Start e;
        Model f;
        Callback p;
    }
    static class Callback {
        boolean a;
        final Manager b;
        final Model c;
        int calls;
        Callback(Manager manager, Model model) { b = manager; c = model; }
        public void a(Response results, Code code, boolean partial, List<?> metrics) {
            check(!a && b.p == this && c == b.f && code == null && !partial && metrics == null);
            c.rows = results.c.b;
            calls++;
        }
    }
    static class Handle implements Start {
        final Callback o;
        final Body u;
        final Executor i = Runnable::run;
        public boolean h;
        final boolean s = false;
        boolean online = true;
        final Policy r = () -> online;
        int restored;
        Handle(Manager manager, Query query) {
            o = new Callback(manager, query);
            u = query.a;
        }
        public void c() { hooks.run("typed-suggestion-transport", this, () -> restored++); }
    }
    private static final List<SearchClient.Result> PLACES = List.of(
            new SearchClient.Result("广州塔（甲入口）", -1), new SearchClient.Result("广州塔（乙入口）", -2));
    private static int cases;
    private static HostHooks hooks;
    private final NativeSuggestions adapter;
    private final Manager manager = new Manager();
    private final TextView editor = new TextView();
    private boolean enabled = true, mainland = true, details = true;

    private SuggestionTransportFixture() throws Exception {
        cases++;
        Handler.reset();
        SearchClient.reset();
        hooks = new HostHooks();
        ClassLoader host = new ClassLoader(getClass().getClassLoader()) {
            @Override public Class<?> loadClass(String name) throws ClassNotFoundException {
                return switch (name) {
                    case "cnrh" -> Proto.class;
                    case "cooh" -> Icon.class;
                    case "crbx" -> Response.class;
                    case "crbv" -> Page.class;
                    case "crbz" -> Body.class;
                    case "ayqc" -> Handle.class;
                    case "ayqa" -> Delayed.class;
                    case "aymv" -> Callback.class;
                    case "aymw" -> Manager.class;
                    case "aync" -> Model.class;
                    case "aymt" -> Query.class;
                    case "aypz" -> Mode.class;
                    case "axkb" -> Policy.class;
                    case "axma" -> Start.class;
                    case "crbw" -> Row.class;
                    case "cfts" -> Template.class;
                    case "cefu" -> Point.class;
                    case "io.grpc.Status$Code" -> Code.class;
                    default -> super.loadClass(name);
                };
            }
        };
        adapter = NativeSuggestions.install(hooks, new HostSymbols(host), this);
        check(hooks.methods.size() == 1 && hooks.methods.containsKey(Handle.class.getDeclaredMethod("c")));
    }

    @Override public TextView currentEditor() { return editor.shown ? editor : null; }
    @Override public Coordinates mainlandCenter(TextView view) {
        return mainland && view == editor ? Coordinates.wgs84(23.106, 113.325) : null;
    }
    @Override public boolean suggestionsEnabled() { return enabled; }
    @Override public boolean supportsPlaceDetails() { return details; }
    private Object coordinate;
    @Override public void rememberCoordinate(Object point) { coordinate = point; }

    Handle begin(Mode mode, String text) {
        if (manager.p != null) manager.p.a = true;
        Query model = new Query(mode);
        model.text = editor.text = text;
        Handle h = new Handle(manager, model);
        manager.p = h.o;
        manager.e = new Delayed(h);
        manager.f = model;
        manager.e.c();
        return h;
    }

    Handle ready(Mode mode) {
        Handle h = begin(mode, "广州塔");
        Handler.advance(299);
        check(SearchClient.listener == null);
        Handler.advance(1);
        check(SearchClient.listener != null && h.restored == 0);
        check(hooks.methods.size() == 1);
        return h;
    }

    void deliver() { SearchClient.listener.onResults("广州塔", "AMAP", PLACES); }

    static String string(NativeProto.Message data, int number) {
        return StandardCharsets.UTF_8.decode(data.single(number).bytes(2)).toString();
    }

    public static void main(String[] args) throws Exception {
        var f = new SuggestionTransportFixture();
        Handle h = f.ready(Mode.SEARCH);
        f.deliver(); f.deliver();
        check(SearchClient.tickets && h.o.calls == 1 && hooks.methods.size() == 1 && f.coordinate == null);
        for (int i = 0; i < PLACES.size(); i++) {
            var payload = f.manager.f.rows.get(i).candidate;
            var detail = payload.message(6);
            String id = NativePlaceResponse.featureId(PLACES.get(i).alias);
            check(!payload.hasAny(7) && string(detail, 2).equals(PLACES.get(i).name));
            check(id.equals(string(detail, 1)) && id.equals(string(detail.message(38).message(1), 1)));
            check(detail.message(10).coordinate(2) == 113.325 && detail.message(10).coordinate(3) == 23.106);
        }
        for (Mode mode : Arrays.asList(Mode.START_LOCATION, Mode.END_LOCATION)) {
            f = new SuggestionTransportFixture(); f.ready(mode); f.deliver();
            check(!SearchClient.tickets && f.manager.f.rows.size() == 2);
            for (int i = 0; i < 2; i++) {
                var row = f.manager.f.rows.get(i).candidate;
                var waypoint = row.message(7);
                check(!row.hasAny(6) && string(waypoint, 4).equals(PLACES.get(i).name));
                check(waypoint.message(3).coordinate(3) == 23.106 && waypoint.message(3).coordinate(4) == 113.325);
            }
        }
        f = new SuggestionTransportFixture(); f.enabled = false;
        check(f.begin(Mode.SEARCH, "广州塔").restored == 1 && SearchClient.listener == null);
        f = new SuggestionTransportFixture();
        check(f.begin(Mode.VIA_LOCATION, "广州塔").restored == 1);
        check(f.begin(Mode.SEARCH, " ").restored == 1);
        f = new SuggestionTransportFixture();
        h = f.begin(Mode.SEARCH, "广州塔"); f.mainland = false; Handler.advance(500);
        check(h.restored == 1 && SearchClient.listener == null);
        f = new SuggestionTransportFixture();
        h = f.begin(Mode.SEARCH, "广州塔"); h.online = false; Handler.advance(500);
        check(h.restored == 1 && SearchClient.listener == null);
        f = new SuggestionTransportFixture();
        h = f.begin(Mode.SEARCH, "广州塔"); h.h = true; Handler.advance(500);
        check(h.restored == 0 && SearchClient.listener == null);
        f = new SuggestionTransportFixture();
        h = f.ready(Mode.SEARCH); h.o.a = true;
        SearchClient.listener.whileCurrent(() -> { throw new AssertionError("expired input sent"); });
        f.deliver(); check(h.o.calls == 0 && h.restored == 0);
        f = new SuggestionTransportFixture();
        h = f.ready(Mode.SEARCH); f.editor.text = ""; f.deliver();
        check(h.o.calls == 0 && h.restored == 0);
        f = new SuggestionTransportFixture();
        h = f.ready(Mode.SEARCH); Handler.advance(8001); f.deliver();
        check(h.restored == 1 && h.o.calls == 0);
        f = new SuggestionTransportFixture();
        h = f.ready(Mode.SEARCH); SearchClient.listener.onError("", "", false);
        check(h.restored == 1 && h.o.calls == 0);
        f = new SuggestionTransportFixture();
        h = f.ready(Mode.SEARCH); f.deliver(); f.enabled = false; f.adapter.clear();
        check(h.o.calls == 2 && f.manager.f.rows.isEmpty() && h.restored == 1);
        f = new SuggestionTransportFixture();
        h = f.ready(Mode.SEARCH); f.editor.detach(); f.deliver();
        check(h.o.calls == 0 && h.restored == 0);
        f = new SuggestionTransportFixture();
        f.details = false; f.ready(Mode.SEARCH);
        SearchClient.listener.onResults("广州塔", "AMAP", List.of(new SearchClient.Result("广州塔", 0)));
        Row anonymous = f.manager.f.rows.get(0);
        var detail = anonymous.candidate.message(6);
        check(!SearchClient.tickets && f.coordinate == anonymous.template.anchor && !detail.hasAny(1, 38)
                && string(detail, 2).equals("广州塔") && detail.message(10).coordinate(3) == 23.106);
        f = new SuggestionTransportFixture();
        h = f.ready(Mode.SEARCH); SearchClient.Listener late = SearchClient.listener;
        Handle second = f.begin(Mode.END_LOCATION, "广州塔"); Handler.advance(300);
        late.onResults("广州塔", "AMAP", PLACES); f.deliver();
        check(h.o.calls == 0 && second.o.calls == 1 && second.o.c.rows.get(0).candidate.hasAny(7));
        System.out.println("OK typed-suggestion-transport (" + cases + ")");
    }

    private static void check(boolean ok) { if (!ok) throw new AssertionError("suggestion case " + cases); }
}

final class NativeMapCoordinates {
    static Coordinates displayPoint(boolean road, double lat, double lng) { return Coordinates.wgs84(lat, lng); }
}
