#!/usr/bin/env python3
"""Build the offline line-colour index from AMap city maps and RMG Palette."""
import argparse
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
import re
import tempfile
from urllib.request import urlopen

from rmg_palette import enrich

ROOT = Path(__file__).resolve().parents[2]
ORIGIN = "https://m.amap.com/subway/data/"
SNAPSHOT = ROOT / "core/data/amap-metro-colors.tsv"
OUTPUT = ROOT / "app/src/main/assets/transit/metro-colors.tsv"


def read_json(filename, input_dir):
    if input_dir:
        return json.loads((input_dir / filename).read_bytes())
    with urlopen(ORIGIN + filename, timeout=30) as response:
        return json.load(response)


def field(value):
    if not isinstance(value, str) or not value.strip() or any(ord(c) < 32 for c in value):
        raise ValueError("Missing or invalid name in upstream rail map")
    return value.strip()


def extract(city, input_dir):
    code, slug = city["adcode"], city["spell"]
    if not re.fullmatch(r"[0-9]{4}", code) or not re.fullmatch(r"[a-z]+", slug):
        raise ValueError("Invalid city identifier")
    name = field(city["cityname"]).removesuffix("特别行政区").removesuffix("市")
    chart = read_json(f"{code}_drw_{slug}.json", input_dir)
    if chart["i"] != code or not chart["l"]:
        raise ValueError(f"Missing map for {name}")
    records = []
    for line in chart["l"]:
        line_name = field(line["ln"])
        color = line["cl"].upper()
        if not re.fullmatch(r"[0-9A-F]{6}", color):
            raise ValueError(f"Invalid colour for {name} {line_name}")
        ids = {line.get("ls", ""), *line.get("li", "").split("|")}
        ids.update(branch.get("li", "") for branch in line.get("f", []))
        ids.discard("")
        if any(not re.fullmatch("[0-9]{12}", id_) for id_ in ids):
            raise ValueError(f"Invalid line ID for {name} {line_name}")
        records.append((code + "00", name, line_name, color, ids))
    return records


def unambiguous(rows):
    by_id = defaultdict(set)
    for _, _, _, color, ids in rows:
        for id_ in ids.split("|"):
            if id_:
                by_id[id_].add(color)
    ambiguous = {id_ for id_, colors in by_id.items() if len(colors) > 1}
    if ambiguous:
        print(f"Omitting {len(ambiguous)} conflicting line IDs.")
    return [(*key, "|".join(i for i in ids.split("|") if i not in ambiguous))
            for *key, ids in sorted(rows)]


def amap_rows(input_dir):
    cities = read_json("citylist.json", input_dir)["citylist"]
    codes = {city["adcode"] for city in cities}
    if not cities or len(codes) != len(cities):
        raise ValueError("Empty or duplicate city in citylist")
    lines = {}
    colors_by_name = defaultdict(set)
    count = 0
    with ThreadPoolExecutor(max_workers=4) as executor:
        for records in executor.map(lambda city: extract(city, input_dir), cities):
            for code, city, name, color, ids in records:
                count += 1
                lines.setdefault((code, city, name, color), set()).update(ids)
                colors_by_name[(code, name)].add(color)
    if any(len(colors) > 1 for colors in colors_by_name.values()):
        raise ValueError("Conflicting colours for the same city and line; review the map changes")
    print(f"AMap: {len(cities)} city maps, {count} line entries, {len(lines)} city/line colours.")
    return unambiguous([(*key, "|".join(sorted(ids))) for key, ids in lines.items()])


def write_rows(path, rows):
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", newline="\n",
                                     dir=path.parent, delete=False) as output:
        for row in rows:
            output.write("\t".join(row) + "\n")
    Path(output.name).chmod(0o644)
    Path(output.name).replace(path)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    inputs = parser.add_mutually_exclusive_group()
    inputs.add_argument("--refresh-amap", action="store_true", help="update the AMap snapshot from current public maps")
    inputs.add_argument("--input-dir", type=Path, help="update the AMap snapshot from saved citylist.json and city maps")
    parser.add_argument("--amap-snapshot", type=Path, default=SNAPSHOT)
    parser.add_argument("--rmg-dir", type=Path, help="use a local checkout of the pinned RMG Palette revision")
    parser.add_argument("--output", type=Path, default=OUTPUT)
    args = parser.parse_args()
    refresh = args.refresh_amap or args.input_dir is not None
    if refresh:
        base = amap_rows(args.input_dir)
    else:
        base = [tuple(line.split("\t")) for line in args.amap_snapshot.read_text(encoding="utf-8").splitlines()]
    # Recheck colours after the overlay as well: adjacent cities' charts sometimes
    # attach the same provider line ID to different lines.
    final = unambiguous(enrich(base, args.rmg_dir))
    if refresh:
        write_rows(args.amap_snapshot, base)
    write_rows(args.output, final)
    print(f"Output: {len({row[0] for row in final})} cities, {len(final)} city/line colours.")


if __name__ == "__main__":
    main()
