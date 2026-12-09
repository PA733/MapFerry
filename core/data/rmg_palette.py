"""Overlay a pinned RMG Palette snapshot on independently identified city rail lines."""
from collections import defaultdict
from hashlib import sha256
import io
import json
from pathlib import Path
import re
import tarfile
import unicodedata
from urllib.request import urlopen

REVISION = "c0cff2216dae790e90432ab6ed8a592cc8ef7879"
ARCHIVE = "https://codeload.github.com/railmapgen/rmg-palette/tar.gz/" + REVISION
SHA256 = "29d8caa7a6676de743e3bfec83201f41c67326a6d8c1fe9952c3a13665839134"
RESOURCE_MANIFEST_SHA256 = "7ddc9ca9d8174f52fb43479a7b062ba7ba8108dd07ee036a5fd94d7e84b03992"

# These operating services have a separate source confirming their existence.
# See rmg-palette.md. Unmatched RMG entries can also be historic or planned.
REVIEWED = {
    ("110000", "北京"): ("btt1",),
    ("310000", "上海"): ("t1", "t2"),
    ("321100", "镇江"): ("ningju",),
    ("440100", "广州"): ("thz1", "thp1", "thp2"),
    ("810000", "香港"): ("lr505", "lr507", "lr610", "lr614", "lr614p", "lr615",
                          "lr615p", "lr705", "lr706", "lr751", "lr761p"),
}


def aliases(name, city):
    """Use alternate names supplied by the source, retaining branch/service qualifiers."""
    name = unicodedata.normalize("NFKC", name).strip().upper()
    if name.startswith(city + "捷运"):
        name = name[len(city + "捷运"):]
    names = {name}
    # "1号线(罗宝线)" and "1号线/罗宝线" use different delimiters in the two maps.
    bracket = re.fullmatch(r"([^()]+?)\s*\(([^()]+线)\)", name)
    if bracket:
        name = bracket[1].strip()
        names.update((name, bracket[2].strip()))
    if "/" in name:
        parts = [p.strip() for p in name.split("/")]
        names.update(parts)
        names.add("".join(parts))  # Beijing's published "4号线大兴线".
    return names


def load(read):
    cities = {}
    for city in json.loads(read("city-config.json")):
        if city["country"] not in {"CN", "HK", "MO", "TW"}:
            continue
        name = city["name"]["zh-Hans"]
        slug = city["id"]
        if not re.fullmatch(r"[a-z0-9-]+", slug) or name in cities:
            raise ValueError("Invalid or duplicate RMG city")
        names = defaultdict(set)
        by_id = {}
        for entry in json.loads(read(f"palettes/{slug}.json")):
            line = entry["name"].get("zh-Hans", "")
            rgb = entry["colour"].lstrip("#").upper()
            if not line:
                continue
            if entry["id"] in by_id or not re.fullmatch(r"[0-9A-F]{6}", rgb):
                raise ValueError(f"Invalid RMG entry in {slug}: {entry['id']}")
            by_id[entry["id"]] = (line, rgb)
            for alias in aliases(line, name):
                names[alias].add(rgb)
        cities[name] = (names, by_id)
    return cities


def snapshot(directory):
    if directory is not None:
        root = Path(directory) / "public/resources"
        hashes = {}

        def read_local(path):
            data = (root / path).read_bytes()
            hashes[path] = sha256(data).hexdigest()
            return data

        result = load(read_local)
        manifest = "".join(f"{hashes[path]} {path}\n" for path in sorted(hashes))
        if sha256(manifest.encode()).hexdigest() != RESOURCE_MANIFEST_SHA256:
            raise ValueError("Local RMG resources do not match the pinned revision")
        return result
    with urlopen(ARCHIVE, timeout=60) as response:
        data = response.read()
    if sha256(data).hexdigest() != SHA256:
        raise ValueError("Unexpected RMG Palette archive digest")
    prefix = f"rmg-palette-{REVISION}/public/resources/"
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as archive:
        # Open only fixed resource names and city slugs. Never extract the archive.
        def read(path):
            with archive.extractfile(prefix + path) as stream:
                return stream.read()
        return load(read)


def enrich(rows, rmg_dir=None):
    cities = snapshot(rmg_dir)
    output = []
    used_names = set()
    matches = changed = added = 0
    for code, city, name, color, ids in rows:
        used_names.add((city, name))
        if city in cities:
            names, _ = cities[city]
            candidates = set()
            for alias in aliases(name, city):
                candidates.update(names.get(alias, ()))
            if len(candidates) == 1:
                candidate = candidates.pop()
                matches += 1
                changed += int(color != candidate)
                color = candidate
        output.append((code, city, name, color, ids))
    for (code, city), ids in REVIEWED.items():
        _, palette = cities[city]
        for line_id in ids:
            name, rgb = palette[line_id]
            # Direction/loop explanatory names in RMG are not part of HK route numbers.
            if city == "香港" and line_id.startswith("lr"):
                name = "轻铁" + line_id[2:].upper() + "线"
            if (city, name) not in used_names:
                output.append((code, city, name, rgb, ""))
                added += 1
    print(f"RMG {REVISION[:12]}: {matches} city/line colours matched "
          f"({changed} differed from AMap), {added} reviewed additional lines")
    return sorted(output)
