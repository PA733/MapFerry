package com.ypemc.mapferry.ipc;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.ypemc.mapferry.core.RoutePlan;
import com.ypemc.mapferry.core.SearchException;

/** Collect a preview in requested mode order. All modes share one deadline and cancellation. */
final class RouteBatch {
    interface Lookup {
        List<RoutePlan> plan(RoutePlan.Mode mode) throws IOException;
    }

    static final class Result {
        final List<RoutePlan> routes;
        final int[] outcomes;

        Result(List<RoutePlan> routes, int[] outcomes) {
            this.routes = routes;
            this.outcomes = outcomes;
        }
    }

    static Result query(ExecutorService workers, List<RoutePlan.Mode> modes, long remainingMs,
                        boolean reportOutcomes, Lookup lookup) throws IOException {
        if (remainingMs <= 0) throw new IOException("Route timeout");
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(remainingMs);
        ExecutorCompletionService<List<RoutePlan>> completed = new ExecutorCompletionService<>(workers);
        List<Future<List<RoutePlan>>> pending = new ArrayList<>();
        List<List<RoutePlan>> groups = new ArrayList<>(Collections.nCopies(modes.size(), Collections.emptyList()));
        int[] outcomes = new int[modes.size()];
        try {
            for (RoutePlan.Mode mode : modes) {
                pending.add(completed.submit(() -> lookup.plan(mode)));
            }
            for (int i = 0; i < modes.size(); i++) {
                Future<List<RoutePlan>> done = completed.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                if (done == null) throw new IOException("Route timeout");
                int index = pending.indexOf(done);
                List<RoutePlan> plans;
                try {
                    plans = done.get();
                } catch (ExecutionException failed) {
                    Throwable cause = failed.getCause();
                    if (!reportOutcomes || !(cause instanceof IOException)) throw new IOException("Route unavailable");
                    outcomes[index] = cause instanceof SearchException safe && safe.providerCode > 0
                            ? safe.providerCode : SearchWire.ROUTE_QUERY_FAILED;
                    continue;
                }
                RoutePlan.Mode mode = modes.get(index);
                for (RoutePlan plan : plans) {
                    if (plan.mode != mode) throw new IOException("Unexpected route mode");
                }
                groups.set(index, plans);
                outcomes[index] = plans.isEmpty() ? SearchWire.ROUTE_NO_ROUTES : SearchWire.ROUTE_AVAILABLE;
            }
            List<RoutePlan> routes = new ArrayList<>();
            for (List<RoutePlan> group : groups) routes.addAll(group);
            return new Result(routes, outcomes);
        } catch (InterruptedException canceled) {
            Thread.currentThread().interrupt();
            throw new IOException("Route canceled");
        } finally {
            for (Future<?> task : pending) task.cancel(true);
        }
    }
}
