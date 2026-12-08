"""Inspect the gmap_id pairs in three local UCSD Google Local 2021 business archives."""

import argparse
import datetime
import gzip
import hashlib
import json
from pathlib import Path
import re


SOURCE = "https://mcauleylab.ucsd.edu/public_datasets/gdrive/googlelocal/"
STATES = ("Alaska", "Hawaii", "Wyoming")
PAIR = re.compile(r"0x([0-9a-f]{1,16}):0x([0-9a-f]{1,16})", re.I)
U64_SIZE = 1 << 64
CANDIDATES = (U64_SIZE - 1, 0x9999999999999999, 10**18 - 1, 10**19 - 1, 2**63 - 1)


def read_archive(path):
    pairs = set()
    rows = malformed = 0
    with gzip.open(path, "rb") as archive:
        for line in archive:
            rows += 1
            try:
                record = json.loads(line)
            except (ValueError, UnicodeDecodeError):
                record = None
            value = record.get("gmap_id") if isinstance(record, dict) else None
            match = PAIR.fullmatch(value) if isinstance(value, str) else None
            if match:
                pairs.add(tuple(int(word, 16) for word in match.groups()))
            else:
                malformed += 1
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(chunk)
    return pairs, {
        "url": SOURCE + path.name,
        "gzip_sha256": digest.hexdigest(),
        "rows": rows,
        "malformed_rows": malformed,
        "unique_pairs": len(pairs),
        "duplicate_valid_rows_within_file": rows - malformed - len(pairs),
    }


def analyze(directory, retrieved):
    files = []
    pairs = set()
    for state in STATES:
        state_pairs, info = read_archive(directory / f"meta-{state}.json.gz")
        info["unique_pairs_in_prior_files"] = len(pairs & state_pairs)
        pairs.update(state_pairs)
        files.append(info)

    candidates = []
    for candidate in CANDIDATES:
        candidates.append({
            "hex": f"0x{candidate:016x}",
            "decimal": str(candidate),
            "high_matches": sum(high == candidate for high, low in pairs),
            "low_matches": sum(low == candidate for high, low in pairs),
            "low_in_first_descending_million_inclusive": sum(
                candidate - 999_999 <= low <= candidate for high, low in pairs
            ),
        })
    maximum_low = max(low for high, low in pairs)
    return {
        "dataset": "UCSD Google Local Data (2021), US business metadata through September 2021",
        "catalog": SOURCE,
        "download_date_utc": retrieved.isoformat(),
        "files": files,
        "rows": sum(file["rows"] for file in files),
        "unique_pairs": len(pairs),
        "counting_unit": "Distinct numeric (high, low) pairs in gmap_id across all files",
        "candidates": candidates,
        "high_sign_bit_set": sum(high >= 2**63 for high, low in pairs),
        "low_sign_bit_set": sum(low >= 2**63 for high, low in pairs),
        "low_in_top_one_percent": sum(low * 100 >= 99 * U64_SIZE for high, low in pairs),
        "maximum_low_hex": f"0x{maximum_low:016x}",
        "unsigned_max_minus_maximum_low_decimal": str(U64_SIZE - 1 - maximum_low),
    }


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="directory containing meta-{Alaska,Hawaii,Wyoming}.json.gz")
    parser.add_argument("--download-date", required=True, type=datetime.date.fromisoformat, help="UTC YYYY-MM-DD")
    args = parser.parse_args()
    print(json.dumps(analyze(args.directory, args.download_date), indent=2))
