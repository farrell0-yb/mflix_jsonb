#!/usr/bin/env python3
from __future__ import annotations

import json
import shutil
from pathlib import Path


BASE_DIR = Path(__file__).resolve().parent
SOURCE_DIR = BASE_DIR.parent / "21 - mql"

LINE_FILES = [
    ("20 - movies.json", "20 - movies.jsonl"),
    ("21 - comments.json", "21 - comments.jsonl"),
    ("23 - users.json", "23 - users.jsonl"),
    ("24 - theaters.json", "24 - theaters.jsonl"),
    ("25 - sessions.json", "25 - sessions.jsonl"),
]


def copy_json_lines(source_name: str, target_name: str) -> None:
    source = SOURCE_DIR / source_name
    target = BASE_DIR / target_name
    shutil.copyfile(source, target)


def write_embedded_movies() -> None:
    source = SOURCE_DIR / "30 - sample_mflix.embedded_movies.json"
    target = BASE_DIR / "30 - embedded_movies.jsonl"

    with source.open("r", encoding="utf-8") as source_file:
        docs = json.load(source_file)

    with target.open("w", encoding="utf-8") as target_file:
        for doc in docs:
            target_file.write(json.dumps(doc, ensure_ascii=False, separators=(",", ":")))
            target_file.write("\n")


def main() -> None:
    for source_name, target_name in LINE_FILES:
        copy_json_lines(source_name, target_name)

    write_embedded_movies()
    print(f"Prepared YugabyteDB JSONL data in {BASE_DIR}")


if __name__ == "__main__":
    main()




