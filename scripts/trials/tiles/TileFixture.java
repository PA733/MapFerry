package com.ypemc.mapferry.ipc;

import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Parcel;
import android.os.SharedMemory;
import android.system.OsConstants;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.Arrays;

import com.ypemc.mapferry.ui.SearchSettings;
import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoadTile;
import com.ypemc.mapferry.core.RoutePlan;
import com.ypemc.mapferry.core.StaticRoadMap;

/** Android bitmap and IPC tests in an isolated process. No provider, user or Maps data. */
public final class TileFixture extends ContextWrapper {
    private static final RoadTile CELL = new RoadTile(14, 13489, 6208);
    private static final ComponentName SERVICE = new ComponentName(SearchWire.MODULE, TileWire.SERVICE);
    private static final byte[] PAYLOAD = new byte[1_300_000];
    private enum Scenario { SUCCESS, MISS, CANCEL, DISCONNECT, SILENT, REJECT, COOLDOWN }
    private final Handler handler = new Handler(Looper.getMainLooper(), this::receive);
    private final TileClient client = new TileClient(this, handler);
    private final Scenario scenario;
    private final File directory;
    private ServiceConnection connection;
    private int loads, cancels, releases, results;

    private TileFixture(Scenario scenario, File directory) {
        super(null);
        this.scenario = scenario;
        this.directory = directory;
    }

    @Override public File getNoBackupFilesDir() { return directory; }
    @Override public Context getApplicationContext() { return this; }

    @Override public boolean bindService(Intent intent, ServiceConnection target, int flags) {
        check(SERVICE.equals(intent.getComponent()));
        connection = target;
        if (scenario == Scenario.REJECT) return false;
        handler.post(() -> target.onServiceConnected(SERVICE, new Messenger(handler).getBinder()));
        return true;
    }

    @Override public void unbindService(ServiceConnection target) {
        check(connection == target);
        releases++;
    }

    private boolean receive(Message request) {
        if (request.what == TileWire.CANCEL) {
            cancels++;
            return true;
        }
        check(++loads == 1 && request.what == TileWire.LOAD);
        Bundle body = request.getData();
        if (scenario == Scenario.COOLDOWN) {
            check(TileWire.Request.read(body).provider() == Provider.OSM);
            TileWire.reply(request.replyTo, request.arg1, null, 12_345);
            TileWire.reply(request.replyTo, request.arg1, null, 12_345);
            return true;
        }
        check(body.size() == 5);
        TileWire.Request parsed = TileWire.Request.read(body);
        check(parsed.tile().equals(CELL) && parsed.provider() == Provider.BAIDU
                && parsed.navigation() == RoutePlan.Mode.TRANSIT);
        try {
            switch (scenario) {
                case SUCCESS -> {
                    // A descriptor is parcelled even for images larger than the Binder limit.
                    request.replyTo.send(image(request.arg1));
                    request.replyTo.send(image(request.arg1)); // duplicate must close its descriptor
                }
                case MISS -> TileWire.reply(request.replyTo, request.arg1, null);
                case CANCEL -> {
                    client.close();
                    request.replyTo.send(image(request.arg1));
                }
                case DISCONNECT -> connection.onBindingDied(SERVICE);
                case SILENT -> { /* the client deadline must wake this request */ }
                default -> throw new AssertionError("Unexpected binding");
            }
        } catch (Exception error) {
            throw new AssertionError(error);
        }
        return true;
    }

    private static Message image(int id) throws Exception {
        Parcel parcel = Parcel.obtain();
        try (SharedMemory source = SharedMemory.create("fixture", PAYLOAD.length)) {
            ByteBuffer output = source.mapReadWrite();
            try {
                output.put(PAYLOAD);
            } finally {
                SharedMemory.unmap(output);
            }
            check(source.setProtect(OsConstants.PROT_READ));
            Message.obtain(null, TileWire.IMAGE, id, 0, source).writeToParcel(parcel, 0);
            check(parcel.dataSize() < 1024 && parcel.hasFileDescriptors());
            parcel.setDataPosition(0);
            return Message.CREATOR.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
    }

    private void begin() {
        if (scenario == Scenario.COOLDOWN) {
            client.load(Provider.OSM, CELL, null, null, null,
                    result -> { throw new AssertionError("Unexpected tile response"); }, delay -> {
                        check(++results == 1 && delay == 12_345);
                        handler.post(client::close);
                    });
            return;
        }
        client.load(Provider.BAIDU, CELL, RoutePlan.Mode.TRANSIT, result -> {
            check(++results == 1);
            if (scenario == Scenario.SUCCESS) check(Arrays.equals(PAYLOAD, result));
            else check(result == null);
            handler.post(client::close);
        });
    }

    private void verify() {
        check(loads == (scenario == Scenario.REJECT ? 0 : 1));
        check(results == 1 && releases == 1);
        check(cancels == (scenario == Scenario.CANCEL || scenario == Scenario.SILENT ||
                scenario == Scenario.DISCONNECT ? 1 : 0));
    }

    private void settings() throws IOException {
        SearchSettings settings = new SearchSettings(this);
        check(!settings.basemapEnabled() && !settings.mayLoadTiles(Provider.AMAP, null));
        File file = new File(directory, "search-profiles-v1");
        String enabled = "default=AMAP\nAMAP=fixture\nBAIDU=fixture\nproviderBasemap=true\n";
        Files.write(file.toPath(), enabled.getBytes());
        check(settings.mayLoadTiles(Provider.AMAP, null));
        check(!settings.mayLoadTiles(Provider.BAIDU, null));
        check(!settings.mayLoadTiles(Provider.BAIDU, RoutePlan.Mode.WALKING));
        Files.write(file.toPath(), (enabled + "providerRoutes=true\n").getBytes());
        check(settings.mayLoadTiles(Provider.BAIDU, RoutePlan.Mode.WALKING));
        check(settings.mayLoadTiles(Provider.BAIDU, RoutePlan.Mode.DRIVING));
        check(settings.mayLoadTiles(Provider.BAIDU, RoutePlan.Mode.TRANSIT));
        check(!settings.mayLoadTiles(Provider.OSM, RoutePlan.Mode.DRIVING));
        check(!settings.mayLoadTiles(null, RoutePlan.Mode.WALKING));
        Files.delete(file.toPath());
    }

    private static void bitmap(Provider provider) throws IOException {
        StaticRoadMap frame = StaticRoadMap.covering(provider, CELL);
        Bitmap source = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888);
        source.eraseColor(0xffff0000);
        android.graphics.Canvas canvas = new android.graphics.Canvas(source);
        android.graphics.Paint paint = new android.graphics.Paint();
        paint.setColor(0xff0000ff);
        canvas.drawRect(frame.width / 2f, 0, frame.width, frame.height, paint);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        check(source.compress(Bitmap.CompressFormat.PNG, 100, bytes));
        source.recycle();
        Bitmap block = RoadRaster.decode(frame, bytes.toByteArray());
        for (int x = 0; x < 2; x++) for (int y = 0; y < 2; y++) {
            RoadTile sub = new RoadTile(CELL.zoom() + 1, CELL.x() * 2 + x, CELL.y() * 2 + y);
            byte[] jpeg = RoadRaster.cut(block, CELL, sub);
            Bitmap decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
            check(decoded.getWidth() * 2 == block.getWidth() && !block.isRecycled());
            int value = decoded.getPixel(decoded.getWidth() / 2, decoded.getHeight() / 2);
            check((x == 0 ? value >> 16 & 255 : value & 255) > 245);
            decoded.recycle();
        }
        try {
            RoadRaster.cut(block, CELL, new RoadTile(CELL.zoom(), CELL.x() + 1, CELL.y()));
            throw new AssertionError("Neighbour passed the cut gate");
        } catch (IOException expected) {}
        try {
            RoadRaster.decode(frame, new byte[7]);
            throw new AssertionError("Malformed image");
        } catch (IOException expected) {}
        block.recycle();
    }

    private static void quota() {
        TileQuota quota = new TileQuota();
        check(quota.reserve(Provider.AMAP, 0) == 0);
        check(quota.reserve(Provider.AMAP, 10) >= 330);
        check(quota.reserve(Provider.BAIDU, 10) == 0);
        check(quota.reject(Provider.AMAP, 1, 100, 10021));
        check(quota.reserve(Provider.AMAP, 105) >= 1000);
        check(!quota.reject(Provider.BAIDU, 1, 200, 211));
        check(quota.coolingDown(Provider.BAIDU, 1, 202));
        check(!quota.coolingDown(Provider.BAIDU, 2, 202));
        check(!quota.coolingDown(Provider.BAIDU, 1, 62_000));
    }

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError("Tile fixture failed");
    }

    public static void main(String[] args) throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        quota();
        bitmap(Provider.AMAP);
        bitmap(Provider.BAIDU);
        Arrays.fill(PAYLOAD, (byte) 67);
        PAYLOAD[0] = 7;
        TileFixture[] cases = new TileFixture[Scenario.values().length];
        for (Scenario scenario : Scenario.values()) {
            cases[scenario.ordinal()] = new TileFixture(scenario, new File(args[0]));
        }
        cases[0].settings();
        com.ypemc.mapferry.ui.EngineChoicesFixture.check(cases[0]);
        OsmQueueFixture.start();
        MapPlaceFixture.start(cases[0].directory, cases[0].handler);
        var osm = new TileWire.Request(Provider.OSM, CELL, null);
        var packet = osm.message(7, new Messenger(cases[0].handler)).getData();
        check(packet.size() == 4 && TileWire.Request.read(packet).equals(osm));
        for (TileFixture test : cases) test.begin();
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            for (TileFixture test : cases) test.verify();
            System.out.println("OK road-tiles");
            System.exit(0);
        }, TileWire.TIMEOUT_MS + 600);
        Looper.loop();
    }
}
