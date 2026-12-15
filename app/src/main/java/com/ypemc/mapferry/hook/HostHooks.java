package com.ypemc.mapferry.hook;

import android.util.Log;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface.HookHandle;
import io.github.libxposed.api.XposedInterface.Hooker;
import io.github.libxposed.api.XposedModule;

/** Hook groups are assembled and retired on the main looper. A partial group stays passive. */
final class HostHooks {
    interface Installer { void install(HostHooks hooks) throws ReflectiveOperationException; }

    private final XposedModule module;
    private final List<HookHandle> installed = new ArrayList<>();
    private final List<HostHooks> children = new ArrayList<>();
    private volatile boolean active;

    HostHooks(XposedModule module) { this.module = module; }

    void add(Method target, String id, Hooker callback) {
        installed.add(module.hook(target).setId(id).intercept(chain ->
                active ? callback.intercept(chain) : chain.proceed()));
    }

    boolean optional(String component, Installer installer) {
        HostHooks child = new HostHooks(module);
        try {
            installer.install(child);
            children.add(child);
            if (active) child.activate();
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            child.discard();
            Log.w("MapsBridgeQuery", component + " unavailable: " + unavailable.getClass().getSimpleName());
            return false;
        }
    }

    void activate() {
        for (HostHooks child : children) child.activate();
        active = true;
    }

    void discard() {
        active = false;
        for (HostHooks child : children) child.discard();
        children.clear();
        for (HookHandle hook : installed) {
            try {
                hook.unhook();
            } catch (RuntimeException | LinkageError unavailable) {
                // Any hook left behind still goes directly to the original operation.
            }
        }
        installed.clear();
    }
}
