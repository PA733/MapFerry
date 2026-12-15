package com.ypemc.mapferry.core;

import java.util.function.IntPredicate;

/** Pick a display colour when the source has no line colour. */
public final class TransitPalette {
    private static final int[] COLORS = {
            0x007F73, 0x9B4172, 0x335DA8, 0xB55721, 0x7956A5, 0x54832C,
            0xAD3840, 0x197EAD, 0x85711F, 0x466C60, 0x674B73, 0xA3614C
    };

    private TransitPalette() {}

    public static int choose(String key, IntPredicate occupied) {
        int hash = key.hashCode();
        int start = Math.floorMod(hash, COLORS.length);
        for (int i = 0; i < COLORS.length; i++) {
            int color = COLORS[(start + i) % COLORS.length];
            if (!occupied.test(color)) return color;
        }
        // The odd increment visits every RGB. Keep the expanded palette legible on a map.
        int color = hash & 0xffffff;
        for (int i = 0; i < 1 << 24; i++, color = (color + 0x172b39) & 0xffffff) {
            int r = color >>> 16, g = color >> 8 & 255, b = color & 255;
            int brightest = Math.max(r, Math.max(g, b));
            if (brightest >= 110 && brightest <= 222 && brightest - Math.min(r, Math.min(g, b)) >= 55
                    && !occupied.test(color)) return color;
        }
        throw new IllegalStateException("Transit colour space exhausted");
    }
}
