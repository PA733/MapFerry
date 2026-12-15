package com.ypemc.mapferry.hook;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/** Bounded, read-only protobuf views shared by the Maps request adapters. */
final class NativeProto {
    private NativeProto() {}

    static final class Message {
        static final Message EMPTY = new Message(ByteBuffer.allocate(0));
        final List<Field> fields = new ArrayList<>();

        Message(ByteBuffer in) {
            while (in.hasRemaining()) {
                int offset = in.position();
                long tag = varint(in);
                if (fields.size() >= 256 || tag < 8 || tag > 0xffffffffL) throw new IllegalArgumentException();
                int number = (int) (tag >>> 3);
                int type = (int) tag & 7;
                if (type == 0) {
                    fields.add(new Field(number, type, varint(in), null, offset));
                    continue;
                }
                long size;
                switch (type) {
                    case 1: size = 8; break;
                    case 2: size = varint(in); break;
                    case 5: size = 4; break;
                    default: throw new IllegalArgumentException();
                }
                if (size < 0 || size > in.remaining()) throw new IllegalArgumentException();
                ByteBuffer bytes = in.slice();
                bytes.limit((int) size);
                fields.add(new Field(number, type, 0, bytes, offset));
                in.position(in.position() + (int) size);
            }
        }

        List<Field> all(int number) {
            List<Field> matches = new ArrayList<>();
            for (Field field : fields) if (field.number == number) matches.add(field);
            return matches;
        }

        String enumCode(int number) {
            Field field = single(number);
            if (field == null) return "-";
            return field.type == 0 && field.value >= 0 && field.value < 64 ? Long.toString(field.value) : "?";
        }

        String schema() {
            StringBuilder result = new StringBuilder();
            long seen = 0;
            for (Field field : fields) {
                if (field.number > 63 || (seen & (1L << field.number)) != 0) continue;
                if (Long.bitCount(seen) == 16) { result.append('+'); break; }
                seen |= 1L << field.number;
                if (result.length() > 0) result.append(',');
                result.append(field.number).append(':').append(field.type);
            }
            return result.toString();
        }

        boolean hasAny(int... numbers) {
            for (Field field : fields) {
                for (int number : numbers) if (field.number == number) return true;
            }
            return false;
        }

        Field single(int number) {
            Field found = null;
            for (Field field : fields) {
                if (field.number != number) continue;
                if (found != null) throw new IllegalArgumentException();
                found = field;
            }
            return found;
        }

        Message message(int number) {
            Field field = single(number);
            return field == null ? EMPTY : new Message(field.bytes(2));
        }

        long integer(int number, long missing) {
            Field field = single(number);
            if (field == null) return missing;
            if (field.type != 0) throw new IllegalArgumentException();
            return field.value;
        }

        double coordinate(int number) {
            Field field = single(number);
            if (field == null) throw new IllegalArgumentException();
            return field.bytes(1).order(ByteOrder.LITTLE_ENDIAN).getDouble();
        }

        double signedE7(int number) {
            Field field = single(number);
            if (field == null) throw new IllegalArgumentException();
            return field.bytes(5).order(ByteOrder.LITTLE_ENDIAN).getInt() * 1e-7;
        }

        private static long varint(ByteBuffer in) {
            long value = 0;
            for (int shift = 0; shift < 64; shift += 7) {
                int b = in.get() & 255;
                if (shift == 63 && b > 1) throw new IllegalArgumentException();
                value |= (long) (b & 127) << shift;
                if (b < 128) return value;
            }
            throw new IllegalArgumentException();
        }
    }

    static final class Field {
        final int number, type;
        final long value;
        final ByteBuffer data;

        final int offset;

        Field(int number, int type, long value, ByteBuffer data, int offset) {
            this.offset = offset;
            this.number = number;
            this.type = type;
            this.value = value;
            this.data = data;
        }

        ByteBuffer bytes(int expectedType) {
            if (type != expectedType) throw new IllegalArgumentException();
            return data.duplicate();
        }
    }
}
