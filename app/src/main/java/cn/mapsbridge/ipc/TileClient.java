package cn.mapsbridge.ipc;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

import dev.mapsbridge.core.Provider;
import dev.mapsbridge.core.RoadTile;
import dev.mapsbridge.core.RoutePlan;

/** One binding for the visible map. All state is confined to its tile dispatcher. */
public final class TileClient implements AutoCloseable {
    private final Context context;
    private final Handler worker;
    private final Messenger reply;
    private final Map<Integer, Waiting> pending = new LinkedHashMap<>();
    private int sequence;
    private Connection connection;
    private Messenger service;

    public TileClient(Context context, Handler worker) {
        this.context = context.getApplicationContext();
        this.worker = worker;
        reply = new Messenger(new Handler(worker.getLooper(), message -> {
            Waiting job = pending.remove(message.arg1);
            if (job != null) worker.removeCallbacks(job);
            TileWire.receive(message, job == null ? null : job.callback);
            return true;
        }));
    }

    public void load(Provider provider, RoadTile tile, RoutePlan.Mode navigation, Consumer<byte[]> callback) {
        if (pending.size() >= TileWire.CAPACITY) {
            callback.accept(null);
            return;
        }
        Waiting job = new Waiting(++sequence, new TileWire.Request(provider, tile, navigation), callback);
        pending.put(job.id, job);
        worker.postDelayed(job, TileWire.TIMEOUT_MS);
        if (service != null) {
            job.send();
        } else if (connection == null) {
            connection = new Connection();
            try {
                Intent target = new Intent().setClassName(SearchWire.MODULE, TileWire.SERVICE);
                if (!context.bindService(target, connection, Context.BIND_AUTO_CREATE)) close();
            } catch (RuntimeException unavailable) {
                close();
            }
        }
    }

    private final class Waiting implements Runnable {
        final int id;
        final TileWire.Request request;
        final Consumer<byte[]> callback;

        Waiting(int id, TileWire.Request request, Consumer<byte[]> callback) {
            this.id = id;
            this.request = request;
            this.callback = callback;
        }

        void send() {
            try {
                service.send(request.message(id, reply));
            } catch (RemoteException | RuntimeException lost) {
                close();
            }
        }

        @Override public void run() {
            if (pending.remove(id) != this) return;
            worker.removeCallbacks(this);
            if (service != null) {
                Message cancel = Message.obtain(null, TileWire.CANCEL, id, 0);
                cancel.replyTo = reply;
                try {
                    service.send(cancel);
                } catch (RemoteException | RuntimeException lost) {
                    // Servers also discard expired requests.
                }
            }
            callback.accept(null);
        }
    }

    private final class Connection implements ServiceConnection {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            worker.post(() -> {
                if (connection != this) return;
                service = new Messenger(binder);
                for (Waiting job : new ArrayList<>(pending.values())) {
                    if (connection != this) break;
                    job.send();
                }
            });
        }

        private void lost() {
            worker.post(() -> { if (connection == this) close(); });
        }

        @Override public void onServiceDisconnected(ComponentName name) { lost(); }
        @Override public void onBindingDied(ComponentName name) { lost(); }
        @Override public void onNullBinding(ComponentName name) { lost(); }
    }

    public void cancelAll() {
        for (Waiting job : new ArrayList<>(pending.values())) job.run();
    }

    @Override public void close() {
        Connection old = connection;
        connection = null;
        cancelAll();
        service = null;
        if (old != null) {
            try {
                context.unbindService(old);
            } catch (IllegalArgumentException | SecurityException notBound) {
                // Binding may have failed before the connection was registered.
            }
        }
    }
}
