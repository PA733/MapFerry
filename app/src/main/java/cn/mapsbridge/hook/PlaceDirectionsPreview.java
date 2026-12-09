package cn.mapsbridge.hook;

import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import dev.mapsbridge.core.Coordinates;

/** Lets an eligible, explicit directions-button click take Maps' ordinary preview branch. */
final class PlaceDirectionsPreview {
    private final NativeRouteTransport.Delegate delegate;
    private final ThreadLocal<Object> clicking = new ThreadLocal<>();
    private final Field controller, cachedOwner, alternate, destination, options, mode;
    private final Method editingRoute, state, detailLevel, point, serialize;
    private final Object summary;
    private final Field request, latitude, longitude;

    private PlaceDirectionsPreview(HostSymbols symbols, NativeRouteTransport.Delegate delegate)
            throws ReflectiveOperationException {
        this.delegate = delegate;
        Class<?> card = symbols.type("anix");
        Class<?> latLng = symbols.type("bkas");
        controller = symbols.field(symbols.type("aveb"), "d");
        cachedOwner = symbols.field(card, "j");
        alternate = symbols.field(card, "o");
        destination = symbols.field(card, "i");
        options = symbols.field(card, "b");
        mode = symbols.field(card, "l");
        editingRoute = symbols.method(card, "n");
        state = symbols.method(symbols.type("vyo"), "b");
        detailLevel = symbols.method(symbols.type("wdw"), "d");
        summary = symbols.enumValue("cjqq", "SUMMARY");
        request = symbols.field(symbols.type("wdw"), "f");
        point = symbols.method(symbols.type("yjm"), "m");
        latitude = symbols.field(latLng, "a");
        longitude = symbols.field(latLng, "b");
        serialize = symbols.method(symbols.type("cnrh"), "toByteArray");
    }

    static void install(HostHooks hooks, HostSymbols symbols, NativeRouteTransport.Delegate delegate)
            throws ReflectiveOperationException {
        PlaceDirectionsPreview preview = new PlaceDirectionsPreview(symbols, delegate);
        Method click = symbols.method(symbols.type("aveb"), "d", symbols.type("bdor"));
        Method valid = symbols.method(symbols.type("anix"), "l", boolean.class);
        hooks.add(click, "place-directions-click", chain -> {
            Object previous = preview.clicking.get();
            Object owner;
            try {
                owner = preview.controller.get(chain.getThisObject());
            } catch (ReflectiveOperationException | RuntimeException changed) {
                return chain.proceed();
            }
            preview.clicking.set(owner);
            try {
                return chain.proceed();
            } finally {
                if (previous == null) preview.clicking.remove();
                else preview.clicking.set(previous);
            }
        });
        hooks.add(valid, "place-directions-click-preview", chain -> {
            Object result = chain.proceed();
            if (Boolean.TRUE.equals(result) && Boolean.TRUE.equals(chain.getArg(0))
                    && preview.clicking.get() == chain.getThisObject()
                    && preview.shouldStartNewPreview(chain.getThisObject())) {
                // TODO: 地点卡预取请求接入路线转换后，复用端点、方式和选项均匹配的供应商结果。
                // 届时只在缓存缺失、失效或条件不一致时让 Maps 发起新查询。
                if (Log.isLoggable("MapsBridgeRoute", Log.DEBUG)) Log.d("MapsBridgeRoute", "place-preview-refresh");
                return false;
            }
            return result;
        });
    }

    private boolean shouldStartNewPreview(Object card) {
        if (!delegate.enabled()) return false;
        try {
            // avit.gd supplies no options override for an ordinary place card. The
            // waypoint editor can carry its own cqzi options and prefetched route.
            if (alternate.get(card) != null || options.get(card) != null
                    || Boolean.TRUE.equals(editingRoute.invoke(card))) return false;
            Object selected = mode.get(card);
            if (selected != null) {
                String name = ((Enum<?>) selected).name();
                if (!("DRIVE".equals(name) || "WALK".equals(name) || "TRANSIT".equals(name)
                        || "MIXED".equals(name))) return false;
            }
            Object owner = cachedOwner.get(card);
            if (owner == null) return false;
            Object snapshot = state.invoke(owner);
            // Maps already starts a fresh request for a summary-only result.
            if (snapshot == null || detailLevel.invoke(snapshot) == summary) return false;
            Object cached = request.get(snapshot);
            Object target = destination.get(card);
            if (cached == null || target == null) return false;
            Object location = point.invoke(target);
            return location != null && NativeRouteRequest.matchesPlacePrefetch((byte[]) serialize.invoke(cached),
                    delegate.currentMainlandFix(), Coordinates.wgs84(latitude.getDouble(location), longitude.getDouble(location)));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError changed) {
            return false;
        }
    }
}
