package cn.mapsbridge.hook;

import android.app.Activity;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import cn.mapsbridge.ipc.PlaceAliasStore;

/** Opens an owned map marker through the current Maps 26.49 search list's selection handler. */
final class NativePinCard {
    private final Object primarySlot;
    private final Method primary, feature, select;
    private final Field fragmentController, search, owner, high, low;
    private final Constructor<?> card;

    NativePinCard(HostSymbols symbols) throws ReflectiveOperationException {
        Class<?> slot = symbols.type("oaa");
        primarySlot = symbols.field(slot, "a").get(null);
        primary = symbols.method(symbols.type("oaf"), "Q", slot);
        fragmentController = symbols.field(symbols.type("awfr"), "aM");
        search = symbols.declaredField(symbols.type("awhe"), "l");
        search.setAccessible(true);
        Class<?> veneer = symbols.type("awgb");
        owner = symbols.field(veneer, "b");
        Class<?> place = symbols.type("ooi");
        feature = symbols.method(place, "t");
        high = symbols.field(symbols.type("bkal"), "b");
        low = symbols.field(symbols.type("bkal"), "c");
        Class<?> arguments = symbols.type("aste");
        card = symbols.constructor(arguments);
        select = symbols.method(veneer, "m", place, arguments);
    }

    boolean open(Activity activity, Object model) throws ReflectiveOperationException {
        Object id = feature.invoke(model);
        if (id == null || !PlaceAliasStore.hasAliasPrefix(high.getLong(id)) || low.getLong(id) == 0) return false;
        Object fragment = primary.invoke(activity, primarySlot);
        if (!fragmentController.getDeclaringClass().isInstance(fragment)) return false;
        Object controller = fragmentController.get(fragment);
        if (controller == null) return false;
        Object veneer = search.get(controller);
        if (!owner.getDeclaringClass().isInstance(veneer) || owner.get(veneer) != activity) return false;
        select.invoke(veneer, model, card.newInstance());
        return true;
    }
}
