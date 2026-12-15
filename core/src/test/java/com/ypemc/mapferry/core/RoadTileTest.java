package com.ypemc.mapferry.core;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

/** No network. Coordinate, batching, static image, signature and boundary contracts. */
final class RoadTileTest {
    private static final RoadTile BEIJING = new RoadTile(14, 13489, 6208);
    private static final RoadTile GUANGZHOU = new RoadTile(14, 13349, 7110);

    static void run() throws Exception {
        boundaries();
        calibration();
        Locale initial = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.FRANCE);
            for (Provider provider : new Provider[]{Provider.AMAP, Provider.BAIDU}) {
                requests(provider);
                grouping(provider);
                mesh(provider);
            }
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, initial);
        }
        failures();
        System.out.println("RoadTileTest passed (AMap and Baidu)");
    }

    private static RoadTile cell(double lat, double lon, int z) {
        int side = 1 << z;
        return new RoadTile(z, (int) ((lon + 180) / 360 * side),
                (int) ((1 - Math.log(Math.tan(Math.PI / 4 + Math.toRadians(lat) / 2)) / Math.PI) * side / 2));
    }

    private static void boundaries() {
        check(GUANGZHOU.insideMainland() && BEIJING.insideMainland());
        for (double[] p : new double[][]{{22.28, 114.16}, {22.2, 113.54}, {25.03, 121.56},
                {22.44, 113.76}, {20.16, 110.28}, {22.52, 114.06}, {40.7, -74.0}}) {
            for (int z : new int[]{6, 12, 14, 18}) {
                RoadTile outside = cell(p[0], p[1], z);
                check(!outside.insideMainland());
                check(StaticRoadMap.covering(Provider.AMAP, outside) == null);
                check(StaticRoadMap.covering(Provider.BAIDU, outside) == null);
            }
        }
        check(cell(19.04, 109.84, 16).insideMainland());
        check(cell(31.23, 121.47, 17).insideMainland());
        check(!cell(22.543096, 114.057865, 12).insideMainland());
        check(!cell(39.91, 116.39, 2).mayBeMainland());
        boolean straddles = false;
        for (int i = 0; i < 20; i++) {
            RoadTile edge = cell(22.52 + .003 * i, 114.06, 14);
            Coordinates center = edge.point(.5, .5).toWgs84();
            if (MainlandRegion.containsLocation(center.latitude, center.longitude, 10)
                    && !edge.insideMainland()) straddles = true;
        }
        check(straddles);
        for (int[] args : new int[][]{{-1, 0, 0}, {32, 0, 0}, {8, -1, 12}, {8, 0, 256}, {14, 16384, 23}}) {
            try {
                new RoadTile(args[0], args[1], args[2]);
                throw new AssertionError("Invalid XYZ");
            } catch (IllegalArgumentException expected) {}
        }
    }

    private static void requests(Provider provider) throws Exception {
        boolean amap = provider == Provider.AMAP;
        StaticRoadMap map = StaticRoadMap.covering(provider, GUANGZHOU);
        check(map.area.equals(GUANGZHOU));
        check(map.zoom == (amap ? 15 : 16));
        String fake = UUID.randomUUID() + "+/?";
        String secret = UUID.randomUUID().toString();
        URI uri = URI.create(map.request(fake, secret));
        check(uri.getScheme().equals("https"));
        check(uri.getHost().equals(amap ? "restapi.amap.com" : "api.map.baidu.com"));
        check(uri.getPath().equals(amap ? "/v3/staticmap" : "/staticimage"));
        String query = URLDecoder.decode(uri.getRawQuery(), StandardCharsets.UTF_8);
        check(query.contains((amap ? "key=" : "ak=") + fake));
        check(!query.contains(secret) && !query.contains("city") && !query.contains("region"));
        check(amap == query.contains("scale=1"));
        if (amap) {
            check(query.contains("location=113.323975,23.110049"));
            check(query.contains("size=1024*1024") && query.contains("traffic=0") && !query.contains("sn="));
        } else {
            check(query.contains("center=113.330511,23.115820") && query.contains("coordtype=bd09ll"));
            String ordered = uri.getPath() + "?" + uri.getRawQuery().split("&sn=")[0];
            String material = URLEncoder.encode(ordered + secret, StandardCharsets.UTF_8);
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("MD5")
                    .digest(material.getBytes(StandardCharsets.UTF_8)));
            check(query.endsWith("&sn=" + digest));
            check(!map.request(fake, "").contains("&sn="));
            check(URI.create(map.request(fake, "")).getPath().equals("/staticimage/v2"));
        }
    }

    private static void grouping(Provider provider) {
        int z = provider == Provider.AMAP ? 17 : 18;
        RoadTile sample = cell(39.912, 116.4, z);
        RoadTile area = sample.parent();
        for (int dx = 0; dx <= 1; dx++) for (int dy = 0; dy <= 1; dy++) {
            StaticRoadMap page = StaticRoadMap.covering(provider, new RoadTile(z, area.x() * 2 + dx, area.y() * 2 + dy));
            check(page.area.equals(area));
        }
        for (int i = 12; i <= 21; i++) {
            StaticRoadMap page = StaticRoadMap.covering(provider, cell(39.912, 116.4, i));
            check(page.zoom <= (provider == Provider.AMAP ? 17 : 19));
            check(page.width <= 1024 && page.height <= 1024);
        }
    }

    private static void calibration() {
        // Measured offsets of the four marker tips from a fifth marker at the
        // exact image centre. Only public grid cells and pixel deltas are retained.
        baiduMarkers(GUANGZHOU, -154, -155, 153, -150, -153, 149, 153, 153);
        baiduMarkers(BEIJING, -153, -152, 153, -152, -153, 153, 153, 153);
        baiduMarkers(new RoadTile(12, 3337, 1777), -153, -153, 153, -152, -153, 150, 153, 152);
        for (RoadTile cell : new RoadTile[]{GUANGZHOU, BEIJING}) {
            StaticRoadMap frame = StaticRoadMap.covering(Provider.AMAP, cell);
            check(frame.sample(.625, .5).x() - frame.sample(.375, .5).x() == 256);
            check(frame.sample(.5, .625).y() - frame.sample(.5, .375).y() == 256);
        }
    }

    private static void baiduMarkers(RoadTile cell, int... measured) {
        StaticRoadMap frame = StaticRoadMap.covering(Provider.BAIDU, cell);
        StaticRoadMap.Point center = frame.sample(.5, .5);
        for (int i = 0; i < 4; i++) {
            StaticRoadMap.Point p = frame.sample(.25 + .5 * (i & 1), .25 + .5 * (i >> 1));
            check(Math.abs(p.x() - center.x() - measured[2 * i]) < 1.5);
            check(Math.abs(p.y() - center.y() - measured[2 * i + 1]) < 1.5);
        }
    }

    private static void mesh(Provider provider) {
        StaticRoadMap a = StaticRoadMap.covering(provider, BEIJING);
        StaticRoadMap b = StaticRoadMap.covering(provider,
                new RoadTile(BEIJING.zoom(), BEIJING.x() + 1, BEIJING.y()));
        check(a.sample(.5, .5).x() == a.width / 2.0 && a.sample(.5, .5).y() == a.height / 2.0);
        double dx = a.sample(1, 0).x() - b.sample(0, 0).x();
        double dy = a.sample(1, 0).y() - b.sample(0, 0).y();
        for (int i = 0; i <= 64; i++) {
            double v = i / 64.0;
            check(Math.abs(a.sample(1, v).x() - b.sample(0, v).x() - dx) < 1e-7);
            check(Math.abs(a.sample(1, v).y() - b.sample(0, v).y() - dy) < 1e-7);
            check(a.sample(1, v).x() > a.sample(0, v).x());
            check(a.sample(v, 1).y() > a.sample(v, 0).y());
        }
        if (provider == Provider.AMAP) {
            check(dx == 1024 && dy == 0);
        } else {
            check(dx > 590 && dx < 640);
            check(Math.abs(a.sample(.25, .25).y() - a.height * .25) > .5);
        }
        int[] grid = new int[a.width * a.height];
        for (int i = 0; i < grid.length; i++) {
            grid[i] = 0xff000000 | ((i % a.width) * 256 / a.width << 16) | ((i / a.width) * 256 / a.height);
        }
        int[] pixels = RoadMapMesh.project(a, grid, 256);
        int center = pixels[128 * 256 + 128];
        check(Math.abs((center & 255) - 128) <= 2 && Math.abs((center >> 16 & 255) - 128) <= 2);
        check((pixels[0] & 255) < 8 && (pixels[65535] & 255) > 246);
    }

    private static void failures() throws IOException {
        for (String error : new String[]{"{\"status\":211}", "{\"infocode\":\"10021\"}", "not an image"}) {
            try {
                StaticRoadMap.checked(error.getBytes(StandardCharsets.UTF_8));
                throw new AssertionError("Non-image delivered");
            } catch (StaticRoadMap.Unavailable e) {
                check(e.code == (error.contains("211") ? 211 : error.contains("10021") ? 10021 : 0));
                check(!e.getMessage().contains(error) && e.getCause() == null);
            }
        }
        StaticRoadMap.Download call = new StaticRoadMap.Download();
        call.cancel();
        try {
            call.fetch(StaticRoadMap.covering(Provider.AMAP, BEIJING), UUID.randomUUID().toString(), "");
            throw new AssertionError("Cancelled request proceeded");
        } catch (IOException expected) {
            check(expected.getCause() == null);
        }
    }

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError("Invalid map contract");
    }
}
