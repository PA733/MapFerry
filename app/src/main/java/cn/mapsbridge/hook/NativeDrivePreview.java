package cn.mapsbridge.hook;

import android.content.Context;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Opens Maps 26.49's local step browser for a provider trip selected with Preview. */
final class NativeDrivePreview {
    private final Field launcher, activity, storageWriter, browserProvider, storedTrip;
    private final Method tripId, groupIndex, storageIndex, storage, readTrip, getBrowser, open;

    private NativeDrivePreview(HostSymbols symbols) throws ReflectiveOperationException {
        Class<?> coordinator = symbols.type("wjv"), group = symbols.type("xaa");
        Class<?> trip = symbols.type("crhu"), item = symbols.type("yhs");
        launcher = symbols.field(symbols.type("xba"), "e");
        activity = symbols.field(coordinator, "a");
        browserProvider = symbols.field(coordinator, "b");
        storageWriter = symbols.field(coordinator, "d");
        tripId = symbols.method(trip, "M");
        groupIndex = symbols.method(group, "M", trip);
        storageIndex = symbols.method(group, "E", int.class);
        storage = symbols.method(group, "z", Context.class);
        readTrip = symbols.method(item, "b", int.class, Context.class);
        storedTrip = symbols.field(symbols.type("yij"), "ac");
        getBrowser = symbols.method(symbols.type("crko"), "a");
        open = symbols.method(symbols.type("bfvk"), "cJ", symbols.type("aydt"), item,
                int.class, int.class);
    }

    static void install(HostHooks hooks, HostSymbols symbols, NativeRouteTransport.Delegate delegate)
            throws ReflectiveOperationException {
        NativeDrivePreview adapter = new NativeDrivePreview(symbols);
        Method preview = symbols.method(symbols.type("xba"), "g", symbols.type("ayzp"),
                symbols.type("xaa"), symbols.type("crhu"), symbols.type("bdor"));
        hooks.add(preview, "provider-drive-step-preview", chain -> {
            try {
                if (delegate.enabled() && adapter.openProviderTrip(chain.getThisObject(),
                        chain.getArg(1), chain.getArg(2))) return null;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                if (Log.isLoggable("MapsBridgeRoute", Log.DEBUG)) {
                    Log.d("MapsBridgeRoute", "drive-step-preview-unavailable "
                            + unavailable.getClass().getSimpleName());
                }
            }
            return chain.proceed();
        });
    }

    private boolean openProviderTrip(Object controller, Object group, Object trip)
            throws ReflectiveOperationException {
        String id = (String) tripId.invoke(trip);
        if (!NativeRouteResponse.isProviderDriveTrip(id)) return false;

        // The visible alternatives, group and storage item have different indices in mixed results.
        Integer selected = (Integer) groupIndex.invoke(group, trip);
        if (selected == null) return false;
        Integer index = (Integer) storageIndex.invoke(group, selected);
        if (index == null) return false;
        Object driver = launcher.get(controller);
        Context context = (Context) activity.get(driver);
        Object item = storage.invoke(group, context);
        Object model = readTrip.invoke(item, index, context);
        if (model == null || !id.equals(tripId.invoke(storedTrip.get(model)))) return false;

        // This is the same entry Maps uses when the user taps the first row in its steps list.
        Object browser = getBrowser.invoke(browserProvider.get(driver));
        open.invoke(browser, storageWriter.get(driver), item, index, 0);
        if (Log.isLoggable("MapsBridgeRoute", Log.DEBUG)) Log.d("MapsBridgeRoute", "drive-step-preview-open");
        return true;
    }
}
