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

import java.util.ArrayList;
import java.util.List;

import dev.mapsbridge.core.Coordinates;

/** One connection per active Maps search request. Call on the main thread. */
public final class SearchClient implements AutoCloseable {
    public enum Scope { UNKNOWN, CONFIGURATION, CITY, MAINLAND, NEARBY, CITY_AFTER_EMPTY_NEARBY, MAINLAND_AFTER_EMPTY_NEARBY, SUGGESTIONS }

    public interface Listener {
        void onResults(String query, String providerLabel, List<Result> places);
        default void onResults(String query, String providerLabel, Scope scope, List<Result> places) {
            onResults(query, providerLabel, places);
        }
        void onError(String query, String message, boolean needsSettings);
    }

    public static final class Result {
        public final String id, name, address;
        /** Geographic WGS84 point, in degrees, for the native Maps place model. */
        public final double latitude, longitude;
        /** Straight-line metres from the submitted center for NEARBY hits only, otherwise NaN. */
        public final double distanceMeters;

        private Result(Bundle row) {
            this(row.getString(SearchWire.ID), row.getString(SearchWire.NAME), row.getString(SearchWire.ADDRESS),
                    row.getDouble(SearchWire.LATITUDE, Double.NaN), row.getDouble(SearchWire.LONGITUDE, Double.NaN),
                    row.getDouble(SearchWire.DISTANCE, Double.NaN));
        }

        public Result(String id, String name, String address, double latitude, double longitude, double distanceMeters) {
            this.id = id;
            this.name = name;
            this.address = address;
            this.latitude = latitude;
            this.longitude = longitude;
            this.distanceMeters = distanceMeters;
        }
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
        issue(query, center, false);
    }

    /** Only call for an edit in a confirmed mainland Maps window. The initial check carries no input. */
    public void suggest(String query, Coordinates confirmedMainlandCenter) {
        if (closed) return;
        if (query.trim().isEmpty() || confirmedMainlandCenter == null
                || confirmedMainlandCenter.crs != Coordinates.Crs.WGS84) {
            cancelPending();
            listener.onError(query, "当前位置无法使用服务商联想。", false);
            return;
        }
        issue(query, confirmedMainlandCenter, true);
    }

    private void issue(String query, Coordinates center, boolean suggestion) {
        if (closed) return;
        cancelPending();
        suggesting = suggestion;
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
            if (pendingQuery != null) sendPending(false);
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
        if (closed || pendingQuery == null || msg.arg1 != generation) return true;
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
        if (endpoint != null && pendingQuery != null) {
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
    }

    @Override public void close() {
        closed = true;
        cancelPending();
        release();
    }
}
