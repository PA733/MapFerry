"""Install an offline AMap transport for one temporary Android user in the copied APK sources."""
from pathlib import Path


def install(main, replace_once, *, user_serial):
    if type(user_serial) is not int or not 0 < user_serial <= 2**31 - 1:
        raise ValueError("Expected the positive serial of the temporary Android user")

    java = Path(main) / "java"
    fixture = java / "com/ypemc/mapferry/core/FixturePois.java"
    fixture.parent.mkdir(parents=True, exist_ok=True)
    source = Path(__file__).with_name("FixturePois.java").read_text()
    fixture.write_text(replace_once(source, "__FIXTURE_USER_SERIAL__", str(user_serial)))

    # The ContentProvider and the Messenger service must both see the same
    # synthetic profile. Keep it entirely in memory for this one test user.
    settings = java / "com/ypemc/mapferry/ui/SearchSettings.java"
    anchor = "    public SearchSettings(Context context) {"
    code = replace_once(settings.read_text(), anchor, """    private final boolean fixture;

""" + anchor + """
        fixture = com.ypemc.mapferry.core.FixturePois.enabled(context);""")
    anchor = "    public Engines engines() {"
    code = replace_once(code, anchor, anchor + """
        if (fixture) {
            Properties data = new Properties();
            data.setProperty("default", "AMAP");
            data.setProperty("AMAP", "offline-fixture");
            return new Engines(data);
        }""")
    anchor = "    public Profile load(Provider provider) throws IOException {"
    settings.write_text(replace_once(code, anchor, anchor + """
        if (fixture) return provider == Provider.AMAP ? new Profile("广州市", "offline-fixture", "") : null;"""))

    service = java / "com/ypemc/mapferry/ipc/SearchService.java"
    code = replace_once(service.read_text(), "import com.ypemc.mapferry.core.PlaceSearch;",
                        "import com.ypemc.mapferry.core.PlaceSearch;\nimport com.ypemc.mapferry.core.FixturePois;")
    code = replace_once(code, "            PlaceSearch search = new PlaceSearch();",
                        "            PlaceSearch search = FixturePois.search(this);")
    code = replace_once(code, "place = new PlaceSearch().detail(ref.provider, ref.poiId,",
                        "place = FixturePois.search(this).detail(ref.provider, ref.poiId,")
    code = replace_once(code, 'case AMAP -> "高德地图";',
                        'case AMAP -> FixturePois.enabled(this) ? "离线试验地点" : "高德地图";')
    service.write_text(code)
