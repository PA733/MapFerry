package com.ypemc.mapferry.ipc;

import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;

import java.util.ArrayList;
import java.util.List;

import com.ypemc.mapferry.core.Coordinates;

/** Issue two home candidates through Messenger, then select only the second one. */
final class SuggestionClientFixture extends ContextWrapper implements SearchClient.Listener {
    private final Handler peer = new Handler(Looper.getMainLooper(), this::receive);
    private final SearchClient client = new SearchClient(this, this);
    private boolean completed;

    SuggestionClientFixture() { super(null); }

    void start() { client.suggestWithAliases("公共地标", Coordinates.wgs84(23.106, 113.325)); }
    void verify() { require(completed); }

    @Override public Context getApplicationContext() { return this; }
    @Override public ContentResolver getContentResolver() { throw new SecurityException("fixture"); }

    @Override public boolean bindService(Intent target, ServiceConnection connection, int flags) {
        peer.post(() -> connection.onServiceConnected(new ComponentName(SearchWire.MODULE, SearchWire.SERVICE),
                new Messenger(peer).getBinder()));
        return true;
    }

    @Override public void unbindService(ServiceConnection connection) {}

    private boolean receive(Message request) {
        Bundle input = request.getData(), data = new Bundle();
        int kind;
        switch (request.what) {
            case SearchWire.CHECK_SUGGESTIONS -> {
                require(!input.containsKey(SearchWire.TEXT) && !input.containsKey(SearchWire.CENTER_LAT));
                kind = SearchWire.REQUEST_SUGGESTION_TEXT;
                data.putString(SearchWire.PROVIDER, "AMAP");
            }
            case SearchWire.SUGGEST -> {
                require(input.getBoolean(SearchWire.WANT_SUGGESTION_ALIASES) && !input.getBoolean(SearchWire.WANT_ALIASES));
                require(!input.containsKey(SearchWire.CENTER_LAT) && "公共地标".equals(input.getString(SearchWire.TEXT)));
                kind = SearchWire.RESULTS;
                ArrayList<Bundle> rows = new ArrayList<>();
                for (long ticket : new long[]{71, 72}) {
                    Bundle row = new Bundle();
                    SearchWire.putAlias(row, new PlaceAliasStore.Alias(0xfff123456789abcdL, ticket));
                    rows.add(row);
                }
                data.putParcelableArrayList(SearchWire.ROWS, rows);
            }
            case SearchWire.FETCH_ALIAS_DETAILS -> {
                PlaceAliasStore.Alias alias = SearchWire.readAlias(input);
                require(input.size() == 3 && input.getBoolean(SearchWire.OPENED_SUGGESTION));
                require(alias != null && alias.high == 0xfff123456789abcdL && alias.low == 72);
                kind = SearchWire.PLACE_DETAILS;
                SearchWire.putAlias(data, alias);
                data.putString(SearchWire.ID, "fixture");
                data.putString(SearchWire.NAME, "公开地标");
                data.putString(SearchWire.ADDRESS, "公开地址");
                data.putDouble(SearchWire.LATITUDE, 23.106);
                data.putDouble(SearchWire.LONGITUDE, 113.325);
            }
            default -> throw new AssertionError("Unexpected suggestion message");
        }
        Message response = Message.obtain(null, kind, request.arg1, 0);
        response.setData(data);
        try {
            request.replyTo.send(response);
        } catch (RemoteException error) {
            throw new AssertionError(error);
        }
        return true;
    }

    @Override public void onResults(String query, String label, List<SearchClient.Result> results) {
        require(results.size() == 2 && results.get(0).alias.low == 71 && results.get(1).alias.low == 72);
        client.close();
        PlaceAliasStore.Alias selected = results.get(1).alias;
        SearchClient.fetchAliasDetails(this, selected.high, selected.low, true, new SearchClient.DetailListener() {
            public void onMissing() { throw new AssertionError("Lost reserved ID"); }
            public void onUnavailable() { throw new AssertionError("Missed selection"); }
            public void onResult(SearchClient.Result row) {
                require(row.alias.high == selected.high && row.alias.low == selected.low && !completed);
                completed = true;
            }
        });
    }

    @Override public void onError(String query, String message, boolean needsSettings) {
        throw new AssertionError("Suggestion request failed");
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError("Unexpected suggestion selection");
    }
}
