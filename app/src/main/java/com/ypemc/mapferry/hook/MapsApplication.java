package com.ypemc.mapferry.hook;

import android.app.Application;

import java.util.concurrent.atomic.AtomicReference;

/** Find the application published by Maps before it launches the first activity. */
final class MapsApplication {
    private MapsApplication() {}

    static Application current(ClassLoader loader, boolean reference, boolean archive) throws ReflectiveOperationException {
        // On 26.49 ncm.onCreate publishes an oyd with the Application in its
        // synthetic capture. The verified 26.48 equivalent is ncd -> oxt.
        if (reference || archive) {
            try {
                Application published = published(loader, reference);
                if (published != null) return published;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                // The publication can be absent if Maps is still initializing.
            }
        }
        // For discovery on unrecognized APKs, avoid reading any obfuscated
        // fields. If Android does not expose the process Application, leave Maps alone.
        return (Application) Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
    }

    static Application published(ClassLoader loader, boolean reference) throws ReflectiveOperationException {
        Class<?> owner = loader.loadClass(reference ? "bfny" : "bflm");
        AtomicReference<?> publication = (AtomicReference<?>) owner.getField("a").get(null);
        Object holder = publication.get();
        if (holder == null || holder.getClass() != loader.loadClass(reference ? "oyd" : "oxt")) return null;
        Object value = holder.getClass().getField("b").get(holder);
        return value instanceof Application app ? app : null;
    }
}
