package com.ypemc.mapferry.hook;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Desktop entry for the same DEX reader and fingerprints embedded in the module. */
public final class BuildDiscoveryBaseline {
    private static final class Record {
        String shape, behavior;
        int classMatches;
        Map<String, String> descriptors = new HashMap<>();
        Map<String, String> declarations = new HashMap<>();
        Map<String, String> required = new TreeMap<>();
    }
    private static String declaring(String cls, String member, Map<String, Record> records,
                                    Map<String, List<String>> bases, Set<String> visited) {
        if (!visited.add(cls) || !records.containsKey(cls)) return null;
        if (records.get(cls).declarations.containsKey(member)) return cls;
        for (String parent : bases.get(cls)) {
            String match = declaring(parent, member, records, bases, visited);
            if (match != null) return match;
        }
        return null;
    }

    // Select distinct consumer methods for each role. During target scans a witness
    // that names different members in otherwise identical callers is discarded.
    private static List<String> consumers(String[] apks, List<String> inventory, Map<String, Record> owners) throws IOException {
        Map<String, Map<String, String>> byRole = new TreeMap<>();
        for (String role : inventory) byRole.put(role, new TreeMap<>());
        MapsDexDiscovery.visit(apks, (dex, cls) -> {
            for (MapsDexDiscovery.Member m : cls.methods) {
                if (m.code == 0) continue;
                int length = dex.i32(m.code + 12);
                if (length < 14 || length > 4096) continue;
                Map<String, String> occurrences = new HashMap<>();
                DexUseSites.references(dex, m, (pc, slot, symbol) -> {
                    Map<String, String> chosen = byRole.get(symbol);
                    if (chosen != null && chosen.size() < 32)
                        occurrences.putIfAbsent(symbol, pc + "/" + slot);
                });
                String declared = "method." + cls.name + "#" + m.key;
                if (byRole.containsKey(declared)) {
                    occurrences.put(declared, "-1/member");
                    occurrences.put("class." + cls.name, "-1/owner");
                }
                if (occurrences.isEmpty()) continue;
                String body = dex.body(m, null);
                String shape = DexUseSites.shape(dex, m);
                for (Map.Entry<String, String> entry : occurrences.entrySet())
                    byRole.get(entry.getKey()).putIfAbsent(body, "U\t" + entry.getKey() + "\t"
                            + shape + "\t" + body + "/" + entry.getValue());
            }
        });
        List<String> result = new ArrayList<>();
        for (Map<String, String> records : byRole.values()) result.addAll(records.values());
        Collections.sort(result);
        DexUseSites reference = new DexUseSites();
        for (String line : result) reference.load(line.split("\t", -1));
        Map<String, List<Record>> shapes = new HashMap<>();
        for (Record owner : owners.values())
            shapes.computeIfAbsent(owner.shape, unused -> new ArrayList<>()).add(owner);
        MapsDexDiscovery.visit(apks, (dex, cls) -> {
            reference.observe(dex, cls);
            List<Record> candidates = shapes.get(cls.shape);
            if (candidates == null) return;
            String behavior = new MapsDexDiscovery.Signatures(dex, cls).behavior;
            for (Record rec : candidates) if (behavior.equals(rec.behavior)) rec.classMatches++;
        });
        result.removeIf(line -> !reference.confirmsReference(line.split("\t", -1)));
        return result;
    }

    public static void main(String[] args) throws IOException {
        String[] apks = Arrays.copyOfRange(args, 3, args.length);
        if (args[0].equals("scan")) {
            try (java.io.InputStream input = Files.newInputStream(Path.of(args[1]));
                 BufferedWriter output = Files.newBufferedWriter(Path.of(args[2]), StandardCharsets.US_ASCII)) {
                Properties result = MapsDexDiscovery.scan(apks, input);
                result.store(output, "Static candidates; count of 1 means structurally unique");
            }
            return;
        }
        if (!args[0].equals("seed")) throw new IllegalArgumentException("seed or scan");
        List<String> inventory = Files.readAllLines(Path.of(args[1]), StandardCharsets.UTF_8);
        Set<String> requested = new TreeSet<>();
        for (String key : inventory) if (key.startsWith("class.")) requested.add(key.substring(6));
        Map<String, List<String>> bases = new HashMap<>();
        MapsDexDiscovery.visit(apks, (dex, cls) -> {
            List<String> parents = new ArrayList<>();
            parents.add(cls.parent);
            parents.addAll(cls.interfaces);
            bases.put(cls.name, parents);
        });
        Set<String> needed = new HashSet<>(requested);
        List<String> queue = new ArrayList<>(needed);
        for (int i = 0; i < queue.size(); i++) {
            for (String parent : bases.getOrDefault(queue.get(i), List.of()))
                if (bases.containsKey(parent) && needed.add(parent)) queue.add(parent);
        }
        Map<String, Record> records = new TreeMap<>();
        MapsDexDiscovery.visit(apks, (dex, cls) -> {
            if (!needed.contains(cls.name)) return;
            MapsDexDiscovery.Signatures signatures = new MapsDexDiscovery.Signatures(dex, cls);
            Record rec = new Record();
            rec.shape = cls.shape; rec.behavior = signatures.behavior;
            for (Map.Entry<MapsDexDiscovery.Member, String> entry : signatures.members.entrySet()) {
                MapsDexDiscovery.Member m = entry.getKey();
                // Reflection chooses the specific covariant method ahead of the compiler bridge.
                if (m.key.contains("(") && (m.flags & 0x40) != 0) continue;
                rec.descriptors.put(m.key, m.descriptor);
                if (rec.declarations.put(m.key, entry.getValue()) != null)
                    throw new IOException("Ambiguous declaration " + cls.name + "#" + m.key);
            }
            records.put(cls.name, rec);
        });
        for (String key : inventory) {
            if (key.startsWith("class.")) continue;
            String[] parts = key.substring(key.indexOf('.') + 1).split("#", 2);
            String owner = declaring(parts[0], parts[1], records, bases, new HashSet<>());
            if (owner == null) throw new IOException("Missing declaration " + key);
            Record rec = records.get(owner);
            rec.required.put(key, rec.declarations.get(parts[1]));
        }
        List<String> sites = consumers(apks, inventory, records);
        try (BufferedWriter out = Files.newBufferedWriter(Path.of(args[2]), StandardCharsets.US_ASCII)) {
            out.write(MapsDexDiscovery.FORMAT + "\n");
            for (String name : requested) {
                if (!records.containsKey(name)) throw new IOException("Missing Maps class " + name);
            }
            for (Map.Entry<String, Record> entry : records.entrySet()) {
                Record rec = entry.getValue();
                if (!requested.contains(entry.getKey()) && rec.required.isEmpty()) continue;
                out.write("C\t" + entry.getKey() + "\t" + rec.shape + "\t"
                        + (rec.classMatches == 1 ? rec.behavior : "-") + "\n");
                for (Map.Entry<String, String> symbol : rec.required.entrySet()) {
                    String digest = symbol.getValue();
                    String descriptor = rec.descriptors.get(symbol.getKey().split("#", 2)[1]);
                    boolean sameSignature = Collections.frequency(rec.descriptors.values(), descriptor) == 1;
                    out.write("S\t" + entry.getKey() + "\t" + symbol.getKey() + "\t"
                            + (Collections.frequency(rec.declarations.values(), digest) == 1 ? digest : "-") + "\n");
                    out.write("D\t" + entry.getKey() + "\t" + symbol.getKey() + "\t"
                            + (sameSignature ? "+" : "-") + descriptor + "\n");
                }
            }
            for (String site : sites) out.write(site + "\n");
        }
    }
}
