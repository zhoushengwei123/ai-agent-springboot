#!/usr/bin/env python
"""
Split normalized intent JSONL into stratified train/dev/test files.

Each input row must contain text and primaryIntent. The script preserves the original
schema, only changing file placement. It uses stratification so every intent appears in
each split when the source data has enough samples.
"""

from __future__ import annotations

import argparse
import json
from collections import Counter
from pathlib import Path

from sklearn.model_selection import train_test_split


def read_jsonl(path: Path) -> list[dict]:
    records: list[dict] = []
    with path.open("r", encoding="utf-8") as file:
        for line_no, line in enumerate(file, start=1):
            if not line.strip():
                continue
            record = json.loads(line)
            if not record.get("text") or not record.get("primaryIntent"):
                raise ValueError(f"{path}:{line_no} missing text or primaryIntent")
            records.append(record)
    return records


def write_jsonl(path: Path, records: list[dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="\n") as file:
        for record in records:
            file.write(json.dumps(record, ensure_ascii=False) + "\n")


def labels(records: list[dict]) -> list[str]:
    return [record["primaryIntent"] for record in records]


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--input", default="data/intent/labeled/ecommerce-intent-seed-v0.1.0.jsonl")
    parser.add_argument("--output-dir", default="data/intent/splits")
    parser.add_argument("--dev-size", type=float, default=0.15)
    parser.add_argument("--test-size", type=float, default=0.15)
    parser.add_argument("--seed", type=int, default=20260707)
    args = parser.parse_args()

    records = read_jsonl(Path(args.input))
    train_dev, test = train_test_split(
        records,
        test_size=args.test_size,
        random_state=args.seed,
        stratify=labels(records),
    )
    relative_dev_size = args.dev_size / (1.0 - args.test_size)
    train, dev = train_test_split(
        train_dev,
        test_size=relative_dev_size,
        random_state=args.seed,
        stratify=labels(train_dev),
    )

    output_dir = Path(args.output_dir)
    write_jsonl(output_dir / "train.jsonl", train)
    write_jsonl(output_dir / "dev.jsonl", dev)
    write_jsonl(output_dir / "test.jsonl", test)

    print(json.dumps({
        "input": args.input,
        "outputDir": args.output_dir,
        "total": len(records),
        "train": len(train),
        "dev": len(dev),
        "test": len(test),
        "labelCounts": Counter(labels(records)),
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
