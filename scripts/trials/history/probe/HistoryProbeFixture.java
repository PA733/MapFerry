package com.ypemc.mapferry.hook;

import android.app.Activity;
import android.util.Log;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

import com.ypemc.mapferry.ipc.SearchClient;
import io.github.libxposed.api.XposedModule;

/** The positive control reuses the genuine feature of the very same public landmark. */
final class HistoryProbeFixture {
    private static final String TAG = "MapsHistoryProbe";
    private static final String BASE_ID =
            "76703314:da1b2f58a3b9ba9202b59e557cb43310d2e83a75fb4e188ffebe4c82d94fd779";

    static boolean install(XposedModule module, HostSymbols symbols, Activity activity) {
        if (!symbols.isReferenceBuild()) return false;
        HostHooks observation = new HostHooks(module);
        try {
            if (!ApkInstallIdentity.matches(new String[]{activity.getApplicationInfo().sourceDir},
                    Collections.singletonList(BASE_ID), true)) return false;
            HistoryProbe.install(observation, symbols, activity);
            observation.activate();
            return true;
        } catch (IOException | ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            observation.discard();
            Log.w(TAG, "probe-unavailable " + unavailable.getClass().getSimpleName());
            return false;
        }
    }

    static Object build(NativePlaceResponse responses, String keyword, List<SearchClient.Result> rows,
                        int width, int height, boolean road) throws ReflectiveOperationException {
        SearchClient.Result match = null;
        String verified = null;
        for (SearchClient.Result row : rows) {
            String candidate = HistoryProbe.verifiedFeature(keyword, row);
            if (candidate == null) continue;
            if (match != null) {
                Log.i(TAG, "public-row-ambiguous");
                return responses.build(keyword, rows, width, height, road);
            }
            match = row;
            verified = candidate;
        }
        if (match == null) return responses.build(keyword, rows, width, height, road);
        Object result = responses.build(keyword, Collections.singletonList(match), width, height, road, verified);
        Log.i(TAG, "public-provider-row-with-verified-feature");
        return result;
    }
}
