package cn.mapsbridge.ipc;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import dev.mapsbridge.core.Coordinates;
import dev.mapsbridge.core.PlaceDetails;
import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoutePlan;

/** One connection per active Maps search request. Call on the main thread. */
public final class SearchClient implements AutoCloseable {
    public enum Scope { UNKNOWN, CONFIGURATION, CITY, MAINLAND, NEARBY, CITY_AFTER_EMPTY_NEARBY, MAINLAND_AFTER_EMPTY_NEARBY, SUGGESTIONS, MAINLAND_WITH_CITY_BIAS }

    public interface Listener {
        void onResults(String query, String providerLabel, List<Result> places);
        default void onResults(String query, String providerLabel, Scope scope, List<Result> places) {
            onResults(query, providerLabel, places);
        }
        void onError(String query, String message, boolean needsSettings);
    }

    public interface RouteListener {
        void onRoutes(List<RoutePlan> routes);
        /** Each entry identifies a requested mode with no usable plan in a completed preview. */
        default void onRoutes(List<RoutePlan> routes, Map<RoutePlan.Mode, Integer> issues) {
            onRoutes(routes);
        }
        void onUnavailable();
    }

    public static final int NO_ROUTES = SearchWire.ROUTE_NO_ROUTES;
    public static final int QUERY_FAILED = SearchWire.ROUTE_QUERY_FAILED;

    public interface AliasListener {
        /** A null place is an authoritative miss in the local registry. */
        void onResolved(PlaceAliasStore.PlaceRef place);
        void onUnavailable();
    }

    public interface DetailListener {
        void onResult(Result place);
        /** Only a confirmed absence of the complete pair in the local registry. */
        void onMissing();
        void onUnavailable();
    }

    public static final class Result {
        public final String id, name, address;
        /** Optional information from the exact provider ID in an opened card. */
        public final PlaceDetails details;
        private final long suggestionTicket;
        /** Populated only when this result was issued a durable alias. */
        public final PlaceAliasStore.Alias alias;
        /** Geographic WGS84 point, in degrees, for the native Maps place model. */
        public final double latitude, longitude;
        /** Straight-line metres from the submitted center for NEARBY hits only, otherwise NaN. */
        public final double distanceMeters;

        private Result(Bundle row) {
            this(row.getString(SearchWire.ID), row.getString(SearchWire.NAME), row.getString(SearchWire.ADDRESS),
                    row.getDouble(SearchWire.LATITUDE, Double.NaN), row.getDouble(SearchWire.LONGITUDE, Double.NaN),
                    row.getDouble(SearchWire.DISTANCE, Double.NaN), SearchWire.readAlias(row), SearchWire.readDetails(row),
                    row.getLong(SearchWire.SUGGESTION_TICKET));
        }

        public Result(String id, String name, String address, double latitude, double longitude, double distanceMeters) {
            this(id, name, address, latitude, longitude, distanceMeters, null);
        }

        private Result(String id, String name, String address, double latitude, double longitude,
                       double distanceMeters, PlaceAliasStore.Alias alias) {
            this(id, name, address, latitude, longitude, distanceMeters, alias, PlaceDetails.EMPTY, 0);
        }

        private Result(String id, String name, String address, double latitude, double longitude,
                       double distanceMeters, PlaceAliasStore.Alias alias, PlaceDetails details, long suggestionTicket) {
            this.id = id;
            this.name = name;
            this.address = address;
            this.latitude = latitude;
            this.longitude = longitude;
            this.distanceMeters = distanceMeters;
            this.alias = alias;
            this.details = details;
            this.suggestionTicket = suggestionTicket;
        }

        public boolean hasSuggestionTicket() { return suggestionTicket != 0; }
    }

    private static final String UNAVAILABLE = "无法连接地点搜索。请打开地点来源设置后重试。";
    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper(), this::receive);
    private final Messenger replies = new Messenger(main);
    private final Runnable bindingTimeout = this::connectionFailed;
    private Connection connection;
    private Messenger endpoint;
    private String pendingQuery;
    private Coordinates pendingCenter;
    private boolean suggesting;
    private String suggestionProvider;
    private boolean wantAliases;
    private Consumer<Message> singleReply;
    private int singleKind;
    private Bundle singleInput;
    private int replyTimeout;
    private int generation;
    private boolean closed;

    public SearchClient(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    /** Empty text asks only for the configured provider and city. */
    public void search(String query) {
        search(query, null);
    }

    /** The fix stays in Maps until the module confirms that this search can use it. */
    public void search(String query, Coordinates center) {
        issue(query, center, false, false);
    }

    /** Request durable aliases for formal results whose full provider ID fits the search wire. */
    public void searchWithAliases(String query, Coordinates center) {
        issue(query, center, false, true);
    }

    /** Local lookup by both alias halves. The result may carry a previously received provider name. */
    public static Runnable resolveAlias(Context context, long high, long low, AliasListener callback) {
        if (callback == null) throw new IllegalArgumentException("Missing alias listener");
        return requestAlias(context, high, low, SearchWire.RESOLVE_ALIAS, msg -> {
            if (msg == null || msg.what != SearchWire.ALIAS_RESOLUTION) {
                callback.onUnavailable();
                return;
            }
            PlaceAliasStore.PlaceRef ref;
            try {
                ref = SearchWire.readResolution(msg.getData());
            } catch (IllegalArgumentException invalidReply) {
                callback.onUnavailable();
                return;
            }
            callback.onResolved(ref);
        });
    }

    /** Persist only a user-selected home suggestion. All other candidates stay ephemeral. */
    public static Runnable registerSuggestion(Context context, Result selected, Consumer<PlaceAliasStore.Alias> callback) {
        long ticket = selected == null ? 0 : selected.suggestionTicket;
        Bundle input = null;
        if (ticket != 0) {
            input = new Bundle();
            input.putLong(SearchWire.SUGGESTION_TICKET, ticket);
        }
        return singleRequest(context, SearchWire.SELECT_SUGGESTION, input, 6000, msg -> {
            PlaceAliasStore.Alias alias = null;
            if (msg != null && msg.what == SearchWire.SUGGESTION_ALIAS
                    && msg.getData().getLong(SearchWire.SUGGESTION_TICKET) == ticket) {
                alias = SearchWire.readAlias(msg.getData());
            }
            callback.accept(alias != null && PlaceAliasStore.hasAliasPrefix(alias.high) ? alias : null);
        });
    }

    /** Call on the main thread for a user-opened provider place in a confirmed mainland window. */
    public static Runnable fetchAliasDetails(Context context, long high, long low, DetailListener callback) {
        if (callback == null) throw new IllegalArgumentException("Missing detail listener");
        return requestAlias(context, high, low, SearchWire.FETCH_ALIAS_DETAILS, msg -> {
            if (msg != null && msg.what == SearchWire.ALIAS_MISSING) {
                callback.onMissing();
                return;
            }
            if (msg != null && msg.what == SearchWire.PLACE_DETAILS) {
                Result place = new Result(msg.getData());
                if (place.alias != null && place.alias.high == high && place.alias.low == low
                        && SearchWire.completeId(place.id) && place.name != null && !place.name.trim().isEmpty()
                        && place.address != null && place.latitude >= -90 && place.latitude <= 90
                        && place.longitude >= -180 && place.longitude <= 180) {
                    callback.onResult(place);
                    return;
                }
            }
            callback.onUnavailable();
        });
    }

    private static Runnable requestAlias(Context context, long high, long low, int kind, Consumer<Message> reply) {
        Bundle data = new Bundle();
        data.putLong(SearchWire.ALIAS_HIGH, high);
        data.putLong(SearchWire.ALIAS_LOW, low);
        // A zero half cannot be a local alias.
        return singleRequest(context, kind, high == 0 || low == 0 ? null : data,
                kind == SearchWire.FETCH_ALIAS_DETAILS ? 16_000 : 6000, reply);
    }

    /** Start/cancel on the main thread for an explicit two-endpoint route preview. */
    public static Runnable planRoute(Context context, RoutePlan.Mode mode, Coordinates origin,
                                     Coordinates destination, RouteListener callback) {
        return planRoutes(context, Collections.singletonList(mode), origin, destination, callback);
    }

    /** Plan every requested mode against one saved source and publish a single ordered reply. */
    public static Runnable planRoutes(Context context, List<RoutePlan.Mode> modes, Coordinates origin,
                                      Coordinates destination, RouteListener callback) {
        return planRoutes(context, modes, origin, destination, false, callback);
    }

    public static Runnable planRoutes(Context context, List<RoutePlan.Mode> modes, Coordinates origin,
                                      Coordinates destination, boolean navigationRequested, RouteListener callback) {
        return planRoutes(context, modes, origin, destination, navigationRequested
                ? Collections.singleton(RoutePlan.Mode.DRIVING) : Collections.emptySet(), callback);
    }

    public static Runnable planRoutes(Context context, List<RoutePlan.Mode> modes, Coordinates origin,
                                      Coordinates destination, Set<RoutePlan.Mode> navigationModes, RouteListener callback) {
        EnumSet<RoutePlan.Mode> guided = EnumSet.noneOf(RoutePlan.Mode.class);
        guided.addAll(navigationModes);
        if (modes != null) guided.retainAll(modes);
        int kind = SearchWire.PLAN_ROUTE;
        if (!guided.isEmpty()) {
            // An older service understands the original driving-only navigation operation.
            kind = guided.equals(EnumSet.of(RoutePlan.Mode.DRIVING)) ? SearchWire.PLAN_NAVIGATION : SearchWire.PLAN_GUIDED_ROUTES;
        }
        return requestRoutes(context, kind, modes, origin, destination, guided, callback);
    }

    /** Bind the request to the provider of the selected trip before any location leaves the module. */
    public static Runnable rerouteDrive(Context context, Provider provider, Coordinates origin, Coordinates destination,
                                        RouteListener callback) {
        return reroute(context, provider, RoutePlan.Mode.DRIVING, origin, destination, callback);
    }

    public static Runnable reroute(Context context, Provider provider, RoutePlan.Mode mode, Coordinates origin,
                                   Coordinates destination, RouteListener callback) {
        if ((provider != Provider.AMAP && provider != Provider.BAIDU) || mode == null) {
            callback.onUnavailable();
            return () -> {};
        }
        int kind = mode == RoutePlan.Mode.DRIVING
                ? (provider == Provider.AMAP ? SearchWire.REROUTE_AMAP_DRIVING : SearchWire.REROUTE_BAIDU_DRIVING)
                : (provider == Provider.AMAP ? SearchWire.REROUTE_AMAP_NON_DRIVING : SearchWire.REROUTE_BAIDU_NON_DRIVING);
        return requestRoutes(context, kind, Collections.singletonList(mode), origin, destination,
                Collections.singleton(mode), callback);
    }

    private static Runnable requestRoutes(Context context, int operation, List<RoutePlan.Mode> modes,
                                          Coordinates origin, Coordinates destination, Set<RoutePlan.Mode> guided,
                                          RouteListener callback) {
        if (callback == null) throw new IllegalArgumentException("Missing route listener");
        List<RoutePlan.Mode> requested = modes == null ? Collections.emptyList() : new ArrayList<>(modes);
        String[] names = new String[requested.size()];
        Provider required = SearchWire.rerouteProvider(operation);
        Bundle data = null;
        if (!requested.isEmpty() && requested.size() <= RoutePlan.Mode.values().length
                && !requested.contains(null) && new HashSet<>(requested).size() == requested.size()
                && origin != null && destination != null
                && origin.crs == Coordinates.Crs.WGS84 && destination.crs == Coordinates.Crs.WGS84) {
            data = new Bundle();
            for (int i = 0; i < names.length; i++) names[i] = requested.get(i).name();
            data.putStringArray(SearchWire.ROUTE_MODES, names);
            if (required == null) data.putBoolean(SearchWire.WANT_ROUTE_OUTCOMES, true);
            if (operation == SearchWire.PLAN_GUIDED_ROUTES) {
                data.putStringArray(SearchWire.NAVIGATION_MODES, guided.stream().map(Enum::name).toArray(String[]::new));
            }
            data.putInt(SearchWire.MAX_ROUTE_FORMAT, RoutePayload.CURRENT_FORMAT);
            data.putDoubleArray(SearchWire.ROUTE_ENDPOINTS, new double[]{origin.latitude, origin.longitude,
                    destination.latitude, destination.longitude});
        }
        return singleRequest(context, operation, data, SearchWire.ROUTE_TIMEOUT_MS, msg -> {
            if (msg == null || msg.what != SearchWire.ROUTE_PLANS) {
                callback.onUnavailable();
                return;
            }
            List<RoutePlan> routes;
            Map<RoutePlan.Mode, Integer> issues = null;
            try {
                Bundle result = msg.getData();
                if (!Arrays.equals(names, result.getStringArray(SearchWire.ROUTE_MODES))) {
                    throw new IOException("Incomplete route reply");
                }
                routes = RoutePayload.readReply(result, requested);
                if (result.containsKey(SearchWire.ROUTE_OUTCOMES)) {
                    if (required != null) throw new IOException("Unexpected reroute outcomes");
                    issues = readIssues(result.getIntArray(SearchWire.ROUTE_OUTCOMES), requested, routes);
                }
                if (required != null) {
                    for (RoutePlan plan : routes) {
                        if (plan.provider != required) throw new IOException("Reroute source changed");
                    }
                }
            } catch (IOException | RuntimeException invalidReply) {
                callback.onUnavailable();
                return;
            }
            if (issues == null) callback.onRoutes(routes);
            else callback.onRoutes(routes, issues);
        });
    }

    private static Map<RoutePlan.Mode, Integer> readIssues(int[] outcomes, List<RoutePlan.Mode> requested,
                                                           List<RoutePlan> routes) throws IOException {
        if (outcomes == null || outcomes.length != requested.size()) throw new IOException("Incomplete route outcomes");
        EnumSet<RoutePlan.Mode> available = EnumSet.noneOf(RoutePlan.Mode.class);
        for (RoutePlan route : routes) available.add(route.mode);
        EnumMap<RoutePlan.Mode, Integer> issues = new EnumMap<>(RoutePlan.Mode.class);
        for (int i = 0; i < outcomes.length; i++) {
            RoutePlan.Mode mode = requested.get(i);
            int outcome = outcomes[i];
            if (outcome < QUERY_FAILED || outcome > 999999
                    || (outcome == SearchWire.ROUTE_AVAILABLE) != available.contains(mode)) {
                throw new IOException("Invalid route outcome");
            }
            if (outcome != SearchWire.ROUTE_AVAILABLE) issues.put(mode, outcome);
        }
        return Collections.unmodifiableMap(issues);
    }

    private static Runnable singleRequest(Context context, int kind, Bundle data, int timeout,
                                          Consumer<Message> reply) {
        SearchClient client = new SearchClient(context, null);
        client.singleReply = reply;
        client.singleKind = kind;
        client.singleInput = data;
        client.replyTimeout = timeout;
        client.generation++;
        client.main.post(data == null ? client::connectionFailed : client::connect);
        return client::close;
    }

    /** Only call for an edit in a confirmed mainland Maps window. The initial check carries no input. */
    public void suggest(String query, Coordinates confirmedMainlandCenter) {
        suggest(query, confirmedMainlandCenter, false);
    }

    /** Home search only. A durable alias is issued separately on selection. */
    public void suggestWithAliases(String query, Coordinates confirmedMainlandCenter) {
        suggest(query, confirmedMainlandCenter, true);
    }

    private void suggest(String query, Coordinates confirmedMainlandCenter, boolean tickets) {
        if (closed) return;
        if (query.trim().isEmpty() || confirmedMainlandCenter == null
                || confirmedMainlandCenter.crs != Coordinates.Crs.WGS84) {
            cancelPending();
            listener.onError(query, "当前位置无法使用服务商联想。", false);
            return;
        }
        issue(query, confirmedMainlandCenter, true, tickets);
    }

    private void issue(String query, Coordinates center, boolean suggestion, boolean aliases) {
        if (closed) return;
        cancelPending();
        suggesting = suggestion;
        wantAliases = aliases;
        pendingQuery = query;
        pendingCenter = center != null && center.crs == Coordinates.Crs.WGS84 && !query.trim().isEmpty()
                ? center : null;
        generation++;
        if (query.codePointCount(0, query.length()) > SearchWire.MAX_CHARS) {
            pendingQuery = null;
            pendingCenter = null;
            listener.onError(query, "关键词最多可输入 80 个字。", false);
            return;
        }
        connect();
    }

    private void connect() {
        if (closed) return;
        if (endpoint != null) {
            sendPending(false);
        } else if (connection == null) {
            connection = new Connection();
            // A user-configured source grants Maps this URI. Taking it keeps the module visible
            // for explicit service binding after reboot, without changing the Maps manifest.
            try {
                context.getContentResolver().takePersistableUriPermission(SourceAccess.CURRENT,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException noGrantYet) {
                // Some hosts can bind directly. Otherwise the panel offers the settings entry.
            }
            Intent target = new Intent("cn.mapsbridge.action.QUERY_PLACES")
                    .setClassName(SearchWire.MODULE, SearchWire.SERVICE);
            try {
                if (context.bindService(target, connection, Context.BIND_AUTO_CREATE)) {
                    main.postDelayed(bindingTimeout, 6000);
                } else {
                    connectionFailed();
                }
            } catch (SecurityException | IllegalArgumentException failure) {
                connectionFailed();
            }
        }
    }

    private final class Connection implements ServiceConnection {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            if (this != connection) return;
            main.removeCallbacks(bindingTimeout);
            endpoint = new Messenger(binder);
            if (singleReply != null) {
                // Older services ignore unknown requests. Report unavailable if they never reply.
                main.postDelayed(bindingTimeout, replyTimeout);
                Message msg = Message.obtain(null, singleKind, generation, 0);
                msg.replyTo = replies;
                msg.setData(singleInput);
                singleInput = null;
                try {
                    endpoint.send(msg);
                } catch (RemoteException unavailable) {
                    connectionFailed();
                }
            } else if (pendingQuery != null) {
                sendPending(false);
            }
        }

        @Override public void onServiceDisconnected(ComponentName name) { failed(); }
        @Override public void onBindingDied(ComponentName name) { failed(); }
        @Override public void onNullBinding(ComponentName name) { failed(); }

        private void failed() {
            if (this == connection) connectionFailed();
        }
    }

    private void sendPending(boolean sendCenter) {
        int kind = sendCenter ? SearchWire.QUERY_WITH_CENTER : SearchWire.QUERY;
        if (suggesting) kind = SearchWire.CHECK_SUGGESTIONS;
        send(kind, sendCenter);
    }

    private void send(int kind, boolean sendCenter) {
        if (closed || pendingQuery == null) return;
        Message msg = Message.obtain(null, kind, generation, 0);
        msg.replyTo = replies;
        Bundle data = new Bundle();
        if (kind != SearchWire.CHECK_SUGGESTIONS) data.putString(SearchWire.TEXT, pendingQuery);
        if (kind == SearchWire.SUGGEST) data.putString(SearchWire.PROVIDER, suggestionProvider);
        if (wantAliases && !suggesting) data.putBoolean(SearchWire.WANT_ALIASES, true);
        if (wantAliases && kind == SearchWire.SUGGEST) data.putBoolean(SearchWire.WANT_SUGGESTION_TICKETS, true);
        data.putBoolean(SearchWire.CENTER_AVAILABLE, pendingCenter != null);
        if (sendCenter && pendingCenter != null) {
            data.putDouble(SearchWire.CENTER_LAT, pendingCenter.latitude);
            data.putDouble(SearchWire.CENTER_LON, pendingCenter.longitude);
            pendingCenter = null;
        }
        msg.setData(data);
        try {
            endpoint.send(msg);
        } catch (RemoteException unreachable) {
            connectionFailed();
        }
    }

    private boolean receive(Message msg) {
        if (closed || msg.arg1 != generation) return true;
        if (singleReply != null) {
            Consumer<Message> callback = singleReply;
            singleReply = null;
            close();
            callback.accept(msg);
            return true;
        }
        if (pendingQuery == null) return true;
        String query = pendingQuery;
        Bundle data = msg.getData();
        if (msg.what == SearchWire.REQUEST_SUGGESTION_TEXT && suggesting && endpoint != null) {
            suggestionProvider = data.getString(SearchWire.PROVIDER);
            send(SearchWire.SUGGEST, data.getBoolean(SearchWire.CENTER_AVAILABLE));
            pendingCenter = null;
        } else if (msg.what == SearchWire.REQUEST_CENTER && !suggesting) {
            if (endpoint != null && pendingCenter != null) sendPending(true);
        } else if (msg.what == SearchWire.RESULTS) {
            ArrayList<Bundle> rows = data.getParcelableArrayList(SearchWire.ROWS);
            List<Result> matches = new ArrayList<>();
            if (rows != null) for (Bundle row : rows) matches.add(new Result(row));
            pendingQuery = null;
            pendingCenter = null;
            Scope scope;
            try {
                scope = Scope.valueOf(data.getString(SearchWire.SCOPE, "UNKNOWN"));
            } catch (IllegalArgumentException unknownScope) {
                scope = Scope.UNKNOWN;
            }
            listener.onResults(query, data.getString(SearchWire.SOURCE), scope, matches);
        } else if (msg.what == SearchWire.ERROR) {
            pendingQuery = null;
            pendingCenter = null;
            listener.onError(query, data.getString(SearchWire.MESSAGE), data.getBoolean(SearchWire.SETTINGS));
        }
        return true;
    }

    private void connectionFailed() {
        if (singleReply != null) {
            Consumer<Message> callback = singleReply;
            close();
            callback.accept(null);
            return;
        }
        release();
        String query = pendingQuery;
        pendingQuery = null;
        pendingCenter = null;
        if (!closed && query != null) listener.onError(query, UNAVAILABLE, true);
    }

    private void release() {
        main.removeCallbacks(bindingTimeout);
        Connection old = connection;
        connection = null;
        endpoint = null;
        if (old != null) {
            try {
                context.unbindService(old);
            } catch (IllegalArgumentException notRegistered) {
                // bindService may reject the explicit component before registering the connection.
            }
        }
    }

    /** Stop any previous edit immediately; the binding can be reused for the next debounced query. */
    public void cancelPending() {
        if (endpoint != null && (pendingQuery != null || singleReply != null)) {
            Message cancel = Message.obtain(null, SearchWire.CANCEL, generation, 0);
            cancel.replyTo = replies;
            try {
                endpoint.send(cancel);
            } catch (RemoteException disconnected) {
                // No reachable service to cancel.
            }
        }
        pendingQuery = null;
        pendingCenter = null;
        suggestionProvider = null;
        singleReply = null;
        singleInput = null;
    }

    @Override public void close() {
        closed = true;
        cancelPending();
        release();
    }
}
