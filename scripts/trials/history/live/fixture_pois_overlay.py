"""Install an offline AMap transport for one temporary Android user in the copied APK sources."""
from pathlib import Path


def install(main, replace_once, *, user_serial):
    if type(user_serial) is not int or not 0 < user_serial <= 2**31 - 1:
        raise ValueError("Expected the positive serial of the temporary Android user")

    java = Path(main) / "java"
    fixture = java / "dev/mapsbridge/core/FixturePois.java"
    fixture.parent.mkdir(parents=True, exist_ok=True)
    source = Path(__file__).with_name("FixturePois.java").read_text()
    fixture.write_text(replace_once(source, "__FIXTURE_USER_SERIAL__", str(user_serial)))

    settings = java / "cn/mapsbridge/ui/SearchSettings.java"
    anchor = "    public Provider defaultProvider() {"
    settings.write_text(replace_once(settings.read_text(), anchor, """    public static Profile offlineFixtureProfile() {
        return new Profile("广州市", "offline-fixture", "");
    }

""" + anchor))

    service = java / "cn/mapsbridge/ipc/SearchService.java"
    code = replace_once(service.read_text(), "import dev.mapsbridge.core.PlaceSearch;",
                        "import dev.mapsbridge.core.PlaceSearch;\nimport dev.mapsbridge.core.FixturePois;")
    code = replace_once(code, "\n        Provider provider = settings.defaultProvider();\n",
                        "\n        Provider provider = FixturePois.enabled(this) ? Provider.AMAP : settings.defaultProvider();\n")
    code = replace_once(code, "            profile = settings.load(provider);",
                        "            profile = loadProfile(settings, provider);")
    for variable in ("profile", "current"):
        code = replace_once(code, f"SearchSettings.Profile {variable} = settings.load(ref.provider);",
                            f"SearchSettings.Profile {variable} = loadProfile(settings, ref.provider);")
    anchor = "    private void fetchDetails(Request job,"
    code = replace_once(code, anchor, """    private SearchSettings.Profile loadProfile(SearchSettings settings, Provider provider)
            throws IOException {
        if (provider == Provider.AMAP && FixturePois.enabled(this)) return SearchSettings.offlineFixtureProfile();
        return settings.load(provider);
    }

""" + anchor)
    code = replace_once(code, "            PlaceSearch search = new PlaceSearch();",
                        "            PlaceSearch search = FixturePois.search(this);")
    code = replace_once(code, "Place place = new PlaceSearch().detail(ref.provider, ref.poiId,",
                        "Place place = FixturePois.search(this).detail(ref.provider, ref.poiId,")
    code = replace_once(code, 'result.putString(SearchWire.SOURCE, (provider == Provider.AMAP ? "高德地图" : "百度地图")',
                        'result.putString(SearchWire.SOURCE, (FixturePois.enabled(this) ? "离线试验地点"'
                        ' : provider == Provider.AMAP ? "高德地图" : "百度地图")')
    service.write_text(code)
