package com.ypemc.mapferry.hook;

import android.content.Context;
import com.ypemc.mapferry.core.Coordinates;

import java.nio.ByteBuffer;
import java.util.List;

/** Drop a single emitted field and ask Maps' installed Live Trips parser to start the same trip. */
final class TransitRequiredFieldsFixture {
    private static long varint(ByteBuffer input) {
        long value = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            int next = input.get() & 255;
            value |= (long) (next & 127) << shift;
            if (next < 128) return value;
        }
        throw new AssertionError("Invalid test message");
    }

    private static NativePlaceResponse.Wire drop(ByteBuffer input, int[] path, int depth) {
        NativePlaceResponse.Wire out = new NativePlaceResponse.Wire();
        while (input.hasRemaining()) {
            int start = input.position();
            int tag = (int) varint(input), number = tag >>> 3;
            ByteBuffer child = null;
            switch (tag & 7) {
                case 0 -> varint(input);
                case 1 -> input.position(input.position() + 8);
                case 2 -> {
                    int length = Math.toIntExact(varint(input));
                    child = input.slice();
                    child.limit(length);
                    input.position(input.position() + length);
                }
                case 5 -> input.position(input.position() + 4);
                default -> throw new AssertionError("Invalid wire type");
            }
            if (number == path[depth]) {
                if (depth == path.length - 1) continue;
                out.message(number, drop(child, path, depth + 1));
            } else {
                out.write(input.array(), input.arrayOffset() + start, input.position() - start);
            }
        }
        return out;
    }

    static byte[] withoutRouteTimezone(byte[] offered) {
        byte[] noDepartureZone = drop(ByteBuffer.wrap(offered), new int[]{1, 1, 2, 1, 6, 5, 2}, 0).toByteArray();
        return drop(ByteBuffer.wrap(noDepartureZone), new int[]{1, 1, 2, 1, 6, 6, 2}, 0).toByteArray();
    }

    static void verify(ClassLoader host, Context context, Coordinates from, Coordinates to, byte[] offered) throws Exception {
        // aatc.directions.trips[].summary.time and ...legs[].groups[].vehicle
        int[][] paths = {{1,1,2,1,6,5}, {1,1,2,1,6,6}, {1,1,2,2,2,6,7},
                {1,1,2,2,2,6,15}, {1,1,2,2,2,6,17}, {1,1,2,2,2,6,18},
                {1,1,2,2,2,6,8,5}, {1,1,2,2,2,6,8,1}, {1,1,2,2,2,6,8,7}, {1,1,2,2,2,6,13}};
        String[] names = {"estimatedDeparture", "estimatedArrival", "vehicleType", "emptyToken", "noRealtime", "rideDuration",
                "intermediatePoint", "intermediateName", "intermediateId", "rideBlock"};
        Class<?> type = host.loadClass("com.google.android.apps.gmm.directions.livetrips.jni.LiveTripsGuiderJni");
        for (int i = 0; i < paths.length; i++) {
            byte[] stripped = drop(ByteBuffer.wrap(offered), paths[i], 0).toByteArray();
            Object routes = RouteResponseArt.parseRoutes(host, stripped);
            Object model = TransitEligibilityFixture.model(host, context, routes, from, to);
            byte[] trips = (byte[]) host.loadClass("yzq").getMethod("aC", Iterable.class).invoke(null, List.of(model));
            Object engine = type.getConstructor().newInstance();
            long ptr = (long) type.getMethod("e").invoke(engine);
            try {
                boolean ok = (boolean) type.getMethod("nativeStartGuiding", long.class, byte[].class, byte[].class,
                        int.class, int.class, byte[].class).invoke(engine, ptr, trips, new byte[0], 0, 3, new byte[0]);
                // Live Trips requires a real point for every station. A blank
                // stop to satisfy the UI counter also breaks a mixed group.
                boolean optional = names[i].equals("noRealtime") || names[i].equals("intermediateName");
                if (ok != optional) throw new AssertionError("Unexpected nativeStartGuiding result without " + names[i]);
                System.out.println("without=" + names[i] + " start=" + ok);
            } finally {
                type.getMethod("nativeStopGuiding", long.class).invoke(engine, ptr);
                type.getMethod("c").invoke(engine);
            }
        }
    }
}
