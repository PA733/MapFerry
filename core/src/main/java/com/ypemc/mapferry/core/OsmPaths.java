package com.ypemc.mapferry.core;

import java.util.Arrays;
import java.util.List;

/** Clip in continuous Mercator space. Round only once, at the target Paint grid. */
final class OsmPaths {
    private OsmPaths() {}

    /** Append independent line fragments, including the case where both endpoints lie outside. */
    static void lines(double[] path, double low, double high, List<double[]> out) {
        Buffer line = new Buffer();
        int previousEnd = 0;
        for (int i = 2; i < path.length; i += 2) {
            double x = path[i - 2], y = path[i - 1], dx = path[i] - x, dy = path[i + 1] - y;
            double start = 0, end = 1;
            if (dx != 0) {
                double t0 = (low - x) / dx, t1 = (high - x) / dx;
                start = Math.max(start, Math.min(t0, t1));
                end = Math.min(end, Math.max(t0, t1));
            } else if (x < low || x > high) continue;
            if (dy != 0) {
                double t0 = (low - y) / dy, t1 = (high - y) / dy;
                start = Math.max(start, Math.min(t0, t1));
                end = Math.min(end, Math.max(t0, t1));
            } else if (y < low || y > high) continue;
            if (start >= end) continue;
            // A vertex can sit exactly on an edge before a run of wholly
            // invisible segments. Do not connect that exit to the next entry.
            if (previousEnd != i - 2 || start > 0) {
                if (line.size >= 4) out.add(line.get());
                line.size = 0;
            }
            if (line.size == 0) line.add(x + start * dx, y + start * dy);
            line.add(x + end * dx, y + end * dy);
            previousEnd = end == 1 ? i : -1;
        }
        if (line.size >= 4) out.add(line.get());
    }

    /** Sutherland–Hodgman clipping of one unclosed exterior or interior ring. */
    static double[] ring(double[] path, double low, double high) {
        for (int side = 0; side < 4; side++) {
            if (path.length < 6) return new double[0];
            int axis = side / 2;
            boolean lower = side % 2 == 0;
            double edge = lower ? low : high;
            int outside = axis;
            while (outside < path.length && (lower ? path[outside] >= edge : path[outside] <= edge)) outside += 2;
            if (outside == path.length) continue;
            Buffer output = new Buffer();
            int prev = path.length - 2;
            for (int i = 0; i < path.length; i += 2) {
                double a = path[prev + axis], b = path[i + axis];
                boolean inA = lower ? a >= edge : a <= edge;
                boolean inB = lower ? b >= edge : b <= edge;
                if (inA != inB) {
                    double t = (edge - a) / (b - a);
                    double other = path[prev + 1 - axis] * (1 - t) + path[i + 1 - axis] * t;
                    output.add(axis == 0 ? edge : other, axis == 1 ? edge : other);
                }
                if (inB) output.add(path[i], path[i + 1]);
                prev = i;
            }
            output.unclose();
            path = output.get();
        }
        return path;
    }

    static long area(int[] ring) {
        long sum = 0;
        for (int i = 0, j = ring.length - 2; i < ring.length; j = i, i += 2) {
            sum += (long) ring[j] * ring[i + 1] - (long) ring[i] * ring[j + 1];
        }
        return sum;
    }

    static int[] round(double[] path, boolean polygon) {
        int[] coords = new int[path.length];
        int n = 0;
        for (int i = 0; i < path.length; i += 2) {
            int x = (int) Math.round(path[i]), y = (int) Math.round(path[i + 1]);
            if (n > 0 && x == coords[n - 2] && y == coords[n - 1]) continue;
            coords[n++] = x;
            coords[n++] = y;
        }
        if (polygon && n > 2 && coords[0] == coords[n - 2] && coords[1] == coords[n - 1]) n -= 2;
        return n == coords.length ? coords : Arrays.copyOf(coords, n);
    }

    static final class Buffer {
        private double[] xy = new double[16];
        int size;

        void add(double x, double y) {
            if (size != 0 && x == xy[size - 2] && y == xy[size - 1]) return;
            if (size == xy.length) xy = Arrays.copyOf(xy, size * 2);
            xy[size++] = x;
            xy[size++] = y;
        }

        void unclose() {
            if (size > 2 && xy[size - 2] == xy[0] && xy[size - 1] == xy[1]) size -= 2;
        }

        double[] get() {
            return Arrays.copyOf(xy, size);
        }
    }
}
