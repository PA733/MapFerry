"""Generate the inland Pearl River administrative supplement from a pinned geoBoundaries release."""
from collections import Counter, defaultdict
import hashlib
import json
from pathlib import Path
import sys

SOURCE_SHA256 = "ebc259316773470c93d3340da9e47fd94bf3ef9ff1b103a7f3fb894e64a340a1"
DISTRICTS = {
    "17275852B38988280096574": "Guangzhoushi",
    "17275852B7296923051238": "Panyushi",
    "17275852B37976290279083": "Shundeshi",
}


def merged_ring(data):
    edges = Counter()
    found = set()
    for feature in data["features"]:
        props = feature["properties"]
        if props["shapeID"] not in DISTRICTS:
            continue
        if props["shapeName"] != DISTRICTS[props["shapeID"]]:
            raise ValueError("Unexpected district")
        found.add(props["shapeID"])
        geometry = feature["geometry"]
        if geometry["type"] != "Polygon" or len(geometry["coordinates"]) != 1:
            raise ValueError("Expected a single exterior ring")
        points = [tuple(round(v * 100_000) for v in xy) for xy in geometry["coordinates"][0]]
        if points[0] != points[-1]:
            raise ValueError("Expected a closed ring")
        for a, b in zip(points, points[1:]):
            edges[tuple(sorted((a, b)))] += 1
    if found != DISTRICTS.keys():
        raise ValueError("Missing administrative areas")

    # The three adjacent polygons share identical edges. Stitch only their exterior.
    neighbours = defaultdict(list)
    for (a, b), count in edges.items():
        if count == 1:
            neighbours[a].append(b)
            neighbours[b].append(a)
        elif count != 2:
            raise ValueError("Unexpected edge multiplicity")
    if any(len(adjacent) != 2 for adjacent in neighbours.values()):
        raise ValueError("Expected a closed exterior")
    ring = [min(neighbours)]
    current = min(neighbours[ring[0]])
    while current != ring[0]:
        a, b = neighbours[current]
        following = b if a == ring[-1] else a
        ring.append(current)
        current = following
    if len(ring) != len(neighbours):
        raise ValueError("Unexpected disconnected rings")
    return ring


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("Usage: python3 generate-pearl-river.py geoBoundaries-CHN-ADM2.geojson")
    source = Path(sys.argv[1]).read_bytes()
    if hashlib.sha256(source).hexdigest() != SOURCE_SHA256:
        raise ValueError("Expected geoBoundaries CHN-ADM2-17275852 (see core/data/README.md)")
    ring = merged_ring(json.loads(source))
    lines = []
    for start in range(0, len(ring), 5):
        lines.append("        " + ", ".join(f"{x}, {y}" for x, y in ring[start:start + 5]) + ",")
    output = Path(__file__).resolve().parents[1] / "src/main/java/com/ypemc/mapferry/core/PearlRiverBoundary.java"
    output.write_text("""package com.ypemc.mapferry.core;

/** Generated from geoBoundaries CHN-ADM2-17275852 (PDDL). See core/data/README.md. */
final class PearlRiverBoundary {
    private PearlRiverBoundary() {}

    static final int[][] RINGS = {{
""" + "\n".join(lines) + """
    }};
}
""", encoding="utf-8")
