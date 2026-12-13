package cn.mapsbridge.ipc;

import android.app.Service;
import android.database.sqlite.SQLiteException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.concurrent.atomic.AtomicLong;

import cn.mapsbridge.ui.SearchSettings;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.MainlandRegion;
import dev.mapsbridge.core.MetroColorCatalog;
import dev.mapsbridge.core.Place;
import dev.mapsbridge.core.PlaceSearch;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.SearchException;
import dev.mapsbridge.core.RoutePlan;
import dev.mapsbridge.core.RoutePlanner;

/** Only the target Maps app can perform searches using the module's settings. */
public final class SearchService extends Service {
    private static final String ROUTE_TAG = "MapsBridgeRoute";
    private final Messenger endpoint = new Messenger(new Handler(Looper.getMainLooper(), this::receive));
    // Slow autocomplete must not delay an explicit submit. Each queue coalesces edits per client.
    private final RequestQueue submissions = new RequestQueue();
    private final RequestQueue suggestions = new RequestQueue();
    private final ExecutorService routeWorkers = Executors.newFixedThreadPool(RoutePlan.Mode.values().length);
    private static final AtomicLong settingsVersion = new AtomicLong();
    private static final AtomicLong routeVersion = new AtomicLong();
    private static final SuggestionTickets suggestionTickets = new SuggestionTickets();
    private final RequestQueue routeQueries = new RequestQueue();
    private final RequestQueue aliasLookups = new RequestQueue();
    // A slow detail lookup for a dismissed card must not hold up a new keyword search.
    private final RequestQueue placeDetails = new RequestQueue();
    // Each edit may bind a new service instance. Cache just one approximate cell in the
    // module process so consecutive edits need not repeat the reverse geocoding call.
    private static volatile CityHint lastCity;

    private static final class CityHint {
        final Provider provider;
        final int latitudeCell, longitudeCell;
        final String city;
        final long expires;

        CityHint(Provider provider, int lat, int lon, String city) {
            this.provider = provider;
            latitudeCell = lat;
            longitudeCell = lon;
            this.city = city;
            expires = SystemClock.elapsedRealtime() + (city.isEmpty() ? 15_000 : 120_000);
        }
    }

    static void sourceSettingsChanged() {
        settingsVersion.incrementAndGet();
        suggestionTickets.clear();
        lastCity = null;
    }

    static void routeSettingsChanged() { routeVersion.incrementAndGet(); }

    private static final class Request {
        final long settingsAtSubmit;
        final long createdAt = SystemClock.elapsedRealtime();
        final Messenger reply;
        final int id;
        final String query;
        final Bundle input;
        final int kind;
        volatile boolean cancelled;

        Request(Messenger reply, int id, String query, Bundle input, int kind) {
            settingsAtSubmit = SearchWire.isRouteRequest(kind) ? routeVersion.get() : settingsVersion.get();
            this.reply = reply;
            this.id = id;
            this.query = query;
            this.input = input;
            this.kind = kind;
        }

        boolean stopped() {
            return cancelled || !reply.getBinder().isBinderAlive();
        }

        boolean currentSearch() {
            if (stopped()) return false;
            if (settingsAtSubmit == settingsVersion.get()) return true;
            cancelSearch();
            return false;
        }

        void cancelSearch() {
            cancelled = true;
            error(reply, id, "地点搜索设置已更改，请重新搜索。", false);
        }
    }

    @Override public IBinder onBind(Intent intent) { return endpoint.getBinder(); }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        stopSelf(startId);
        return START_NOT_STICKY;
    }

    private boolean receive(Message msg) {
        if (msg.replyTo == null || !isMapsUid(getPackageManager(), msg.sendingUid)) return true;
        Messenger reply = msg.replyTo;
        int request = msg.arg1;
        IBinder client = reply.getBinder();
        if (msg.what == SearchWire.CANCEL) {
            submissions.cancel(client, request);
            suggestions.cancel(client, request);
            aliasLookups.cancel(client, request);
            placeDetails.cancel(client, request);
            routeQueries.cancel(client, request);
            return true;
        }
        if (SearchWire.isRouteRequest(msg.what)) {
            routeQueries.enqueue(client, new Request(reply, request, "", msg.getData(), msg.what));
            return true;
        }
        if (msg.what == SearchWire.RESOLVE_ALIAS || msg.what == SearchWire.FETCH_ALIAS_DETAILS) {
            RequestQueue queue = msg.what == SearchWire.FETCH_ALIAS_DETAILS ? placeDetails : aliasLookups;
            queue.enqueue(client, new Request(reply, request, "", msg.getData(), msg.what));
            return true;
        }
        boolean suggesting = msg.what == SearchWire.CHECK_SUGGESTIONS || msg.what == SearchWire.SUGGEST;
        if (!suggesting && msg.what != SearchWire.QUERY_WITH_CENTER && msg.what != SearchWire.QUERY) return true;
        Bundle data = msg.getData();
        String query = msg.what == SearchWire.CHECK_SUGGESTIONS ? "" : data.getString(SearchWire.TEXT);
        if (query == null || query.codePointCount(0, query.length()) > SearchWire.MAX_CHARS) {
            error(reply, request, "关键词最多可输入 80 个字。", false);
            return true;
        }
        (suggesting ? suggestions : submissions).enqueue(client, new Request(reply, request, query.trim(), data, msg.what));
        return true;
    }

    static boolean isMapsUid(PackageManager packages, int uid) {
        try {
            return uid == packages.getPackageUid(SearchWire.MAPS, 0);
        } catch (PackageManager.NameNotFoundException missing) {
            return false;
        }
    }

    private final class RequestQueue {
        private final ExecutorService worker = Executors.newSingleThreadExecutor();
        private final LinkedHashMap<IBinder, Request> pending = new LinkedHashMap<>();
        private Request active;
        private boolean draining;
        private Thread runner;

        private void cancelActive() {
            active.cancelled = true;
            // Route planning waits on separate network workers. Wake the coordinator immediately.
            if (SearchWire.isRouteRequest(active.kind) && runner != null) runner.interrupt();
        }

        synchronized void enqueue(IBinder client, Request request) {
            if (worker.isShutdown()) return;
            if (active != null && active.reply.getBinder().equals(client)) cancelActive();
            pending.put(client, request);
            if (!draining) {
                draining = true;
                worker.execute(this::drain);
            }
        }

        synchronized void cancel(IBinder client, int id) {
            Request queued = pending.get(client);
            if (queued != null && queued.id == id) pending.remove(client);
            if (active != null && active.id == id && active.reply.getBinder().equals(client)) cancelActive();
        }

        private void drain() {
            while (true) {
                Request next;
                synchronized (this) {
                    if (pending.isEmpty()) {
                        active = null;
                        draining = false;
                        return;
                    }
                    next = pending.remove(pending.keySet().iterator().next());
                    active = next;
                    runner = Thread.currentThread();
                    Thread.interrupted(); // Clear cancellation of the previous job before taking ownership.
                }
                if (!next.stopped()) {
                    try {
                        search(next);
                    } catch (RuntimeException unavailable) {
                        if (!next.stopped()) error(next.reply, next.id, "暂时无法搜索地点，请重试。", false);
                    }
                }
            }
        }

        synchronized void close() {
            pending.clear();
            if (active != null) cancelActive();
            worker.shutdownNow();
        }
    }

    private void search(Request job) {
        Messenger reply = job.reply;
        int request = job.id;
        String query = job.query;
        Bundle input = job.input;
        if (SearchWire.isRouteRequest(job.kind)) {
            planRoute(job);
            return;
        }
        SearchSettings settings = new SearchSettings(this);
        if (job.kind != SearchWire.RESOLVE_ALIAS && !settings.engines().searching()) {
            error(reply, request, "请先开启地点搜索。", true);
            return;
        }
        if (job.kind == SearchWire.RESOLVE_ALIAS || job.kind == SearchWire.FETCH_ALIAS_DETAILS) {
            PlaceAliasStore.Alias alias = SearchWire.readAlias(input);
            if (alias == null) {
                send(reply, request, SearchWire.ERROR, new Bundle());
                return;
            }
            PlaceAliasStore.PlaceRef ref;
            try (PlaceAliasStore store = new PlaceAliasStore(this)) {
                // A label already carried a name, address and position in its viewport response.
                // Resolving that exact reservation never initiates an online detail request.
                Place marker = MapPlaceTickets.find(alias, settings.engines().markers());
                if (marker != null && store.issued(alias)) {
                    Bundle row = placeRow(marker);
                    row.putString(SearchWire.ID, marker.id);
                    row.putString(SearchWire.PROVIDER, marker.provider.name());
                    row.putString(SearchWire.ALIAS_DISPLAY_NAME, marker.name);
                    SearchWire.putAlias(row, alias);
                    SearchWire.putDetails(row, marker.details);
                    if (job.currentSearch() && MapPlaceTickets.find(alias, settings.engines().markers()) == marker) {
                        send(reply, request, job.kind == SearchWire.RESOLVE_ALIAS
                                ? SearchWire.ALIAS_RESOLUTION : SearchWire.PLACE_DETAILS, row);
                    } else if (!job.stopped()) send(reply, request, SearchWire.ERROR, new Bundle());
                    return;
                }
                boolean openedSuggestion = job.kind == SearchWire.FETCH_ALIAS_DETAILS
                        && input.getBoolean(SearchWire.OPENED_SUGGESTION);
                if (openedSuggestion && store.issued(alias)) {
                    SearchSettings current = new SearchSettings(this);
                    if (job.stopped()) return;
                    ref = current.suggestionsEnabled() && job.settingsAtSubmit == settingsVersion.get()
                            ? suggestionTickets.select(store, alias, current.defaultProvider(), job.settingsAtSubmit)
                            : null;
                } else {
                    ref = store.resolve(alias.high, alias.low);
                }
                // Missing, expired or unselected reservations cannot be handed to Google.
                // A foreign namespace or genuinely unissued pair is still a native miss.
                if (ref == null && store.issued(alias)) {
                    send(reply, request, SearchWire.ERROR, new Bundle());
                    return;
                }
            }
            if (job.stopped()) return;
            if (job.kind == SearchWire.RESOLVE_ALIAS) {
                send(reply, request, SearchWire.ALIAS_RESOLUTION, SearchWire.aliasResolution(ref));
            } else if (ref == null) {
                send(reply, request, SearchWire.ALIAS_MISSING, new Bundle());
            } else {
                fetchDetails(job, alias, ref);
            }
            return;
        }
        boolean suggesting = job.kind == SearchWire.CHECK_SUGGESTIONS || job.kind == SearchWire.SUGGEST;
        if (suggesting && !settings.suggestionsEnabled()) {
            error(reply, request, "服务商联想已关闭。", false);
            return;
        }
        Provider provider = settings.defaultProvider();
        SearchSettings.Profile profile;
        try {
            profile = settings.load(provider);
        } catch (IOException unreadable) {
            error(reply, request, "无法读取地点来源，请重新设置。", true);
            return;
        }
        if (profile == null || provider.needsKey() && profile.key.isEmpty()) {
            error(reply, request, "请先保存地点搜索来源。", true);
            return;
        }
        String city = profile.city.trim();
        if (job.kind == SearchWire.CHECK_SUGGESTIONS) {
            Bundle permission = new Bundle();
            permission.putBoolean(SearchWire.CENTER_AVAILABLE, city.isEmpty() && settings.nearbyEnabled()
                    && input.getBoolean(SearchWire.CENTER_AVAILABLE));
            permission.putString(SearchWire.PROVIDER, provider.name());
            send(reply, request, SearchWire.REQUEST_SUGGESTION_TEXT, permission);
            return;
        }
        if (suggesting && (query.isEmpty() || !provider.name().equals(input.getString(SearchWire.PROVIDER)))) {
            error(reply, request, "地点来源已变更，请重新输入。", false);
            return;
        }
        Coordinates center = null;
        if (!query.isEmpty() && city.isEmpty() && input.getBoolean(SearchWire.CENTER_AVAILABLE)
                && settings.nearbyEnabled()) {
            if (job.kind == SearchWire.QUERY) {
                send(reply, request, SearchWire.REQUEST_CENTER, new Bundle());
                return;
            }
            double lat = input.getDouble(SearchWire.CENTER_LAT, Double.NaN);
            double lon = input.getDouble(SearchWire.CENTER_LON, Double.NaN);
            // Maps checks the fix including its actual uncertainty before offering it. Independently
            // recheck the point against the mainland mask here, using a one-metre numeric margin.
            if (MainlandRegion.containsLocation(lat, lon, 1)) center = Coordinates.wgs84(lat, lon);
        }
        try {
            if (!job.currentSearch()) return;
            SearchClient.Scope scope;
            PlaceSearch search = new PlaceSearch();
            List<Place> places;
            if (suggesting) {
                if (!maySuggest(job, settings, provider, profile, center != null)) return;
                String suggestionRegion = city;
                if (center != null) {
                    suggestionRegion = cityAtCenter(search, provider, center, profile, job);
                    if (!maySuggest(job, settings, provider, profile, true)) return;
                }
                places = search.suggest(provider, suggestionRegion, center, query, profile.key, profile.signingKey);
                if (!maySuggest(job, settings, provider, profile, center != null)) return;
                scope = SearchClient.Scope.SUGGESTIONS;
            } else if (query.isEmpty()) {
                places = Collections.emptyList();
                scope = SearchClient.Scope.CONFIGURATION;
            } else if (!city.isEmpty()) {
                places = search.search(provider, city, query, profile.key, profile.signingKey,
                        () -> maySupplement(job, settings, provider, profile));
                scope = SearchClient.Scope.CITY;
            } else if (center != null) {
                if (!mayContinueLocalSearch(job, settings, provider, profile)) return;
                String hint = cityAtCenter(search, provider, center, profile, job);
                if (!mayContinueLocalSearch(job, settings, provider, profile)) return;
                places = search.searchWithCityBias(provider, hint, center, query, profile.key, profile.signingKey);
                scope = hint.isEmpty() ? SearchClient.Scope.MAINLAND : SearchClient.Scope.MAINLAND_WITH_CITY_BIAS;
            } else {
                places = search.searchMainland(provider, query, profile.key, profile.signingKey);
                scope = SearchClient.Scope.MAINLAND;
            }
            if (!stillConfigured(job, settings, provider, profile, center != null)) return;
            ArrayList<Bundle> rows = new ArrayList<>();
            List<Place> page = places.subList(0, Math.min(10, places.size()));
            boolean wantAliases = !query.isEmpty() && Provider.online(provider)
                    && input.getBoolean(suggesting ? SearchWire.WANT_SUGGESTION_ALIASES : SearchWire.WANT_ALIASES);
            boolean needStore = wantAliases && !page.isEmpty();
            try (PlaceAliasStore store = openResultAliases(needStore)) {
                for (Place place : page) {
                    if (!job.currentSearch()) return;
                    Place snapshot = place.provider == Provider.OSM ? place : null;
                    SearchWire.AliasIssuer issuer = store == null ? null : (source, id, label) -> suggesting
                            ? suggestionTickets.issue(store, source, id, label, job.settingsAtSubmit, snapshot)
                            : suggestionTickets.searchResult(store, source, id, label, job.settingsAtSubmit, snapshot);
                    Bundle row = placeRow(place);
                    if (snapshot != null) SearchWire.putDetails(row, snapshot.details);
                    SearchWire.putPlaceId(row, place.provider, wantAliases && !SearchWire.completeId(place.id) ? "" : place.id,
                            place.name, issuer);
                    if (!suggesting && store != null && SearchWire.readAlias(row) == null) {
                        try {
                            SearchWire.putAlias(row, suggestionTickets.reserve(store));
                            row.putString(SearchWire.ID, "");
                        } catch (SQLiteException unavailable) {
                            // The coordinate and display name are still usable.
                        }
                    }
                    rows.add(row);
                }
            }
            if (job.stopped()) return;
            Bundle result = new Bundle();
            String region = city.isEmpty() ? "中国大陆" : city;
            String label = switch (provider) {
                case AMAP -> "高德地图";
                case BAIDU -> "百度地图";
                case OSM -> "OpenStreetMap";
                case SAMPLE -> throw new IllegalArgumentException();
            };
            result.putString(SearchWire.SOURCE, label + " · " + region);
            result.putString(SearchWire.SCOPE, scope.name());
            result.putParcelableArrayList(SearchWire.ROWS, rows);
            if (!suggesting && Log.isLoggable("MapsBridgeQuery", Log.DEBUG)) {
                Log.d("MapsBridgeQuery", "provider=" + provider + " scope=" + scope + " count=" + rows.size());
            }
            if (job.currentSearch()) send(reply, request, SearchWire.RESULTS, result);
        } catch (SearchException safe) {
            error(reply, request, safe.getMessage(), false);
        } catch (IOException | IllegalArgumentException failure) {
            error(reply, request, "暂时无法搜索地点，请重试。", false);
        }
    }

    private void planRoute(Request job) {
        SearchSettings settings = new SearchSettings(this);
        try {
            double[] endpoints = job.input.getDoubleArray(SearchWire.ROUTE_ENDPOINTS);
            if (endpoints == null || endpoints.length != 4 || !settings.routesEnabled()) {
                send(job.reply, job.id, SearchWire.ERROR, new Bundle());
                return;
            }
            String[] names = job.input.getStringArray(SearchWire.ROUTE_MODES);
            if (names == null || names.length == 0 || names.length > RoutePlan.Mode.values().length) {
                throw new IllegalArgumentException("Invalid route modes");
            }
            List<RoutePlan.Mode> modes = new ArrayList<>(names.length);
            for (String name : names) {
                if (name == null) throw new IllegalArgumentException("Missing route mode");
                RoutePlan.Mode mode = RoutePlan.Mode.valueOf(name);
                if (modes.contains(mode)) throw new IllegalArgumentException("Duplicate route mode");
                modes.add(mode);
            }
            Coordinates origin = Coordinates.wgs84(endpoints[0], endpoints[1]);
            Coordinates destination = Coordinates.wgs84(endpoints[2], endpoints[3]);
            Provider provider = settings.routeProvider();
            if (provider == Provider.OSM && modes.size() == 1 && modes.get(0) == RoutePlan.Mode.TRANSIT) {
                send(job.reply, job.id, SearchWire.ERROR, new Bundle());
                return;
            }
            Provider required = SearchWire.rerouteProvider(job.kind);
            EnumSet<RoutePlan.Mode> guided = guidedModes(job.kind, modes, job.input);
            if ((required != null && provider != required) || (!guided.isEmpty() && !settings.navigationModes().containsAll(guided))) {
                send(job.reply, job.id, SearchWire.ERROR, new Bundle());
                return;
            }
            SearchSettings.Profile profile = settings.routeProfile(provider);
            if (profile == null || provider.needsKey() && profile.key.isEmpty()) {
                send(job.reply, job.id, SearchWire.ERROR, new Bundle());
                return;
            }
            // In particular, recheck before each transit reverse-geocode and the final query.
            BooleanSupplier allowed = () -> {
                if (job.stopped() || routeVersion.get() != job.settingsAtSubmit
                        || SystemClock.elapsedRealtime() - job.createdAt >= SearchWire.ROUTE_TIMEOUT_MS
                        || !settings.routesEnabled()
                        || (!guided.isEmpty() && !settings.navigationModes().containsAll(guided))
                        || settings.routeProvider() != provider) return false;
                try {
                    SearchSettings.Profile current = settings.routeProfile(provider);
                    return current != null && profile.key.equals(current.key)
                            && profile.signingKey.equals(current.signingKey);
                } catch (IOException unreadable) {
                    return false;
                }
            };
            long remaining = SearchWire.ROUTE_TIMEOUT_MS - (SystemClock.elapsedRealtime() - job.createdAt);
            boolean reportOutcomes = required == null && job.input.getBoolean(SearchWire.WANT_ROUTE_OUTCOMES, false);
            RouteBatch.Result batch = RouteBatch.query(routeWorkers, modes, remaining, reportOutcomes,
                    mode -> planMode(provider, mode, origin, destination, profile, allowed, guided.contains(mode),
                            required != null, reportOutcomes));
            if (job.stopped()) return;
            if (!allowed.getAsBoolean() || provider == Provider.OSM && batch.routes.isEmpty()) {
                send(job.reply, job.id, SearchWire.ERROR, new Bundle());
                return;
            }
            List<RoutePlan> routes = TransitLineColors.apply(this, batch.routes);
            Bundle result = new Bundle();
            result.putStringArray(SearchWire.ROUTE_MODES, names);
            if (reportOutcomes) result.putIntArray(SearchWire.ROUTE_OUTCOMES, batch.outcomes);
            RoutePayload.writeReply(result, job.input, routes);
            if (allowed.getAsBoolean()) {
                send(job.reply, job.id, SearchWire.ROUTE_PLANS, result);
                return;
            }
        } catch (IOException | IllegalArgumentException unavailable) {
            // A failed or oversized route is returned to Maps' normal planner.
        }
        if (!job.stopped()) send(job.reply, job.id, SearchWire.ERROR, new Bundle());
    }

    static EnumSet<RoutePlan.Mode> guidedModes(int kind, List<RoutePlan.Mode> modes, Bundle input) {
        EnumSet<RoutePlan.Mode> guided = EnumSet.noneOf(RoutePlan.Mode.class);
        if (kind == SearchWire.PLAN_NAVIGATION) {
            // Clients predating per-mode authorization requested driving guidance only.
            if (modes.contains(RoutePlan.Mode.DRIVING)) guided.add(RoutePlan.Mode.DRIVING);
        } else if (kind == SearchWire.PLAN_GUIDED_ROUTES) {
            String[] selected = input.getStringArray(SearchWire.NAVIGATION_MODES);
            if (selected == null || selected.length == 0 || selected.length > modes.size()) {
                throw new IllegalArgumentException("Invalid navigation modes");
            }
            for (String name : selected) {
                if (name == null) throw new IllegalArgumentException("Missing navigation mode");
                RoutePlan.Mode mode = RoutePlan.Mode.valueOf(name);
                if (!modes.contains(mode) || !guided.add(mode)) throw new IllegalArgumentException("Unexpected navigation mode");
            }
        } else if (SearchWire.rerouteProvider(kind) != null) {
            boolean driving = kind == SearchWire.REROUTE_AMAP_DRIVING || kind == SearchWire.REROUTE_BAIDU_DRIVING;
            if (modes.size() != 1 || driving != (modes.get(0) == RoutePlan.Mode.DRIVING)) {
                throw new IllegalArgumentException("Invalid reroute mode");
            }
            guided.add(modes.get(0));
        }
        return guided;
    }

    private List<RoutePlan> planMode(Provider provider, RoutePlan.Mode mode, Coordinates origin,
                                     Coordinates destination, SearchSettings.Profile profile,
                                     BooleanSupplier allowed, boolean guidance, boolean reroute, boolean reportOutcomes) throws IOException {
        MetroColorCatalog catalog = mode == RoutePlan.Mode.TRANSIT ? TransitLineColors.catalog(this) : null;
        boolean debug = Log.isLoggable(ROUTE_TAG, Log.DEBUG);
        String source = " provider=" + provider + " mode=" + mode;
        RoutePlanner planner = new RoutePlanner(debug ? (stage, candidates, accepted, statusCode) -> {
            Log.d(ROUTE_TAG, "provider-stage" + source + " stage=" + stage + " candidates=" + candidates
                    + " accepted=" + accepted + " code=" + statusCode);
        } : null, step -> catalog == null ? -1 : catalog.rgb(provider, step));
        try {
            List<RoutePlan> plans;
            if (reroute) plans = planner.reroute(provider, mode, origin, destination, profile.key, profile.signingKey, allowed);
            else plans = planner.planPreview(provider, mode, origin, destination, profile.key, profile.signingKey,
                    allowed, guidance, reportOutcomes);
            if (debug) Log.d(ROUTE_TAG, "provider-mode-result" + source + " count=" + plans.size());
            return plans;
        } catch (IOException | RuntimeException failure) {
            if (debug) Log.d(ROUTE_TAG, "provider-mode-failed" + source);
            throw failure;
        }
    }

    private PlaceAliasStore openResultAliases(boolean needed) {
        try {
            return needed ? new PlaceAliasStore(this) : null;
        } catch (SQLiteException unavailable) {
            // The search itself succeeded. These rows can still open their named coordinates.
            return null;
        }
    }

    private void fetchDetails(Request job, PlaceAliasStore.Alias alias, PlaceAliasStore.PlaceRef ref) {
        SearchSettings settings = new SearchSettings(this);
        try {
            SearchSettings.Profile profile = settings.load(ref.provider);
            if (profile == null || ref.provider.needsKey() && profile.key.isEmpty()) {
                send(job.reply, job.id, SearchWire.ERROR, new Bundle());
                return;
            }
            if (job.stopped()) return;
            Place place;
            if (ref.provider == Provider.OSM) {
                try (PlaceAliasStore store = new PlaceAliasStore(this)) {
                    place = store.osmCard(alias, ref.poiId);
                }
                if (place == null) throw new IOException("Missing OSM card");
            } else {
                place = new PlaceSearch().detail(ref.provider, ref.poiId, profile.key, profile.signingKey);
            }
            if (job.stopped()) return;
            // Forgetting this source while HTTPS is in flight must also stop delivery.
            SearchSettings.Profile current = settings.load(ref.provider);
            if (job.settingsAtSubmit != settingsVersion.get() || !settings.engines().searching()
                    || current == null || !profile.key.equals(current.key) || !profile.signingKey.equals(current.signingKey)
                    || place.provider != ref.provider || !ref.poiId.equals(place.id)) {
                send(job.reply, job.id, SearchWire.ERROR, new Bundle());
                return;
            }
            Bundle row = placeRow(place);
            row.putString(SearchWire.ID, ref.poiId);
            SearchWire.putDetails(row, place.details);
            SearchWire.putAlias(row, alias);
            if (ref.displayName != null) {
                // Search and detail APIs can use different labels for the same branch.
                row.putString(SearchWire.NAME, ref.displayName);
            } else {
                try (PlaceAliasStore store = new PlaceAliasStore(this)) {
                    store.fillMissingDisplayName(alias, place.name);
                } catch (SQLiteException unavailable) {
                    Log.w("MapsBridgeQuery", "Could not fill the local place name");
                }
            }
            if (!job.stopped()) send(job.reply, job.id, SearchWire.PLACE_DETAILS, row);
        } catch (IOException unavailable) {
            if (!job.stopped()) send(job.reply, job.id, SearchWire.ERROR, new Bundle());
        }
    }

    private static Bundle placeRow(Place place) {
        Bundle row = new Bundle();
        Coordinates geographic = place.coordinates.toWgs84();
        row.putDouble(SearchWire.LATITUDE, geographic.latitude);
        row.putDouble(SearchWire.LONGITUDE, geographic.longitude);
        row.putString(SearchWire.NAME, limit(place.name, SearchWire.MAX_NAME_CHARS));
        row.putString(SearchWire.ADDRESS, limit(place.address, 512));
        return row;
    }

    private static String cityAtCenter(PlaceSearch search, Provider provider, Coordinates center,
                                       SearchSettings.Profile profile, Request job) {
        int lat = (int) Math.floor(center.latitude * 1000);
        int lon = (int) Math.floor(center.longitude * 1000);
        CityHint cached = lastCity;
        if (cached != null && cached.provider == provider && cached.latitudeCell == lat
                && cached.longitudeCell == lon && SystemClock.elapsedRealtime() < cached.expires) {
            return cached.city;
        }
        String city;
        try {
            city = search.resolveSearchCity(provider, center, profile.key, profile.signingKey);
        } catch (IOException unavailable) {
            city = "";
        }
        if (!job.stopped() && settingsVersion.get() == job.settingsAtSubmit) {
            lastCity = new CityHint(provider, lat, lon, city);
        }
        return city;
    }

    private static boolean maySuggest(Request job, SearchSettings settings, Provider provider,
                                      SearchSettings.Profile original, boolean sharedCenter) throws IOException {
        if (job.stopped()) return false;
        if (!settings.suggestionsEnabled()) {
            error(job.reply, job.id, "服务商联想已关闭。", false);
            return false;
        }
        return stillConfigured(job, settings, provider, original, sharedCenter);
    }

    private static boolean mayContinueLocalSearch(Request job, SearchSettings settings, Provider provider,
                                                  SearchSettings.Profile original) throws IOException {
        return stillConfigured(job, settings, provider, original, true);
    }

    private static boolean maySupplement(Request job, SearchSettings settings, Provider provider,
                                         SearchSettings.Profile original) throws IOException {
        // The native request has a 16 s deadline. When earlier stages ran slowly, deliver
        // the regional matches we already have instead of spending the rest on enrichment.
        return SystemClock.elapsedRealtime() - job.createdAt < 8000
                && stillConfigured(job, settings, provider, original, false);
    }

    private static boolean stillConfigured(Request job, SearchSettings settings, Provider provider,
                                          SearchSettings.Profile original, boolean requiresNearby) throws IOException {
        if (job.stopped()) return false;
        SearchSettings.Engines engines = settings.engines();
        if (settingsVersion.get() == job.settingsAtSubmit && (!requiresNearby || settings.nearbyEnabled())
                && engines.searching() && engines.search() == provider) {
            SearchSettings.Profile current = settings.load(provider);
            if (current != null && current.city.equals(original.city) && current.key.equals(original.key)
                    && current.signingKey.equals(original.signingKey)) return !job.stopped();
        }
        job.cancelSearch();
        return false;
    }

    private static String limit(String value, int max) {
        return value.substring(0, Math.min(value.length(), max));
    }

    private static void error(Messenger reply, int request, String message, boolean settings) {
        Bundle data = new Bundle();
        data.putString(SearchWire.MESSAGE, message);
        data.putBoolean(SearchWire.SETTINGS, settings);
        send(reply, request, SearchWire.ERROR, data);
    }

    private static void send(Messenger reply, int request, int kind, Bundle data) {
        Message message = Message.obtain(null, kind, request, 0);
        message.setData(data);
        try {
            reply.send(message);
        } catch (RemoteException closed) {
            // The panel went away before the provider returned.
        }
    }

    @Override public void onDestroy() {
        submissions.close();
        suggestions.close();
        aliasLookups.close();
        placeDetails.close();
        routeQueries.close();
        routeWorkers.shutdownNow();
        super.onDestroy();
    }
}
