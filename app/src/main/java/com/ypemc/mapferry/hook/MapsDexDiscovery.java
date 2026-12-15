package com.ypemc.mapferry.hook;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Local, read-only discovery. Unique static candidates still require a verified behavior profile. */
public final class MapsDexDiscovery {
    private static final Pattern DEX = Pattern.compile("classes(?:[2-9]|[1-9][0-9]+)?\\.dex");
    private static final int MAX_DEX_BYTES = 48 * 1024 * 1024;
    static final String FORMAT = "MapsBridge dex shapes 5";

    private MapsDexDiscovery() {}

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static String hex(byte[] bytes, int length) {
        StringBuilder out = new StringBuilder(2 * length);
        for (int i = 0; i < length; i++) {
            out.append(Character.forDigit((bytes[i] >>> 4) & 15, 16));
            out.append(Character.forDigit(bytes[i] & 15, 16));
        }
        return out.toString();
    }

    static String digest(String value) {
        return hex(sha256().digest(value.getBytes(StandardCharsets.UTF_8)), 16);
    }

    interface Visitor {
        void visit(Dex dex, Definition cls) throws IOException;
    }

    static void visit(String[] apks, Visitor visitor) throws IOException {
        int count = 0;
        Set<String> seen = new HashSet<>();
        for (String path : apks) {
            try (ZipFile apk = new ZipFile(path)) {
                Enumeration<? extends ZipEntry> entries = apk.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    if (!DEX.matcher(entry.getName()).matches()) continue;
                    long size = entry.getSize();
                    if (size < 112 || size > MAX_DEX_BYTES) throw new IOException("Unsupported DEX size");
                    byte[] data = new byte[(int) size];
                    try (java.io.DataInputStream stream = new java.io.DataInputStream(apk.getInputStream(entry))) {
                        stream.readFully(data);
                        if (stream.read() != -1) throw new IOException("Invalid DEX entry size");
                    }
                    Dex dex = new Dex(data);
                    for (int i = 0; i < dex.count[5]; i++) {
                        Definition def = dex.definition(i);
                        if (!seen.add(def.name)) throw new IOException("Duplicate DEX class");
                        visitor.visit(dex, def);
                    }
                    count++;
                }
            } catch (IndexOutOfBoundsException | NegativeArraySizeException malformed) {
                throw new IOException("Malformed DEX", malformed);
            }
        }
        if (count == 0) throw new IOException("Missing DEX");
    }

    static final class Member {
        int flags, index, code;
        String name, key, shape, descriptor;
    }

    static final class Definition {
        String name, parent, shape;
        List<String> interfaces;
        Member[] fields, methods;
    }

    private static String normalized(String name) {
        int array = name.indexOf('[');
        if (array >= 0) return normalized(name.substring(0, array)) + name.substring(array);
        if (name.indexOf('.') >= 0 || PRIMITIVES.containsValue(name)) return name;
        return "@";
    }

    private static final Map<Character, String> PRIMITIVES = primitiveNames();
    private static Map<Character, String> primitiveNames() {
        String[] names = {"void", "boolean", "byte", "short", "char", "int", "long", "float", "double"};
        Map<Character, String> result = new HashMap<>();
        for (int i = 0; i < names.length; i++) result.put("VZBSCIJFD".charAt(i), names[i]);
        return result;
    }

    static String javaName(String descriptor) throws IOException {
        if (descriptor.startsWith("[")) return javaName(descriptor.substring(1)) + "[]";
        if (descriptor.startsWith("L") && descriptor.endsWith(";"))
            return descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
        String primitive = descriptor.length() == 1 ? PRIMITIVES.get(descriptor.charAt(0)) : null;
        if (primitive == null) throw new IOException("Invalid DEX type");
        return primitive;
    }

    static final class Dex {
        final byte[] b;
        final int[] count = new int[6], table = new int[6];
        final String[] strings, types, normTypes, signatures, parameters;
        Dex(byte[] bytes) throws IOException {
            b = bytes;
            String magic = new String(b, 0, 8, StandardCharsets.US_ASCII);
            if (!magic.matches("dex\\n(035|037|038|039|040)\\x00") || i32(32) != b.length
                    || i32(36) != 112 || i32(40) != 0x12345678) throw new IOException("Unsupported DEX header");
            int[] stride = {4, 4, 12, 8, 8, 32};
            for (int t = 0; t < count.length; t++) {
                count[t] = i32(56 + 8 * t);
                table[t] = i32(60 + 8 * t);
                if (count[t] < 0 || table[t] < 0 || count[t] > (b.length - table[t]) / stride[t])
                    throw new IOException("Invalid DEX table");
            }
            strings = new String[count[0]];
            types = new String[count[1]];
            normTypes = new String[count[1]];
            for (int i = 0; i < types.length; i++) {
                types[i] = javaName(string(i32(table[1] + i * 4)));
                normTypes[i] = normalized(types[i]);
            }
            signatures = new String[count[2]];
            parameters = new String[count[2]];
            for (int i = 0; i < signatures.length; i++) {
                int at = table[2] + 12 * i;
                int list = i32(at + 8);
                parameters[i] = "(" + String.join(",", typeList(list, types)) + ")";
                signatures[i] = "(" + String.join(",", typeList(list, normTypes)) + ")" + normTypes[i32(at + 4)];
            }
        }

        int u16(int p) { return (b[p] & 255) | ((b[p + 1] & 255) << 8); }
        int i32(int p) { return u16(p) | (u16(p + 2) << 16); }
        int leb(int[] pos) throws IOException {
            int value = 0;
            for (int shift = 0; shift <= 28; shift += 7) {
                int v = b[pos[0]++] & 255;
                if (shift == 28 && v > 7) throw new IOException("Oversize DEX index");
                value |= (v & 127) << shift;
                if (v < 128) return value;
            }
            throw new IOException("Invalid DEX index");
        }

        List<String> typeList(int p, String[] names) throws IOException {
            if (p == 0) return Collections.emptyList();
            int n = i32(p);
            if (n < 0 || n > (b.length - p - 4) / 2) throw new IOException("Invalid type list");
            List<String> result = new ArrayList<>(n);
            for (int i = 0; i < n; i++) result.add(names[u16(p + 4 + i * 2)]);
            return result;
        }

        String string(int id) throws IOException {
            if (strings[id] != null) return strings[id];
            int[] pos = {i32(table[0] + 4 * id)};
            int chars = leb(pos);
            int p = pos[0];
            if (chars > b.length - p) throw new IOException("Invalid DEX string");
            // Modified UTF-8, including surrogate pairs and embedded NULs.
            StringBuilder result = new StringBuilder(chars);
            while (result.length() < chars) {
                int a = b[p++] & 255;
                if ((a & 128) == 0 && a != 0) result.append((char) a);
                else if ((a & 224) == 192) result.append((char) ((a & 31) << 6 | continuation(p++)));
                else if ((a & 240) == 224) result.append((char) ((a & 15) << 12 | continuation(p++) << 6 | continuation(p++)));
                else throw new IOException("Invalid DEX string");
            }
            if (b[p] != 0) throw new IOException("Unterminated DEX string");
            return strings[id] = result.toString();
        }
        int continuation(int pos) throws IOException {
            int v = b[pos] & 255;
            if ((v & 192) != 128) throw new IOException("Invalid DEX string");
            return v & 63;
        }

        Definition definition(int index) throws IOException {
            int p = table[5] + index * 32;
            Definition cls = new Definition();
            cls.name = types[i32(p)];
            cls.parent = i32(p + 8) == -1 ? "" : types[i32(p + 8)];
            cls.interfaces = typeList(i32(p + 12), types);
            List<String> tokens = new ArrayList<>();
            tokens.add("P" + normalized(cls.parent) + ":" + i32(p + 4));
            for (String iface : cls.interfaces) tokens.add("I" + normalized(iface));
            int[] pos = {i32(p + 24)};
            int[] lengths = new int[4];
            if (pos[0] != 0) {
                for (int i = 0; i < 4; i++) {
                    lengths[i] = leb(pos);
                    if (lengths[i] > count[i < 2 ? 3 : 4]) throw new IOException("Invalid DEX member list");
                }
            }
            cls.fields = new Member[lengths[0] + lengths[1]];
            cls.methods = new Member[lengths[2] + lengths[3]];
            for (int section = 0; section < 4; section++) {
                boolean method = section >= 2;
                int id = 0, first = (section & 1) == 0 ? 0 : lengths[section - 1];
                for (int j = 0; j < lengths[section]; j++) {
                    id += leb(pos);
                    int at = table[method ? 4 : 3] + id * 8;
                    Member m = new Member();
                    m.flags = leb(pos);
                    m.index = id;
                    m.name = string(i32(at + 4));
                    int ty = u16(at + 2);
                    m.key = m.name + (method ? parameters[ty] : "");
                    String special = method && m.name.startsWith("<") ? m.name : "";
                    m.shape = m.flags + ":" + special + (method ? signatures[ty] : normTypes[ty]);
                    if (method) {
                        String params = parameters[ty];
                        String ret = types[i32(table[2] + 12 * ty + 4)];
                        m.descriptor = m.flags + "/" + special + "/" + ret + "/"
                                + params.substring(1, params.length() - 1);
                    } else {
                        m.descriptor = m.flags + "//" + types[ty] + "/";
                    }
                    tokens.add((method ? "M" : "F") + m.shape);
                    if (method) m.code = leb(pos);
                    (method ? cls.methods : cls.fields)[first + j] = m;
                }
            }
            cls.shape = bag(tokens);
            return cls;
        }

        int width(int p, int first) throws IOException {
            if ((first & 255) != 0 || first == 0) return WIDTH[first & 255];
            if (first == 256) return 4 + 2 * u16(p + 2);
            if (first == 512) return 2 + 4 * u16(p + 2);
            if (first == 768) {
                long bytes = Integer.toUnsignedLong(i32(p + 4)) * u16(p + 2);
                if (bytes > b.length) throw new IOException("Invalid DEX array payload");
                return 4 + (int) ((bytes + 1) / 2);
            }
            throw new IOException("Unknown DEX payload");
        }

        String body(Member method, Map<Integer, List<Integer>> sites) throws IOException {
            if (method.code == 0) return "-";
            int start = method.code + 16, units = i32(method.code + 12);
            if (units < 0 || units > (b.length - start) / 2) throw new IOException("Invalid DEX code range");
            // Hash registers, constants and control flow; normalize only pool indices and host names.
            StringBuilder tokens = new StringBuilder();
            for (int pc = 0; pc < units;) {
                int p = start + 2 * pc, first = u16(p), op = first & 255;
                int width = width(p, first), skip = 0;
                String ref = null;
                if (op == 0x1a || op == 0x1b) {
                    skip = op == 0x1a ? 1 : 2;
                    ref = string(skip == 1 ? u16(p + 2) : i32(p + 2));
                } else if (op == 0x1c || op == 0x1f || op == 0x20 || op >= 0x22 && op <= 0x25) {
                    ref = normTypes[u16(p + 2)];
                    skip = 1;
                } else if (op >= 0x52 && op <= 0x6d) {
                    int field = u16(p + 2), at = table[3] + 8 * field;
                    ref = normTypes[u16(at)] + ":" + normTypes[u16(at + 2)];
                    if (sites != null) sites.computeIfAbsent(field, unused -> new ArrayList<>()).add(pc);
                    skip = 1;
                } else if (op >= 0x6e && op <= 0x72 || op >= 0x74 && op <= 0x78) {
                    int at = table[4] + 8 * u16(p + 2);
                    String owner = normTypes[u16(at)];
                    ref = owner + (owner.equals("@") ? "" : string(i32(at + 4))) + signatures[u16(at + 2)];
                    skip = 1;
                }
                if (width <= 0 || width > units - pc) throw new IOException("Invalid DEX instruction");
                tokens.append(first).append(',');
                if (ref != null) tokens.append(ref.length()).append(':').append(ref).append(',');
                for (int n = skip + 1; n < width; n++) tokens.append(u16(p + 2 * n)).append(',');
                pc += width;
            }
            return digest(tokens.toString());
        }
    }

    private static final int[] WIDTH = widths();
    private static int[] widths() {
        int[] out = new int[256];
        int[][] groups = {
            {0,1,4,4,7,7,10,18,29,30,33,33,39,40,0x7b,0x8f,0xb0,0xcf},
            {2,2,5,5,8,8,19,19,21,22,25,26,28,28,31,32,34,35,41,41,0x2d,0x3d,0x44,0x6d,0x90,0xaf,0xd0,0xe2,0xfe,0xff},
            {3,3,6,6,9,9,20,20,23,23,27,27,36,38,42,44,0x6e,0x72,0x74,0x78,0xfc,0xfd},
            {0xfa,0xfb}, {24,24}
        };
        for (int w = 0; w < groups.length; w++) {
            for (int i = 0; i < groups[w].length; i += 2)
                Arrays.fill(out, groups[w][i], groups[w][i + 1] + 1, w + 1);
        }
        return out;
    }

    static String bag(List<String> values) {
        Collections.sort(values);
        return digest(String.join("\n", values));
    }

    static final class Signatures {
        final Map<Member, String> members = new HashMap<>();
        final String behavior;
        Signatures(Dex dex, Definition cls) throws IOException {
            List<String> bodies = new ArrayList<>();
            Map<Integer, List<String>> fieldSites = new HashMap<>();
            for (Member method : cls.methods) {
                Map<Integer, List<Integer>> sites = new HashMap<>();
                String fingerprint = digest(method.shape + ":" + dex.body(method, sites));
                members.put(method, fingerprint);
                bodies.add(fingerprint);
                for (Map.Entry<Integer, List<Integer>> site : sites.entrySet()) {
                    fieldSites.computeIfAbsent(site.getKey(), unused -> new ArrayList<>())
                            .add(fingerprint + site.getValue());
                }
            }
            for (Member field : cls.fields) {
                List<String> refs = fieldSites.get(field.index);
                String usage = refs == null ? "-" : bag(refs);
                members.put(field, digest(field.shape + ":" + usage));
            }
            behavior = bag(bodies);
        }
    }

    private static class Role {
        String name, shape, behavior;
        int matches;
        Map<String, String> expected = new HashMap<>();
        Map<String, String> declarations = new HashMap<>();
        Map<String, List<String>> candidates = new HashMap<>();
    }

    private static String mappedType(String type, Properties out) {
        if (type.isEmpty()) return type;
        if (type.endsWith("[]")) {
            String element = mappedType(type.substring(0, type.length() - 2), out);
            return element == null ? null : element + "[]";
        }
        if (type.contains(".") || PRIMITIVES.containsValue(type)) return type;
        return out.getProperty("class." + type);
    }

    private static boolean fits(String expected, String actual, Properties symbols, boolean exactBody) {
        String[] a = expected.split("/", -1), b = actual.split("/", -1);
        if (!a[0].equals(b[0]) || !a[1].equals(b[1])) return false;
        String[] wanted = (a[2] + "," + a[3]).split(",", -1);
        String[] present = (b[2] + "," + b[3]).split(",", -1);
        if (wanted.length != present.length) return false;
        for (int i = 0; i < wanted.length; i++) {
            String mapped = mappedType(wanted[i], symbols);
            if (mapped == null) {
                if (!exactBody || !normalized(wanted[i]).equals(normalized(present[i]))) return false;
            } else if (!mapped.equals(present[i])) return false;
        }
        return true;
    }

    private static void inspectDeclarations(String[] apks, Collection<Role> roles, Properties symbols,
                                            Set<String> conflicts) throws IOException {
        Map<String, List<Role>> byOwner = new HashMap<>();
        for (Role role : roles) {
            String target = symbols.getProperty("class." + role.name);
            if (target != null && !role.declarations.isEmpty())
                byOwner.computeIfAbsent(target, unused -> new ArrayList<>()).add(role);
        }
        visit(apks, (dex, cls) -> {
            List<Role> owners = byOwner.get(cls.name);
            if (owners == null) return;
            Signatures sigs = new Signatures(dex, cls);
            for (Role role : owners) {
                for (Map.Entry<String, String> entry : role.declarations.entrySet()) {
                    String key = entry.getKey();
                    if (conflicts.contains(key)) continue;
                    boolean isField = key.startsWith("field.");
                    boolean uniqueInReference = entry.getValue().startsWith("+");
                    String descriptor = entry.getValue().substring(1);
                    List<String> sameBody = new ArrayList<>(), sameType = new ArrayList<>();
                    for (Member m : isField ? cls.fields : cls.methods) {
                        boolean exact = sigs.members.get(m).equals(role.expected.get(key));
                        if (fits(descriptor, m.descriptor, symbols, exact)) {
                            if (uniqueInReference) sameType.add(m.name);
                            if (exact) sameBody.add(m.name);
                        }
                    }
                    String prior = symbols.getProperty(key);
                    List<String> candidates = sameBody.isEmpty() ? sameType : sameBody;
                    if (prior != null) {
                        // A qualified use site carries the actual declaration. A known
                        // descriptor disagreement invalidates it, even when the name survived.
                        boolean compatible = false;
                        for (Member m : isField ? cls.fields : cls.methods)
                            if (m.name.equals(prior) && fits(descriptor, m.descriptor, symbols, true))
                                compatible = true;
                        if (!compatible) {
                            symbols.remove(key);
                            symbols.setProperty("count." + key, "0");
                        }
                    } else {
                        symbols.setProperty("count." + key, Integer.toString(candidates.size()));
                        if (candidates.size() == 1) symbols.setProperty(key, candidates.get(0));
                    }
                }
            }
        });
    }

    public static Properties scan(String[] apks, InputStream baseline) throws IOException {
        Map<String, Role> roles = new HashMap<>();
        Map<String, List<Role>> shapes = new HashMap<>();
        BufferedReader lines = new BufferedReader(new InputStreamReader(baseline, StandardCharsets.US_ASCII));
        if (!FORMAT.equals(lines.readLine())) throw new IOException("Invalid Maps discovery baseline");
        DexUseSites sites = new DexUseSites();
        String line;
        while ((line = lines.readLine()) != null) {
            String[] parts = line.split("\t", -1);
            if (parts.length != 4) throw new IOException("Invalid discovery role");
            if (parts[0].equals("C")) {
                Role role = new Role();
                role.name = parts[1]; role.shape = parts[2]; role.behavior = parts[3];
                if (roles.put(role.name, role) != null) throw new IOException("Duplicate discovery role");
                shapes.computeIfAbsent(role.shape, unused -> new ArrayList<>()).add(role);
            } else if (parts[0].equals("U")) {
                sites.load(parts);
            } else if (parts[0].equals("D") && roles.containsKey(parts[1])) {
                roles.get(parts[1]).declarations.put(parts[2], parts[3]);
            } else if (parts[0].equals("S") && roles.containsKey(parts[1])) {
                roles.get(parts[1]).expected.put(parts[2], parts[3]);
            } else throw new IOException("Invalid discovery member");
        }
        if (roles.isEmpty()) throw new IOException("Empty Maps discovery baseline");

        visit(apks, (dex, cls) -> {
            sites.observe(dex, cls);
            List<Role> possible = shapes.get(cls.shape);
            if (possible == null) return;
            Signatures signatures = new Signatures(dex, cls);
            for (Role role : possible) {
                if (!role.behavior.equals(signatures.behavior)) continue;
                role.matches++;
                if (role.matches != 1) {
                    role.candidates.clear();
                    continue;
                }
                role.candidates.put("class." + role.name, Collections.singletonList(cls.name));
                for (Map.Entry<String, String> spec : role.expected.entrySet()) {
                    boolean field = spec.getKey().startsWith("field.");
                    List<String> names = new ArrayList<>();
                    for (Member member : field ? cls.fields : cls.methods) {
                        if (spec.getValue().equals(signatures.members.get(member))) names.add(member.name);
                    }
                    role.candidates.put(spec.getKey(), names);
                }
            }
        });
        Properties result = new Properties();
        for (Role role : roles.values()) {
            List<String> keys = new ArrayList<>(role.expected.keySet());
            keys.add("class." + role.name);
            for (String key : keys) {
                List<String> names = role.candidates.get(key);
                int n = role.matches == 1 && names != null ? names.size() : role.matches;
                result.setProperty("count." + key, Integer.toString(n));
                if (n == 1 && names != null) result.setProperty(key, names.get(0));
            }
        }
        Set<String> conflicts = sites.combine(result);
        inspectDeclarations(apks, roles.values(), result, conflicts);
        List<String> digests = new ArrayList<>();
        byte[] buffer = new byte[64 * 1024];
        for (String path : apks) {
            try (InputStream input = new java.io.FileInputStream(path)) {
                MessageDigest hash = sha256();
                for (int read; (read = input.read(buffer)) != -1;) hash.update(buffer, 0, read);
                digests.add(hex(hash.digest(), 32));
            }
        }
        Collections.sort(digests);
        result.setProperty("apkSha256", String.join(",", digests));
        return result;
    }
}
