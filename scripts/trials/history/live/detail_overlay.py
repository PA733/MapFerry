"""Build an opt-in 26.49 Maps detail transport in a temporary module source tree."""
from pathlib import Path
import shutil


def install(hook, replace_once, *, issue_aliases):
    for name in ("NativeDetailIdentity.java", "NativeDetailTransport.java"):
        shutil.copyfile(Path(__file__).with_name(name), hook / name)

    entry = hook / "MapsSearchEntry.java"
    code = entry.read_text()
    field = "    private NativePlaceResponse responses;"
    code = replace_once(code, field, field + "\n    private NativeDetailTransport detailTransport;")
    code = replace_once(code, "            hooks.activate();",
                        "            hooks.activate();\n            installDetails(activity, symbols);")
    anchor = "    private void resumed(Activity activity) {"
    code = replace_once(code, anchor, """    private void installDetails(Activity activity, HostSymbols symbols) {
        if (!symbols.isReferenceBuild()) return;
        HostHooks detailHooks = new HostHooks(this);
        try {
            if (!ApkInstallIdentity.matches(new String[]{activity.getApplicationInfo().sourceDir},
                    java.util.Collections.singletonList(
                            "76703314:da1b2f58a3b9ba9202b59e557cb43310d2e83a75fb4e188ffebe4c82d94fd779"),
                    true)) return;
            NativeDetailTransport installed = NativeDetailTransport.install(detailHooks, symbols,
                    activity.getApplicationContext(), responses,
                    () -> foreground != null && region.gateStatus(foreground) == DeviceRegion.GateStatus.MAINLAND);
            detailHooks.activate();
            detailTransport = installed;
        } catch (IOException | ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            detailHooks.discard();
            Log.w(TAG, "Detail adapter unavailable: " + unavailable.getClass().getSimpleName());
        }
    }

""" + anchor)
    code = replace_once(code, "                    execution.clear();",
                        "                    execution.clear();\n                    if (detailTransport != null) detailTransport.clear();")
    if issue_aliases:
        for query in ("query", "waitingQuery"):
            statement = "completion.whileCurrent(() -> client.search(" + query + ", center));"
            code = replace_once(code, statement, "completion.whileCurrent(() -> search(" + query + ", center));")
        anchor = "        void begin(String query, Coordinates center) {"
        code = replace_once(code, anchor, """        private void search(String query, Coordinates center) {
            if (detailTransport == null) client.search(query, center);
            else client.searchWithAliases(query, center);
        }

""" + anchor)
    entry.write_text(code)

    projection = hook / "NativePlaceResponse.java"
    code = projection.read_text()
    code = replace_once(code, "            if (place.address != null && !place.address.isEmpty()) row.text(4, place.address);",
                        """            if (place.address != null && !place.address.isEmpty()) {
                row.text(4, place.address);  // cqyu.s: result address lines (ooi.bF).
                row.text(24, place.address); // cqyu.t: formatted place-sheet address (ooi.bx).
            }""")
    code = replace_once(code, "            if (!ambiguous.contains(key)) {",
                        """            boolean hasAlias = place.alias != null && place.alias.low != 0
                    && cn.mapsbridge.ipc.PlaceAliasStore.hasAliasPrefix(place.alias.high);
            if (hasAlias || !ambiguous.contains(key)) {""")
    code = replace_once(code, "                identifier.text(5, key); // ccnl.g: normalized coordinate-only lookup",
                        """                if (hasAlias) {
                    identifier.text(1, "0x" + Long.toHexString(place.alias.high)
                            + ":0x" + Long.toHexString(place.alias.low));
                } else {
                    identifier.text(5, key);
                }""")
    projection.write_text(code)


def install_fixture_host(hook, replace_once):
    """Use a public test origin and restrict the diagnostic adapter to its temporary user."""
    entry = hook / "MapsSearchEntry.java"
    code = entry.read_text()
    install_host = "    private void installHost(Activity activity, JSONObject profile) {"
    code = replace_once(code, install_host, install_host
                        + "\n        if (!dev.mapsbridge.core.FixturePois.enabled(activity)) return;")
    code = replace_once(code, "        new Request(activity, completion).begin(query, center);",
                        """        if (!dev.mapsbridge.core.FixturePois.supportsQuery(query)
                || !new java.io.File(activity.getNoBackupFilesDir(), "mapsbridge-fixture-armed").isFile()) return false;
        new Request(activity, completion).begin(query, Coordinates.wgs84(23.10889, 113.31889));""")
    code = replace_once(code, "() -> foreground != null && region.gateStatus(foreground) == DeviceRegion.GateStatus.MAINLAND",
                        "() -> foreground != null && dev.mapsbridge.core.FixturePois.enabled(foreground)")
    entry.write_text(code)

    bridge = hook / "NativeDetailTransport.java"
    code = bridge.read_text()
    code = replace_once(code, "        if (!identity.requiresDispatch(proto)) return false;", """        if (!identity.requiresDispatch(proto)) {
            Log.i(TAG, "fixture-native-pass");
            return false;
        }""")
    for statement, event in (("Pending job = new Pending(handle, proto);", "fixture-candidate"),
                             ("accept.invoke(nativeOnlineCallback.newInstance(handle), result, null);", "fixture-detail-delivered"),
                             ("finish.invoke(handle);", "fixture-detail-unavailable")):
        anchor, = (line for line in code.splitlines() if line.strip() == statement)
        indent = anchor[:len(anchor) - len(anchor.lstrip())]
        code = replace_once(code, anchor, anchor + "\n" + indent + f'Log.i(TAG, "{event}");')
    bridge.write_text(code)
