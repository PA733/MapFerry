package com.ypemc.mapferry.ipc;

import android.os.Handler;
import android.os.Messenger;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import com.ypemc.mapferry.hook.OsmPaint;
import java.util.List;

import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.MarkerWindow;
import com.ypemc.mapferry.core.RoadTile;
import com.ypemc.mapferry.core.RoutePlan;
import com.ypemc.mapferry.core.VectorNetworkFixture;

/** The real handler, wire, reservation store and Paint encoder with a deterministic two-place page. */
final class MapPlaceFixture {
    private static final RoadTile WEST = new RoadTile(17, 107914, 49664);
    private static final RoadTile EAST = new RoadTile(17, 107915, 49664);

    static void start(File directory, Handler handler) {
        var view = MarkerWindow.at(39.9087, 116.3974, 17);
        var request = new TileWire.Request(Provider.OSM, WEST, null, false, Provider.AMAP, view);
        var packet = request.message(1, new Messenger(handler)).getData();
        check(packet.size() == 8 && TileWire.Request.read(packet).equals(request));
        check(request.markersOnly());
        var overview = new TileWire.Request(Provider.OSM, new RoadTile(10, 843, 388), null, true,
                Provider.AMAP, view.forOverview());
        check(!overview.markersOnly() && TileWire.Request.read(
                overview.message(2, new Messenger(handler)).getData()).equals(overview));
        try {
            new TileWire.Request(Provider.OSM, EAST, null, false, Provider.AMAP,
                    MarkerWindow.at(23.1091, 113.325, 17));
            throw new AssertionError("Unrelated map area accepted");
        } catch (IllegalArgumentException expected) { }
        for (String invalid : List.of("OSM", "SAMPLE", "OTHER")) {
            packet.putString("markers", invalid);
            try {
                TileWire.Request.read(packet);
                throw new AssertionError("Invalid source admitted");
            } catch (IllegalArgumentException expected) { }
        }
        try {
            new TileWire.Request(Provider.AMAP, WEST, RoutePlan.Mode.DRIVING, false, Provider.BAIDU, view);
            throw new AssertionError("Guidance request admitted");
        } catch (IllegalArgumentException expected) { }

        List<MapPlaceTickets.Ticket> page;
        var places = VectorNetworkFixture.markers();
        try (var store = new PlaceAliasStore(new File(directory, "marker-fixture.db"))) {
            page = MapPlaceTickets.issue(store, places, () -> true);
            check(page.size() == 2 && page.get(0).alias().low != page.get(1).alias().low);
            for (var row : page) {
                var alias = row.alias();
                check(store.issued(alias) && store.resolve(alias.high, alias.low) == null);
                check(MapPlaceTickets.find(alias, Provider.AMAP) == row.place());
                check(MapPlaceTickets.find(alias, Provider.BAIDU) == null);
                check(MapPlaceTickets.find(new PlaceAliasStore.Alias(alias.high ^ 1L, alias.low), Provider.AMAP) == null);
            }
            check(MapPlaceTickets.issue(store, places, () -> false).isEmpty());
        }

        int[] calls = {0};
        var queue = new MapPlaceQueue(handler, Runnable::run, (source, area, allowed) -> {
            check(source == Provider.AMAP && area.equals(view) && allowed.getAsBoolean());
            calls[0]++;
            return page;
        });
        List<List<OsmPaint.Marker>> hits = new ArrayList<>();
        queue.new Request(WEST, Provider.AMAP, view, () -> true, hits::add).start();
        queue.new Request(EAST, Provider.AMAP, view, () -> true, hits::add).start();
        var cancelled = queue.new Request(EAST, Provider.AMAP, view, () -> true, bytes -> {
            throw new AssertionError("Cancelled marker delivered");
        });
        cancelled.start();
        cancelled.cancel();
        int[] misses = {0};
        java.util.function.Consumer<List<OsmPaint.Marker>> miss = bytes -> { check(bytes.isEmpty()); misses[0]++; };
        boolean[] authorized = {true};
        queue.new Request(EAST, Provider.AMAP, view, () -> authorized[0], miss).start();
        authorized[0] = false;
        queue.new Request(new RoadTile(17, 65536, 65536), Provider.AMAP, view, () -> true, miss).start();
        queue.new Request(new RoadTile(8, 210, 97), Provider.AMAP, view, () -> true, miss).start();
        int[] failures = {0};
        var unavailable = new MapPlaceQueue(handler, Runnable::run, (source, area, allowed) -> {
            failures[0]++;
            throw new IOException("Test failure");
        });
        unavailable.new Request(EAST, Provider.BAIDU, view, () -> true, miss).start();

        // Hold the asynchronous worker past its client's deadline; the runnable must not start HTTPS.
        var delayed = new MapPlaceQueue(handler, task -> handler.postDelayed(task, 3500),
                (source, area, allowed) -> { throw new AssertionError("Expired query started"); });
        delayed.new Request(WEST, Provider.AMAP, view, () -> true, miss).start();

        handler.postDelayed(() -> {
            check(calls[0] == 1 && hits.size() == 2 && hits.get(0) != null && hits.get(1) != null);
            check(hits.get(0).get(0).low() != hits.get(1).get(0).low());
            queue.new Request(WEST, Provider.AMAP, view, () -> true, hits::add).start();
            check(calls[0] == 1 && hits.size() == 3 && hits.get(0).equals(hits.get(2)));
            unavailable.new Request(WEST, Provider.BAIDU, view, () -> true, miss).start();
            check(failures[0] == 1 && misses[0] == 5);
            MapPlaceTickets.clear();
            check(MapPlaceTickets.find(page.get(0).alias(), Provider.AMAP) == null);
            queue.new Request(EAST, Provider.AMAP, view, () -> true, miss).start();
        }, 1800);
        handler.postDelayed(() -> check(misses[0] == 7 && calls[0] == 1 && failures[0] == 1), 5500);
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("Unexpected map place delivery");
    }
}
