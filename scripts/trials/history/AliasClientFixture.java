package cn.mapsbridge.ipc;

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
import android.os.Process;
import android.os.RemoteException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import dev.mapsbridge.core.PlaceDetails;
import dev.mapsbridge.core.Provider;

/** Isolated main-looper test with an in-process Messenger peer. No application or location access. */
public final class AliasClientFixture extends ContextWrapper implements SearchClient.AliasListener, SearchClient.DetailListener {
    private enum Reply { FOUND, LEGACY_FOUND, MISSING, ERROR, CANCEL, SILENT, WRONG_HIGH, WRONG_LOW, ZERO_HIGH, ZERO_LOW }
    private static final long HIGH = 0xfff123456789abcdL;
    private static final long LOW = 0xffffffffffffffffL;

    private final Reply reply;
    private final boolean details;
    private final Handler handler = new Handler(Looper.getMainLooper(), this::receive);
    private Runnable cancel;
    private int requests, cancellations, releases, notifications;

    private long requestHigh() {
        if (reply == Reply.MISSING) return 0x123456789abcdef0L;
        return reply == Reply.ZERO_HIGH ? 0 : HIGH;
    }

    private long requestLow() { return reply == Reply.ZERO_LOW ? 0 : LOW; }

    private AliasClientFixture(Reply reply, boolean details) {
        super(null);
        this.reply = reply;
        this.details = details;
    }

    @Override public Context getApplicationContext() { return this; }
    @Override public ContentResolver getContentResolver() { throw new SecurityException("fixture"); }

    @Override public boolean bindService(Intent target, ServiceConnection connection, int flags) {
        ComponentName peer = new ComponentName(SearchWire.MODULE, SearchWire.SERVICE);
        require(peer.equals(target.getComponent()));
        handler.post(() -> connection.onServiceConnected(peer, new Messenger(handler).getBinder()));
        return true;
    }

    @Override public void unbindService(ServiceConnection connection) { releases++; }

    private boolean receive(Message message) {
        if (message.what == SearchWire.CANCEL) {
            cancellations++;
            return true;
        }
        require(message.what == (details ? SearchWire.FETCH_ALIAS_DETAILS : SearchWire.RESOLVE_ALIAS));
        Bundle request = message.getData();
        require(request.size() == 2 && request.getLong(SearchWire.ALIAS_HIGH) == requestHigh()
                && request.getLong(SearchWire.ALIAS_LOW) == requestLow());
        requests++;
        if (reply == Reply.SILENT) return true; // Older service ignores this message kind.

        Messenger destination = message.replyTo;
        Message response = Message.obtain(null, SearchWire.ERROR, message.arg1, 0);
        if (reply != Reply.ERROR) {
            if (details) {
                response.what = reply == Reply.MISSING ? SearchWire.ALIAS_MISSING : SearchWire.PLACE_DETAILS;
                Bundle row = new Bundle();
                row.putString(SearchWire.ID, "public-fixture");
                row.putString(SearchWire.NAME, "广州塔");
                row.putString(SearchWire.ADDRESS, "阅江西路");
                row.putDouble(SearchWire.LATITUDE, 23.106);
                row.putDouble(SearchWire.LONGITUDE, 113.325);
                if (reply == Reply.FOUND) {
                    SearchWire.putDetails(row, new PlaceDetails("观景台", "020-00000000", "09:00–18:00", 4.5, 23,
                            Collections.singletonList("https://store.is.autonavi.com/fixture.jpg")));
                }
                SearchWire.putAlias(row, new PlaceAliasStore.Alias(reply == Reply.WRONG_HIGH ? HIGH ^ 1 : HIGH,
                        reply == Reply.WRONG_LOW ? LOW ^ 1 : LOW));
                if (response.what == SearchWire.PLACE_DETAILS) response.setData(row);
            } else {
                response.what = SearchWire.ALIAS_RESOLUTION;
                if (reply == Reply.LEGACY_FOUND) {
                    Bundle legacy = new Bundle();
                    legacy.putString(SearchWire.PROVIDER, Provider.BAIDU.name());
                    legacy.putString(SearchWire.ID, "public-fixture");
                    response.setData(legacy);
                } else {
                    response.setData(SearchWire.aliasResolution(reply == Reply.FOUND
                            ? new PlaceAliasStore.PlaceRef(Provider.BAIDU, "public-fixture", "广州塔") : null));
                }
            }
        }
        if (reply == Reply.CANCEL) cancel.run();
        try {
            destination.send(response);
        } catch (RemoteException error) {
            throw new AssertionError(error);
        }
        return true;
    }

    @Override public void onResolved(PlaceAliasStore.PlaceRef place) {
        notifications++;
        require(!details);
        if (reply == Reply.MISSING) require(place == null);
        else {
            require(place != null && place.provider == Provider.BAIDU && "public-fixture".equals(place.poiId));
            if (reply == Reply.LEGACY_FOUND) require(place.displayName == null);
            else require(reply == Reply.FOUND && "广州塔".equals(place.displayName));
        }
    }

    @Override public void onResult(SearchClient.Result place) {
        notifications++;
        require(details && (reply == Reply.FOUND || reply == Reply.LEGACY_FOUND)
                && place.alias.high == HIGH && place.alias.low == LOW
                && "public-fixture".equals(place.id) && "广州塔".equals(place.name) && "阅江西路".equals(place.address)
                && place.latitude == 23.106 && place.longitude == 113.325);
        if (reply == Reply.LEGACY_FOUND) require(place.details == PlaceDetails.EMPTY);
        else require("观景台".equals(place.details.category) && "020-00000000".equals(place.details.phone)
                && "09:00–18:00".equals(place.details.openingHours) && place.details.rating == 4.5
                && place.details.reviewCount == 23 && place.details.photoUrls.equals(
                        Collections.singletonList("https://store.is.autonavi.com/fixture.jpg")));
    }

    @Override public void onMissing() {
        notifications++;
        require(details && reply == Reply.MISSING);
    }

    @Override public void onUnavailable() {
        notifications++;
        require(reply == Reply.ERROR || reply == Reply.SILENT || requestHigh() == 0 || requestLow() == 0
                || (details && (reply == Reply.WRONG_HIGH || reply == Reply.WRONG_LOW)));
    }

    private static void require(boolean valid) {
        if (!valid) throw new AssertionError("Alias client control failed");
    }

    private static void checkWireBits() {
        Bundle data = new Bundle();
        require(SearchWire.readAlias(data) == null);
        data.putLong(SearchWire.ALIAS_HIGH, HIGH);
        require(SearchWire.readAlias(data) == null);
        data.putInt(SearchWire.ALIAS_LOW, -1);
        require(SearchWire.readAlias(data) == null);
        data.putLong(SearchWire.ALIAS_LOW, 0L);
        require(SearchWire.readAlias(data) == null);
        data.putLong(SearchWire.ALIAS_LOW, LOW);
        data.putString(SearchWire.ALIAS_HIGH, "fixture");
        require(SearchWire.readAlias(data) == null);
        data.putLong(SearchWire.ALIAS_HIGH, 0L);
        require(SearchWire.readAlias(data) == null);
        for (long high : new long[]{1, HIGH, Long.MIN_VALUE}) {
            for (long low : new long[]{1, LOW, Long.MIN_VALUE}) {
                SearchWire.putAlias(data, new PlaceAliasStore.Alias(high, low));
                PlaceAliasStore.Alias alias = SearchWire.readAlias(data);
                require(alias != null && alias.high == high && alias.low == low);
            }
        }
    }

    private static void checkSuggestionTickets() {
        SuggestionTickets tickets = new SuggestionTickets();
        long first = tickets.issue(Provider.AMAP, "public-fixture", "广州塔", 1);
        long second = tickets.issue(Provider.BAIDU, "public-fixture", "广州塔", 1);
        require(first != 0 && second != 0 && first != second);
        require(tickets.resolve(first, 1).provider == Provider.AMAP
                && tickets.resolve(second, 1).provider == Provider.BAIDU
                && "public-fixture".equals(tickets.resolve(second, 1).poiId));
        require(tickets.resolve(second, 2) == null && tickets.resolve(0, 1) == null
                && new SuggestionTickets().resolve(first, 1) == null);
        require(tickets.issue(Provider.BAIDU, "", "广州塔", 1) == 0);
        require(tickets.issue(Provider.AMAP, "id|other", "广州塔", 1) == 0);
        for (int i = 0; i < 100; i++) tickets.issue(Provider.AMAP, "fixed-" + i, "固定地点", 1);
        require(tickets.resolve(first, 1) == null && tickets.resolve(second, 1) == null);
        long recent = tickets.issue(Provider.BAIDU, "public-fixture", "广州塔", 1);
        tickets.clear();
        require(tickets.resolve(recent, 1) == null);
    }

    public static void main(String[] args) {
        try {
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
            checkWireBits();
            checkSuggestionTickets();
            SuggestionClientFixture home = new SuggestionClientFixture();
            home.start();
            List<AliasClientFixture> peers = new ArrayList<>();
            for (boolean details : new boolean[]{false, true}) {
                for (Reply reply : Reply.values()) {
                    if (!details && (reply == Reply.WRONG_HIGH || reply == Reply.WRONG_LOW)) continue;
                    AliasClientFixture peer = new AliasClientFixture(reply, details);
                    peers.add(peer);
                    peer.cancel = details ? SearchClient.fetchAliasDetails(peer, peer.requestHigh(), peer.requestLow(), peer)
                            : SearchClient.resolveAlias(peer, peer.requestHigh(), peer.requestLow(), peer);
                }
            }
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                home.verify();
                for (AliasClientFixture peer : peers) {
                    int calls = peer.requestHigh() == 0 || peer.requestLow() == 0 ? 0 : 1;
                    require(peer.requests == calls && peer.releases == calls);
                    require(peer.notifications == (peer.reply == Reply.CANCEL ? 0 : 1));
                    require(peer.cancellations == (peer.reply == Reply.CANCEL || peer.reply == Reply.SILENT ? 1 : 0));
                }
                System.out.println("OK alias-ipc " + Process.myPid());
                System.exit(0);
            }, 17_000);
            Looper.loop();
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
            System.exit(1);
        }
    }
}
