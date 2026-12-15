package com.ypemc.mapferry.ipc;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

import com.ypemc.mapferry.core.Provider;
import com.ypemc.mapferry.core.RoadMapMesh;
import com.ypemc.mapferry.core.RoadTile;
import com.ypemc.mapferry.core.StaticRoadMap;

final class RoadRaster {
    private RoadRaster() {}

    static Bitmap decode(StaticRoadMap frame, byte[] image) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(image, 0, image.length, options);
        if (options.outWidth != frame.width || options.outHeight != frame.height) {
            throw new IOException("Unexpected static map dimensions");
        }
        options.inJustDecodeBounds = false;
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap source = BitmapFactory.decodeByteArray(image, 0, image.length, options);
        if (source == null) throw new IOException("Unreadable static map");
        // The AMap raster already spans the exact GCJ-02 Web Mercator grid.
        if (frame.provider == Provider.AMAP) return source;
        try {
            int[] pixels = new int[frame.width * frame.height];
            source.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height);
            int side = frame.width > 512 ? 640 : 320;
            int[] warped = RoadMapMesh.project(frame, pixels, side);
            Bitmap result = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
            result.setPixels(warped, 0, side, 0, 0, side, side);
            // The projection has a small overscan. Keep the complete original provider
            // credit strip inside the image, including the logo and approval number.
            int footer = 32;
            int credit = Math.min(160, frame.width);
            new Canvas(result).drawBitmap(source, new Rect(0, frame.height - footer, credit, frame.height),
                    new Rect(0, side - footer, credit, side), new Paint(Paint.FILTER_BITMAP_FLAG));
            return result;
        } finally {
            source.recycle();
        }
    }

    static byte[] cut(Bitmap block, RoadTile area, RoadTile tile) throws IOException {
        int shift = tile.zoom() - area.zoom();
        if (shift < 0 || shift > 7 || tile.x() >> shift != area.x() || tile.y() >> shift != area.y()) {
            throw new IOException("Tile not in block");
        }
        int size = block.getWidth() >> shift;
        int mask = (1 << shift) - 1;
        Bitmap region = Bitmap.createBitmap(block, (tile.x() & mask) * size, (tile.y() & mask) * size, size, size);
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            if (!region.compress(Bitmap.CompressFormat.JPEG, 94, bytes) || bytes.size() > TileWire.MAX_BYTES) {
                throw new IOException("Cannot encode road tile");
            }
            return bytes.toByteArray();
        } finally {
            if (region != block) region.recycle();
        }
    }
}
