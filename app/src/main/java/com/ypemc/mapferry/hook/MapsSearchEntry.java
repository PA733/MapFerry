package com.ypemc.mapferry.hook;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import com.ypemc.mapferry.ipc.PlaceAliasStore;
import com.ypemc.mapferry.ipc.SearchClient;
import com.ypemc.mapferry.ipc.SourceAccess;
import com.ypemc.mapferry.core.Coordinates;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoutePlan;
import com.ypemc.mapferry.core.RoutePlanner;
import io.github.libxposed.api.XposedModule;

/** Keeps the host editor and results surface intact. Adapt only the verified Maps build. */
public final class MapsSearchEntry extends XposedModule implements NativeQueryExecution.Delegate, NativeSuggestions.Delegate {
    private static final String MAPS = "com.google.android.apps.maps";
    private static final String MAPS_ACTIVITY = "com.google.android.maps.MapsActivity";
    private static final long VERSION_CODE = 1068916962L;
    private static final long ARCHIVE_VERSION_CODE = 1068905304L;
    private static final long MAPS_26_51 = 1068941386L;
    private static final String REFERENCE_APK =
            "76703314:da1b2f58a3b9ba9202b59e557cb43310d2e83a75fb4e188ffebe4c82d94fd779";
    private static final String TAG = "MapsBridgeQuery";

    private final DeviceRegion region = new DeviceRegion();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Activity foreground;
    private volatile Activity resumedActivity;
    private boolean discoveryStarted;
    private boolean referencePending;
    private final AtomicReference<JSONObject> verifiedProfile = new AtomicReference<>();
    private int editorId;
    private NativeQueryExecution execution;
    private NativePlaceResponse responses;
    // Only the reference and reviewed full profiles carry route and map-place bindings.
    private HostSymbols mapAndRouteSymbols;
    private NativeDetailTransport detailTransport;
    private NativeResultPins pins;
    private HostSymbols searchSymbols;
    private NativeSuggestions suggestions;
    private HostHooks suggestionHooks, routeHooks;
    private NativeRouteTransport routes;
    private NativeBasemap basemap;
    private MapPlaceCamera mapPlaceCamera;
    private boolean creditedOsmMap;
    private BasemapTrip dashboard;
    private WeakReference<Activity> modeOwner = new WeakReference<>(null);
    private Runnable checkMapMode;
    private volatile boolean routeAccess;
    private Provider routeSource;
    private volatile Set<RoutePlan.Mode> navigationAccess = Collections.emptySet();
    private Set<RoutePlan.Mode> requestedNavigation = Collections.emptySet();
    private volatile boolean suggestEnabled;
    private volatile boolean searchEnabled;
    private int preferenceGeneration;
    private final ExecutorService preferences = Executors.newSingleThreadExecutor();
    private final ContentObserver preferenceObserver = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) {
            observeTrip(resumedActivity);
            if (resumedActivity != null) refreshPreferences(resumedActivity);
            else {
                if (basemap != null) basemap.suspend();
                disableSuggestions();
                if (observedContext != null) readPreferences(observedContext, ++preferenceGeneration, false);
            }
        }
    };
    private Context observedContext;

    @Override public void onModuleLoaded(ModuleLoadedParam process) {
        if (!MAPS.equals(process.getProcessName())) detach();
    }

    @Override public void onPackageReady(PackageReadyParam pkg) {
        if (!pkg.isFirstPackage() || !MAPS.equals(pkg.getPackageName())) return;
        // PackageReady runs while Android is binding the process. The next main
        // loop iteration sees the Application and precedes queued activity launches.
        // Post once, never poll or reorder subsequent activity callbacks.
        ApplicationInfo info = pkg.getApplicationInfo();
        ClassLoader loader = pkg.getClassLoader();
        main.postAtFrontOfQueue(() -> attachApplication(info, loader));
    }

    private void attachApplication(ApplicationInfo info, ClassLoader loader) {
        if (discoveryStarted) return;
        try {
            // Only access an application-owned field after verifying the installed code APK.
            boolean reference = ApkInstallIdentity.matches(new String[]{info.sourceDir},
                    Collections.singletonList(REFERENCE_APK), Build.VERSION.SDK_INT >= 28);
            JSONObject profile = null;
            MapsApplication publication = reference ? MapsApplication.MAPS_26_49 : null;
            if (!reference) {
                String modulePath = getModuleApplicationInfo().sourceDir;
                profile = HostDiscovery.fastVerified(info, MAPS_26_51, modulePath);
                if (profile != null) {
                    publication = MapsApplication.MAPS_26_51;
                } else {
                    profile = HostDiscovery.fastVerified(info, ARCHIVE_VERSION_CODE, modulePath);
                    if (profile != null) publication = MapsApplication.MAPS_26_48;
                }
            }
            Application app = MapsApplication.current(loader, publication);
            if (app == null || !MAPS.equals(app.getPackageName())
                    || !info.sourceDir.equals(app.getApplicationInfo().sourceDir)) return;
            app.registerActivityLifecycleCallbacks(new MapsLifecycle());
            prepareHost(app, reference, profile);
        } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError unavailable) {
            Log.w(TAG, "Maps application unavailable");
        }
    }

    private final class MapsLifecycle implements Application.ActivityLifecycleCallbacks {
        @Override public void onActivityPreResumed(Activity activity) {
            if (!MAPS_ACTIVITY.equals(activity.getClass().getName())) return;
            if (basemap != null) basemap.resume();
            JSONObject profile = verifiedProfile.getAndSet(null);
            if (referencePending || profile != null) {
                referencePending = false;
                installHost(activity, profile);
            }
            resumedActivity = activity;
        }

        @Override public void onActivityCreated(Activity activity, Bundle state) {
            if (Build.VERSION.SDK_INT < 29 && MAPS_ACTIVITY.equals(activity.getClass().getName())) {
                onActivityPreResumed(activity);
                resumedActivity = null;
            }
        }

        @Override public void onActivityResumed(Activity activity) {
            if (Build.VERSION.SDK_INT < 29) onActivityPreResumed(activity);
            if (resumedActivity == activity) resumed(activity);
        }

        @Override public void onActivityPaused(Activity activity) {
            if (resumedActivity == activity) {
                if (checkMapMode != null) main.removeCallbacks(checkMapMode);
                checkMapMode = null;
                observeTrip(activity);
                resumedActivity = null;
                if (routes != null) routes.clearPreviews();
            }
            if (foreground == activity) {
                foreground = null;
                pausePreferences();
                if (execution != null) execution.clear();
                if (detailTransport != null) detailTransport.clear();
                if (pins != null) pins.pause(activity);
                region.pause(activity);
            }
        }

        @Override public void onActivityStarted(Activity activity) {}
        @Override public void onActivityStopped(Activity activity) {
            // Maps also pauses when the map view is recreated. In that case requests
            // from its replacement have already begun and must share the same source.
            if (basemap != null && MAPS_ACTIVITY.equals(activity.getClass().getName())
                    && resumedActivity == null && !activity.isChangingConfigurations()) {
                basemap.suspend();
            }
        }
        @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
        @Override public void onActivityDestroyed(Activity activity) {}
    }

    private void prepareHost(Context host, boolean reference, JSONObject fastProfile) {
        if (discoveryStarted) return;
        discoveryStarted = true;
        try {
            PackageInfo info = host.getPackageManager().getPackageInfo(MAPS, 0);
            long code = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
            if (code == VERSION_CODE) {
                // Every adapter requires the reviewed code APK, including the search transport.
                if (!reference) return;
                referencePending = true;
                mapAndRouteSymbols = new HostSymbols(host.getClassLoader());
                if (Build.VERSION.SDK_INT >= 29) prepareBasemap(host, GeoXpTiles.Revision.MAPS_26_49);
                readPreferences(host, preferenceGeneration, true);
                return;
            }
            String modulePath = getModuleApplicationInfo().sourceDir;
            JSONObject installed = fastProfile != null && fastProfile.optLong("versionCode") == code
                    ? fastProfile : null;
            if (installed != null) {
                if (code == ARCHIVE_VERSION_CODE && Build.VERSION.SDK_INT >= 29) {
                    prepareBasemap(host, GeoXpTiles.Revision.MAPS_26_48);
                } else if (code == MAPS_26_51) {
                    if (installed.has("routes")) {
                        mapAndRouteSymbols = new HostSymbols(host.getClassLoader(), installed);
                    }
                    if (Build.VERSION.SDK_INT >= 29) prepareBasemap(host, GeoXpTiles.Revision.MAPS_26_51);
                    if (mapAndRouteSymbols != null) readPreferences(host, preferenceGeneration, true);
                }
                if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "maps-installed-profile-ready");
                verifiedProfile.set(installed);
                return;
            }
            preferences.execute(() -> {
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                    JSONObject profile = HostDiscovery.resolve(host, info, code, modulePath);
                    if (profile != null) {
                        // The main looper may already be starting Maps. Let the pre-resume callback
                        // claim this result immediately even if the posted callback is still queued.
                        verifiedProfile.set(profile);
                        main.post(() -> {
                            Activity activity = resumedActivity;
                            if (activity != null && verifiedProfile.compareAndSet(profile, null)) {
                                installHost(activity, profile);
                                resumed(activity);
                            }
                        });
                    }
                } catch (OutOfMemoryError insufficientHeap) {
                    Log.w(TAG, "Maps update discovery exceeded the available heap");
                } catch (IOException | JSONException | RuntimeException | LinkageError unavailable) {
                    Log.w(TAG, "Maps update discovery unavailable: " + unavailable.getClass().getSimpleName());
                }
            });
        } catch (PackageManager.NameNotFoundException | JSONException | RuntimeException | LinkageError unavailable) {
            Log.w(TAG, "Maps build information unavailable");
        }
    }

    private void prepareBasemap(Context app, GeoXpTiles.Revision revision) {
        try {
            // GeoXP initializes its sole factory before the first Activity is resumed.
            if (!SourceAccess.hasBasemapService(app)) return;
            basemap = new NativeBasemap(this, app, revision, mapAndRouteSymbols, () -> {
                Activity owner = resumedActivity;
                return owner != null && pins != null && pins.usesRoadCoordinates(owner);
            }, owner -> {
                if (pins != null) pins.rememberMapType(owner);
            }, () -> {
                main.post(this::checkGuidanceMap);
                // The guider may publish its first progress model after the camera
                // has already submitted its initial tiles.
                main.postDelayed(this::checkGuidanceMap, 300);
            }, () -> main.post(this::showMapCredit), () -> detailTransport != null && mapPlaceCamera != null,
                    () -> {
                        Activity owner = resumedActivity;
                        return owner == null || pins == null || mapPlaceCamera == null ? null
                                : mapPlaceCamera.read(owner, pins.layerController(owner));
                    });
            basemap.install();
            if (mapAndRouteSymbols == null) return;
            try {
                mapPlaceCamera = new MapPlaceCamera(mapAndRouteSymbols);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                Log.w(TAG, "Map place projection unavailable");
            }
            dashboard = new BasemapTrip(mapAndRouteSymbols, () -> main.post(() -> {
                Activity activity = resumedActivity;
                if (activity != null && !activity.isDestroyed() && !activity.isFinishing()) {
                    readPreferences(app, preferenceGeneration, true);
                }
            }));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            Log.w(TAG, "Road map integration unavailable");
        }
    }

    // The Paint copyright field is not visible on every Maps surface. Show the
    // attribution on first delivery without intercepting any drawing or UI method.
    private void showMapCredit() {
        if (creditedOsmMap || resumedActivity == null || basemap == null || !basemap.enabled()) return;
        creditedOsmMap = OsmCredit.show(resumedActivity);
    }

    private void observeTrip(Activity owner) {
        if (dashboard != null) dashboard.observe(owner, routes == null ? null : routes::isIssuedNavigation);
    }

    private void checkGuidanceMap() {
        Activity activity = resumedActivity;
        if (activity == null || pins == null || dashboard == null || !basemap.enabled()) return;
        observeTrip(activity);
        dashboard.showRaster(activity, pins);
    }

    private void installRoutes(Context context, Set<RoutePlan.Mode> requested) {
        HostHooks hooks = new HostHooks(this);
        try {
            HostSymbols routeSymbols = mapAndRouteSymbols;
            NativeRouteTransport.Delegate routeDelegate = new NativeRouteTransport.Delegate() {
                @Override public boolean enabled() { return routeAccess && resumedActivity != null; }

                @Override public void showRouteIssues(String message) {
                    Activity activity = resumedActivity;
                    if (activity != null) Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
                }

                @Override public Set<RoutePlan.Mode> navigationModes() {
                    return routeAccess ? navigationAccess : Collections.emptySet();
                }

                @Override public Runnable localAliasName(long high, long low, Consumer<String> reply) {
                    return SearchClient.resolveAlias(context, high, low, new SearchClient.AliasListener() {
                        @Override public void onResolved(PlaceAliasStore.PlaceRef place) {
                            reply.accept(place == null ? null : place.displayName);
                        }
                        @Override public void onUnavailable() { reply.accept(null); }
                    });
                }

                @Override public Coordinates cachedMainlandFix() {
                    Activity owner = resumedActivity;
                    return owner == null ? null : region.routeFix(owner, true);
                }

                @Override public Coordinates currentMainlandFix() {
                    Activity owner = resumedActivity;
                    return owner == null ? null : region.routeFix(owner, false);
                }

                @Override public boolean usesRoadCoordinates() {
                    Activity owner = resumedActivity;
                    return owner != null && pins != null && pins.usesRoadCoordinates(owner);
                }

                @Override public Runnable plan(List<RoutePlan.Mode> modes, Coordinates origin, Coordinates destination,
                                               SearchClient.RouteListener listener) {
                    return plan(modes, origin, destination, Collections.emptySet(), listener);
                }

                @Override public Runnable plan(List<RoutePlan.Mode> modes, Coordinates origin, Coordinates destination,
                                               Set<RoutePlan.Mode> guided, SearchClient.RouteListener listener) {
                    if (!enabled() || !navigationModes().containsAll(guided)) {
                        listener.onUnavailable();
                        return () -> {};
                    }
                    return SearchClient.planRoutes(context, modes, origin, destination, guided, listener);
                }

                @Override public Runnable reroute(Provider provider, RoutePlan.Mode mode, Coordinates origin, Coordinates destination,
                                                  SearchClient.RouteListener listener) {
                    if (!navigationModes().contains(mode)) {
                        listener.onUnavailable();
                        return () -> {};
                    }
                    return SearchClient.reroute(context, provider, mode, origin, destination, listener);
                }
            };
            RouteWaypointNames waypoints = new RouteWaypointNames(routeSymbols, context.getResources());
            NativeRouteTransport transport = NativeRouteTransport.install(hooks, routeSymbols, routeDelegate, waypoints);
            if (!requested.isEmpty()) {
                transport.onFirstPlan(() -> enableNavigation(routeSymbols, transport, requested));
            }
            routes = transport;
            routeHooks = hooks;
            requestedNavigation = requested;
            routeAccess = true;
            hooks.activate();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            hooks.discard();
            Log.w(TAG, "Maps route integration unavailable: " + incompatible.getClass().getSimpleName());
        }
    }

    // No session or reroute callbacks are needed until an authorized mainland plan
    // has passed the endpoint, options, location and cancellation checks.
    private void enableNavigation(HostSymbols routeSymbols, NativeRouteTransport transport,
                                  Set<RoutePlan.Mode> requested) {
        if (transport != routes || !routeAccess) return;
        EnumSet<RoutePlan.Mode> available = EnumSet.noneOf(RoutePlan.Mode.class);
        if (requested.contains(RoutePlan.Mode.DRIVING) || requested.contains(RoutePlan.Mode.WALKING)) {
            try {
                RerouteOwner owner = new RerouteOwner(routeSymbols, transport::isIssuedNavigation,
                        (origin, goal) -> RoutePlanner.isMainlandEndpoint(origin) && RoutePlanner.isMainlandEndpoint(goal));
                transport.enableRerouting(owner);
                available.add(RoutePlan.Mode.DRIVING);
                available.add(RoutePlan.Mode.WALKING);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                Log.w(TAG, "Road navigation unavailable");
            }
        }
        if (requested.contains(RoutePlan.Mode.TRANSIT)) {
            try {
                transport.enableRerouting(new TransitRerouteOwner(routeSymbols, transport::isIssuedNavigation));
                available.add(RoutePlan.Mode.TRANSIT);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                Log.w(TAG, "Transit navigation unavailable");
            }
        }
        available.retainAll(requested);
        navigationAccess = Collections.unmodifiableSet(available);
        if (!available.isEmpty() && detailTransport != null) {
            try {
                detailTransport.onArrival(new ArrivalDetails(routeSymbols, transport::isIssuedNavigation,
                        transport::activeDestinationTitle)::attach);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                Log.w(TAG, "Arrival detail context unavailable");
            }
        }
    }

    private void disableRoutes() {
        routeAccess = false;
        routeSource = null;
        navigationAccess = Collections.emptySet();
        if (detailTransport != null) detailTransport.onArrival(null);
        if (routes != null) routes.clear();
        if (routeHooks != null) routeHooks.discard();
        routes = null;
        routeHooks = null;
    }

    private void readPreferences(Context context, int generation, boolean foregroundOrStartup) {
        preferences.execute(() -> {
            SourceAccess.Selection selection = SourceAccess.selection(context);
            Provider provider = mapAndRouteSymbols != null ? selection.routes() : null;
            Set<RoutePlan.Mode> navigation = provider == null ? Collections.emptySet() : selection.navigation();
            main.post(() -> {
                if (preferenceGeneration != generation) return;
                if (foregroundOrStartup && basemap != null) {
                    observeTrip(resumedActivity);
                    basemap.configure(selection.map(), resumedActivity, dashboard, navigation);
                    if (dashboard != null && pins != null && resumedActivity != null && basemap.enabled()) {
                        dashboard.showRaster(resumedActivity, pins);
                    }
                }
                // Unrelated map or place updates must not retire an active trip's
                // transport, issued IDs or reroute ownership.
                if (provider != routeSource || !requestedNavigation.equals(navigation)) disableRoutes();
                if (!foregroundOrStartup) return;
                if (provider != null && routes == null) {
                    installRoutes(context, navigation);
                    if (routes != null) routeSource = provider;
                }
                if (foreground == null || execution == null) return;
                searchEnabled = selection.search();
                boolean allowed = selection.suggestions();
                if (!allowed) disableSuggestions();
                else if (suggestions == null) installSuggestions(foreground);
                suggestEnabled = allowed && suggestions != null;
            });
        });
    }

    private void installHost(Activity activity, JSONObject profile) {
        HostHooks hooks = new HostHooks(this);
        try {
            ClassLoader loader = activity.getClassLoader();
            HostSymbols symbols = profile == null ? new HostSymbols(loader) : new HostSymbols(loader, profile);
            responses = new NativePlaceResponse(symbols);
            if (!symbols.isReferenceBuild()) HostProjectionCheck.verify(symbols, responses);
            NativeQueryExecution query = NativeQueryExecution.install(hooks, symbols, this);
            hooks.optional("Provider map markers", group ->
                    pins = NativeResultPins.install(group, symbols));
            if (pins != null && basemap != null) pins.onMapMode(this::mapModeChanged);
            searchSymbols = symbols;
            execution = query;
            hooks.activate();
            installDetails(activity, symbols);
        } catch (JSONException | ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            hooks.discard();
            Log.w(TAG, "Maps search integration unavailable: " + incompatible.getClass().getSimpleName());
        }
    }

    private void mapModeChanged(Activity owner) {
        if (owner != resumedActivity) return;
        // A freshly attached view reports the default layer before restoring its
        // actual map type. Treat the first settled value as a baseline, never as
        // another user change that might recursively recreate the new Activity.
        if (checkMapMode != null) main.removeCallbacks(checkMapMode);
        checkMapMode = () -> {
            checkMapMode = null;
            if (owner != resumedActivity || owner.isDestroyed() || owner.isFinishing()) return;
            boolean changedHere = modeOwner.get() == owner;
            modeOwner = new WeakReference<>(owner);
            observeTrip(owner);
            basemap.mapMode(owner, pins.usesRoadCoordinates(owner), changedHere, dashboard);
        };
        main.postDelayed(checkMapMode, 750);
    }

    private void installDetails(Activity activity, HostSymbols symbols) {
        HostHooks hooks = new HostHooks(this);
        try {
            NativeDetailTransport adapter = NativeDetailTransport.install(hooks, symbols, activity, responses,
                    () -> foreground != null && region.gateStatus(foreground) == DeviceRegion.GateStatus.MAINLAND);
            if (pins != null) adapter.onRow(pins::rememberRow);
            hooks.activate();
            detailTransport = adapter;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            hooks.discard();
            Log.w(TAG, "Place details unavailable: " + unavailable.getClass().getSimpleName());
        }
    }

    private void resumed(Activity activity) {
        if (execution == null && mapAndRouteSymbols == null) return;
        foreground = activity;
        if (pins != null) pins.resume(activity);
        region.resume(activity);
        Context context = activity.getApplicationContext();
        if (observedContext == null) {
            try {
                context.getContentResolver().registerContentObserver(SourceAccess.CURRENT, false, preferenceObserver);
                observedContext = context;
            } catch (SecurityException unavailable) {
                // Settings may become visible after the user configures the first source.
            }
        }
        refreshPreferences(activity);
    }

    private void refreshPreferences(Activity activity) {
        suggestEnabled = false;
        if (suggestions != null) suggestions.clear();
        readPreferences(activity.getApplicationContext(), ++preferenceGeneration, true);
    }

    private void installSuggestions(Activity activity) {
        editorId = activity.getResources().getIdentifier("search_omnibox_edit_text", "id", MAPS);
        if (editorId == 0) return;
        HostHooks group = new HostHooks(this);
        try {
            if (!searchSymbols.isReferenceBuild()) HostProjectionCheck.verifySuggestions(searchSymbols);
            suggestions = NativeSuggestions.install(group, searchSymbols, this);
            suggestionHooks = group;
            group.activate();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            group.discard();
            Log.w(TAG, "Provider suggestions unavailable: " + incompatible.getClass().getSimpleName());
        }
    }

    private void disableSuggestions() {
        suggestEnabled = false;
        if (suggestions != null) suggestions.clear();
        if (suggestionHooks != null) suggestionHooks.discard();
        suggestions = null;
        suggestionHooks = null;
    }

    private void pausePreferences() {
        suggestEnabled = false;
        if (suggestions != null) suggestions.clear();
        // A live trip may continue in the background. Keep observing revocation.
        if (mapAndRouteSymbols != null && observedContext != null) return;
        ++preferenceGeneration;
        disableRoutes();
        if (observedContext != null) {
            observedContext.getContentResolver().unregisterContentObserver(preferenceObserver);
            observedContext = null;
        }
    }

    @Override public boolean suggestionsEnabled() {
        return foreground != null && suggestEnabled && (pins == null || !pins.awaitingMapMode(foreground));
    }

    @Override public boolean supportsPlaceDetails() {
        return detailTransport != null;
    }

    @Override public void rememberCoordinate(Object point) {
        if (pins != null) pins.rememberSuggestionPoint(point);
    }

    @Override public TextView currentEditor() {
        Activity activity = foreground;
        if (Looper.myLooper() != Looper.getMainLooper() || activity == null || editorId == 0) return null;
        View editor = activity.findViewById(editorId);
        return editor instanceof TextView ? (TextView) editor : null;
    }

    private boolean isActiveEditor(TextView editor) {
        Activity activity = foreground;
        return activity != null && Looper.myLooper() == Looper.getMainLooper() && editor != null
                && editor == currentEditor() && editor.isShown()
                && editor.getRootView() == activity.getWindow().getDecorView();
    }

    @Override public Coordinates mainlandCenter(TextView editor) {
        return isActiveEditor(editor) ? region.mainlandCenter(foreground) : null;
    }

    private static boolean mayReceiveFix(DeviceRegion.GateStatus state) {
        return state == DeviceRegion.GateStatus.STALE || state == DeviceRegion.GateStatus.NO_FIX
                || state == DeviceRegion.GateStatus.MAINLAND;
    }

    @Override public boolean start(Activity owner, String query, long fixDeadline, NativeQueryExecution.Completion completion) {
        if (!searchEnabled || owner == null || foreground != owner || Looper.myLooper() != Looper.getMainLooper()) return false;
        DeviceRegion.GateStatus state = region.gateStatus(owner);
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "Location gate: " + state);
        if (!mayReceiveFix(state)) return false;
        new Request(owner, completion).begin(query, fixDeadline);
        return true;
    }

    private final class Request implements SearchClient.Listener {
        final int width, height;
        final NativeQueryExecution.Completion completion;
        final SearchClient client;
        final Activity owner;
        String waitingQuery;
        long waitDeadline;
        final Runnable retry = this::tryFreshFix;
        boolean closed;

        Request(Activity activity, NativeQueryExecution.Completion completion) {
            owner = activity;
            this.completion = completion;
            this.client = new SearchClient(activity, this);
            View decor = activity.getWindow().getDecorView();
            width = decor.getWidth();
            height = decor.getHeight();
        }

        void begin(String query, long fixDeadline) {
            completion.onFinished(this::close);
            if (closed) return;
            // The host request remains cancellable while a foreground fix is being refreshed.
            waitingQuery = query;
            waitDeadline = fixDeadline;
            tryFreshFix();
        }

        private void search(String query, Coordinates center) {
            if (detailTransport != null) client.searchWithAliases(query, center);
            else client.search(query, center);
        }

        private void tryFreshFix() {
            if (closed || foreground != owner) {
                completion.cancel();
                return;
            }
            Coordinates center = region.mainlandCenter(owner);
            if (center != null) {
                completion.whileCurrent(() -> search(waitingQuery, center));
                waitingQuery = null;
                return;
            }
            long remaining = waitDeadline - SystemClock.uptimeMillis();
            DeviceRegion.GateStatus state = region.gateStatus(owner);
            if (remaining <= 0 || !mayReceiveFix(state)) {
                if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "Location refresh ended: " + state);
                completion.fallback();
                return;
            }
            main.postDelayed(retry, Math.min(200, remaining));
        }

        private void close() {
            closed = true;
            waitingQuery = null;
            main.removeCallbacks(retry);
            client.close();
        }

        @Override public void whileCurrent(Runnable action) {
            if (foreground != owner) completion.cancel();
            else if (region.gateStatus(owner) != DeviceRegion.GateStatus.MAINLAND) completion.fallback();
            else completion.whileCurrent(action);
        }

        @Override public void onResults(String searched, String provider, List<SearchClient.Result> rows) {
            Object response;
            try {
                boolean roadCoordinates = pins != null && pins.usesRoadCoordinates(owner);
                int viewportWidth = pins != null && pins.awaitingMapMode(owner) ? 0 : width;
                response = responses.build(searched, rows, viewportWidth, height, roadCoordinates);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                Log.w(TAG, "Could not project provider response");
                completion.fallback();
                return;
            }
            whileCurrent(() -> {
                if (pins != null && !rows.isEmpty()) {
                    pins.remember(response);
                }
                if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "Provider response ready: " + rows.size());
                completion.success(response);
            });
        }

        @Override public void onError(String searched, String safeMessage, boolean needsSettings) {
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "Place search unavailable; settings=" + needsSettings);
            completion.fallback();
        }
    }
}
