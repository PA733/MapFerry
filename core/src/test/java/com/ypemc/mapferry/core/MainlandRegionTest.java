package com.ypemc.mapferry.core;

/** Offline regression cases for the packaged boundary and the reported accuracy footprint. */
public final class MainlandRegionTest {
    public static void main(String[] args) {
        check("Beijing", true, 39.91, 116.39, 20);
        check("Shanghai", true, 31.23, 121.47, 20);
        check("Wuhan", true, 30.59, 114.31, 20);
        check("Guangzhou", true, 23.13, 113.26, 20);
        // Public bridge points on Pearl River channels omitted by the national land outline.
        check("Shawan Bridge", true, 22.90477, 113.39273, 88);
        check("Huangpu Bridge", true, 23.068611, 113.480833, 88);
        check("Shawan Bridge, accuracy beyond supported channel", false, 22.90477, 113.39273, 2_000);
        check("Huangpu Bridge, accuracy straddles administrative outline", false, 23.068611, 113.480833, 1_000);
        check("open Pearl River estuary", false, 22.44, 113.76, 20);
        check("Longgang, Shenzhen", true, 22.72, 114.24, 20);
        check("Shenzhen civic center, precise", true, 22.543096, 114.057865, 20);
        check("Shenzhen civic center, uncertain", false, 22.543096, 114.057865, 2_000);
        check("Qiongzhong, Hainan", true, 19.04, 109.84, 20);
        check("Haikou inland fix", true, 19.99, 110.35, 30);
        check("same fix reaches coast", false, 19.99, 110.35, 30_000);

        check("Hong Kong Central", false, 22.28, 114.16, 10);
        check("Macau peninsula", false, 22.20, 113.54, 10);
        check("Taipei", false, 25.03, 121.56, 10);
        check("Kinmen island", false, 24.44, 118.33, 10);
        check("Hanoi", false, 21.03, 105.85, 10);
        check("Ulaanbaatar", false, 47.92, 106.92, 10);
        check("Qiongzhou Strait", false, 20.16, 110.28, 10);
        check("Shenzhen River checkpoint", false, 22.522, 114.067, 5);
        check("Gongbei near Macau boundary", false, 22.2174, 113.5483, 5);

        check("missing accuracy", false, 39.9, 116.4, Double.NaN);
        check("zero accuracy", false, 39.9, 116.4, 0);
        check("negative accuracy", false, 39.9, 116.4, -1);
        check("infinite uncertainty", false, 39.9, 116.4, Double.POSITIVE_INFINITY);
        check("invalid latitude", false, Double.NaN, 116.4, 20);
        check("invalid longitude", false, 39.9, 181, 20);
    }

    private static void check(String location, boolean expected, double lat, double lon, double accuracy) {
        if (MainlandRegion.containsLocation(lat, lon, accuracy) != expected) {
            throw new AssertionError(location + ": expected mainland=" + expected);
        }
    }
}
