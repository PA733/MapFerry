package android.util;

public final class Log {
    public static boolean isLoggable(String tag, int level) {
        return "MapsBridgeNavTrial".equals(tag) && Boolean.getBoolean("mapsbridge.rerouteTrial");
    }
    public static int d(String tag, String message) { return 0; }
}
