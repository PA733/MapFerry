package com.ypemc.mapferry.hook;

import android.content.Context;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import com.ypemc.mapferry.core.Coordinates;
import io.github.libxposed.api.XposedModule;

/** Debug APK only. Traces the selected alternative across Maps 26.49's legacy navigation handoff. */
final class DrivingNavigationTrial {
    static final String MARKER = "nav-trial/";
    private static final String TAG = "MapsBridgeNavTrial";

    private String selected;
    private Object selectedShape;
    private String lastAdoption;
    private int lastStep;

    static boolean enabled(Coordinates origin, Coordinates destination) {
        return Log.isLoggable(TAG, Log.DEBUG) && NavigationTrialArea.startsAtPublicOrigin(origin, destination);
    }

    static void install(XposedModule owner, HostSymbols symbols) {
        HostHooks hooks = new HostHooks(owner);
        try {
            new DrivingNavigationTrial().observe(hooks, symbols);
            hooks.activate();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            hooks.discard();
            Log.w(TAG, "trial-observation-unavailable");
        }
    }

    @FunctionalInterface
    private interface Measurement {
        void read() throws ReflectiveOperationException;
    }

    private synchronized void sample(Measurement measurement) {
        if (!Log.isLoggable(TAG, Log.DEBUG)) {
            selected = null;
            return;
        }
        try {
            measurement.read();
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            selected = null;
        }
    }

    private void observe(HostHooks hooks, HostSymbols symbols) throws ReflectiveOperationException {
        Class<?> trip = symbols.type("crhu"), group = symbols.type("xaa");
        Class<?> routes = symbols.type("yiq");
        Class<?> controller = symbols.type("bmdh");
        Method tripId = symbols.method(trip, "M");
        Method selectedRoute = symbols.method(routes, "f");
        Field tripData = symbols.field(symbols.type("yij"), "ac");
        Field shape = symbols.field(symbols.type("yij"), "k");
        Method modelForTrip = symbols.method(group, "K", trip, Context.class);
        Field context = symbols.field(symbols.type("wjv"), "a");
        Field active = symbols.field(controller, "d");
        Field state = symbols.field(controller, "a");
        Field step = symbols.field(symbols.type("bmdm"), "d");
        Field stepNumber = symbols.field(symbols.type("yja"), "h");

        hooks.add(symbols.method(symbols.type("wjv"), "b", group, trip), "trial-start", chain -> {
            sample(() -> {
                Object target = chain.getArg(1);
                String id = (String) tripId.invoke(target);
                selected = null;
                selectedShape = null;
                lastAdoption = null;
                lastStep = -1;
                if (NativeRouteResponse.isProviderDriveTrip(id) && id.contains("/" + MARKER)) {
                    Object model = modelForTrip.invoke(chain.getArg(0), target, context.get(chain.getThisObject()));
                    if (model == null) return;
                    selectedShape = shape.get(model);
                    selected = id;
                    Log.d(TAG, "public-route-selected");
                }
            });
            return chain.proceed();
        });

        Method createGuider = symbols.declaredMethod(symbols.type("bmkf"), "j", routes, symbols.type("ajua"), boolean.class);
        hooks.add(createGuider, "trial-guider", chain -> {
            Object result = chain.proceed();
            sample(() -> {
                if (result == null || selected == null) return;
                Object route = selectedRoute.invoke(chain.getArg(0));
                Log.d(TAG, "public-route-guider same=" + selected.equals(tripId.invoke(tripData.get(route))));
            });
            return result;
        });

        // The legacy engine can create guiders for several candidates. Its current
        // route getter identifies which candidate the live session actually adopted.
        hooks.add(symbols.declaredMethod(symbols.type("bmkf"), "c"), "trial-adoption", chain -> {
            Object current = chain.proceed();
            sample(() -> {
                if (current == null || selected == null || selectedShape == null) return;
                // bkbe.equals compares the host's encoded geometry arrays as well as their bounds.
                String status = "sameId=" + selected.equals(tripId.invoke(tripData.get(current)))
                        + " sameHostShape=" + selectedShape.equals(shape.get(current));
                if (!status.equals(lastAdoption)) {
                    lastAdoption = status;
                    Log.d(TAG, "public-adopted " + status);
                }
            });
            return current;
        });

        hooks.add(symbols.method(controller, "h", symbols.type("ajua"), boolean.class), "trial-step", chain -> {
            Object result = chain.proceed();
            sample(() -> {
                if (selected == null) return;
                Object host = chain.getThisObject();
                if (!selected.equals(tripId.invoke(tripData.get(active.get(host))))) return;
                Object current = step.get(state.get(host));
                if (current == null) return;
                int index = stepNumber.getInt(current);
                if (index != lastStep) {
                    lastStep = index;
                    Log.d(TAG, "public-route-step index=" + index);
                }
            });
            return result;
        });
    }
}
