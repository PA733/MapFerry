package com.ypemc.mapferry.ipc;

import android.os.Build;
import android.os.Bundle;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SharedMemory;
import android.system.ErrnoException;
import android.system.OsConstants;

import java.nio.ByteBuffer;
import java.util.function.Consumer;

import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.MarkerWindow;
import com.ypemc.mapferry.core.OsmVectorTile;
import com.ypemc.mapferry.core.RoadTile;
import com.ypemc.mapferry.core.RoutePlan;

/** Separate endpoint from search. Only a small descriptor travels through Binder. */
final class TileWire {
    static final String SERVICE = "com.ypemc.mapferry.ipc.TileService";
    static final int LOAD = 1, CANCEL = 2, IMAGE = 3, MISS = 4;
    static final int MAX_BYTES = 2 * 1024 * 1024;
    // A cold GeoXP view requests multiple zooms, sometimes more than 20 blocks.
    // This is an upper bound for the queue; each HTTP attempt is much shorter.
    static final int TIMEOUT_MS = 13_000;
    static final int MARKER_TIMEOUT_MS = 3200;
    static final int CAPACITY = 64;

    record Request(Provider provider, RoadTile tile, RoutePlan.Mode navigation, boolean separatePois,
                   Provider markers, MarkerWindow window) {
        Request(Provider provider, RoadTile tile, RoutePlan.Mode navigation) {
            this(provider, tile, navigation, false, null, null);
        }

        Request {
            if (!Provider.online(provider) || tile.zoom() < (provider == Provider.OSM ? OsmVectorTile.MIN_ZOOM : 12)
                    || !tile.mayBeMainland()) {
                throw new IllegalArgumentException();
            }
            if ((markers == null) != (window == null) || markers != null && (!markers.needsKey()
                    || navigation != null || !window.includes(tile) || tile.overview() != separatePois)) {
                throw new IllegalArgumentException("Invalid marker request");
            }
            if (separatePois && (provider != Provider.OSM || !tile.supportsMarkers() || navigation != null)) {
                throw new IllegalArgumentException("Invalid point layer");
            }
        }

        boolean markersOnly() { return markers != null && !separatePois; }

        Message message(int id, Messenger reply) {
            Message m = Message.obtain(null, LOAD, id, 0);
            m.replyTo = reply;
            Bundle b = m.getData();
            b.putString("source", provider.name());
            b.putInt("x", tile.x());
            b.putInt("y", tile.y());
            b.putInt("z", tile.zoom());
            if (navigation != null) b.putString("trip", navigation.name());
            if (separatePois) b.putBoolean("separatePois", true);
            if (markers != null) {
                b.putString("markers", markers.name());
                b.putInt("viewZ", window.center().zoom());
                b.putInt("viewX", window.center().x());
                b.putInt("viewY", window.center().y());
            }
            return m;
        }

        static Request read(Bundle b) {
            String trip = b.getString("trip");
            String markers = b.getString("markers");
            return new Request(Provider.valueOf(b.getString("source")),
                    new RoadTile(b.getInt("z", -1), b.getInt("x", -1), b.getInt("y", -1)),
                    trip == null ? null : RoutePlan.Mode.valueOf(trip), b.getBoolean("separatePois"),
                    markers == null ? null : Provider.valueOf(markers),
                    markers == null ? null : new MarkerWindow(new RoadTile(b.getInt("viewZ", -1),
                            b.getInt("viewX", -1), b.getInt("viewY", -1))));
        }
    }

    static void reply(Messenger target, int id, byte[] jpeg) {
        reply(target, id, jpeg, 0);
    }

    static void reply(Messenger target, int id, byte[] jpeg, int retryDelayMs) {
        if (Build.VERSION.SDK_INT >= 27 && jpeg != null && jpeg.length > 0 && jpeg.length <= MAX_BYTES) {
            try (SharedMemory image = SharedMemory.create("road-tile", jpeg.length)) {
                ByteBuffer out = image.mapReadWrite();
                try {
                    out.put(jpeg);
                } finally {
                    SharedMemory.unmap(out);
                }
                if (image.setProtect(OsConstants.PROT_READ)) {
                    target.send(Message.obtain(null, IMAGE, id, 0, image));
                    return;
                }
            } catch (ErrnoException | RuntimeException | RemoteException unavailable) {
                // A failed transfer is a cache miss. Never retry with an inline bitmap.
            }
        }
        try {
            target.send(Message.obtain(null, MISS, id, Math.max(0, retryDelayMs)));
        } catch (RemoteException | RuntimeException disconnected) {
            // The client also has an independent deadline.
        }
    }

    static void receive(Message message, Consumer<byte[]> callback) {
        byte[] bytes = null;
        if (Build.VERSION.SDK_INT >= 27 && message.obj instanceof SharedMemory image) {
            try (image) {
                if (callback != null && message.what == IMAGE && image.getSize() <= MAX_BYTES) {
                    ByteBuffer in = image.mapReadOnly();
                    try {
                        bytes = new byte[in.remaining()];
                        in.get(bytes);
                    } finally {
                        SharedMemory.unmap(in);
                    }
                }
            } catch (ErrnoException | RuntimeException unavailable) {
                bytes = null;
            }
        }
        if (callback != null) callback.accept(bytes);
    }

    private TileWire() {}
}
