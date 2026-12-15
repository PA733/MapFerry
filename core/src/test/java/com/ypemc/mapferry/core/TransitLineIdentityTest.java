package com.ypemc.mapferry.core;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

final class TransitLineIdentityTest {
    private static final List<Coordinates> PATH = List.of(Coordinates.gcj02(23.1, 113.3), Coordinates.gcj02(23.2, 113.3));

    static void run() throws IOException {
        Path asset = Path.of("../app/src/main/assets").resolve(MetroColorCatalog.ASSET);
        MetroColorCatalog catalog = MetroColorCatalog.read(Files.newInputStream(asset));
        RoutePlan.Step guangzhou = metro("广州市", "广州地铁１号线(西塱--广州东站)", "");
        RoutePlan.Step shanghai = metro("上海", "轨道交通1号线", "");
        check(catalog.rgb(Provider.AMAP, guangzhou) == 0xF3D03E);
        check(catalog.rgb(Provider.BAIDU, shanghai) == 0xE3002B);
        check(catalog.rgb(Provider.BAIDU, metro("北京", "1号线", "")) == 0xC23A30);
        check(catalog.rgb(Provider.BAIDU, metro("香港特別行政區", "港鐵迪士尼綫", "")) == 0xE66EA5);
        check(catalog.rgb(Provider.AMAP, metro("440300", "6号线支线", "")) == 0x168773);
        check(catalog.rgb(Provider.AMAP, metro("深圳", "6号线(未知支线)", "")) < 0);
        check(catalog.rgb(Provider.AMAP, ride(RoutePlan.Vehicle.TRAM, "广州", "海珠有轨1号线", "")) == 0x61C013);
        check(catalog.rgb(Provider.AMAP, ride(RoutePlan.Vehicle.BUS, "广州", "海珠有轨1号线", "")) < 0);
        check(catalog.rgb(Provider.BAIDU, metro("镇江", "宁句线", "")) == 0xC98BDB);
        check(catalog.rgb(Provider.AMAP, metro("", "1号线", "")) < 0);
        check(catalog.rgb(Provider.AMAP, metro("陌生城市", "1号线", "")) < 0);
        check(catalog.rgb(Provider.AMAP, metro("", "机场线别名", "440100023025")) == 0x00B5E2);
        check(catalog.rgb(Provider.BAIDU, metro("", "机场线别名", "440100023025")) < 0);

        // Deliberately conflicting IDs must be disambiguated by evidence from the same city.
        String conflicts = "110000\t北京\t演示线\t010203\t42\n440100\t广州\t演示线\t030201\t42\n";
        MetroColorCatalog fixture = MetroColorCatalog.read(new ByteArrayInputStream(conflicts.getBytes(StandardCharsets.UTF_8)));
        check(fixture.rgb(Provider.AMAP, metro("", "", "42")) < 0);
        check(fixture.rgb(Provider.AMAP, metro("北京", "别名", "42")) == 0x010203);

        String local = key(guangzhou);
        check(local.equals(TransitLineIdentity.key(Provider.BAIDU, metro("广州", "1号线(西塱方向)", ""))));
        check(!local.equals(key(shanghai)));
        check(!local.equals(key(metro("广州", "1号线(支线)", ""))));
        check(key(metro("", "1号线", "")) == null);
        check(key(metro("广州", "地铁", "")) == null);
        check(!key(ride(RoutePlan.Vehicle.BUS, "广州", "夜11路", "")).equals(key(ride(RoutePlan.Vehicle.BUS, "广州", "11路", ""))));
        check(!key(ride(RoutePlan.Vehicle.BUS, "广州", "11路", "")).equals(key(ride(RoutePlan.Vehicle.BUS, "佛山", "11路", ""))));
        check(key(ride(RoutePlan.Vehicle.TRAIN, "", "g102次列车", "")).equals(
                TransitLineIdentity.key(Provider.BAIDU, ride(RoutePlan.Vehicle.TRAIN, "上海市", "G102", ""))));
        check(key(ride(RoutePlan.Vehicle.TRAIN, "", "机场快线", "")) == null);
        check(key(ride(RoutePlan.Vehicle.TRAIN, "", "V6012", "")) != null);
        check(key(ride(RoutePlan.Vehicle.TRAIN, "", "1462次", "")).equals(key(ride(RoutePlan.Vehicle.TRAIN, "上海", "1462", ""))));
        check(key(ride(RoutePlan.Vehicle.BUS, "", "", "12345")).equals(key(ride(RoutePlan.Vehicle.BUS, "", "8路", "12345"))));
        check(TransitLineIdentity.providerKey(Provider.AMAP, ride(RoutePlan.Vehicle.BUS, "广州", "8路", "12345"))
                .equals(key(ride(RoutePlan.Vehicle.BUS, "", "8路", "12345"))));
        check(!key(ride(RoutePlan.Vehicle.BUS, "", "", "12345")).equals(
                TransitLineIdentity.key(Provider.BAIDU, ride(RoutePlan.Vehicle.BUS, "", "", "12345"))));
    }

    private static RoutePlan.Step metro(String city, String name, String id) {
        return ride(RoutePlan.Vehicle.METRO, city, name, id);
    }

    private static RoutePlan.Step ride(RoutePlan.Vehicle vehicle, String city, String name, String id) {
        return new RoutePlan.Step(RoutePlan.Mode.TRANSIT, "", PATH, name, "", "", 100, -1, vehicle, -1, "", -1,
                -1, List.of(), city, id);
    }

    private static String key(RoutePlan.Step step) {
        return TransitLineIdentity.key(Provider.AMAP, step);
    }

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError("Transit line identity or catalog mismatch");
    }
}
