package cn.mapsbridge.hook;

import android.app.Activity;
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

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.mapsbridge.ipc.SearchClient;
import cn.mapsbridge.ipc.SourceAccess;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.Place;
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
    private boolean checkedHost;
    private int editorId;
    private NativeQueryExecution execution;
    private NativePlaceResponse responses;
    private NativeResultPins pins;
    private NativeSuggestions suggestions;
    private boolean suggestEnabled;
    private int preferenceGeneration;
    private final ExecutorService preferences = Executors.newSingleThreadExecutor();
    private final ContentObserver preferenceObserver = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) {
            if (foreground != null) refreshSuggestionPreference(foreground);
        }
    };
    private Context observedContext;

    @Override public void onModuleLoaded(ModuleLoadedParam process) {
        if (!MAPS.equals(process.getProcessName())) detach();
    }

    @Override public void onPackageReady(PackageReadyParam pkg) {
        if (!pkg.isFirstPackage() || !MAPS.equals(pkg.getPackageName())) return;
        try {
            Method resume = Instrumentation.class.getMethod("callActivityOnResume", Activity.class);
            Method pause = Instrumentation.class.getMethod("callActivityOnPause", Activity.class);
            hook(resume).setId("maps-resume").intercept(chain -> {
                Activity activity = (Activity) chain.getArg(0);
                if (!MAPS_ACTIVITY.equals(activity.getClass().getName()) || !MAPS.equals(activity.getPackageName())) {
                    return chain.proceed();
                }
                // Maps publishes its initial map type from the activity's own onResume.
                if (!checkedHost) installHost(activity);
                Object result = chain.proceed();
                resumed(activity);
                return result;
            });
            hook(pause).setId("maps-pause").intercept(chain -> {
                Object result = chain.proceed();
                Activity activity = (Activity) chain.getArg(0);
                if (foreground == activity) {
                    foreground = null;
                    stopObservingSuggestions();
                    execution.clear();
                    region.pause(activity);
                }
                return result;
            });
        } catch (ReflectiveOperationException unavailable) {
            Log.w(TAG, "Lifecycle integration unavailable");
        }
    }

    private void installHost(Activity activity) {
        checkedHost = true;
        try {
            PackageInfo info = activity.getPackageManager().getPackageInfo(MAPS, 0);
            long code = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
            if (code != VERSION_CODE) return;
            editorId = activity.getResources().getIdentifier("search_omnibox_edit_text", "id", MAPS);
            if (editorId == 0) return;
            ClassLoader loader = activity.getClassLoader();
            responses = new NativePlaceResponse(loader);
            execution = NativeQueryExecution.install(this, loader, this);
            try {
                pins = NativeResultPins.install(this, loader, this::openNamedPlace);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                Log.w(TAG, "Provider map markers unavailable: " + incompatible.getClass().getSimpleName());
            }
            try {
                suggestions = NativeSuggestions.install(this, loader, this);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                Log.w(TAG, "Provider suggestions unavailable: " + incompatible.getClass().getSimpleName());
            }
        } catch (PackageManager.NameNotFoundException | ReflectiveOperationException
                 | RuntimeException | LinkageError incompatible) {
            Log.w(TAG, "Maps search integration unavailable: " + incompatible.getClass().getSimpleName());
            return;
        }
    }

    private void resumed(Activity activity) {
        if (execution != null) {
            foreground = activity;
            region.resume(activity);
            if (suggestions != null) {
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
                refreshSuggestionPreference(activity);
            }
        }
    }

    private void refreshSuggestionPreference(Activity activity) {
        int current = ++preferenceGeneration;
        Context context = activity.getApplicationContext();
        suggestEnabled = false;
        suggestions.clear();
        preferences.execute(() -> {
            boolean allowed = SourceAccess.suggestionsEnabled(context);
            main.post(() -> {
                if (current == preferenceGeneration && foreground == activity) suggestEnabled = allowed;
            });
        });
    }

    private void stopObservingSuggestions() {
        ++preferenceGeneration;
        suggestEnabled = false;
        if (suggestions != null) suggestions.clear();
        if (observedContext != null) {
            observedContext.getContentResolver().unregisterContentObserver(preferenceObserver);
            observedContext = null;
        }
    }

    @Override public boolean suggestionsEnabled() { return foreground != null && suggestEnabled; }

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
                client.search(query, center);
                return;
            }
            // The host request remains cancellable while a foreground fix is being refreshed.
            waitingQuery = query;
            waitDeadline = SystemClock.uptimeMillis() + 2500;
            tryFreshFix();
        }

        private void tryFreshFix() {
            if (closed || foreground != owner) {
                completion.cancel();
                return;
            }
            Coordinates center = region.mainlandCenter(owner);
            if (center != null) {
                client.search(waitingQuery, center);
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
                response = responses.build(searched, rows, width, height, roadCoordinates);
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
