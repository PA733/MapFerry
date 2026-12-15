package com.ypemc.mapferry.hook;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.provider.Settings;

import java.util.List;
import java.util.concurrent.TimeUnit;

import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.MainlandRegion;

/** Uses the Maps process's ordinary foreground location grant. Lifecycle calls run on the UI thread. */
final class DeviceRegion {
    private static final long MAX_AGE_NANOS = TimeUnit.MINUTES.toNanos(2);
    private static final long RENEW_AGE_NANOS = TimeUnit.SECONDS.toNanos(90);
    private static final long RECHECK_MS = 60_000;
    private static final long NETWORK_GRACE_MS = 5_000;
    private static final long FIX_TIMEOUT_MS = 22_000;
    private static final long GPS_RETRY_MS = 180_000;

    enum GateStatus {
        MAINLAND, OUTSIDE_OR_BOUNDARY, STALE, NO_FIX, INVALID_FIX, PERMISSION_DENIED,
        LOCATION_DISABLED, INACTIVE, UNAVAILABLE
    }
    // The network dispatcher can check a cached sample off the main looper.
    private volatile Activity foreground;
    private volatile Monitor monitor;

    void resume(Activity activity) {
        if (foreground == activity) return;
        if (monitor != null) monitor.close();
        foreground = activity;
        monitor = new Monitor(activity.getApplicationContext());
    }

    void pause(Activity activity) {
        if (foreground != activity) return;
        foreground = null;
        monitor.close();
        monitor = null;
    }

    boolean isMainland(Activity activity) {
        return mainlandCenter(activity) != null;
    }

    GateStatus gateStatus(Activity activity) {
        if (foreground != activity || monitor == null) return GateStatus.INACTIVE;
        return monitor.status(monitor.latest);
    }

    /** Keep the host coordinate system for route matching. Prefetch must not start positioning. */
    Coordinates routeFix(Activity activity, boolean cachedOnly) {
        Snapshot fix = mainlandFix(activity, cachedOnly);
        return fix == null ? null : fix.routeCenter;
    }

    Coordinates mainlandCenter(Activity activity) {
        Snapshot fix = mainlandFix(activity, false);
        return fix == null ? null : fix.center;
    }

    private Snapshot mainlandFix(Activity activity, boolean cachedOnly) {
        Monitor current = monitor;
        if (foreground != activity || current == null) return null;
        Snapshot fix = current.latest;
        GateStatus status = current.status(fix);
        if (!cachedOnly && (status == GateStatus.STALE || status == GateStatus.NO_FIX || status == GateStatus.INVALID_FIX))
            current.recheckOnSubmit();
        return status == GateStatus.MAINLAND ? fix : null;
    }

    // Some Maps environments project Location getters onto the mainland road map.
    // On the verified device distanceTo still compares the stored coordinates.
    // Test the very same sample, independently of GPS accuracy and without logging it.
    static Coordinates routePoint(Location fix, Coordinates read, double accuracy) {
        try {
            Location candidate = new Location(fix.getProvider());
            candidate.setLatitude(read.latitude);
            candidate.setLongitude(read.longitude);
            if (fix.distanceTo(candidate) <= 1) return read;
            Coordinates shifted = Coordinates.gcj02(read.latitude, read.longitude);
            Coordinates geographic = shifted.toWgs84();
            candidate.setLatitude(geographic.latitude);
            candidate.setLongitude(geographic.longitude);
            if (fix.distanceTo(candidate) <= 1
                    && MainlandRegion.containsLocation(geographic.latitude, geographic.longitude, accuracy)) return shifted;
        } catch (RuntimeException | LinkageError unavailable) {
            // A failed route-only check must not invalidate the sample used by search.
        }
        return null;
    }

    private static boolean fresh(long time) {
        long age = SystemClock.elapsedRealtimeNanos() - time;
        return time > 0 && age >= 0 && age <= MAX_AGE_NANOS;
    }

    static final class Snapshot {
        static final Snapshot EMPTY = new Snapshot(0, Double.POSITIVE_INFINITY, null);
        final long timeNanos;
        final double accuracyMeters;
        final Coordinates center, routeCenter;

        Snapshot(long timeNanos, double accuracyMeters, Coordinates center) {
            this(timeNanos, accuracyMeters, center, center);
        }

        Snapshot(long timeNanos, double accuracyMeters, Coordinates center, Coordinates routeCenter) {
            this.timeNanos = timeNanos;
            this.accuracyMeters = accuracyMeters;
            this.center = center;
            this.routeCenter = routeCenter;
        }

        // Malformed samples clear older decisions but cannot supersede a valid copy of the same fix.
        static Snapshot from(Location fix, long time) {
            double accuracy = fix.getAccuracy();
            if (fix.hasAccuracy() && accuracy > 0 && Double.isFinite(accuracy)) {
                try {
                    Coordinates point = Coordinates.wgs84(fix.getLatitude(), fix.getLongitude());
                    boolean inside = MainlandRegion.containsLocation(point.latitude, point.longitude, accuracy);
                    if (!inside) return new Snapshot(time, accuracy, null);
                    return new Snapshot(time, accuracy, point, routePoint(fix, point, accuracy));
                } catch (RuntimeException | LinkageError unavailable) {
                    // An invalid coordinate or unreadable boundary data leaves Google search available.
                }
            }
            return new Snapshot(time, Double.POSITIVE_INFINITY, null);
        }

        long nanosUntilRenewal() {
            if (!Double.isFinite(accuracyMeters)) return 0;
            return RENEW_AGE_NANOS - (SystemClock.elapsedRealtimeNanos() - timeNanos);
        }

        GateStatus status() {
            if (timeNanos == 0) return GateStatus.NO_FIX;
            if (!fresh(timeNanos)) return GateStatus.STALE;
            if (!Double.isFinite(accuracyMeters)) return GateStatus.INVALID_FIX;
            return center == null ? GateStatus.OUTSIDE_OR_BOUNDARY : GateStatus.MAINLAND;
        }
    }

    /** All service requests, boundary calculations and callbacks run on one foreground-session thread. */
    private static final class Monitor {
        private final Context context;
        private final LocationManager locations;
        private final HandlerThread thread = new HandlerThread("MapsBridge-region");
        private final Handler worker;
        private final Receiver passive = new Receiver();
        private final Receiver active = new Receiver();
        private final Runnable refreshTask = this::refresh;
        private final Runnable fixTimeout = this::endRequest;
        private final Runnable gpsFallback = this::startGpsIfNeeded;
        private long nextSubmitCheck; // UI thread only
        private long nextRequest;
        private long nextGps;
        private boolean listening;
        private boolean requesting;
        private volatile boolean closed;
        private volatile Snapshot latest = Snapshot.EMPTY;

        Monitor(Context context) {
            this.context = context;
            locations = context.getSystemService(LocationManager.class);
            thread.start();
            worker = new Handler(thread.getLooper());
            worker.post(refreshTask);
        }

        GateStatus status(Snapshot fix) {
            GateStatus unavailable = accessFailure();
            return unavailable == null ? fix.status() : unavailable;
        }

        private GateStatus accessFailure() {
            if (locations == null) return GateStatus.UNAVAILABLE;
            try {
                if (context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
                        && context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                    return GateStatus.PERMISSION_DENIED;
                boolean enabled = Build.VERSION.SDK_INT >= 28 ? locations.isLocationEnabled()
                        : Settings.Secure.getInt(context.getContentResolver(), Settings.Secure.LOCATION_MODE,
                                Settings.Secure.LOCATION_MODE_OFF) != Settings.Secure.LOCATION_MODE_OFF;
                return enabled ? null : GateStatus.LOCATION_DISABLED;
            } catch (SecurityException denied) {
                return GateStatus.PERMISSION_DENIED;
            } catch (RuntimeException unavailable) {
                return GateStatus.UNAVAILABLE;
            }
        }

        void recheckOnSubmit() {
            long now = SystemClock.elapsedRealtime();
            if (closed || now < nextSubmitCheck) return;
            nextSubmitCheck = now + NETWORK_GRACE_MS;
            worker.post(() -> {
                worker.removeCallbacks(refreshTask);
                refresh();
            });
        }

        // Runs with Maps' context and grant. The module deliberately has no location
        // permission. accessFailure() checks the live host grant before each refresh.
        @SuppressLint("MissingPermission")
        private void refresh() {
            if (closed) return;
            long nextCheckMs = RECHECK_MS;
            try {
                if (accessFailure() == null) {
                    List<String> enabled = locations.getProviders(true);
                    if (!listening && enabled.contains(LocationManager.PASSIVE_PROVIDER)) {
                        try {
                            locations.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 1000L, 0f,
                                    passive, worker.getLooper());
                            listening = true;
                        } catch (IllegalArgumentException | SecurityException unavailable) {
                            // Older platforms restrict passive subscriptions to precise grants.
                        }
                    }
                    for (String provider : enabled) {
                        try {
                            observe(locations.getLastKnownLocation(provider));
                        } catch (SecurityException | IllegalArgumentException unavailable) {
                            // A coarse grant or a provider change can rule out just this provider.
                        }
                    }
                    long untilRenewal = latest.nanosUntilRenewal();
                    if (untilRenewal <= 0) {
                        if (!requesting) requestFix(enabled);
                        // A user-triggered cache check during cooldown must not postpone the next attempt.
                        long untilNextAttempt = nextRequest - SystemClock.elapsedRealtime();
                        if (untilNextAttempt > 0) nextCheckMs = Math.min(RECHECK_MS, untilNextAttempt);
                    } else {
                        nextCheckMs = Math.min(RECHECK_MS, TimeUnit.NANOSECONDS.toMillis(untilRenewal) + 1);
                    }
                } else {
                    clearFix();
                    stopListening();
                }
            } catch (RuntimeException unavailable) {
                // Location services and grants may change while the host is in the foreground.
                clearFix();
                stopListening();
            } finally {
                if (!closed) worker.postDelayed(refreshTask, nextCheckMs);
            }
        }

        private void requestFix(List<String> enabled) {
            long now = SystemClock.elapsedRealtime();
            if (closed || now < nextRequest) return;
            nextRequest = now + RECHECK_MS;
            // One registration per available source. A fused provider can be enabled but silent.
            boolean network = enabled.contains(LocationManager.NETWORK_PROVIDER) && registerActive(LocationManager.NETWORK_PROVIDER);
            boolean fused = enabled.contains("fused") && registerActive("fused");
            requesting = network || fused;
            if (requesting) {
                worker.postDelayed(gpsFallback, NETWORK_GRACE_MS);
            } else {
                startGpsIfNeeded();
            }
            if (requesting) worker.postDelayed(fixTimeout, FIX_TIMEOUT_MS);
        }

        // Lint sees the module manifest here as well. Recheck Maps' grant even for
        // the delayed GPS fallback and allow the framework to reject a revoked grant.
        @SuppressLint("MissingPermission")
        private boolean registerActive(String provider) {
            try {
                if (closed || accessFailure() != null) return false;
                locations.requestLocationUpdates(provider, 1000L, 0f, active, worker.getLooper());
                return true;
            } catch (RuntimeException unavailable) {
                return false;
            }
        }

        private void startGpsIfNeeded() {
            long now = SystemClock.elapsedRealtime();
            if (closed || now < nextGps || latest.nanosUntilRenewal() > 0) return;
            try {
                if (accessFailure() != null || context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                        != PackageManager.PERMISSION_GRANTED || !locations.isProviderEnabled(LocationManager.GPS_PROVIDER)) return;
                if (registerActive(LocationManager.GPS_PROVIDER)) {
                    requesting = true;
                    nextGps = now + GPS_RETRY_MS;
                }
            } catch (RuntimeException unavailable) {
                // Other available sources keep their own short-lived registrations.
            }
        }

        private void observe(Location fix) {
            if (closed || fix == null) return;
            long time = fix.getElapsedRealtimeNanos();
            Snapshot previous = latest;
            long age = SystemClock.elapsedRealtimeNanos() - time;
            if (time <= 0 || age < 0 || time < previous.timeNanos) return;
            if (age > MAX_AGE_NANOS) {
                // Retain the timestamp only, so an expired cache is distinguishable from no fix.
                latest = new Snapshot(time, Double.POSITIVE_INFINITY, null);
                return;
            }
            Snapshot candidate = Snapshot.from(fix, time);
            if (time == previous.timeNanos) {
                // Providers may return the same timestamp. Prefer better accuracy; on an equal
                // quality conflict a boundary/outside determination keeps the native query.
                if (candidate.accuracyMeters > previous.accuracyMeters) return;
                if (candidate.accuracyMeters == previous.accuracyMeters && candidate.center != null) return;
            }
            latest = candidate;
        }

        private void clearFix() {
            latest = Snapshot.EMPTY;
        }

        private void endRequest() {
            worker.removeCallbacks(fixTimeout);
            worker.removeCallbacks(gpsFallback);
            if (requesting) remove(active);
            requesting = false;
        }

        private void stopListening() {
            endRequest();
            if (listening) remove(passive);
            listening = false;
        }

        private void remove(Receiver listener) {
            try {
                locations.removeUpdates(listener);
            } catch (RuntimeException unavailable) {
                // The provider, service or grant can disappear before cleanup.
            }
        }

        void close() {
            closed = true;
            worker.postAtFrontOfQueue(() -> {
                worker.removeCallbacksAndMessages(null);
                stopListening();
                thread.quit();
            });
        }

        private final class Receiver implements LocationListener {
            @Override public void onLocationChanged(Location location) {
                observe(location);
                if (requesting && latest.nanosUntilRenewal() > 0) {
                    nextGps = 0;
                    endRequest();
                }
            }
            @Override public void onProviderDisabled(String provider) {
                if (accessFailure() != null) clearFix();
            }
            @Override public void onProviderEnabled(String provider) { }
            @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
        }
    }
}
