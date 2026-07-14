#!/usr/bin/env python
"""
Normalize downloaded public Bitext datasets into the project's intent JSONL schema.

The script maps only audited external labels. Unmapped labels are skipped on purpose:
unreliable label mapping is worse than using fewer high-quality samples for a baseline.
"""

from __future__ import annotations

import argparse
import json
from collections import Counter
from pathlib import Path

import pandas as pd


DATASET_VERSION = "ecommerce-intent-public-seed-v0.2.0"


INPUTS = [
    ("bitext_customer_support", "data/intent/raw/bitext_customer_support.csv"),
    ("bitext_retail_ecommerce", "data/intent/raw/bitext_retail_ecommerce.csv"),
]


RISK_BY_INTENT = {
    "COMPLAINT": "HIGH",
    "REFUND": "LOW",
    "TECH_SUPPORT": "LOW",
    "LOGISTICS": "NONE",
    "INVOICE": "NONE",
    "COUPON": "NONE",
}


def read_jsonl(path: Path) -> list[dict]:
    if not path.exists():
        return []
    records: list[dict] = []
    with path.open("r", encoding="utf-8") as file:
        for line in file:
            if line.strip():
                records.append(json.loads(line))
    return records


def write_jsonl(path: Path, records: list[dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8", newline="\n") as file:
        for record in records:
            file.write(json.dumps(record, ensure_ascii=False) + "\n")


def normalize_public(mapping: dict[str, dict[str, str]], max_per_intent: int) -> tuple[list[dict], dict]:
    records: list[dict] = []
    kept_by_intent: Counter[str] = Counter()
    source_counts: Counter[str] = Counter()
    skipped: Counter[str] = Counter()
    index = 1

    for source_dataset, csv_path in INPUTS:
        df = pd.read_csv(csv_path)
        dataset_mapping = mapping[source_dataset]
        for row in df.itertuples(index=False):
            source_label = str(getattr(row, "intent")).strip()
            mapped_intent = dataset_mapping.get(source_label)
            if not mapped_intent:
                skipped[f"{source_dataset}:{source_label}"] += 1
                continue
            if kept_by_intent[mapped_intent] >= max_per_intent:
                continue
            text = str(getattr(row, "instruction")).strip()
            if not text:
                continue
            records.append({
                "id": f"intent-public-{index:06d}",
                "datasetVersion": DATASET_VERSION,
                "text": text,
                "history": [],
                "primaryIntent": mapped_intent,
                "secondaryIntents": [],
                "riskLevel": RISK_BY_INTENT.get(mapped_intent, "NONE"),
                "isOos": mapped_intent == "UNKNOWN",
                "source": "public_dataset",
                "sourceDataset": source_dataset,
                "sourceLabel": source_label,
                "labelQuality": "silver",
            })
            index += 1
            kept_by_intent[mapped_intent] += 1
            source_counts[source_dataset] += 1

    return records, {
        "publicRecords": len(records),
        "keptByIntent": kept_by_intent,
        "sourceCounts": source_counts,
        "skippedLabelKinds": len(skipped),
        "topSkipped": skipped.most_common(30),
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--mapping-file", default="data/intent/mapping/public-label-to-project-intent-v0.1.json")
    parser.add_argument("--seed-file", default="data/intent/labeled/ecommerce-intent-seed-v0.1.0.jsonl")
    parser.add_argument("--public-output", default="data/intent/normalized/ecommerce-intent-public-v0.2.0.jsonl")
    parser.add_argument("--combined-output", default="data/intent/normalized/ecommerce-intent-public-seed-v0.2.0.jsonl")
    parser.add_argument("--summary-output", default="data/intent/normalized/public_normalization_summary_v0.2.0.json")
    parser.add_argument("--max-per-intent", type=int, default=2500)
    args = parser.parse_args()

    mapping = json.loads(Path(args.mapping_file).read_text(encoding="utf-8"))
    public_records, summary = normalize_public(mapping, args.max_per_intent)
    seed_records = read_jsonl(Path(args.seed_file))
    for offset, record in enumerate(seed_records, start=1):
        record = dict(record)
        record["datasetVersion"] = DATASET_VERSION
        record["id"] = f"intent-seed-publicmix-{offset:06d}"
        public_records.append(record)

    write_jsonl(Path(args.public_output), public_records[:summary["publicRecords"]])
    write_jsonl(Path(args.combined_output), public_records)

    summary = {
        "datasetVersion": DATASET_VERSION,
        **summary,
        "seedRecords": len(seed_records),
        "combinedRecords": len(public_records),
    }
    Path(args.summary_output).parent.mkdir(parents=True, exist_ok=True)
    Path(args.summary_output).write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(summary, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
