package cn.mapsbridge.ipc;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import dev.mapsbridge.core.RoutePlan;

/** Collect a preview in requested mode order. All modes share one deadline and cancellation. */
final class RouteBatch {
    interface Lookup {
        List<RoutePlan> plan(RoutePlan.Mode mode) throws IOException;
    }

    static List<RoutePlan> query(ExecutorService workers, List<RoutePlan.Mode> modes, long remainingMs,
                                 Lookup lookup) throws IOException {
        if (remainingMs <= 0) throw new IOException("Route timeout");
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(remainingMs);
        ExecutorCompletionService<List<RoutePlan>> completed = new ExecutorCompletionService<>(workers);
        List<Future<List<RoutePlan>>> pending = new ArrayList<>();
        EnumMap<RoutePlan.Mode, List<RoutePlan>> groups = new EnumMap<>(RoutePlan.Mode.class);
        try {
            for (RoutePlan.Mode mode : modes) {
                pending.add(completed.submit(() -> lookup.plan(mode)));
            }
            for (int i = 0; i < modes.size(); i++) {
                Future<List<RoutePlan>> done = completed.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (done == null) throw new IOException("Route timeout");
                List<RoutePlan> plans = done.get();
                // Associate the completed future with its submitted mode even when there are no routes.
                RoutePlan.Mode mode = modes.get(pending.indexOf(done));
                for (RoutePlan plan : plans) {
                    if (plan.mode != mode) throw new IOException("Unexpected route mode");
                }
                groups.put(mode, plans);
            }
            List<RoutePlan> routes = new ArrayList<>();
            for (RoutePlan.Mode mode : modes) {
                List<RoutePlan> group = groups.get(mode);
                if (group == null) throw new IOException("Missing route mode");
                routes.addAll(group);
            }
            return routes;
        } catch (ExecutionException failed) {
            throw new IOException("Route unavailable");
        } catch (InterruptedException canceled) {
            Thread.currentThread().interrupt();
            throw new IOException("Route canceled");
        } finally {
            for (Future<?> task : pending) task.cancel(true);
        }
    }
}
