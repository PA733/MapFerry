package cn.mapsbridge.ipc;

import android.app.Service;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import cn.mapsbridge.ui.SearchSettings;
import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.MainlandRegion;
import dev.mapsbridge.core.Place;
import dev.mapsbridge.core.PlaceSearch;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.SearchException;

/** Only the target Maps app can perform searches using the module's settings. */
public final class SearchService extends Service {
    private final Messenger endpoint = new Messenger(new Handler(Looper.getMainLooper(), this::receive));
    // Slow autocomplete must not delay an explicit submit. Each queue coalesces edits per client.
    private final RequestQueue submissions = new RequestQueue();
    private final RequestQueue suggestions = new RequestQueue();
    private final RequestQueue aliasLookups = new RequestQueue();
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

    static void forgetSuggestionCity() { lastCity = null; }

    private static final class Request {
        final long createdAt = SystemClock.elapsedRealtime();
        final Messenger reply;
        final int id;
        final String query;
        final Bundle input;
        final int kind;
        volatile boolean cancelled;

        Request(Messenger reply, int id, String query, Bundle input, int kind) {
            this.reply = reply;
            this.id = id;
            this.query = query;
            this.input = input;
            this.kind = kind;
        }

        boolean stopped() {
            return cancelled || !reply.getBinder().isBinderAlive();
        }
    }

    @Override public IBinder onBind(Intent intent) { return endpoint.getBinder(); }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        stopSelf(startId);
        return START_NOT_STICKY;
    }

    private boolean receive(Message msg) {
        if (msg.replyTo == null || !isMapsUid(msg.sendingUid)) return true;
        Messenger reply = msg.replyTo;
        int request = msg.arg1;
        IBinder client = reply.getBinder();
        if (msg.what == SearchWire.CANCEL) {
            submissions.cancel(client, request);
            suggestions.cancel(client, request);
            aliasLookups.cancel(client, request);
            return true;
        }
        if (msg.what == SearchWire.RESOLVE_ALIAS || msg.what == SearchWire.FETCH_ALIAS_DETAILS) {
            RequestQueue queue = msg.what == SearchWire.RESOLVE_ALIAS ? aliasLookups : submissions;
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

    private boolean isMapsUid(int uid) {
        try {
            return uid == getPackageManager().getPackageUid(SearchWire.MAPS, 0);
        } catch (PackageManager.NameNotFoundException missing) {
            return false;
        }
    }

    private final class RequestQueue {
        private final ExecutorService worker = Executors.newSingleThreadExecutor();
        private final LinkedHashMap<IBinder, Request> pending = new LinkedHashMap<>();
        private Request active;
        private boolean draining;

        synchronized void enqueue(IBinder client, Request request) {
            if (worker.isShutdown()) return;
            if (active != null && active.reply.getBinder().equals(client)) active.cancelled = true;
            pending.put(client, request);
            if (!draining) {
                draining = true;
                worker.execute(this::drain);
            }
        }

        synchronized void cancel(IBinder client, int id) {
            Request queued = pending.get(client);
            if (queued != null && queued.id == id) pending.remove(client);
            if (active != null && active.id == id && active.reply.getBinder().equals(client)) active.cancelled = true;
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
            if (active != null) active.cancelled = true;
            worker.shutdownNow();
        }
    }

    private void search(Request job) {
        Messenger reply = job.reply;
        int request = job.id;
        String query = job.query;
        Bundle input = job.input;
        if (job.kind == SearchWire.RESOLVE_ALIAS || job.kind == SearchWire.FETCH_ALIAS_DETAILS) {
            PlaceAliasStore.Alias alias = SearchWire.readAlias(input);
            if (alias == null) {
                send(reply, request, SearchWire.ERROR, new Bundle());
                return;
            }
            PlaceAliasStore.PlaceRef ref;
            try (PlaceAliasStore store = new PlaceAliasStore(this)) {
                ref = store.resolve(alias.high, alias.low);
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
        SearchSettings settings = new SearchSettings(this);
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
        if (profile == null || profile.key.isEmpty()) {
            error(reply, request, "请先设置高德或百度作为地点来源。", true);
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
            if (job.stopped()) return;
            SearchClient.Scope scope;
            PlaceSearch search = new PlaceSearch();
            List<Place> places;
            if (suggesting) {
                if (center != null) {
                    if (!maySuggest(job, settings, provider, profile, true)) return;
                    city = suggestionCity(search, provider, center, profile, job);
                }
                if (!maySuggest(job, settings, provider, profile, center != null)) return;
                places = search.suggest(provider, city, center, query, profile.key, profile.signingKey);
                if (!maySuggest(job, settings, provider, profile, center != null)) return;
                scope = SearchClient.Scope.SUGGESTIONS;
            } else if (query.isEmpty()) {
                places = Collections.emptyList();
                scope = SearchClient.Scope.CONFIGURATION;
            } else if (!city.isEmpty()) {
                places = search.search(provider, city, query, profile.key, profile.signingKey,
                        () -> maySupplement(job, settings, provider, profile, false));
                scope = SearchClient.Scope.CITY;
            } else if (center != null) {
                places = search.searchNear(provider, center, query, profile.key, profile.signingKey);
                scope = SearchClient.Scope.NEARBY;
                if (places.isEmpty()) {
                    if (!mayContinueLocalSearch(job, settings, provider, profile)) return;
                    String currentCity;
                    try {
                        currentCity = search.resolveSearchCity(provider, center, profile.key, profile.signingKey);
                    } catch (IOException unavailable) {
                        // The configured key may allow POI searches but not reverse geocoding.
                        currentCity = "";
                    }
                    if (!currentCity.isEmpty()) {
                        if (!mayContinueLocalSearch(job, settings, provider, profile)) return;
                        places = search.search(provider, currentCity, query, profile.key, profile.signingKey,
                                () -> maySupplement(job, settings, provider, profile, true));
                        scope = SearchClient.Scope.CITY_AFTER_EMPTY_NEARBY;
                    }
                    if (places.isEmpty()) {
                        if (!mayContinueLocalSearch(job, settings, provider, profile)) return;
                        places = search.searchMainland(provider, query, profile.key, profile.signingKey);
                        scope = SearchClient.Scope.MAINLAND_AFTER_EMPTY_NEARBY;
                    }
                }
            } else {
                places = search.searchMainland(provider, query, profile.key, profile.signingKey);
                scope = SearchClient.Scope.MAINLAND;
            }
            if (job.stopped()) return;
            ArrayList<Bundle> rows = new ArrayList<>();
            List<Place> page = places.subList(0, Math.min(10, places.size()));
            boolean wantAliases = !suggesting && !query.isEmpty()
                    && (provider == Provider.AMAP || provider == Provider.BAIDU)
                    && input.getBoolean(SearchWire.WANT_ALIASES);
            boolean needStore = wantAliases && page.stream().anyMatch(p -> SearchWire.completeId(p.id));
            try (PlaceAliasStore store = needStore ? new PlaceAliasStore(this) : null) {
                for (Place place : page) {
                    if (job.stopped()) return;
                    Bundle row = placeRow(place);
                    if (scope == SearchClient.Scope.NEARBY) row.putDouble(SearchWire.DISTANCE, place.distanceMeters);
                    SearchWire.putPlaceId(row, place.provider, wantAliases && !needStore ? "" : place.id, store);
                    rows.add(row);
                }
            }
            if (job.stopped()) return;
            Bundle result = new Bundle();
            String region = city.isEmpty() ? "中国大陆" : city;
            if (scope == SearchClient.Scope.NEARBY) region = "附近";
            if (scope == SearchClient.Scope.CITY_AFTER_EMPTY_NEARBY) region = "所在城市";
            result.putString(SearchWire.SOURCE, (provider == Provider.AMAP ? "高德地图" : "百度地图") + " · " + region);
            result.putString(SearchWire.SCOPE, scope.name());
            result.putParcelableArrayList(SearchWire.ROWS, rows);
            if (!suggesting && Log.isLoggable("MapsBridgeQuery", Log.DEBUG)) {
                Log.d("MapsBridgeQuery", "provider=" + provider + " scope=" + scope + " count=" + rows.size());
            }
            send(reply, request, SearchWire.RESULTS, result);
        } catch (SearchException safe) {
            error(reply, request, safe.getMessage(), false);
        } catch (IOException | IllegalArgumentException failure) {
            error(reply, request, "暂时无法搜索地点，请重试。", false);
        }
    }

    private void fetchDetails(Request job, PlaceAliasStore.Alias alias, PlaceAliasStore.PlaceRef ref) {
        SearchSettings settings = new SearchSettings(this);
        try {
            SearchSettings.Profile profile = settings.load(ref.provider);
            if (profile == null || profile.key.isEmpty()) {
                send(job.reply, job.id, SearchWire.ERROR, new Bundle());
                return;
            }
            if (job.stopped()) return;
            Place place = new PlaceSearch().detail(ref.provider, ref.poiId, profile.key, profile.signingKey);
            if (job.stopped()) return;
            // Forgetting this source while HTTPS is in flight must also stop delivery.
            SearchSettings.Profile current = settings.load(ref.provider);
            if (current == null || !profile.key.equals(current.key) || !profile.signingKey.equals(current.signingKey)
                    || place.provider != ref.provider || !ref.poiId.equals(place.id)) {
                send(job.reply, job.id, SearchWire.ERROR, new Bundle());
                return;
            }
            Bundle row = placeRow(place);
            row.putString(SearchWire.ID, ref.poiId);
            SearchWire.putAlias(row, alias);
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
        row.putString(SearchWire.NAME, limit(place.name, 256));
        row.putString(SearchWire.ADDRESS, limit(place.address, 512));
        return row;
    }

    private static String suggestionCity(PlaceSearch search, Provider provider, Coordinates center,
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
        if (!job.stopped()) lastCity = new CityHint(provider, lat, lon, city);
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
                                         SearchSettings.Profile original, boolean requiresNearby) throws IOException {
        // The native request has a 16 s deadline. When earlier stages ran slowly, deliver
        // the regional matches we already have instead of spending the rest on enrichment.
        return SystemClock.elapsedRealtime() - job.createdAt < 8000
                && stillConfigured(job, settings, provider, original, requiresNearby);
    }

    private static boolean stillConfigured(Request job, SearchSettings settings, Provider provider,
                                          SearchSettings.Profile original, boolean requiresNearby) throws IOException {
        if (job.stopped()) return false;
        if ((!requiresNearby || settings.nearbyEnabled()) && settings.defaultProvider() == provider) {
            SearchSettings.Profile current = settings.load(provider);
            if (current != null && current.city.equals(original.city) && current.key.equals(original.key)
                    && current.signingKey.equals(original.signingKey)) return !job.stopped();
        }
        job.cancelled = true;
        error(job.reply, job.id, "地点搜索设置已更改，请重新搜索。", false);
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
        super.onDestroy();
    }
}
