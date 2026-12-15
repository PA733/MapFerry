package com.ypemc.mapferry.hook;

import android.os.Handler;
import com.ypemc.mapferry.core.RoadTile;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Replay both observed GeoXP request orders with a deterministic clock. */
final class PaintQueueTest {
    private static final RoadTile CELL = new RoadTile(14, 13489, 6208);
    private static final PaintTile ROADS = new PaintTile(CELL, false);
    private static final PaintTile LABELS = new PaintTile(CELL, true);
    private static final byte[] JPEG = {(byte) 0xff, (byte) 0xd8, 1, 2, (byte) 0xff, (byte) 0xd9};

    private final List<Consumer<byte[]>> downloads = new ArrayList<>();
    private final List<byte[]> roads = new ArrayList<>(), labels = new ArrayList<>();
    private boolean visible = true;
    private final PaintQueue queue = new PaintQueue(new Handler(null), () -> visible, (cell, done) -> downloads.add(done));

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError("Inconsistent map responses");
    }

    private void submit(boolean label) {
        if (label) queue.submit(LABELS, 2, labels::add);
        else queue.submit(ROADS, 1, roads::add);
    }

    private void expect(boolean delivered) {
        check(roads.size() == 1 && labels.size() == 1);
        check(roads.get(0) == labels.get(0) && delivered == (roads.get(0) != null));
        Handler.advance(20_000);
        check(roads.size() == 1 && labels.size() == 1);
    }

    private void pair(boolean first, boolean slow, byte[] image) {
        submit(first);
        submit(first); // Same native request. Its handle can only be completed once.
        if (slow) submit(!first);
        check(downloads.size() == 1);
        downloads.get(0).accept(image);
        if (!slow) {
            Handler.advance(700);
            if (!first && image != null) check(roads.isEmpty());
            submit(!first);
        }
        downloads.get(0).accept(null);
        check(downloads.size() == 1);
        expect(image == JPEG);
    }

    private void unpaired() {
        submit(false);
        downloads.get(0).accept(JPEG);
        Handler.advance(1200);
        check(roads.size() == 1 && roads.get(0) == null);
        submit(true);
        expect(false);
    }

    private void reload() {
        queue.presented(CELL);
        submit(false);
        queue.submit(ROADS, 3, roads::add);
        downloads.get(0).accept(JPEG);
        check(downloads.size() == 1 && roads.size() == 2 && roads.get(0) != null && roads.get(0) == roads.get(1));
        Handler.advance(2000);
        submit(true);
        check(labels.size() == 1 && labels.get(0) == roads.get(0));
        queue.clear();
        roads.clear();
        labels.clear();
        downloads.clear();
        unpaired();
    }

    private void cancelled() {
        submit(true);
        submit(false);
        queue.clear();
        downloads.get(0).accept(JPEG);
        expect(false);
    }

    private void parentLabel() {
        RoadTile child = new RoadTile(20, CELL.x() << 6, CELL.y() << 6);
        RoadTile parent = child.parent().parent();
        queue.submit(new PaintTile(parent, true), 1, labels::add);
        queue.submit(new PaintTile(child, false), 2, roads::add);
        downloads.get(1).accept(JPEG);
        queue.presented(new RoadTile(18, parent.x() + 1, parent.y()));
        Handler.advance(1100);
        check(roads.isEmpty());
        downloads.get(0).accept(JPEG);
        check(labels.size() == 1 && labels.get(0) != null && roads.isEmpty());
        queue.presented(parent);
        check(roads.size() == 1 && roads.get(0) != null);
        queue.submit(new PaintTile(child.parent(), false), 3, roads::add);
        downloads.get(2).accept(JPEG);
        check(roads.size() == 2 && roads.get(1) != null);
        Handler.advance(125_000);
        queue.submit(new PaintTile(child, false), 4, roads::add);
        downloads.get(3).accept(JPEG);
        Handler.advance(1000);
        check(roads.size() == 3 && roads.get(2) == null);
        queue.submit(new PaintTile(parent, true), 5, labels::add);
        queue.submit(new PaintTile(child, false), 6, roads::add);
        downloads.get(5).accept(JPEG);
        queue.labelUnavailable(parent);
        check(roads.size() == 4 && roads.get(3) == null);
        queue.clear();
        Handler.advance(20_000);
        check(roads.size() == 4);
    }

    private void visibility() {
        visible = false;
        submit(false);
        Handler.advance(90);
        submit(true);
        check(downloads.isEmpty());
        visible = true;
        Handler.advance(140);
        check(downloads.size() == 1);
        visible = false;
        downloads.get(0).accept(JPEG);
        expect(false);
    }

    private void boundaries() {
        queue.submit(new PaintTile(new RoadTile(14, 13387, 7151), false), 1, roads::add);
        check(downloads.isEmpty() && roads.size() == 1 && roads.get(0) == null);
    }

    public static void main(String[] args) {
        Handler.reset();
        for (boolean first : new boolean[]{true, false}) for (boolean slow : new boolean[]{true, false}) {
            new PaintQueueTest().pair(first, slow, JPEG);
            new PaintQueueTest().pair(first, slow, null);
        }
        new PaintQueueTest().pair(true, true, new byte[0]);
        new PaintQueueTest().unpaired();
        new PaintQueueTest().reload();
        new PaintQueueTest().parentLabel();
        new PaintQueueTest().cancelled();
        new PaintQueueTest().visibility();
        new PaintQueueTest().boundaries();
        System.out.println("PaintQueueTest passed");
    }
}
