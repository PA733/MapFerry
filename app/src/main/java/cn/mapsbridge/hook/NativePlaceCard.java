package cn.mapsbridge.hook;

import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

/** Projects the provider's name into the Maps 26.49 place card's display-name field. */
final class NativePlaceCard {
    static void install(XposedModule module, ClassLoader loader, NativeResultPins results)
            throws ReflectiveOperationException {
        Class<?> row = loader.loadClass("cqyu");
        Class<?> builder = loader.loadClass("ool");
        Method decode = loader.loadClass("awms").getDeclaredMethod("ao", row, String.class, loader.loadClass("ckas"));
        Field name = row.getField("l");
        Field labeledPin = builder.getField("w");
        Field displayName = builder.getField("x");
        if (decode.getReturnType() != builder || name.getType() != String.class
                || labeledPin.getType() != String.class || displayName.getType() != String.class) {
            throw new NoSuchMethodException("Unsupported place card model");
        }
        module.hook(decode).setId("provider-place-card-name").intercept(chain -> {
            Object model = chain.proceed();
            Object place = chain.getArg(0);
            try {
                // The sheet title (aQ) and toolbar (bq) read different model fields.
                // ooi.m() preserves both when the host rebuilds a selected result.
                if (model != null && results.ownsRow(place)) {
                    String title = (String) name.get(place);
                    labeledPin.set(model, title);
                    displayName.set(model, title);
                    if (Log.isLoggable("MapsBridgeQuery", Log.DEBUG)) Log.d("MapsBridgeQuery", "provider-card-name");
                }
            } catch (IllegalAccessException | RuntimeException unavailable) {
                Log.w("MapsBridgeQuery", "Could not apply provider place card label");
            }
            return model;
        });
    }
}
