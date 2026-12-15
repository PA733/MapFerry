package com.ypemc.mapferry.core;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Tiny synthetic MVT. No downloaded map data is embedded in the tests. */
public final class VectorFixture extends ByteArrayOutputStream {
    public static final RoadTile CELL = new RoadTile(14, 13489, 6208);

    private void varint(int value) {
        while ((value & -128) != 0) {
            write(value | 128);
            value >>>= 7;
        }
        write(value);
    }

    private VectorFixture numbers(int... values) {
        for (int v : values) varint(v);
        return this;
    }

    private VectorFixture raw(int tag, byte[] data) {
        numbers(tag << 3 | 2, data.length);
        writeBytes(data);
        return this;
    }

    private VectorFixture string(int tag, String value) {
        return raw(tag, value.getBytes(StandardCharsets.UTF_8));
    }

    private VectorFixture message(int tag, VectorFixture message) {
        return raw(tag, message.toByteArray());
    }

    private void layer(String layer, String category, String name, int type, VectorFixture geometry) {
        VectorFixture feature = new VectorFixture().numbers(8, 12)
                .message(2, new VectorFixture().numbers(0, 0, 1, 1, 2, 2, 3, 3))
                .numbers(24, type).message(4, geometry);
        VectorFixture source = new VectorFixture().string(1, layer).message(2, feature)
                .string(3, "name").string(3, "class").string(3, "name:zh").string(3, "rank")
                .message(4, new VectorFixture().string(1, "default"))
                .message(4, new VectorFixture().string(1, category))
                .message(4, new VectorFixture().string(1, name))
                .message(4, new VectorFixture().numbers(40, 1))
                .numbers(40, 4096, 120, 2);
        message(3, source);
    }

    public static byte[] data() {
        VectorFixture tile = new VectorFixture();
        // The second point lies in the source buffer, owned by a different XYZ.
        tile.layer("poi", "museum", "测试馆", 1, new VectorFixture().numbers(17, 1600, 3600, 1855, 0));
        tile.layer("place", "city", "测试市", 1, new VectorFixture().numbers(9, 2400, 4000));
        tile.layer("transportation", "primary", "", 2,
                new VectorFixture().numbers(9, 127, 3000, 18, 1528, 0, 1400, 0, 9, 200, 600, 10, 5000, 0));
        tile.layer("transportation_name", "primary", "测试路", 2,
                new VectorFixture().numbers(9, 0, 3000, 10, 8000, 0));
        // Exterior clockwise in screen space, followed by one counterclockwise hole.
        tile.layer("water", "pond", "", 3, new VectorFixture().numbers(
                9, 800, 1000, 26, 4000, 0, 0, 5000, 3999, 0, 15,
                9, 1200, 3999, 26, 0, 1000, 1000, 0, 0, 999, 15));
        return tile.toByteArray();
    }

    static byte[] malformed(int type, int... commands) {
        VectorFixture tile = new VectorFixture();
        tile.layer("transportation", "primary", "测试", type, new VectorFixture().numbers(commands));
        return tile.toByteArray();
    }
}
