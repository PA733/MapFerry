package com.ypemc.mapferry.hook;

import android.content.Context;
import android.content.res.Resources;

import java.util.Arrays;
import java.util.List;

import com.ypemc.mapferry.hook.NativePlaceResponse.Wire;
import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.RoutePlan;

/** Resolve the same endpoint through the Maps directions panel and driving reroute candidate. */
final class NamedDestinationFixture {
    private static final String DMS = "39°54'46.8\"N 116°24'10.8\"E"; // The fixed destination used here.
    private enum Input { CURRENT, LEGACY_ENDPOINT, NON_MODULE_ID, SINGLE }
    private record Restored(Object storage, Object snapshot) {}
    private record Initial(Object waypoint, Object drive, Object alternate) {}

    private NamedDestinationFixture() {}

    static void verify(ClassLoader host, Context context, NativeRerouteFixture reroute, RoutePlan plan,
                       Coordinates origin, Coordinates goal) throws Exception {
        String[] names = {"公开场馆东门", "公开场馆售票处", null};
        String[] ids = {"0x1:0x111", "0x1:0x222", null};
        RouteWaypointNames selectedNames = new RouteWaypointNames(new HostSymbols(host), context.getResources());
        String pointOnMap = context.getString(0x7f14091c); // DA_POINT_ON_MAP, Maps 26.49
        for (int i = 0; i < names.length; i++) {
            String name = names[i];
            Wire request = new Wire();
            byte[] coordinate = RouteResponseArt.waypoint(goal);
            request.write(coordinate, 0, coordinate.length);
            request.integer(5, 4);
            request.integer(6, 2);
            if (i == 0) request.text(1, DMS);
            if (ids[i] != null) {
                request.text(2, ids[i]);
                request.text(4, "");
                request.text(4, " "); // A repeated singular field from an older waypoint.
            }
            byte[] waypoint = NativeRouteResponse.namedWaypoint(request.toByteArray(), name);
            if (name != null && !name.equals(NativeRouteRequest.waypointTitle(waypoint)))
                throw new AssertionError("Missing or duplicated selected title in the encoded waypoint");
            Initial initial = initial(host, context, plan, origin, goal, waypoint, Input.CURRENT);
            Object drive = initial.drive();
            if (name != null) {
                Object resolvedPlace = initial.waypoint().getClass().getField("c").get(initial.waypoint());
                Object point = resolvedPlace.getClass().getField("c").get(resolvedPlace);
                if (!ids[i].equals(point.getClass().getField("e").get(point)))
                    throw new AssertionError("Selected feature ID was lost");
            }
            if (i == 0) {
                // Before the fix the selected title (#4) and the stale coordinate label (#1) coexisted.
                Wire both = new Wire();
                both.write(waypoint, 0, waypoint.length);
                both.text(1, DMS);
                Initial previous = initial(host, context, plan, origin, goal, both.toByteArray(), Input.LEGACY_ENDPOINT);
                String[] labels = display(host, context, previous.waypoint(), previous.drive());
                if (!Arrays.equals(labels, new String[]{name, name, name, DMS, DMS}))
                    throw new AssertionError("Coordinate-title collision control did not reproduce");
            }
            String[] preview = display(host, context, initial.waypoint(), drive);
            String expected = name == null ? pointOnMap : name;
            checkDisplay(preview, expected);

            // Re-serialize the selected Maps placemark using the same encoder as a deviation in the drive.
            Object activeGoal = drive.getClass().getMethod("w").invoke(drive);
            if (i == 0) {
                // A second locally issued plan at the identical coordinates must not own the first plan's arrival.
                Initial other = initial(host, context, plan, origin, goal, waypoint, Input.CURRENT);
                Initial outside = initial(host, context, plan, origin, goal, waypoint, Input.NON_MODULE_ID);
                Initial single = initial(host, context, plan, origin, goal, waypoint, Input.SINGLE);
                Initial otherSingle = initial(host, context, plan, origin, goal, waypoint, Input.SINGLE);
                verifyPlaceUpdate(host, context, reroute, drive, other.drive(), initial.alternate(), outside.drive(),
                        single.drive(), otherSingle.drive(), name, selectedNames);
            }
            if (i == 0 && selectedNames.activeTitle(activeGoal, ids[1]) != null)
                throw new AssertionError("Another feature at the same coordinates reused this title");
            Object packet = reroute.serializeRequest(activeGoal);
            byte[] bytes = (byte[]) packet.getClass().getMethod("toByteArray").invoke(packet);
            NativeRouteRequest decoded = NativeRouteRequest.parseReroute(bytes, origin, goal);
            if (decoded == null) throw new AssertionError("Named endpoint was rejected on reroute");
            if (name != null && name.equals(NativeRouteRequest.waypointName(decoded.destinationWaypoint)))
                throw new AssertionError("Expected the host reroute to omit the selected title");
            String recovered = selectedNames.activeTitle(activeGoal, NativeRouteRequest.waypointFeature(decoded.destinationWaypoint));
            if (name == null && recovered != null) throw new AssertionError("Coordinate-only endpoint acquired a synthetic title");
            if (i == 0) {
                String[] missing = replacementDisplay(host, context, reroute, packet, plan, decoded);
                checkDisplay(missing, pointOnMap);
            }
            decoded = decoded.withDestinationName(recovered);
            if (name == null && NativeRouteRequest.waypointTitle(decoded.destinationWaypoint) != null)
                throw new AssertionError("Coordinate-only reroute includes an explicit place name");
            String[] after = replacementDisplay(host, context, reroute, packet, plan, decoded);
            checkDisplay(after, expected);
            if (!Arrays.equals(preview, after)) throw new AssertionError("Reroute changed the destination display");
        }
        for (String label : List.of("39.913000, 116.403000", "39°54'46.8\"N 115°24'10.8\"E", "示例路8号")) {
            Wire address = new Wire();
            byte[] point = RouteResponseArt.waypoint(goal);
            address.write(point, 0, point.length);
            address.integer(5, 4);
            address.integer(6, 2);
            address.text(1, label);
            address.text(2, ids[0]);
            address.text(4, names[0]); // A named POI that already has its title when Maps starts a request.
            Initial entry = initial(host, context, plan, origin, goal, address.toByteArray(), Input.CURRENT);
            String[] view = display(host, context, entry.waypoint(), entry.drive());
            String expectedPrimary = label.startsWith("39.913000") ? names[0] : label;
            if (!Arrays.equals(view, new String[]{names[0], names[0], names[0], expectedPrimary, expectedPrimary}))
                throw new AssertionError("Coordinate or address label did not follow its own provenance");
        }
        System.out.println("distinctNamesAtSharedCoordinate=true selectedNameSurvivesReroute=true coordinateFallback=true"
                + " nativeDashboardPrimary=true matchingDmsAndDecimalRepaired=true otherAddressPreserved=true"
                + " activeSelectionMatched=true restoredSingleTripMatched=true explicitRestoredAlternativesMatched=true ambiguousRestoreUnchanged=true");
    }

    private static Initial initial(ClassLoader host, Context context, RoutePlan plan, Coordinates origin,
                                   Coordinates goal, byte[] waypoint, Input input) throws Exception {
        List<RoutePlan> candidates = input == Input.SINGLE ? List.of(plan) : List.of(plan, plan);
        byte[] initialBytes = NativeRouteResponse.build(candidates, RouteResponseArt.waypoint(origin), origin,
                waypoint, goal, List.of(), -1, true);
        if (input == Input.NON_MODULE_ID) {
            // Preserve both trips' protobuf lengths while giving them external IDs outside this module's namespace.
            var charset = java.nio.charset.StandardCharsets.ISO_8859_1;
            String payload = new String(initialBytes, charset);
            String external = payload.replace("mapsbridge-drive-", "unaffiliated-nav-");
            if (external.equals(payload) || external.length() != payload.length()) throw new AssertionError("Test trip ID");
            initialBytes = external.getBytes(charset);
        }
        Object routes = RouteResponseArt.parseRoutes(host, initialBytes);
        Class<?> models = host.loadClass("aail"), resolved = host.loadClass("cjus");
        Object originWaypoint = routes.getClass().getMethod("j", int.class).invoke(routes, 0);
        Object goalWaypoint = routes.getClass().getMethod("j", int.class).invoke(routes, 1);
        if (input == Input.LEGACY_ENDPOINT) {
            // The old response echoed its input cjur unchanged within cjus. Feed that exact resolved
            // endpoint to Maps while retaining the same production itinerary and road geometry.
            Wire place = new Wire();
            place.write(waypoint, 0, waypoint.length);
            Wire item = new Wire();
            item.message(1, place);
            Wire endpoint = new Wire();
            endpoint.message(1, item);
            Class<?> message = host.loadClass("cnrh");
            goalWaypoint = message.getMethod("parseFrom", message, byte[].class)
                    .invoke(null, resolved.getField("a").get(null), endpoint.toByteArray());
        }
        Object from = models.getMethod("aQ", String.class, resolved, Context.class)
                .invoke(null, null, originWaypoint, context);
        Object to = models.getMethod("aQ", String.class, resolved, Context.class)
                .invoke(null, null, goalWaypoint, context);
        Class<?> options = host.loadClass("cqzi");
        java.lang.reflect.Method build = host.loadClass("yij").getMethod("q", routes.getClass(), int.class, List.class, options);
        Object[] alternatives = new Object[candidates.size()];
        for (int index = 0; index < alternatives.length; index++) {
            Object builder = build.invoke(null, routes, index, Arrays.asList(from, to), options.getField("a").get(null));
            alternatives[index] = builder.getClass().getMethod("b", Context.class).invoke(builder, context);
        }
        return new Initial(goalWaypoint, alternatives[0], alternatives.length == 2 ? alternatives[1] : null);
    }

    // Use the transport's asto interface, actual per-request callback and the same
    // subscription graph as the host. No Activity is created in this ART process.
    private static Object detail(ClassLoader host, ArrivalDetails adapter, Object snapshot, Object storage,
                                 Object incoming, boolean transit, Runnable change) throws Exception {
        Class<?> keyType = host.loadClass("ayej"), subscriber = host.loadClass("ayei");
        Object binding = keyType.getConstructors()[0].newInstance(null, incoming, true, false);
        Class<?> type = host.loadClass(transit ? "ybr" : "aoeq");
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        var instance = unsafe.getDeclaredField("theUnsafe");
        instance.setAccessible(true);
        Object owner = unsafe.getMethod("allocateInstance", Class.class).invoke(instance.get(null), type);
        type.getField(transit ? "e" : "ak").set(owner, snapshot);
        type.getField(transit ? "ai" : "am").set(owner, binding);
        Object observer = transit ? host.loadClass("aavp").getConstructor(Object.class, int.class).newInstance(owner, 0) : owner;
        java.util.concurrent.Executor idle = ignored -> {};
        var subscribe = keyType.getDeclaredMethod("d", subscriber, java.util.concurrent.Executor.class, boolean.class);
        subscribe.setAccessible(true);
        subscribe.invoke(binding, observer, idle, false);

        Class<?> callback = host.loadClass("asto"), transport = host.loadClass("bvzz"), req = host.loadClass("cfts");
        Object[] received = {null};
        Object handler = java.lang.reflect.Proxy.newProxyInstance(host, new Class<?>[]{callback}, (p, method, args) -> {
            if (!"a".equals(method.getName()) || received[0] != null) throw new AssertionError("Unexpected detail callback");
            received[0] = args[0];
            return null;
        });
        Object request = req.getField("a").get(null);
        if (!transit) {
            Object element = host.loadClass("byhx").getField("Ef").get(null);
            Class<?> message = host.loadClass("cnrh");
            var parse = message.getMethod("parseFrom", message, byte[].class);
            Class<?> context = host.loadClass("cjbm");
            Object headerBuilder = message.getMethod("createBuilder").invoke(context.getField("a").get(null));
            var instanceField = host.loadClass("cnqz").getDeclaredField("instance");
            instanceField.setAccessible(true);
            Object source = instanceField.get(headerBuilder);
            context.getField("b").setInt(source, 64);
            context.getField("h").setInt(source, element.getClass().getField("b").getInt(element));
            if (context.getField("h").getInt(source) != 0xecd4) throw new AssertionError("Arrival source marker");
            Object requestBuilder = message.getMethod("createBuilder").invoke(request);
            request = instanceField.get(requestBuilder);
            req.getField("r").set(request, headerBuilder.getClass().getMethod("build").invoke(headerBuilder));
            req.getField("b").setInt(request, 32768);
            Object original = requestBuilder.getClass().getMethod("build").invoke(requestBuilder);
            request = parse.invoke(null, req.getField("a").get(null), message.getMethod("toByteArray").invoke(original));
        }
        Object response = transport.getConstructor(Object.class, Object.class, Object.class, byte[].class)
                .newInstance(null, handler, incoming, null);
        var saved = host.loadClass("cbah").getField("f");
        Object previous = saved.get(null);
        saved.set(null, storage);
        try {
            adapter.attach(response, request, binding);
            if (change != null) change.run();
            callback.getMethod("a", host.loadClass("ooi")).invoke(transport.getField("b").get(response), incoming);
            if (received[0] == null) throw new AssertionError("Missing detail result");
            return received[0];
        } finally {
            saved.set(null, previous);
        }
    }

    private static void verifyPlaceUpdate(ClassLoader host, Context context, NativeRerouteFixture reroute,
                                          Object drive, Object anotherDrive, Object alternate, Object external,
                                          Object single, Object otherSingle, String expected, RouteWaypointNames names)
            throws Exception {
        Object trip = drive.getClass().getField("ac").get(drive);
        String id = (String) trip.getClass().getMethod("M").invoke(trip);
        java.util.function.Function<Object, String> activeTitle = selected -> {
            try { return names.activeTitle(selected, null); }
            catch (ReflectiveOperationException e) { throw new AssertionError(e); }
        };
        var live = drive.getClass().getMethod("p", java.util.Map.class);
        Object snapshot = live.invoke(drive, (Object) null);
        Object alternateSnapshot = live.invoke(alternate, (Object) null);
        Object otherSnapshot = live.invoke(anotherDrive, (Object) null);
        Object origin = drive.getClass().getMethod("w").invoke(drive);
        Object packet = reroute.serializeRequest(origin);
        Restored first = restoredSnapshot(host, context, drive, packet, 0);
        Restored second = restoredSnapshot(host, context, drive, packet, 1);
        Restored missing = restoredSnapshot(host, context, drive, packet, -1);
        Restored singleRestored = restoredSnapshot(host, context, single, packet, 0);
        Restored otherSingleRestored = restoredSnapshot(host, context, otherSingle, packet, 0);
        Class<?> builderType = host.loadClass("ool");
        Object builder = builderType.getConstructor().newInstance();
        builderType.getMethod("S", host.loadClass("yjm")).invoke(builder, origin);
        Object original = builderType.getMethod("a").invoke(builder);
        var labelOf = original.getClass().getMethod("bA");
        var mutable = original.getClass().getMethod("m");
        for (String label : List.of(DMS, "39.913000,116.403000", "示例路8号", "39.912000,116.403000")) {
            boolean[] enabled = {true};
            var adapter = new ArrivalDetails(new HostSymbols(host), key -> enabled[0] && id.equals(key), activeTitle);
            Object copy = mutable.invoke(original);
            builderType.getMethod("P", String.class).invoke(copy, label);
            Object incoming = builderType.getMethod("a").invoke(copy);
            if (!label.equals(labelOf.invoke(incoming))) throw new AssertionError("Missing input title");
            for (Object other : List.of(alternateSnapshot, otherSnapshot, live.invoke(external, (Object) null))) {
                if (detail(host, adapter, other, null, incoming, false, null) != incoming)
                    throw new AssertionError("Another candidate or non-module trip reused this title");
            }
            for (boolean transit : new boolean[]{false, true}) {
                Object replacement = detail(host, adapter, snapshot, null, incoming, transit, null);
                boolean restore = label.equals(DMS) || label.equals("39.913000,116.403000");
                if (restore != (replacement != incoming) || !(restore ? expected : label).equals(labelOf.invoke(replacement))
                        || !label.equals(labelOf.invoke(incoming)))
                    throw new AssertionError("Unexpected late response title, transit=" + transit + " restore=" + restore);
                Object reverted = mutable.invoke(replacement);
                builderType.getMethod("P", String.class).invoke(reverted, label);
                if (!Arrays.equals(placeBytes(builderType.getMethod("a").invoke(reverted)), placeBytes(incoming)))
                    throw new AssertionError("Non-title details changed");
            }
            if (!label.equals(DMS)) continue;
            Class<?> feature = host.loadClass("bkal");
            Object another = mutable.invoke(original);
            builderType.getMethod("P", String.class).invoke(another, label);
            builderType.getMethod("m", feature).invoke(another, feature.getMethod("e", String.class).invoke(null, "0x1:0x222"));
            Object anotherPlace = builderType.getMethod("a").invoke(another);
            if (detail(host, adapter, snapshot, null, anotherPlace, false, null) != anotherPlace)
                throw new AssertionError("A different feature received this title");
            if (detail(host, adapter, missing.snapshot(), missing.storage(), incoming, false, null) != incoming
                    || detail(host, adapter, first.snapshot(), null, incoming, false, null) != incoming
                    || detail(host, adapter, first.snapshot(), second.storage(), incoming, false, null) != incoming
                    || detail(host, adapter, second.snapshot(), second.storage(), incoming, false, null) != incoming)
                throw new AssertionError("Unconfirmed restored selection acquired a title");
            for (Restored match : List.of(first, second, singleRestored)) {
                int index = match == second ? 1 : 0;
                Object selected = match == second ? alternate : match == first ? drive : single;
                Object chosen = drive.getClass().getField("ac").get(selected);
                String chosenId = (String) chosen.getClass().getMethod("M").invoke(chosen);
                var restored = new ArrivalDetails(new HostSymbols(host), chosenId::equals, activeTitle);
                Object replacement = detail(host, restored, match.snapshot(), match.storage(), incoming, false, null);
                if (replacement == incoming || !expected.equals(labelOf.invoke(replacement)))
                    throw new AssertionError("Lost explicit restored candidate " + index);
                if (detail(host, restored, otherSingleRestored.snapshot(), otherSingleRestored.storage(),
                        incoming, false, null) != incoming) throw new AssertionError("Different single candidate reused a name");
            }
            if (detail(host, adapter, snapshot, null, incoming, false, () -> enabled[0] = false) != incoming)
                throw new AssertionError("Changed route permission ignored");
        }
    }

    /** Mirrors the direction storage item that cbah.Q writes and that the sheet restores using yzq.F. */
    private static Restored restoredSnapshot(ClassLoader host, Context context, Object drive, Object packet,
                                           int selectedIndex) throws Exception {
        Wire saved = new Wire();
        Object response = drive.getClass().getField("c").get(drive);
        Object[] parts = {packet, response};
        for (int i = 0; i < parts.length; i++) {
            byte[] bytes = (byte[]) parts[i].getClass().getMethod("toByteArray").invoke(parts[i]);
            Wire nested = new Wire();
            nested.write(bytes, 0, bytes.length);
            saved.message(i + 1, nested);
        }
        if (selectedIndex >= 0) saved.integer(7, selectedIndex);
        Class<?> storage = host.loadClass("yla");
        Class<?> message = host.loadClass("cnrh");
        Object proto = message.getMethod("parseFrom", message, byte[].class)
                .invoke(null, storage.getField("a").get(null), saved.toByteArray());
        Object snapshot = host.loadClass("yzq").getMethod("F", storage, Context.class).invoke(null, proto, context);
        Object selection = snapshot.getClass().getField("b").get(snapshot);
        boolean present = (storage.getField("b").getInt(proto) & 0x40) != 0;
        if (present != (selectedIndex >= 0)) throw new AssertionError("Wrong selection presence");
        if (!((java.util.Map<?, ?>) selection).isEmpty()
                || snapshot.getClass().getField("k").getInt(snapshot) != Math.max(0, selectedIndex))
            throw new AssertionError("Unexpected restored directions selection");
        return new Restored(proto, snapshot);
    }

    private static byte[] placeBytes(Object place) throws Exception {
        Object proto = place.getClass().getMethod("ay").invoke(place);
        return (byte[]) proto.getClass().getMethod("toByteArray").invoke(proto);
    }

    private static String[] replacementDisplay(ClassLoader host, Context context, NativeRerouteFixture reroute,
                                               Object packet, RoutePlan plan, NativeRouteRequest request) throws Exception {
        byte[] bytes = NativeRouteResponse.buildReroute(List.of(plan), request, null);
        Object batch = reroute.candidate(packet, bytes);
        Object group = batch.getClass().getField("b").get(batch);
        Object candidate = group.getClass().getMethod("f").invoke(group);
        Object routes = batch.getClass().getField("c").get(batch);
        Object goal = routes.getClass().getMethod("j", int.class).invoke(routes, 1);
        return display(host, context, goal, candidate);
    }

    private static String[] display(ClassLoader host, Context context, Object resolved, Object drive) throws Exception {
        String overview = (String) host.loadClass("aail").getMethod("aX", Context.class, host.loadClass("cjus"))
                .invoke(null, context, resolved);
        Object[] maneuvers = (Object[]) drive.getClass().getField("j").get(drive);
        Object step = maneuvers[maneuvers.length - 1]; // DESTINATION enum, the last native maneuver.
        // bmyk.b reads yja.q for the primary navigation banner when step details are absent.
        String banner = step.getClass().getField("q").get(step).toString();
        Object arrival = drive.getClass().getMethod("w").invoke(drive);
        // anzh.b publishes this placemark at the moment the driver arrives.
        Class<?> placemarkWriter = host.loadClass("ool");
        Object writer = placemarkWriter.getConstructor().newInstance();
        placemarkWriter.getMethod("S", host.loadClass("yjm")).invoke(writer, arrival);
        Object placemark = placemarkWriter.getMethod("a").invoke(writer);
        Object cardPlace = placemark.getClass().getMethod("a").invoke(placemark);
        String cardTitle = (String) host.loadClass("yjm").getMethod("aq", Resources.class, boolean.class)
                .invoke(arrival, context.getResources(), true);
        String publishedTitle = (String) host.loadClass("yjm").getMethod("aq", Resources.class, boolean.class)
                .invoke(cardPlace, context.getResources(), true);
        // avjm.en → avjm.em → ahpt(20) selects the published placemark's primary text for Arriving at.
        String dashboardTitle = (String) placemark.getClass().getMethod("bA").invoke(placemark);
        return new String[]{overview, banner, cardTitle, publishedTitle, dashboardTitle};
    }

    private static void checkDisplay(String[] display, String expected) {
        if (!Arrays.stream(display).allMatch(expected::equals))
            throw new AssertionError("Unexpected overview, terminal banner or arrival placemark: " + Arrays.toString(display));
    }
}
