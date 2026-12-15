package com.ypemc.mapferry.core;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Synthetic connections exercise the real catalog, transport and decoder without network access. */
public final class VectorNetworkFixture {
    private static final String METADATA = """
            {"tiles":["https://tiles.openfreemap.org/planet/public/{z}/{x}/{y}.pbf"],"maxzoom":14}
            """;
    private final Map<String, Integer> calls = new HashMap<>();
    private String first;
    private long now;
    public final OpenFreeMap source = new OpenFreeMap(Connection::new, () -> now * 1_000_000);
    public String retryAfter, responseDate;
    public void advance(long millis) { now += millis; }
    public int catalogStatus = 200, catalogs;
    public int timeouts;
    public int status = 200;
    public int requests;
    public boolean corrupt;

    public int unique() { return calls.size(); }

    public static java.util.List<Place> markers() {
        return java.util.List.of(new Place(Provider.AMAP, "fixture-1", "测试馆", "甲入口",
                        Coordinates.gcj02(39.908051, 116.395203)),
                new Place(Provider.AMAP, "fixture-2", "测试馆", "乙入口",
                        Coordinates.gcj02(39.908051, 116.398900)));
    }

    private final class Connection extends HttpURLConnection {
        private final boolean catalog;

        Connection(URL url) {
            super(url);
            if (!"tiles.openfreemap.org".equals(url.getHost())) throw new AssertionError();
            catalog = "/planet".equals(url.getPath());
        }

        @Override public int getResponseCode() throws SocketTimeoutException {
            if (catalog) {
                catalogs++;
                return catalogStatus;
            }
            requests++;
            if (first == null) first = url.getPath();
            int count = calls.merge(url.getPath(), 1, Integer::sum);
            if (count <= timeouts && first.equals(url.getPath())) throw new SocketTimeoutException();
            return status;
        }

        @Override public long getContentLengthLong() { return -1; }
        @Override public String getHeaderField(String name) {
            if ("Date".equalsIgnoreCase(name)) return responseDate;
            return "Retry-After".equalsIgnoreCase(name) ? retryAfter : null;
        }
        @Override public InputStream getInputStream() {
            if (catalog) return new ByteArrayInputStream(METADATA.getBytes(StandardCharsets.UTF_8));
            return new ByteArrayInputStream(corrupt ? new byte[]{26, -1} : VectorFixture.data());
        }
        @Override public boolean usingProxy() { return false; }
        @Override public void connect() {}
        @Override public void disconnect() {}
    }
}
