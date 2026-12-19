package com.ypemc.mapferry.hook;

import org.json.JSONException;
import org.json.JSONObject;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.StringJoiner;

/** Reflection against a reviewed build, with lookup keys kept in the reference build's namespace. */
final class HostSymbols {
    private final ClassLoader loader;
    private final JSONObject classes, methods, fields;
    record RouteBindings(int onlineRerouteArm, int pointOnMap) {}
    final RouteBindings routes;
    private final Map<String, String> referenceNames = new HashMap<>();

    HostSymbols(ClassLoader loader) {
        this.loader = loader;
        classes = methods = fields = null;
        routes = new RouteBindings(19, 0x7f14091c);
    }

    HostSymbols(ClassLoader loader, JSONObject verified) throws JSONException {
        this.loader = loader;
        classes = verified.getJSONObject("classes");
        methods = verified.getJSONObject("methods");
        fields = verified.getJSONObject("fields");
        JSONObject route = verified.optJSONObject("routes");
        routes = route == null ? null : new RouteBindings(
                route.getInt("onlineRerouteArm"), route.getInt("pointOnMap"));
        for (Iterator<String> entries = classes.keys(); entries.hasNext();) {
            String reference = entries.next();
            String target = classes.getString(reference);
            if (referenceNames.put(target, reference) != null) {
                throw new JSONException("Multiple reference classes map to the same target");
            }
        }
    }

    boolean isReferenceBuild() { return classes == null; }

    Object enumValue(String owner, String name) throws ReflectiveOperationException {
        Object[] values = type(owner).getEnumConstants();
        if (values != null) {
            for (Object value : values) {
                if (name.equals(((Enum<?>) value).name())) return value;
            }
        }
        throw new NoSuchFieldException(owner + "." + name);
    }

    Class<?> type(String referenceName) throws ClassNotFoundException {
        String name = isReferenceBuild() ? referenceName : classes.optString(referenceName, "");
        if (name.isEmpty()) throw new ClassNotFoundException(referenceName);
        return loader.loadClass(name);
    }

    private String referenceName(Class<?> type) {
        if (type.isArray()) return referenceName(type.getComponentType()) + "[]";
        return referenceNames.getOrDefault(type.getName(), type.getName());
    }

    private String memberKey(Class<?> owner, String name, Class<?>[] parameters) {
        StringJoiner types = new StringJoiner(",", "(", ")");
        for (Class<?> p : parameters) types.add(referenceName(p));
        return referenceName(owner) + "#" + name + types;
    }

    private String methodName(Class<?> owner, String reference, Class<?>[] parameters) throws NoSuchMethodException {
        if (isReferenceBuild()) return reference;
        String key = memberKey(owner, reference, parameters);
        String name = methods.optString(key, "");
        if (name.isEmpty()) throw new NoSuchMethodException(key);
        return name;
    }

    boolean hasMappedMethod(Class<?> owner, String reference, Class<?>... parameters) {
        return !isReferenceBuild() && methods.has(memberKey(owner, reference, parameters));
    }

    Method method(Class<?> owner, String reference, Class<?>... parameters) throws NoSuchMethodException {
        return owner.getMethod(methodName(owner, reference, parameters), parameters);
    }

    Method declaredMethod(Class<?> owner, String reference, Class<?>... parameters) throws NoSuchMethodException {
        return owner.getDeclaredMethod(methodName(owner, reference, parameters), parameters);
    }

    Constructor<?> constructor(Class<?> owner, Class<?>... parameters) throws NoSuchMethodException {
        if (!"<init>".equals(methodName(owner, "<init>", parameters))) throw new NoSuchMethodException();
        return owner.getConstructor(parameters);
    }

    // For a unique typed edge on a verified build, field names add no evidence.
    // Reject ambiguous declarations, including when an update introduces a second slot.
    static Field finalField(Class<?> owner, Class<?> type) throws NoSuchFieldException {
        return uniqueField(owner, type, true);
    }

    static Field mutableField(Class<?> owner, Class<?> type) throws NoSuchFieldException {
        return uniqueField(owner, type, false);
    }

    private static Field uniqueField(Class<?> owner, Class<?> type, boolean immutable) throws NoSuchFieldException {
        Field result = null;
        for (Field field : owner.getDeclaredFields()) {
            int flags = field.getModifiers();
            if (Modifier.isStatic(flags) || Modifier.isFinal(flags) != immutable
                    || !type.isAssignableFrom(field.getType())) continue;
            if (result != null) throw new NoSuchFieldException("Ambiguous transport field");
            result = field;
        }
        if (result == null) throw new NoSuchFieldException("Missing transport field");
        result.setAccessible(true);
        return result;
    }

    private String fieldName(Class<?> owner, String reference) throws NoSuchFieldException {
        if (isReferenceBuild()) return reference;
        String key = referenceName(owner) + "#" + reference;
        String name = fields.optString(key, "");
        if (name.isEmpty()) throw new NoSuchFieldException(key);
        return name;
    }

    Field field(Class<?> owner, String reference) throws NoSuchFieldException {
        return owner.getField(fieldName(owner, reference));
    }

    Field declaredField(Class<?> owner, String reference) throws NoSuchFieldException {
        return owner.getDeclaredField(fieldName(owner, reference));
    }
}
