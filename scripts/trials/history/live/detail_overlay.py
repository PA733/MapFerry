"""Add fixture-only foreground and logging controls to the production detail adapter."""


def install_fixture_host(hook, replace_once):
    """Use a public test origin and restrict the diagnostic adapter to its temporary user."""
    entry = hook / "MapsSearchEntry.java"
    code = entry.read_text()
    install_host = "    private void prepareHost(Context host, boolean reference, JSONObject archive) {"
    code = replace_once(code, install_host, install_host
                        + "\n        if (!com.ypemc.mapferry.core.FixturePois.enabled(host)) return;")
    code = replace_once(code, "        DeviceRegion.GateStatus state = region.gateStatus(owner);\n        if (Log.isLoggable",
                        """        if (!com.ypemc.mapferry.core.FixturePois.supportsQuery(query)
                || !new java.io.File(owner.getNoBackupFilesDir(), "mapsbridge-fixture-armed").isFile()) return false;
        DeviceRegion.GateStatus state = DeviceRegion.GateStatus.MAINLAND;
        if (Log.isLoggable""")
    code = replace_once(code, "            Coordinates center = region.mainlandCenter(owner);",
                        "            Coordinates center = Coordinates.wgs84(23.10889, 113.31889);")
    code = replace_once(code, "else if (region.gateStatus(owner) != DeviceRegion.GateStatus.MAINLAND)",
                        "else if (!com.ypemc.mapferry.core.FixturePois.enabled(owner))")
    code = replace_once(code, "() -> foreground != null && region.gateStatus(foreground) == DeviceRegion.GateStatus.MAINLAND",
                        "() -> foreground != null && com.ypemc.mapferry.core.FixturePois.enabled(foreground)")
    entry.write_text(code)

    bridge = hook / "NativeDetailTransport.java"
    code = bridge.read_text()
    code = replace_once(code, "        boolean local = identity.requiresDispatch(proto);", """        boolean local = identity.requiresDispatch(proto);
        if (!local) Log.i(TAG, "fixture-native-pass");""")
    for statement, event in (("Pending job = new Pending(handle, proto);", "fixture-candidate"),
                             ("accept.invoke(nativeOnlineCallback.newInstance(handle), result, null);", "fixture-detail-delivered"),
                             ("finish.invoke(handle);", "fixture-detail-unavailable")):
        anchor, = (line for line in code.splitlines() if line.strip() == statement)
        indent = anchor[:len(anchor) - len(anchor.lstrip())]
        code = replace_once(code, anchor, anchor + "\n" + indent + f'Log.i(TAG, "{event}");')
    bridge.write_text(code)
