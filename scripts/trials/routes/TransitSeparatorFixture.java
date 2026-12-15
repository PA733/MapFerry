package com.ypemc.mapferry.hook;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;

/** Rasterize the 26.49 compact transit row. Its parent paints the chevron between groups. */
final class TransitSeparatorFixture {
    private TransitSeparatorFixture() {}

    static void verify(ClassLoader host, Context assets, Object svgRenderer) throws ReflectiveOperationException {
        Resources res = assets.getResources();
        int id = res.getIdentifier("qu_da_nextarrow_right", "raw", "com.google.android.apps.maps");
        int size = Math.round(16 * res.getDisplayMetrics().density);
        Class<?> optionsType = host.loadClass("axnz");
        Object options = optionsType.getConstructor(Integer.class, Integer.class, boolean.class, host.loadClass("bnrm"))
                .newInstance(size, size, true, null);
        Drawable arrow = (Drawable) svgRenderer.getClass().getMethod("I", Resources.class, int.class, optionsType)
                .invoke(svgRenderer, res, id, options);
        arrow.setTint(Color.DKGRAY);

        // Views require a real Android theme. Use Maps' installed resources in the shell
        // process; constructing the offscreen view doesn't start a Maps Activity.
        Context ui = mapsContext();
        Class<?> type = host.loadClass("zwt");
        ViewGroup row = (ViewGroup) type.getConstructor(Context.class).newInstance(ui);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        type.getMethod("m", Drawable.class).invoke(row, arrow);
        for (int i = 0; i < 3; i++) row.addView(new View(ui), size, size);
        int width = 7 * size, height = 2 * size;
        row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        row.layout(0, 0, width, height);
        Bitmap pixels = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        row.draw(new Canvas(pixels));
        for (int i = 0; i < 2; i++) {
            int left = row.getChildAt(i).getRight(), right = row.getChildAt(i + 1).getLeft();
            int mid = rightmostInk(pixels, left, right, height / 2);
            int top = rightmostInk(pixels, left, right, height / 2 - size / 6);
            int bottom = rightmostInk(pixels, left, right, height / 2 + size / 6);
            if (top < 0 || bottom < 0 || mid <= Math.max(top, bottom)) {
                throw new AssertionError("Missing right chevron in transit row gap " + i);
            }
        }
        if (rightmostInk(pixels, row.getChildAt(2).getRight(), width, height / 2) >= 0)
            throw new AssertionError("Unexpected divider after the last transit group");
    }

    static Context mapsContext() throws ReflectiveOperationException {
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            Class<?> memory = Class.forName("com.android.internal.os.ApplicationSharedMemory");
            if (memory.getField("sInstance").get(null) == null) {
                memory.getMethod("setInstance", memory).invoke(null, memory.getMethod("create").invoke(null));
            }
        }
        Class<?> activityThread = Class.forName("android.app.ActivityThread");
        Object thread = activityThread.getMethod("currentActivityThread").invoke(null);
        if (thread == null) thread = activityThread.getMethod("systemMain").invoke(null);
        Context system = (Context) activityThread.getMethod("getSystemContext").invoke(thread);
        try {
            return system.createPackageContext("com.google.android.apps.maps", 0);
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            throw new AssertionError(e);
        }
    }

    private static int rightmostInk(Bitmap pixels, int left, int right, int y) {
        for (int x = right - 1; x >= left; x--)
            if (Color.alpha(pixels.getPixel(x, y)) >= 96) return x;
        return -1;
    }
}
