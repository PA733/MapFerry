package com.ypemc.mapferry.core;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.zip.GZIPInputStream;

/** OpenFreeMap publishes a new dated path in TileJSON when it updates its planet. */
public final class OpenFreeMap {
    static final String AGENT = "MapFerry/0.18 (com.ypemc.mapferry; personal Android client)";
    private static final String PLANET = "https://tiles.openfreemap.org/planet";
    private static final int DEFAULT_PAUSE_MS = 60_000;
    interface Connections {
        HttpURLConnection open(URL url) throws IOException;
    }
    private final Connections connections;
    private final LongSupplier nanos;
    private String prefix;
    private long fetchedAt;
    private volatile long retryAt;

    public OpenFreeMap() {
        this(url -> (HttpURLConnection) url.openConnection());
    }

    OpenFreeMap(Connections connections) {
        this(connections, System::nanoTime);
    }

    OpenFreeMap(Connections connections, LongSupplier nanos) {
        this.connections = connections;
        this.nanos = nanos;
        retryAt = nanos.getAsLong();
    }

    /** Only transient transfer failures merit a second try, never a bad tile or a rate limit. */
    public static final class InterruptedTransfer extends IOException {
        private InterruptedTransfer() { super("Interrupted vector transfer"); }
    }

    static String prefix(String metadata) throws IOException {
        try {
            JSONObject tileJson = new JSONObject(metadata);
            String path = tileJson.getJSONArray("tiles").getString(0);
            String suffix = "/{z}/{x}/{y}.pbf";
            // Treat even the provider's catalog as untrusted. It cannot redirect map
            // requests to another host, scheme or query string.
            if (tileJson.getInt("maxzoom") < OsmVectorTile.MAX_ZOOM || !path.startsWith(PLANET + "/")
                    || !path.endsWith(suffix)) throw new IOException("Unknown vector source");
            String base = path.substring(0, path.length() - suffix.length());
            if (!base.equals(PLANET) && !base.substring(PLANET.length() + 1).matches("[A-Za-z0-9_-]{1,96}")) {
                throw new IOException("Unknown vector edition");
            }
            return base;
        } catch (JSONException | IndexOutOfBoundsException malformed) {
            throw new IOException("Invalid vector catalog");
        }
    }

    private synchronized String edition(Download download) throws IOException {
        if (retryDelayMillis() > 0) throw new IOException("Vector service paused");
        if (prefix == null || nanos.getAsLong() - fetchedAt > TimeUnit.HOURS.toNanos(6)) {
            try {
                byte[] json = download.get(PLANET, 128 * 1024);
                prefix = prefix(new String(json, StandardCharsets.UTF_8));
                fetchedAt = nanos.getAsLong();
            } catch (IOException unavailable) {
                if (!download.cancelled && retryDelayMillis() == 0) pause(10_000);
                // The catalog is shared. Do not start a retry for each waiting source cell.
                throw new IOException("Vector catalog unavailable");
            }
        }
        return prefix;
    }

    /** A delay, never an absolute wall clock, crosses the service boundary. Round up. */
    public int retryDelayMillis() {
        long remaining = retryAt - nanos.getAsLong();
        return remaining <= 0 ? 0 : (int) (1 + TimeUnit.NANOSECONDS.toMillis(remaining - 1));
    }

    private synchronized void pause(int millis) {
        long next = nanos.getAsLong() + TimeUnit.MILLISECONDS.toNanos(millis);
        if (next - retryAt > 0) retryAt = next;
    }

    private static int retryAfter(HttpURLConnection http) {
        try {
            String value = http.getHeaderField("Retry-After");
            if (value != null) {
                value = value.trim();
                if (value.matches("[0-9]+")) {
                    long seconds = Long.parseLong(value);
                    return (int) Math.min(Integer.MAX_VALUE, TimeUnit.SECONDS.toMillis(Math.max(1, seconds)));
                }
                long date = http.getHeaderFieldDate("Retry-After", 0);
                if (date > 0) {
                    // Use the server's own clock when available. Neither wall clock
                    // participates in expiry once this delay has been computed.
                    long delay = date - http.getHeaderFieldDate("Date", System.currentTimeMillis());
                    return (int) Math.min(Integer.MAX_VALUE, Math.max(1000, delay));
                }
            }
        } catch (RuntimeException invalid) {
            // A malformed header must not remove the normal backoff.
        }
        return DEFAULT_PAUSE_MS;
    }

    public final class Download {
        private final BooleanSupplier authorized;
        private volatile HttpURLConnection connection;
        private volatile boolean cancelled;

        public Download(BooleanSupplier authorized) {
            this.authorized = authorized;
        }

        public void cancel() {
            cancelled = true;
            HttpURLConnection current = connection;
            if (current != null) disconnect(current);
        }

        public OsmVectorTile load(RoadTile source) throws IOException {
            if (!OsmVectorTile.allowed(source)) throw new IOException("Unsupported vector cell");
            String base = edition(this);
            String path = base + "/" + source.zoom() + "/" + source.x() + "/" + source.y() + ".pbf";
            byte[] data = get(path, OsmVectorTile.MAX_BYTES);
            if (cancelled) throw new IOException("Cancelled");
            return OsmVectorTile.decode(source, data);
        }

        private byte[] get(String path, int limit) throws IOException {
            HttpURLConnection http = connections.open(new URL(path));
            connection = http;
            try {
                http.setInstanceFollowRedirects(false);
                http.setConnectTimeout(3000);
                http.setReadTimeout(4500);
                http.setRequestProperty("User-Agent", AGENT);
                http.setRequestProperty("Accept-Encoding", "gzip");
                if (cancelled || retryDelayMillis() > 0 || !authorized.getAsBoolean()) throw new IOException();
                int status = http.getResponseCode();
                if (status == 429 || status == 503) pause(retryAfter(http));
                if (status == 403) pause(DEFAULT_PAUSE_MS);
                if (status == 408 || status == 500 || status == 502 || status == 504) throw new InterruptedTransfer();
                if (status != 200 || http.getContentLengthLong() > limit) throw new IOException();
                try (InputStream body = http.getInputStream()) {
                    byte[] data = readBounded(body, limit);
                    if (data.length >= 2 && data[0] == 31 && data[1] == (byte) 139) {
                        try (InputStream gzip = new GZIPInputStream(new ByteArrayInputStream(data))) {
                            return readBounded(gzip, limit);
                        }
                    }
                    return data;
                }
            } catch (InterruptedTransfer | EOFException | SocketException | SocketTimeoutException | UnknownHostException interrupted) {
                if (!cancelled && retryDelayMillis() == 0) throw new InterruptedTransfer();
                throw new IOException("Vector map unavailable");
            } catch (IOException | RuntimeException unavailable) {
                throw new IOException("Vector map unavailable");
            } finally {
                connection = null;
                disconnect(http);
            }
        }

        private byte[] readBounded(InputStream input, int limit) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            for (int n; (n = input.read(buffer)) != -1;) {
                if (cancelled || Thread.currentThread().isInterrupted() || n > limit - out.size()) {
                    throw new IOException();
                }
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }

        private void disconnect(HttpURLConnection http) {
            try { http.disconnect(); }
            catch (RuntimeException closed) { /* cancellation can race a completed transfer */ }
        }
    }
}
