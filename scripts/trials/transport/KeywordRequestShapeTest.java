package cn.mapsbridge.hook;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/** Run with javac/java together with KeywordRequestShape.java. These are API shapes, not UI actions. */
final class KeywordRequestShapeTest {
    private static void check(boolean expected, byte[] bytes) {
        if (KeywordRequestShape.supports(bytes) != expected) {
            throw new AssertionError("Unexpected classification of " + KeywordRequestShape.tags(bytes));
        }
    }

    private static void varint(ByteArrayOutputStream out, long value) {
        while ((value & ~127L) != 0) {
            out.write((int) (value & 127) | 128);
            value >>>= 7;
        }
        out.write((int) value);
    }

    private static byte[] number(int tag, long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        varint(out, (long) tag << 3);
        varint(out, value);
        return out.toByteArray();
    }

    private static byte[] message(int tag, byte[]... values) {
        byte[] payload = join(values);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        varint(out, ((long) tag << 3) | 2);
        varint(out, payload.length);
        out.write(payload, 0, payload.length);
        return out.toByteArray();
    }

    private static byte[] join(byte[]... fields) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] b : fields) out.write(b, 0, b.length);
        return out.toByteArray();
    }

    public static void main(String[] args) {
        byte[] keyword = message(1, new byte[]{65});
        byte[] common = join(keyword, message(2), message(19), message(51, number(2, 2), message(3)));
        check(true, common);
        check(true, join(common, message(12)));
        check(true, join(common, number(3, 0)));
        check(false, message(2));
        check(false, message(1));
        check(false, join(common, number(3, 10)));
        check(false, join(common, number(31, 1)));
        check(false, join(common, number(34, 1)));
        check(false, join(common, message(51, message(1))));
        check(false, join(common, message(51, number(2, 3))));
        check(true, join(common, message(13, number(2, 1)), message(35), message(58, number(3, 2))));
        check(false, join(common, message(13, number(10, 1))));
        check(false, join(common, message(58, number(3, 1))));
        check(false, join(common, number(57, 1)));
        check(false, join(common, message(44)));
        check(false, join(common, message(53)));
        check(false, join(common, message(72)));
        check(false, join(common, message(833)));
        check(false, join(common, new byte[]{0}));
        check(false, Arrays.copyOf(common, common.length - 1));
        System.out.println("Keyword request shape checks passed");
    }
}
