package com.ypemc.mapferry.hook;

import java.util.EnumSet;
import java.util.List;

import com.ypemc.mapferry.hook.NativePlaceResponse.Wire;
import com.ypemc.mapferry.core.RoutePlan;

/** Mode components and their DirectionsIconManager registrations on Maps 26.49. */
final class NativeTransitIcons {
    private NativeTransitIcons() {}

    private enum Glyph {
        WALK(1, "walk", "步行"),
        DRIVE(1, "drive", "驾车"),
        BUS(4, "bus2", "公交车"),
        METRO(4, "subway", "地铁"),
        TRAM(4, "tram2", "有轨电车"),
        TRAIN(4, "rail", "火车"),
        FERRY(4, "ferry", "轮渡");

        final int type;
        final String asset, key, description;

        Glyph(int type, String asset, String description) {
            this.type = type;
            this.asset = asset;
            this.key = "mapsbridge:transit:" + asset;
            this.description = description;
        }

        Wire component() {
            Wire image = new Wire(); // cjmv
            image.integer(1, 3);
            image.text(2, key); // Read as an icon ID by both the card and the boarding binder.
            image.text(4, description);
            Wire component = new Wire(); // cjrc
            component.integer(1, type); // TRAVEL_MODE (1) or VEHICLE_TYPE (4)
            component.message(3, image);
            return component;
        }

        void register(Wire response, int style, String directory) {
            Wire entry = new Wire(); // cqyf: TactileIconUrlMapEntry
            entry.text(1, key);
            entry.integer(2, style);
            entry.text(3, "https://maps.gstatic.com/mapfiles/transit/iw2/" + directory + "/" + asset + ".svg");
            response.message(3, entry); // yhs.k -> DirectionsIconManager.registerIcons
        }
    }

    private static Glyph glyph(RoutePlan.Step step) {
        if (step.mode == RoutePlan.Mode.WALKING) return Glyph.WALK;
        if (step.mode == RoutePlan.Mode.DRIVING) return Glyph.DRIVE;
        return switch (step.vehicle) {
            case BUS -> Glyph.BUS;
            case METRO -> Glyph.METRO;
            case TRAM -> Glyph.TRAM;
            case TRAIN -> Glyph.TRAIN;
            case FERRY -> Glyph.FERRY;
            case PLANE, UNKNOWN -> null;
        };
    }

    static Wire component(RoutePlan.Step step) {
        Glyph glyph = glyph(step);
        return glyph == null ? null : glyph.component();
    }

    static void register(Wire response, List<RoutePlan> plans) {
        EnumSet<Glyph> used = EnumSet.noneOf(Glyph.class);
        for (RoutePlan plan : plans) {
            if (plan.mode != RoutePlan.Mode.TRANSIT) continue;
            for (RoutePlan.Step step : plan.steps) {
                Glyph glyph = glyph(step);
                if (glyph != null) used.add(glyph);
            }
        }
        for (Glyph glyph : used) {
            glyph.register(response, 12, "svg"); // SVG_LIGHT: dark artwork on a light background
            glyph.register(response, 13, "svg_light"); // SVG_DARK: light artwork on a dark background
        }
    }
}
