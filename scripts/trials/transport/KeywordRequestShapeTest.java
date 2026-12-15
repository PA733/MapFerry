package com.ypemc.mapferry.hook;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import static com.ypemc.mapferry.hook.KeywordRequestShape.Action;

/** Raw first-page actions and unsupported controls for the production request reader. */
final class KeywordRequestShapeTest {
    private static int checks;

    private static void check(boolean expected, byte[] bytes) {
        expect(expected ? Action.KEYBOARD : null, bytes, 1);
    }

    private static void expect(Action expected, byte[] bytes, int selection) {
        checks++;
        Action observed = KeywordRequestShape.action(bytes, selection);
        if (expected != observed) throw new AssertionError("Shape " + checks + ": " + observed);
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

    static byte[] from(int element, int action, int context, int event) {
        return message(19, message(4, number(2, element)), number(12, action), number(7, context), number(15, event));
    }

    static byte[] query(int element, int action, int context, int event) {
        return join(message(1, new byte[]{65}), from(element, action, context, event));
    }

    public static void main(String[] args) {
        byte[] keyword = message(1, new byte[]{65});
        byte[] common = join(keyword, message(2), from(4988, 5, 0, 0), message(51, number(2, 2), message(3)));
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
        check(false, join(common, message(12, new byte[]{42})));
        check(false, join(common, keyword));
        check(false, join(common, from(4988, 5, 0, 0)));
        check(false, join(common, number(7, 1)));
        check(false, join(common, new byte[]{(byte) 128}));
        check(false, join(common, new byte[]{(byte) 255, (byte) 255, (byte) 255, (byte) 255, 16}));
        check(false, join(common, new byte[256 * 1024]));
        check(false, query(4988, 18, 0, 0)); // speech
        check(false, query(90077, 0, 89, 0)); // no home record event
        check(false, query(90077, 0, 0, 48834));
        check(false, query(0, 5, 0, 0));
        check(false, join(keyword, message(19)));
        check(false, keyword);
        expect(Action.RECENT, join(query(90077, 0, 89, 48834), message(12)), 1);
        expect(Action.COMPLETION, query(45545, 4, 0, 0), 1);
        byte[] selected = join(query(5361, 4, 0, 0), number(7, 1));
        expect(Action.COMPLETION, selected, 3);
        expect(null, selected, 2); // cached result
        expect(null, selected, 1);
        expect(null, selected, 4);
        expect(null, join(selected, message(53)), 3);
        expect(null, join(selected, message(51, message(1))), 3);
        expect(null, join(selected, message(19, number(15, 48834))), 3);
        System.out.println("OK keyword-actions (" + checks + ")");

    }
}
