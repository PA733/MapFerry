package com.ypemc.mapferry.core;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * A single static map covering a power-of-two block of road tiles. Only the module
 * process has credentials. No location, search query or selected city enters this API.
 */
public final class StaticRoadMap {
    private static final int LIMIT = 3 * 1024 * 1024;
    private static final double BD_FREQUENCY = Math.PI * 3000 / 180;
    private static final double BD_RADIUS = 6378206.4;
    private static final double BD_ECCENTRICITY = Math.sqrt(1 - Math.pow(6356583.8 / BD_RADIUS, 2));

    public final Provider provider;
    public final RoadTile area;
    public final int zoom;
    public final int width;
    public final int height;
    private final Point center;
    private final Point origin;

    /** Pixel positions measured from the top-left edge of the source bitmap. */
    public record Point(double x, double y) {}

    /**
     * At high zoom multiple host cells can use a single provider image. Never
     * request a parent which has not independently passed the mainland gate.
     */
    public static StaticRoadMap covering(Provider provider, RoadTile tile) {
        if (provider != Provider.AMAP && provider != Provider.BAIDU) throw new IllegalArgumentException();
        if (!tile.insideMainland()) return null;
        int limit = provider == Provider.AMAP ? 16 : 17;
        RoadTile block = tile;
        while (block.zoom() > limit) {
            RoadTile parent = block.parent();
            if (!parent.insideMainland()) break;
            block = parent;
        }
        // At the very edge a smaller ungrouped image may not even fit the attribution.
        if (block.zoom() > limit + 1) return null;
        return new StaticRoadMap(provider, block);
    }

    private StaticRoadMap(Provider provider, RoadTile area) {
        this.provider = provider;
        this.area = area;
        Coordinates gcj = area.point(.5, .5);
        if (provider == Provider.AMAP) {
            // v3/staticmap at scale=1 spans 512 px per XYZ cell at the same
            // nominal zoom. Verified with fixed marker spacing in two cities.
            zoom = Math.min(17, area.zoom() + 1);
            center = new Point(gcj.longitude, gcj.latitude);
            width = height = 512 << (zoom - area.zoom());
            origin = null;
        } else {
            zoom = Math.min(19, area.zoom() + 2);
            center = baiduDegrees(gcj);
            origin = mercator(center);
            // Bound the non-linear GCJ -> BD displacement along all four edges.
            double dx = 0, dy = 0;
            for (int i = 0; i <= 32; i++) {
                double t = i / 32.0;
                dx = Math.max(dx, Math.max(Math.abs(offset(0, t).x), Math.abs(offset(1, t).x)));
                dy = Math.max(dy, Math.max(Math.abs(offset(t, 0).y), Math.abs(offset(t, 1).y)));
            }
            width = 2 * ((int) Math.ceil(dx) + 2);
            height = 2 * ((int) Math.ceil(dy) + 2);
            if (width > 1024 || height > 1024) throw new IllegalArgumentException("Projection exceeds image");
        }
    }

    /** Evaluate on a mesh; neighbouring cells share their edge samples. */
    public Point sample(double u, double v) {
        if (!(u >= 0 && u <= 1 && v >= 0 && v <= 1)) throw new IllegalArgumentException();
        if (provider == Provider.AMAP) return new Point(u * width, v * height);
        Point delta = offset(u, v);
        return new Point(width * .5 + delta.x, height * .5 + delta.y);
    }

    private Point offset(double u, double v) {
        Point position = mercator(baiduDegrees(area.point(u, v)));
        double factor = Math.scalb(1.0, zoom - 18);
        return new Point((position.x - origin.x) * factor, (origin.y - position.y) * factor);
    }

    // BD-09 geographic conversion, followed by an ellipsoidal Mercator approximation.
    // Use differences from the same projected centre, never absolute XYZ indices as BD metres.
    private static Point baiduDegrees(Coordinates gcj) {
        double x = gcj.longitude, y = gcj.latitude;
        double length = Math.hypot(x, y) + .00002 * Math.sin(y * BD_FREQUENCY);
        double angle = Math.atan2(y, x) + .000003 * Math.cos(x * BD_FREQUENCY);
        return new Point(length * Math.cos(angle) + .0065, length * Math.sin(angle) + .006);
    }

    private static Point mercator(Point degrees) {
        double lat = Math.toRadians(degrees.y);
        double eSin = BD_ECCENTRICITY * Math.sin(lat);
        double north = Math.log(Math.tan(Math.PI / 4 + lat / 2))
                - BD_ECCENTRICITY * .5 * Math.log((1 + eSin) / (1 - eSin));
        return new Point(BD_RADIUS * Math.toRadians(degrees.x), BD_RADIUS * north);
    }

    String request(String key, String signingKey) throws IOException {
        if (key == null || key.trim().isEmpty()) throw new IOException("Missing map credentials");
        String location = String.format(Locale.ROOT, "%.6f,%.6f", center.x, center.y);
        if (provider == Provider.AMAP) {
            return "https://restapi.amap.com/v3/staticmap?location=" + location + "&zoom=" + zoom
                    + "&size=" + width + "*" + height + "&scale=1&traffic=0&key=" + PlaceSearch.encode(key);
        }
        // The signed profile uses the documented compatibility endpoint. v2 rejected
        // the same server application's SN with 211. Never retry without a signature.
        // Omitting scale selects the ordinary map. Explicit scale=1 on the compatibility
        // endpoint renders oversized high-DPI text and rejects zoom 19.
        String path = signingKey != null && !signingKey.trim().isEmpty() ? "/staticimage" : "/staticimage/v2";
        return PlaceSearch.baiduSignedUrl(path + "?center=" + PlaceSearch.encode(location) + "&coordtype=bd09ll&zoom="
                + zoom + "&width=" + width + "&height=" + height + "&ak=" + PlaceSearch.encode(key),
                signingKey);
    }

    /** Only numeric failure codes may leave the HTTP adapter. */
    public static final class Unavailable extends IOException {
        public final int code;

        Unavailable(int code) {
            super("Static map unavailable");
            this.code = code;
        }
    }

    static byte[] checked(byte[] data) throws Unavailable {
        int n = data.length;
        if (n >= 4 && data[0] == (byte) 0xff && data[1] == (byte) 0xd8
                && data[n - 2] == (byte) 0xff && data[n - 1] == (byte) 0xd9) return data;
        if (n >= 20 && data[0] == (byte) 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G'
                && data[n - 8] == 'I' && data[n - 7] == 'E' && data[n - 6] == 'N' && data[n - 5] == 'D') return data;
        int code = 0;
        if (n <= 8192) {
            try {
                JSONObject error = new JSONObject(new String(data, StandardCharsets.UTF_8));
                code = error.optInt("infocode", error.optInt("status", 0));
            } catch (JSONException invalid) {
                // An HTML error page must never become a texture.
            }
        }
        throw new Unavailable(code);
    }

    /** One cancellable download per block. Exceptions and error bodies must not expose signed URLs. */
    public static final class Download {
        private volatile HttpURLConnection connection;
        private volatile boolean cancelled;

        public void cancel() {
            cancelled = true;
            HttpURLConnection current = connection;
            disconnect(current);
        }

        private static void disconnect(HttpURLConnection current) {
            if (current == null) return;
            try {
                current.disconnect();
            } catch (RuntimeException ignored) {
                // The transport can already have closed the connection on cancellation.
            }
        }

        public byte[] fetch(StaticRoadMap map, String key, String signingKey) throws IOException {
            try {
                HttpURLConnection http = (HttpURLConnection) new URL(map.request(key, signingKey)).openConnection();
                connection = http;
                http.setUseCaches(false);
                http.setInstanceFollowRedirects(false);
                http.setConnectTimeout(2500);
                http.setReadTimeout(3500);
                http.setRequestProperty("Accept", "image/*");
                if (cancelled) throw new IOException();
                int status = http.getResponseCode();
                if (status != HttpURLConnection.HTTP_OK) throw new Unavailable(status);
                if (http.getContentLengthLong() > LIMIT) throw new IOException();
                try (InputStream stream = http.getInputStream()) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buffer = new byte[16384];
                    int count;
                    while ((count = stream.read(buffer)) != -1) {
                        if (cancelled || Thread.currentThread().isInterrupted() || out.size() + count > LIMIT) {
                            throw new IOException();
                        }
                        out.write(buffer, 0, count);
                    }
                    return checked(out.toByteArray());
                }
            } catch (Unavailable sanitized) {
                throw sanitized;
            } catch (IOException | RuntimeException unavailable) {
                throw new IOException("Static map unavailable");
            } finally {
                HttpURLConnection current = connection;
                connection = null;
                disconnect(current);
            }
        }
    }
}
