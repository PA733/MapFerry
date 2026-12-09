package dev.mapsbridge.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.ToIntFunction;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Optional color from AMap's own line catalog, keyed by the exact ID on the accepted itinerary. */
final class AmapLineColors {
    static final String PATH = "/v3/bus/lineid";
    private static final int MAX_LINES = 3;
    private static final ThreadPoolExecutor WORKERS = new ThreadPoolExecutor(0, 2, 15, TimeUnit.SECONDS,
            new SynchronousQueue<>(), work -> {
                Thread thread = new Thread(work, "MapsBridge-line-colors");
                thread.setDaemon(true);
                return thread;
            });

    private AmapLineColors() {}

    static List<RoutePlan> apply(PlaceSearch client, String key, List<RoutePlan> plans,
                                 ToIntFunction<RoutePlan.Step> knownMetroColor) {
        Map<RoutePlan.Step, Integer> known = new IdentityHashMap<>();
        Set<String> ids = new LinkedHashSet<>();
        for (RoutePlan plan : plans) {
            for (RoutePlan.Step step : plan.steps) {
                if (step.vehicle != RoutePlan.Vehicle.METRO) continue;
                int rgb = knownMetroColor.applyAsInt(step);
                if (rgb >= 0 && rgb <= 0xffffff) known.put(step, rgb);
                else if (step.lineColorRgb < 0 && ids.size() < MAX_LINES && step.lineId.matches("[0-9]{8,20}")) {
                    ids.add(step.lineId);
                }
            }
        }
        Map<String, Integer> colors = new ConcurrentHashMap<>();
        if (!ids.isEmpty()) fetch(client, key, ids, colors);
        if (colors.isEmpty() && known.isEmpty()) return plans;
        List<RoutePlan> styled = new ArrayList<>(plans.size());
        for (RoutePlan plan : plans) {
            List<RoutePlan.Step> steps = new ArrayList<>(plan.steps.size());
            for (RoutePlan.Step step : plan.steps) {
                Integer color = known.get(step);
                if (color == null && step.vehicle == RoutePlan.Vehicle.METRO && step.lineColorRgb < 0) {
                    color = colors.get(step.lineId);
                }
                steps.add(color == null ? step : step.withLineColor(color));
            }
            styled.add(new RoutePlan(plan.provider, plan.mode, plan.distanceMeters, plan.durationSeconds, steps,
                    plan.arrivalConfirmed));
        }
        return styled;
    }

    private static void fetch(PlaceSearch client, String key, Set<String> ids, Map<String, Integer> colors) {
        // A slow optional service must not stall the route preview. The same authorized
        // transport checks this submission and its saved source before each HTTP call.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        Future<?> lookup;
        try {
            lookup = WORKERS.submit(() -> {
                for (String id : ids) {
                    if (Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline) return;
                    int color = lookup(client, key, id);
                    if (color >= 0) colors.put(id, color);
                }
            });
        } catch (RejectedExecutionException busy) {
            return;
        }
        try {
            lookup.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException unavailable) {
            // Retain the lookups completed before the deadline.
        } finally {
            lookup.cancel(true);
        }
    }

    private static int lookup(PlaceSearch client, String key, String id) {
        try {
            JSONObject response = new JSONObject(client.fetch("https://restapi.amap.com" + PATH
                    + "?id=" + id + "&extensions=all&output=json&key=" + PlaceSearch.encode(key)));
            if (!"1".equals(response.optString("status"))) return -1;
            JSONArray lines = response.getJSONArray("buslines");
            for (int i = 0; i < lines.length(); i++) {
                JSONObject line = lines.getJSONObject(i);
                if (id.equals(line.optString("id"))) return RoutePlanner.lineColor(line.optString("uicolor"));
            }
        } catch (IOException | JSONException unavailable) {
            // Catalog access is separate from the route service on some AMap keys.
        }
        return -1;
    }
}
