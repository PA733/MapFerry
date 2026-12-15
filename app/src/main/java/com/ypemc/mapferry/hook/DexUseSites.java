package com.ypemc.mapferry.hook;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import com.ypemc.mapferry.hook.MapsDexDiscovery.Definition;
import com.ypemc.mapferry.hook.MapsDexDiscovery.Dex;
import com.ypemc.mapferry.hook.MapsDexDiscovery.Member;

/** Pairs an operand with its consumer's normalized instruction stream and code-unit offset. */
final class DexUseSites {
    interface Reference { void accept(int offset, String slot, String symbol) throws IOException; }

    static String shape(Dex dex, Member m) {
        return dex.i32(m.code + 12) + ":" + m.shape;
    }

    static void references(Dex dex, Member m, Reference visitor) throws IOException {
        // The owner/return/parameters of a matched declaration can identify small marker interfaces.
        reference(dex, m.index, true, -1, visitor);
        int start = m.code + 16, units = dex.i32(m.code + 12);
        if (units < 0 || units > (dex.b.length - start) / 2) throw new IOException("Invalid DEX code range");
        for (int pc = 0; pc < units;) {
            int p = start + 2 * pc, first = dex.u16(p), op = first & 255;
            int width = dex.width(p, first);
            if (width <= 0 || width > units - pc) throw new IOException("Invalid DEX instruction");
            if (op >= 0x52 && op <= 0x6d) reference(dex, dex.u16(p + 2), false, pc, visitor);
            else if (op >= 0x6e && op <= 0x72 || op >= 0x74 && op <= 0x78)
                reference(dex, dex.u16(p + 2), true, pc, visitor);
            else if (op == 0x1c || op == 0x1f || op == 0x20 || op >= 0x22 && op <= 0x25)
                visitor.accept(pc, "type", "class." + dex.types[dex.u16(p + 2)]);
            pc += width;
        }
    }

    private static void reference(Dex dex, int i, boolean method, int pc, Reference visitor) throws IOException {
        int at = dex.table[method ? 4 : 3] + 8 * i;
        String owner = dex.types[dex.u16(at)];
        visitor.accept(pc, "owner", "class." + owner);
        int ty = dex.u16(at + 2);
        String name = dex.string(dex.i32(at + 4));
        if (method) {
            visitor.accept(pc, "member", "method." + owner + "#" + name + dex.parameters[ty]);
            int proto = dex.table[2] + ty * 12;
            visitor.accept(pc, "return", "class." + dex.types[dex.i32(proto + 4)]);
            int list = dex.i32(proto + 8);
            for (int n = 0; list != 0 && n < dex.i32(list); n++)
                visitor.accept(pc, "arg" + n, "class." + dex.types[dex.u16(list + 4 + 2 * n)]);
        } else {
            visitor.accept(pc, "member", "field." + owner + "#" + name);
            visitor.accept(pc, "type", "class." + dex.types[ty]);
        }
    }

    static final class Witness {
        String role, body, slot, target;
        int offset, codeUnits;
        boolean ambiguous;
        void see(String symbol) {
            if (target != null && !target.equals(symbol)) ambiguous = true;
            target = symbol;
        }
    }

    private final Map<String, Map<String, Map<Integer, List<Witness>>>> shapes = new HashMap<>();
    private final Map<String, List<Witness>> roles = new HashMap<>();

    boolean confirmsReference(String[] parts) {
        for (Witness w : roles.get(parts[1]))
            if ((w.body + "/" + w.offset + "/" + w.slot).equals(parts[3]))
                return !w.ambiguous && w.role.equals(w.target);
        return false;
    }

    void load(String[] parts) throws IOException {
        Witness w = new Witness();
        w.role = parts[1];
        String[] key = parts[3].split("/", -1);
        if (key.length != 3) throw new IOException("Invalid use-site signature");
        w.body = key[0];
        try {
            w.offset = Integer.parseInt(key[1]);
            w.codeUnits = Integer.parseInt(parts[2].substring(0, parts[2].indexOf(':')));
        } catch (NumberFormatException invalid) { throw new IOException("Invalid use-site offset", invalid); }
        w.slot = key[2];
        shapes.computeIfAbsent(parts[2], unused -> new HashMap<>())
                .computeIfAbsent(w.body, unused -> new HashMap<>())
                .computeIfAbsent(w.offset, unused -> new ArrayList<>()).add(w);
        roles.computeIfAbsent(w.role, unused -> new ArrayList<>()).add(w);
    }

    void observe(Dex dex, Definition cls) throws IOException {
        for (Member m : cls.methods) {
            if (m.code == 0) continue;
            Map<String, Map<Integer, List<Witness>>> byBody = shapes.get(shape(dex, m));
            if (byBody == null) continue;
            Map<Integer, List<Witness>> byOffset = byBody.get(dex.body(m, null));
            if (byOffset == null) continue;
            references(dex, m, (pc, slot, symbol) -> {
                List<Witness> witnesses = byOffset.get(pc);
                if (witnesses != null) {
                    for (Witness w : witnesses) if (slot.equals(w.slot)) w.see(symbol);
                }
            });
        }
    }

    Set<String> combine(Properties out) {
        Map<String, String> proposals = new HashMap<>();
        Set<String> conflicts = new HashSet<>();
        for (Map.Entry<String, List<Witness>> role : roles.entrySet()) {
            Map<String, Set<String>> evidence = new HashMap<>();
            boolean strong = false;
            for (Witness w : role.getValue()) {
                if (w.target != null && !w.ambiguous) {
                    evidence.computeIfAbsent(w.target, unused -> new HashSet<>()).add(w.body);
                    strong |= w.codeUnits >= 48;
                }
            }
            if (evidence.size() > 1) conflicts.add(role.getKey());
            if (evidence.size() == 1) {
                Map.Entry<String, Set<String>> unique = evidence.entrySet().iterator().next();
                if (strong || unique.getValue().size() >= 2) proposals.put(role.getKey(), unique.getKey());
            }
        }
        // Resolve owner classes before members, and discard evidence when consumers disagree.
        for (boolean classes : new boolean[]{true, false}) {
            for (String role : roles.keySet()) {
                if (role.startsWith("class.") != classes) continue;
                String candidate = proposals.get(role);
                if (conflicts.contains(role)) {
                    out.remove(role);
                    out.setProperty("count." + role, "2");
                    continue;
                }
                if (candidate == null) continue;
                String value;
                if (classes) value = candidate.substring(6);
                else {
                    int hash = candidate.indexOf('#');
                    String owner = candidate.substring(candidate.indexOf('.') + 1, hash);
                    String from = role.substring(role.indexOf('.') + 1, role.indexOf('#'));
                    // Reflection resolves inherited names separately. A differing declaration
                    // here is insufficient to establish it belongs to the requested class.
                    if (!owner.equals(out.getProperty("class." + from))) continue;
                    value = candidate.substring(hash + 1);
                    int params = value.indexOf('(');
                    if (params >= 0) value = value.substring(0, params);
                }
                String other = out.getProperty(role);
                if (other == null || other.equals(value)) {
                    out.setProperty(role, value);
                    out.setProperty("count." + role, "1");
                } else {
                    out.remove(role);
                    out.setProperty("count." + role, "2");
                }
            }
        }
        return conflicts;
    }
}
