package com.ypemc.mapferry.core;

/** Reprojects a provider image once, before cutting out any of its children. */
public final class RoadMapMesh {
    private static final int DIVISIONS = 32;

    private RoadMapMesh() {}

    /** Bilinear interpolation of both the inverse projection and the opaque source pixels. */
    public static int[] project(StaticRoadMap map, int[] input, int outputSize) {
        if (input.length != map.width * map.height || outputSize < DIVISIONS
                || outputSize > 1024 || outputSize % DIVISIONS != 0) {
            throw new IllegalArgumentException("Invalid raster size");
        }
        int[] output = new int[outputSize * outputSize];
        int cell = outputSize / DIVISIONS;
        StaticRoadMap.Point[] bottom = row(map, 0);
        for (int band = 0; band < DIVISIONS; band++) {
            StaticRoadMap.Point[] top = bottom;
            bottom = row(map, band + 1);
            for (int j = 0; j < cell; j++) {
                double v = (j + .5) / cell;
                int dst = (band * cell + j) * outputSize;
                for (int k = 0; k < DIVISIONS; k++) {
                    double left = lerp(top[k].x(), bottom[k].x(), v);
                    double right = lerp(top[k + 1].x(), bottom[k + 1].x(), v);
                    double up = lerp(top[k].y(), bottom[k].y(), v);
                    double down = lerp(top[k + 1].y(), bottom[k + 1].y(), v);
                    for (int i = 0; i < cell; i++) {
                        double u = (i + .5) / cell;
                        double x = lerp(left, right, u) - .5;
                        double y = lerp(up, down, u) - .5;
                        if (x < 0 || y < 0 || x >= map.width || y >= map.height) {
                            throw new IllegalArgumentException("Incomplete source coverage");
                        }
                        int ix = (int) x, iy = (int) y;
                        int p = iy * map.width + ix;
                        int q = iy == map.height - 1 ? p : p + map.width;
                        int step = ix == map.width - 1 ? 0 : 1;
                        int tx = (int) ((x - ix) * 256), ty = (int) ((y - iy) * 256);
                        output[dst++] = mix(mix(input[p], input[p + step], tx),
                                mix(input[q], input[q + step], tx), ty);
                    }
                }
            }
        }
        return output;
    }

    private static StaticRoadMap.Point[] row(StaticRoadMap map, int y) {
        StaticRoadMap.Point[] row = new StaticRoadMap.Point[DIVISIONS + 1];
        for (int x = 0; x <= DIVISIONS; x++) {
            row[x] = map.sample((double) x / DIVISIONS, (double) y / DIVISIONS);
        }
        return row;
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    private static int mix(int a, int b, int fraction) {
        int r = 256 - fraction;
        int rb = (a & 0xff00ff) * r + (b & 0xff00ff) * fraction;
        int g = (a & 0x00ff00) * r + (b & 0x00ff00) * fraction;
        return 0xff000000 | ((rb >>> 8) & 0xff00ff) | ((g >>> 8) & 0x00ff00);
    }
}
