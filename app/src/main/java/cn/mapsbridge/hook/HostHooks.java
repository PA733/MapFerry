package cn.mapsbridge.hook;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface.HookHandle;
import io.github.libxposed.api.XposedInterface.Hooker;
import io.github.libxposed.api.XposedModule;

/** Keeps all callbacks passive until installation of the whole host adapter succeeds. */
final class HostHooks {
    private final XposedModule module;
    private final List<HookHandle> installed = new ArrayList<>();
    private volatile boolean active;

    HostHooks(XposedModule module) { this.module = module; }

    void add(Method target, String id, Hooker callback) {
        installed.add(module.hook(target).setId(id).intercept(chain ->
                active ? callback.intercept(chain) : chain.proceed()));
    }

    void activate() {
        active = true;
        installed.clear();
    }

    void discard() {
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
