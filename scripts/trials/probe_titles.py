"""Exact public titles compiled into a temporary history or selected-pin probe."""
import json
from pathlib import Path


def add_titles_option(parser):
    parser.add_argument("--public-titles-file", type=Path, metavar="FILE",
                        help="local UTF-8 file with one or two exact public place titles, one per line (A, B)")


def write_probe_titles(hook, path):
    titles = ["虚构门店 A", "虚构门店 B"]
    if path is not None:
        lines = path.read_text(encoding="utf-8").splitlines()
        if not 1 <= len(lines) <= 2:
            raise ValueError("Expected one or two public titles")
        for i, line in enumerate(lines):
            title = line.strip().replace("（", "(").replace("）", ")")
            if not title or not title.isprintable() or len(title) > 160:
                raise ValueError(f"Invalid public title on line {i + 1}")
            titles[i] = title
        if len(set(["广州塔", *titles])) != 3:
            raise ValueError("Use distinct public titles")
    a, b = (json.dumps(title, ensure_ascii=False) for title in titles)
    (hook / "ProbeTitles.java").write_text(
        "package com.ypemc.mapferry.hook;\nfinal class ProbeTitles {\n"
        f"    static final String A = {a};\n    static final String B = {b};\n}}\n", encoding="utf-8")
