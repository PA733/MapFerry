package cn.mapsbridge.hook;

/** Projects a first-page Maps 26.48/26.49 keyword request onto the provider search API. */
final class KeywordRequestShape {
    private KeywordRequestShape() {}

    static boolean supports(byte[] proto) {
        return inspect(proto, null);
    }

    /** Trial diagnostics for fixed public inputs only. No field contents are reported. */
    static String tags(byte[] proto) {
        StringBuilder shape = new StringBuilder();
        inspect(proto, shape);
        return shape.toString();
    }

    private static boolean inspect(byte[] data, StringBuilder shape) {
        if (data == null || data.length == 0 || data.length > 256 * 1024) return false;
        try {
            Reader in = new Reader(data, 0, data.length);
            boolean keyword = false;
            boolean convertible = true;
            while (in.next()) {
                if (shape != null && shape.length() < 256) shape.append(in.field).append('.');
                switch (in.field) {
                    case 1: // crbo.e: actual keyword; caller also checks text and awmp.h().
                        keyword = in.type == 2 && in.size > 0;
                        convertible &= keyword;
                        break;
                    case 3: // Optional result offset. A later page cannot use a fresh top-ten search.
                        convertible &= in.type == 0 && in.scalar == 0;
                        break;
                    case 12: // Recent text sets this bytes field to EMPTY. Opaque tokens are host-specific.
                        convertible &= in.type == 2 && in.size == 0;
                        if (shape != null && in.size != 0 && shape.length() < 256) shape.append("(nonempty)");
                        break;
                    case 31: case 34: // Explicit re-search of current viewport (awgr.i).
                        convertible &= in.type == 0 && in.scalar == 0;
                        break;
                    case 13: case 35: case 51: case 58:
                        if (in.type != 2) return false;
                        Reader options = new Reader(data, in.start, in.start + in.size);
                        if (shape != null && shape.length() < 256) shape.append('(');
                        while (options.next()) {
                            if (shape != null && shape.length() < 256) shape.append(options.field).append('.');
                            convertible &= defaultOptions(in.field, options);
                        }
                        if (shape != null && shape.length() < 256) shape.append(')');
                        break;
                    // Rendering, origin and capabilities commonly supplied by Maps to an
                    // ordinary text request. Never copy their contents into provider IPC.
                    case 2: case 11: case 14: case 15: case 16: case 19: case 20: case 32:
                    case 36: case 37: case 38: case 39: case 46: case 47: case 56: case 64:
                    case 68: case 76:
                        convertible &= in.type == 2;
                        break;
                    case 4: case 8: case 24: case 43: case 48: case 62: case 74: case 75:
                        convertible &= in.type == 0;
                        break;
                    default:
                        // Includes categories (57/60), routed requests (44/72), explicit
                        // geographic reference (53), continuation data, and unknown extensions.
                        convertible = false;
                }
            }
            return convertible && keyword;
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    private static boolean defaultOptions(int group, Reader option) {
        switch (group) {
            case 13: // The request constructor sets cqyy.d (13.2) for ordinary searches.
                return option.field == 2 && option.type == 0 && option.scalar == 1;
            case 35: // Optional client identifier appended by that same constructor.
                return option.field == 6 && option.type == 2;
            case 51: // Mode/capabilities supplied by awgb.ar. 51.1 is the applied filter criteria.
                return (option.field == 2 && option.type == 0 && option.scalar == 2)
                        || (option.field == 3 && option.type == 2);
            case 58: // Filter preferences. UNKNOWN_FILTER_PREFERENCE=0, FILTER_ON=1, FILTER_OFF=2.
                return option.field >= 3 && option.field <= 5 && option.type == 0
                        && (option.scalar == 0 || option.scalar == 2);
            default:
                return false;
        }
    }

    private static final class Reader {
        final byte[] data;
        final int end;
        int pos, field, type, start, size;
        long scalar;

        Reader(byte[] data, int pos, int end) {
            this.data = data;
            this.pos = pos;
            this.end = end;
        }

        boolean next() {
            if (pos == end) return false;
            long key = varint();
            if (key <= 0 || key > 0xffffffffL || (key >>> 3) == 0) throw new IllegalArgumentException();
            field = (int) (key >>> 3);
            type = (int) key & 7;
            size = 0;
            scalar = 0;
            if (type == 0) {
                scalar = varint();
                return true;
            }
            long length;
            switch (type) {
                case 1: length = 8; break;
                case 2: length = varint(); break;
                case 5: length = 4; break;
                default: throw new IllegalArgumentException();
            }
            if (length < 0 || length > end - pos) throw new IllegalArgumentException();
            start = pos;
            size = (int) length;
            pos += size;
            return true;
        }

        private long varint() {
            long v = 0;
            for (int shift = 0; shift < 64 && pos < end; shift += 7) {
                int b = data[pos++] & 0xff;
                if (shift == 63 && b > 1) throw new IllegalArgumentException();
                v |= (long) (b & 127) << shift;
                if (b < 128) return v;
            }
            throw new IllegalArgumentException();
        }
    }
}
