package com.ypemc.mapferry.hook;

import android.app.Application;

import java.util.concurrent.atomic.AtomicReference;

/** Find the application published by Maps before it launches the first activity. */
enum MapsApplication {
    MAPS_26_48("bflm", "oxt"),
    MAPS_26_49("bfny", "oyd"),
    MAPS_26_51("bekd", "pbj");

    private final String publisher, capture;

    MapsApplication(String publisher, String capture) {
        this.publisher = publisher;
        this.capture = capture;
    }

    static Application current(ClassLoader loader, MapsApplication verified) throws ReflectiveOperationException {
        if (verified != null) {
            try {
                Application published = verified.published(loader);
                if (published != null) return published;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                // The publication can be absent if Maps is still initializing.
            }
        }
        // For discovery on unrecognized APKs, avoid reading any obfuscated
        // fields. If Android does not expose the process Application, leave Maps alone.
        return (Application) Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
    }

    Application published(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> owner = loader.loadClass(publisher);
        AtomicReference<?> publication = (AtomicReference<?>) owner.getField("a").get(null);
        Object holder = publication.get();
        if (holder == null || holder.getClass() != loader.loadClass(capture)) return null;
        Object value = holder.getClass().getField("b").get(holder);
        return value instanceof Application app ? app : null;
    }
}
