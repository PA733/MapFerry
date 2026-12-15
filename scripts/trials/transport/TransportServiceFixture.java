package com.ypemc.mapferry.ipc;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.util.Log;

import java.util.ArrayList;

/** Only included by the exercise builder. The late reply intentionally outlives a canceled request. */
final class TransportServiceFixture {
    private static final String TAG = "MapsBridgeQuery";

    static boolean handle(String query, int id, Messenger reply) {
        if ("广州塔".equals(query)) {
            Bundle error = new Bundle();
            error.putString(SearchWire.MESSAGE, "试验地点服务暂时不可用");
            Log.i(TAG, "transport-fixture-error");
            send(reply, SearchWire.ERROR, id, error);
            return true;
        }
        if (!"天安门".equals(query)) return false;

        Bundle row = new Bundle();
        row.putString(SearchWire.ID, "transport-exercise");
        row.putString(SearchWire.NAME, "天安门（延迟测试）");
        row.putString(SearchWire.ADDRESS, "北京市东长安街");
        row.putDouble(SearchWire.LATITUDE, 39.9087);
        row.putDouble(SearchWire.LONGITUDE, 116.3975);
        ArrayList<Bundle> rows = new ArrayList<>();
        rows.add(row);
        Bundle result = new Bundle();
        result.putString(SearchWire.SOURCE, "试验地点服务");
        result.putString(SearchWire.SCOPE, SearchClient.Scope.CITY.name());
        result.putParcelableArrayList(SearchWire.ROWS, rows);
        Log.i(TAG, "transport-fixture-delay");
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            Log.i(TAG, "transport-fixture-late-reply");
            send(reply, SearchWire.RESULTS, id, result);
        }, 5000);
        return true;
    }

    private static void send(Messenger reply, int kind, int id, Bundle data) {
        Message message = Message.obtain(null, kind, id, 0);
        message.setData(data);
        try {
            reply.send(message);
        } catch (RemoteException closed) {
            Log.i(TAG, "transport-fixture-reply-closed");
        }
    }
}
