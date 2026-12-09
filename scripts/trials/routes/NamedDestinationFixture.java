package cn.mapsbridge.hook;

import android.content.Context;
import android.content.res.Resources;

import java.util.Arrays;
import java.util.List;

import cn.mapsbridge.hook.NativePlaceResponse.Wire;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.RoutePlan;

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

    /** Late place details can replace the original published placemark in the arrival dashboard. */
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
        Object snapshot = drive.getClass().getMethod("p", java.util.Map.class).invoke(drive, (Object) null);
        Object alternateSnapshot = alternate.getClass().getMethod("p", java.util.Map.class).invoke(alternate, (Object) null);
        Object otherSnapshot = anotherDrive.getClass().getMethod("p", java.util.Map.class).invoke(anotherDrive, (Object) null);
        Object origin = drive.getClass().getMethod("w").invoke(drive);
        Object packet = reroute.serializeRequest(origin);
        Restored restoredSnapshot = restoredSnapshot(host, context, drive, packet, 0);
        Restored restoredAlternate = restoredSnapshot(host, context, drive, packet, 1);
        Restored missingSelection = restoredSnapshot(host, context, drive, packet, -1);
        Restored singleRestored = restoredSnapshot(host, context, single, packet, 0);
        Restored otherSingleRestored = restoredSnapshot(host, context, otherSingle, packet, 0);


        Class<?> builderType = host.loadClass("ool");
        Object builder = builderType.getConstructor().newInstance();
        builderType.getMethod("S", host.loadClass("yjm")).invoke(builder, origin);
        Object original = builderType.getMethod("a").invoke(builder);
        for (String label : List.of(DMS, "39.913000,116.403000", "示例路8号", "39.912000,116.403000")) {
            NativeArrivalPlace adapter = new NativeArrivalPlace(new HostSymbols(host), id::equals, activeTitle);
            Object mutable = original.getClass().getMethod("m").invoke(original);
            builderType.getMethod("P", String.class).invoke(mutable, label);
            Object incoming = builderType.getMethod("a").invoke(mutable);
            if (!label.equals(incoming.getClass().getMethod("bA").invoke(incoming)))
                throw new AssertionError("Host did not publish the late primary label");
            if (adapter.forSnapshot(snapshot, incoming) != incoming)
                throw new AssertionError("Unmatched arrival adopted an incoming place");
            if (label.equals(DMS)) {
                NativeArrivalPlace nonModule = new NativeArrivalPlace(new HostSymbols(host), ignored -> true, activeTitle);
                nonModule.remember(external);
                Object outsiderSnapshot = external.getClass().getMethod("p", java.util.Map.class).invoke(external, (Object) null);
                if (nonModule.forSnapshot(outsiderSnapshot, incoming) != incoming)
                    throw new AssertionError("Non-module route changed a dashboard placemark");
            }
            adapter.remember(drive);
            if (adapter.forSnapshot(alternateSnapshot, incoming) != incoming)
                throw new AssertionError("Another alternative in the same response reused this arrival");
            if (adapter.forSnapshot(otherSnapshot, incoming) != incoming)
                throw new AssertionError("Another trip at the same endpoint inherited a late title");
            if (label.equals(DMS)) {
                verifyStoredSelection(host, context, drive, alternate, activeTitle, incoming, expected, restoredSnapshot, restoredAlternate);
                Object other = incoming.getClass().getMethod("m").invoke(incoming);
                Class<?> feature = host.loadClass("bkal");
                Object otherId = feature.getMethod("e", String.class).invoke(null, "0x1:0x222");
                if (otherId == null) throw new AssertionError("The second feature ID was not parsed");
                builderType.getMethod("m", feature).invoke(other, otherId);
                Object otherPlace = builderType.getMethod("a").invoke(other);
                if (adapter.forSnapshot(snapshot, otherPlace) != otherPlace)
                    throw new AssertionError("A different feature received the arrival title");
            }
            if (adapter.forSnapshot(missingSelection.snapshot(), incoming) != incoming)
                throw new AssertionError("A saved route with an omitted selection borrowed the primary route");
            if (adapter.forSnapshot(restoredAlternate.snapshot(), incoming) != incoming)
                throw new AssertionError("Another saved alternative inherited the active title");
            Object replacement = adapter.forSnapshot(snapshot, incoming);
            boolean shouldRestore = label.equals(DMS) || label.equals("39.913000,116.403000");
            if (shouldRestore != (replacement != incoming)
                    || !(shouldRestore ? expected : label).equals(replacement.getClass().getMethod("bA").invoke(replacement))
                    || !label.equals(incoming.getClass().getMethod("bA").invoke(incoming)))
                throw new AssertionError("Late native placemark title was restored for the wrong update: " + label);
            if (shouldRestore) {
                if (adapter.forSnapshot(restoredSnapshot.snapshot(), incoming) != incoming)
                    throw new AssertionError("A restored multi-candidate route has no active selection map");
                Object singleTrip = single.getClass().getField("ac").get(single);
                String singleId = (String) singleTrip.getClass().getMethod("M").invoke(singleTrip);
                NativeArrivalPlace only = new NativeArrivalPlace(new HostSymbols(host), singleId::equals, activeTitle);
                only.remember(single);
                Object restoredSelection = only.forSnapshot(singleRestored.snapshot(), incoming);
                if (restoredSelection == incoming || !expected.equals(restoredSelection.getClass().getMethod("bA").invoke(restoredSelection)))
                    throw new AssertionError("Restoring a single candidate from real route storage lost its title");
                if (only.forSnapshot(otherSingleRestored.snapshot(), incoming) != incoming)
                    throw new AssertionError("Unrelated single-candidate storage reused a title");
                // Changing only the primary title back must recover the entire original place-details proto.
                Object reverted = replacement.getClass().getMethod("m").invoke(replacement);
                builderType.getMethod("P", String.class).invoke(reverted, label);
                Object restored = builderType.getMethod("a").invoke(reverted);
                if (!Arrays.equals(placeBytes(restored), placeBytes(incoming)))
                    throw new AssertionError("Updating the arrival title also changed other place details");
            }
            adapter.remember(anotherDrive); // This trip has no issued title in the fixture.
            if (adapter.forSnapshot(snapshot, incoming) != incoming)
                throw new AssertionError("An unowned trip retained the previous arrival");
        }
    }

    private static void verifyStoredSelection(ClassLoader host, Context context, Object drive, Object alternate,
                                              java.util.function.Function<Object, String> activeTitle,
                                              Object incoming, String name, Restored first, Restored second) throws Exception {
        Object id0 = drive.getClass().getField("ac").get(drive);
        Object id1 = alternate.getClass().getField("ac").get(alternate);
        List<?> ids = Arrays.asList(id0.getClass().getMethod("M").invoke(id0), id1.getClass().getMethod("M").invoke(id1));
        Class<?> storage = host.loadClass("yla");
        java.lang.reflect.Method restore = host.loadClass("yzq").getMethod("F", storage, Context.class);
        Object unobserved = restore.invoke(null, first.storage(), context);
        Object copy = first.storage().getClass().getMethod("toBuilder").invoke(first.storage());
        copy.getClass().getMethod("copyOnWrite").invoke(copy);
        java.lang.reflect.Field mutable = host.loadClass("cnqz").getDeclaredField("instance");
        mutable.setAccessible(true);
        Object fields = mutable.get(copy);
        java.lang.reflect.Field presence = storage.getField("b");
        presence.setInt(fields, presence.getInt(fields) & ~0x40); // Omit only the proto2 presence bit for selected index 0.
        Object noIndex = copy.getClass().getMethod("build").invoke(copy);
        Object ambiguous = restore.invoke(null, noIndex, context);
        if (storage.getField("d").get(first.storage()) != storage.getField("d").get(noIndex)
                || storage.getField("c").get(first.storage()) != storage.getField("c").get(noIndex))
            throw new AssertionError("Control did not share a request and response with the explicit selection");
        Object routesA = first.snapshot().getClass().getField("a").get(first.snapshot());
        Object routesB = ambiguous.getClass().getField("a").get(ambiguous);
        if (routesA.getClass().getField("a").get(routesA) != routesB.getClass().getField("a").get(routesB))
            throw new AssertionError("Restored responses unexpectedly differ");
        for (int index = 0; index < 2; index++) {
            NativeArrivalPlace owner = new NativeArrivalPlace(new HostSymbols(host), ids::contains, activeTitle);
            Object active = index == 0 ? drive : alternate;
            Restored match = index == 0 ? first : second, foreign = index == 0 ? second : first;
            if (index == 0) owner.remember(active);
            owner.restored(match.storage(), match.snapshot());
            owner.restored(foreign.storage(), foreign.snapshot());
            owner.restored(noIndex, ambiguous);
            if (index == 1) owner.remember(active);
            Object displayed = owner.forSnapshot(match.snapshot(), incoming);
            if (displayed == incoming || !name.equals(displayed.getClass().getMethod("bA").invoke(displayed)))
                throw new AssertionError("Explicit restored candidate " + index + " did not recover its title");
            if (owner.forSnapshot(foreign.snapshot(), incoming) != incoming
                    || owner.forSnapshot(ambiguous, incoming) != incoming || owner.forSnapshot(unobserved, incoming) != incoming)
                throw new AssertionError("An unbound or different restored selection acquired the POI title");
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
