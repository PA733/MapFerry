package cn.mapsbridge.hook;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Build;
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
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import cn.mapsbridge.ipc.PlaceAliasStore;
import cn.mapsbridge.ipc.SearchClient;
import cn.mapsbridge.ipc.SourceAccess;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.Place;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;
import dev.mapsbridge.core.RoutePlanner;
import io.github.libxposed.api.XposedModule;

/** Keeps the host editor and results surface intact. Adapt only the verified Maps build. */
public final class MapsSearchEntry extends XposedModule implements NativeQueryExecution.Delegate, NativeSuggestions.Delegate {
    private static final String MAPS = "com.google.android.apps.maps";
    private static final String MAPS_ACTIVITY = "com.google.android.maps.MapsActivity";
    private static final long VERSION_CODE = 1068916962L;
    private static final String TAG = "MapsBridgeQuery";

    private final DeviceRegion region = new DeviceRegion();
    private final Handler main = new Handler(Looper.getMainLooper());
    private Activity foreground;
    private volatile Activity resumedActivity;
    private boolean discoveryStarted;
    private boolean referencePending;
    private final AtomicReference<JSONObject> verifiedProfile = new AtomicReference<>();
    private int editorId;
    private NativeQueryExecution execution;
    private NativePlaceResponse responses;
    private boolean verifiedReferenceApk;
    private NativeDetailTransport detailTransport;
    private NativeResultPins pins;
    private NativePinCard pinCard;
    private NativeSuggestions suggestions;
    private NativeRouteTransport routes;
    private volatile boolean routeAccess;
    private volatile Set<RoutePlan.Mode> navigationAccess = Collections.emptySet();
    private volatile boolean roadNavigationAvailable;
    private boolean suggestEnabled;
    private int preferenceGeneration;
    private final ExecutorService preferences = Executors.newSingleThreadExecutor();
    private final ContentObserver preferenceObserver = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) {
            if (routes != null) {
                routeAccess = false;
                navigationAccess = Collections.emptySet();
                routes.clear();
            }
            if (resumedActivity != null) {
                refreshPreferences(resumedActivity);
            } else if (routes != null && observedContext != null) {
                readRoutePreference(observedContext, ++preferenceGeneration);
            }
        }
    };
    private Context observedContext;

    @Override public void onModuleLoaded(ModuleLoadedParam process) {
        if (!MAPS.equals(process.getProcessName())) detach();
    }

    @Override public void onPackageReady(PackageReadyParam pkg) {
        if (!pkg.isFirstPackage() || !MAPS.equals(pkg.getPackageName())) return;
        try {
            Method create = Instrumentation.class.getMethod("callApplicationOnCreate", Application.class);
            hook(create).setId("maps-discovery").intercept(chain -> {
                Application app = (Application) chain.getArg(0);
                if (MAPS.equals(app.getPackageName())) prepareHost(app);
                return chain.proceed();
            });
            Method resume = Instrumentation.class.getMethod("callActivityOnResume", Activity.class);
            Method pause = Instrumentation.class.getMethod("callActivityOnPause", Activity.class);
            hook(resume).setId("maps-resume").intercept(chain -> {
                Activity activity = (Activity) chain.getArg(0);
                if (!MAPS_ACTIVITY.equals(activity.getClass().getName()) || !MAPS.equals(activity.getPackageName())) {
                    return chain.proceed();
                }
                // Maps publishes its initial map type from the activity's own onResume.
                if (!discoveryStarted) prepareHost(activity.getApplicationContext());
                JSONObject profile = verifiedProfile.getAndSet(null);
                if (referencePending || profile != null) {
                    referencePending = false;
                    installHost(activity, profile);
                }
                resumedActivity = activity;
                Object result = chain.proceed();
                resumed(activity);
                return result;
            });
            hook(pause).setId("maps-pause").intercept(chain -> {
                Object result = chain.proceed();
                Activity activity = (Activity) chain.getArg(0);
                if (resumedActivity == activity) {
                    resumedActivity = null;
                    if (routes != null) routes.clearPreviews();
                }
                if (foreground == activity) {
                    foreground = null;
                    pausePreferences();
                    if (execution != null) execution.clear();
                    if (detailTransport != null) detailTransport.clear();
                    region.pause(activity);
                }
                return result;
            });
        } catch (ReflectiveOperationException unavailable) {
            Log.w(TAG, "Lifecycle integration unavailable");
        }
    }

    private void prepareHost(Context host) {
        if (discoveryStarted) return;
        discoveryStarted = true;
        try {
            PackageInfo info = host.getPackageManager().getPackageInfo(MAPS, 0);
            long code = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
            if (code == VERSION_CODE) {
                referencePending = true;
                // Detail and route transports require the exact reviewed base APK.
                verifiedReferenceApk = ApkInstallIdentity.matches(new String[]{host.getApplicationInfo().sourceDir},
                        Collections.singletonList("76703314:da1b2f58a3b9ba9202b59e557cb43310d2e83a75fb4e188ffebe4c82d94fd779"),
                        Build.VERSION.SDK_INT >= 28);
                if (verifiedReferenceApk) installRoutes(host);
                return;
            }
            String modulePath = getModuleApplicationInfo().sourceDir;
            JSONObject installed = HostDiscovery.fastVerified(host, code, modulePath);
            if (installed != null) {
                if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "maps-installed-profile-ready");
                verifiedProfile.set(installed);
                return;
            }
            preferences.execute(() -> {
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                    JSONObject profile = HostDiscovery.resolve(host, info, code, modulePath);
                    if (profile != null) {
                        // The main looper may already be starting Maps. Let the before-resume hook
                        // claim this result immediately even if the posted callback is still queued.
                        verifiedProfile.set(profile);
                        main.post(() -> {
                            Activity activity = resumedActivity;
                            if (activity != null && verifiedProfile.compareAndSet(profile, null)) {
                                installHost(activity, profile);
                                if (pins != null) pins.attachedAfterResume(activity);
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
        } catch (PackageManager.NameNotFoundException | IOException | RuntimeException | LinkageError unavailable) {
            Log.w(TAG, "Maps build information unavailable");
        }
    }

    private void installRoutes(Context context) {
        HostHooks hooks = new HostHooks(this);
        try {
            HostSymbols routeSymbols = new HostSymbols(context.getClassLoader());
            NativeRouteTransport.Delegate routeDelegate = new NativeRouteTransport.Delegate() {
                @Override public boolean enabled() { return routeAccess && resumedActivity != null; }

                @Override public void showRouteIssues(String message) {
                    Activity activity = resumedActivity;
                    if (activity != null) Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
                }

                @Override public Set<RoutePlan.Mode> navigationModes() {
                    if (!routeAccess) return Collections.emptySet();
                    Set<RoutePlan.Mode> allowed = navigationAccess;
                    if (roadNavigationAvailable) return allowed;
                    // Transit uses Maps' separate live trip session.
                    return allowed.contains(RoutePlan.Mode.TRANSIT)
                            ? Collections.singleton(RoutePlan.Mode.TRANSIT) : Collections.emptySet();
                }

                @Override public Runnable localAliasName(long high, long low, Consumer<String> reply) {
                    return SearchClient.resolveAlias(context, high, low, new SearchClient.AliasListener() {
                        @Override public void onResolved(PlaceAliasStore.PlaceRef place) {
                            reply.accept(place == null ? null : place.displayName);
                        }
                        @Override public void onUnavailable() { reply.accept(null); }
                    });
                }

                @Override public Coordinates currentMainlandFix() {
                    Activity owner = resumedActivity;
                    return owner == null ? null : region.mainlandCenter(owner);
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
            routes = NativeRouteTransport.install(hooks, routeSymbols, routeDelegate);
            NativeTransitStopCount.install(hooks, routeSymbols);
            hooks.activate();
            HostHooks nameHooks = new HostHooks(this);
            try {
                RouteWaypointNames names = RouteWaypointNames.install(nameHooks, routeSymbols, context.getResources(),
                        () -> routeDelegate.enabled() || routeDelegate.navigationSessionAllowed());
                routes.useWaypointNames(names);
                nameHooks.activate();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                nameHooks.discard();
                Log.w(TAG, "Route waypoint labels unavailable: " + unavailable.getClass().getSimpleName());
            }
            HostHooks navigationHooks = new HostHooks(this);
            try {
                RerouteOwner owner = RerouteOwner.install(navigationHooks, routeSymbols,
                        routeDelegate::navigationSessionAllowed,
                        (origin, goal) -> RoutePlanner.isMainlandEndpoint(origin) && RoutePlanner.isMainlandEndpoint(goal),
                        false);
                navigationHooks.activate();
                routes.enableRerouting(owner);
                roadNavigationAvailable = true;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                navigationHooks.discard();
                Log.w(TAG, "Provider navigation unavailable: " + unavailable.getClass().getSimpleName());
            }
            HostHooks liveTripHooks = new HostHooks(this);
            try {
                NativeTransitCandidates.install(liveTripHooks, routeSymbols, routes::isIssuedNavigation);
                TransitRerouteOwner transitOwner = TransitRerouteOwner.install(liveTripHooks, routeSymbols,
                        routes::isIssuedNavigation);
                liveTripHooks.activate();
                routes.enableRerouting(transitOwner);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                liveTripHooks.discard();
                Log.w(TAG, "Transit rerouting unavailable: " + unavailable.getClass().getSimpleName());
            }
            HostHooks arrivalHooks = new HostHooks(this);
            try {
                NativeArrivalPlace arrival = NativeArrivalPlace.install(arrivalHooks, routeSymbols,
                        routeDelegate::navigationSessionAllowed, routes::isIssuedNavigation, routes::activeDestinationTitle);
                routes.clearArrivalWith(arrival::clear);
                arrivalHooks.activate();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                arrivalHooks.discard();
                Log.w(TAG, "Arrival place label unavailable: " + unavailable.getClass().getSimpleName());
            }
            HostHooks placeHooks = new HostHooks(this);
            try {
                PlaceDirectionsPreview.install(placeHooks, routeSymbols, routeDelegate);
                placeHooks.activate();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                placeHooks.discard();
                Log.w(TAG, "Place directions refresh unavailable: " + unavailable.getClass().getSimpleName());
            }
            HostHooks previewHooks = new HostHooks(this);
            try {
                NativeDrivePreview.install(previewHooks, routeSymbols, routeDelegate);
                previewHooks.activate();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                previewHooks.discard();
                Log.w(TAG, "Driving step preview unavailable: " + unavailable.getClass().getSimpleName());
            }
            // Deep links can start a route on the first resume. Warm the preference at app startup.
            readRoutePreference(context, preferenceGeneration);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            hooks.discard();
            Log.w(TAG, "Maps route integration unavailable: " + incompatible.getClass().getSimpleName());
        }
    }

    private void readRoutePreference(Context context, int generation) {
        preferences.execute(() -> {
            boolean allowed = SourceAccess.routesEnabled(context);
            Set<RoutePlan.Mode> navigation = allowed ? SourceAccess.navigationModes(context) : Collections.emptySet();
            main.post(() -> {
                if (preferenceGeneration == generation) {
                    routeAccess = allowed;
                    navigationAccess = navigation;
                }
            });
        });
    }

    private void installHost(Activity activity, JSONObject profile) {
        HostHooks hooks = new HostHooks(this);
        try {
            ClassLoader loader = activity.getClassLoader();
            HostSymbols symbols = profile == null ? new HostSymbols(loader) : new HostSymbols(loader, profile);
            editorId = activity.getResources().getIdentifier("search_omnibox_edit_text", "id", MAPS);
            if (editorId == 0) return;
            responses = new NativePlaceResponse(symbols);
            if (!symbols.isReferenceBuild()) HostProjectionCheck.verify(symbols, responses);
            NativeQueryExecution query = NativeQueryExecution.install(hooks, symbols, this);
            try {
                pins = NativeResultPins.install(hooks, symbols, this::openPin);
                if (verifiedReferenceApk && symbols.isReferenceBuild()) pinCard = new NativePinCard(symbols);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                if (!symbols.isReferenceBuild()) throw incompatible;
                Log.w(TAG, "Provider map markers unavailable: " + incompatible.getClass().getSimpleName());
            }
            try {
                suggestions = NativeSuggestions.install(hooks, symbols, this);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                if (!symbols.isReferenceBuild()) throw incompatible;
                Log.w(TAG, "Provider suggestions unavailable: " + incompatible.getClass().getSimpleName());
            }
            execution = query;
            hooks.activate();
            if (verifiedReferenceApk && symbols.isReferenceBuild()) installDetails(activity, symbols);
        } catch (JSONException | ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
            hooks.discard();
            Log.w(TAG, "Maps search integration unavailable: " + incompatible.getClass().getSimpleName());
        }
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
        if (execution != null || routes != null) {
            foreground = activity;
            region.resume(activity);
        }
        if (routes != null || suggestions != null && execution != null) {
            Context context = activity.getApplicationContext();
            if (observedContext == null) {
                try {
                    context.getContentResolver().registerContentObserver(
                            SourceAccess.CURRENT, false, preferenceObserver);
                    observedContext = context;
                } catch (SecurityException unavailable) {
                    // Settings can become visible after the user configures the first source.
                }
            }
            refreshPreferences(activity);
        }
    }

    private void refreshPreferences(Activity activity) {
        int current = ++preferenceGeneration;
        Context context = activity.getApplicationContext();
        if (routes != null) readRoutePreference(context, current);
        if (suggestions == null || execution == null) return;
        suggestEnabled = false;
        suggestions.clear();
        preferences.execute(() -> {
            boolean allowed = SourceAccess.suggestionsEnabled(context);
            main.post(() -> {
                if (current == preferenceGeneration && foreground == activity) suggestEnabled = allowed;
            });
        });
    }

    private void pausePreferences() {
        suggestEnabled = false;
        if (suggestions != null) suggestions.clear();
        // A navigation session may continue after MapsActivity pauses. Keep the
        // application-context observer alive so revocation and source changes cancel it.
        if (routes != null && observedContext != null) return;
        ++preferenceGeneration;
        routeAccess = false;
        navigationAccess = Collections.emptySet();
        if (observedContext != null) {
            observedContext.getContentResolver().unregisterContentObserver(preferenceObserver);
            observedContext = null;
        }
    }

    @Override public boolean suggestionsEnabled() {
        return foreground != null && suggestEnabled && (pins == null || !pins.awaitingMapMode(foreground));
    }

    @Override public boolean detailSelectionEnabled() {
        return detailTransport != null;
    }

    private boolean openPin(View view, Object model, double latitude, double longitude, String name) {
        Activity owner = foreground;
        if (owner == null || view.getRootView() != owner.getWindow().getDecorView()
                || mainlandCenter(owner) == null) return false;
        if (detailTransport != null && pinCard != null) {
            try {
                if (pinCard.open(owner, model)) {
                    if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "provider-pin-card-selected");
                    return true;
                }
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                Log.w(TAG, "Native marker selection unavailable");
            }
        }
        return openNamedPlace(latitude, longitude, name);
    }

    @Override public void openSuggestion(SearchClient.Result result) {
        if (suggestionsEnabled()) openNamedPlace(result.latitude, result.longitude, result.name);
    }

    boolean openNamedPlace(double latitude, double longitude, String name) {
        Activity activity = foreground;
        if (activity == null || name == null || name.trim().isEmpty()
                || mainlandCenter(activity) == null) return false;
        Coordinates pin = NativeMapCoordinates.displayPoint(pins != null && pins.usesRoadCoordinates(activity),
                latitude, longitude);
        Uri uri = Uri.parse(Place.mapsPinUri(pin, name));
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, uri).setPackage(MAPS));
            return true;
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            Log.w(TAG, "Could not open named place in Maps");
            return false;
        }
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

    // The dedicated recent-search page can have no visible editor.
    @Override public Coordinates mainlandCenter(Activity owner) {
        return owner != null && owner == foreground ? region.mainlandCenter(owner) : null;
    }

    @Override public boolean canAwaitCenter(Activity owner) {
        return owner != null && owner == foreground && mayReceiveFix(region.gateStatus(owner));
    }

    private static boolean mayReceiveFix(DeviceRegion.GateStatus state) {
        return state == DeviceRegion.GateStatus.STALE || state == DeviceRegion.GateStatus.NO_FIX
                || state == DeviceRegion.GateStatus.MAINLAND;
    }

    @Override public boolean canAwaitCenter(TextView editor) {
        if (!isActiveEditor(editor)) return false;
        DeviceRegion.GateStatus state = region.gateStatus(foreground);
        if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "Location gate: " + state);
        return mayReceiveFix(state);
    }

    @Override public boolean start(String query, Coordinates center, NativeQueryExecution.Completion completion) {
        Activity activity = foreground;
        if (Looper.myLooper() != Looper.getMainLooper() || activity == null || query.isEmpty()
                || query.codePointCount(0, query.length()) > 80) return false;
        new Request(activity, completion).begin(query, center);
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

        void begin(String query, Coordinates center) {
            completion.onFinished(this::close);
            if (closed) return;
            if (center != null) {
                search(query, center);
                return;
            }
            // The host request remains cancellable while a foreground fix is being refreshed.
            waitingQuery = query;
            waitDeadline = SystemClock.uptimeMillis() + 2500;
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
                search(waitingQuery, center);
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
            if (pins != null) pins.remember(response);
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "Provider response ready: " + rows.size());
            completion.success(response);
        }

        @Override public void onError(String searched, String safeMessage, boolean needsSettings) {
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "Place search unavailable; settings=" + needsSettings);
            completion.fallback();
        }
    }
}
