#!/usr/bin/env python
"""
Train the baseline customer-service intent classifier.

This first baseline intentionally uses scikit-learn char n-gram TF-IDF plus logistic
regression instead of a large Transformer. It is cheap to run on a developer laptop,
stores a real model artifact, and gives the project a reproducible training loop before
public WWW2025/Bitext data and GPU resources are available.
"""

from __future__ import annotations

import argparse
import json
import time
from collections import Counter
from pathlib import Path

import joblib
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import accuracy_score, classification_report, f1_score
from sklearn.pipeline import Pipeline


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


def evaluate(model: Pipeline, records: list[dict]) -> dict:
    texts = [record["text"] for record in records]
    y_true = [record["primaryIntent"] for record in records]
    y_pred = model.predict(texts)
    return {
        "accuracy": accuracy_score(y_true, y_pred),
        "macroF1": f1_score(y_true, y_pred, average="macro"),
        "weightedF1": f1_score(y_true, y_pred, average="weighted"),
        "classificationReport": classification_report(y_true, y_pred, output_dict=True, zero_division=0),
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--train-file", default="data/intent/splits/train.jsonl")
    parser.add_argument("--dev-file", default="data/intent/splits/dev.jsonl")
    parser.add_argument("--output-dir", default="models/intent/intent-cls-v0.1")
    parser.add_argument("--model-version", default="intent-cls-v0.1")
    parser.add_argument("--dataset-version", default="ecommerce-intent-seed-v0.1.0")
    parser.add_argument("--max-iter", type=int, default=1200)
    args = parser.parse_args()

    start = time.time()
    train_records = read_jsonl(Path(args.train_file))
    dev_records = read_jsonl(Path(args.dev_file))

    label_names = sorted({record["primaryIntent"] for record in train_records})
    label_to_id = {label: index for index, label in enumerate(label_names)}
    id_to_label = {str(index): label for label, index in label_to_id.items()}

    model = Pipeline([
        ("tfidf", TfidfVectorizer(analyzer="char", ngram_range=(2, 4), min_df=1, sublinear_tf=True)),
        ("classifier", LogisticRegression(
            max_iter=args.max_iter,
            class_weight="balanced",
            solver="liblinear",
            random_state=20260707,
        )),
    ])

    model.fit(
        [record["text"] for record in train_records],
        [record["primaryIntent"] for record in train_records],
    )
    dev_metrics = evaluate(model, dev_records)

    output_dir = Path(args.output_dir)
    output_dir.mkdir(parents=True, exist_ok=True)
    joblib.dump(model, output_dir / "model.joblib")

    metadata = {
        "modelVersion": args.model_version,
        "datasetVersion": args.dataset_version,
        "baseModel": "sklearn-tfidf-char-ngram-logistic-regression",
        "createdAtEpochSeconds": int(time.time()),
        "trainFile": args.train_file,
        "devFile": args.dev_file,
        "trainSamples": len(train_records),
        "devSamples": len(dev_records),
        "labelCounts": Counter(record["primaryIntent"] for record in train_records),
        "hyperParams": {
            "vectorizer": "TfidfVectorizer(analyzer=char, ngram_range=(2,4), sublinear_tf=True)",
            "classifier": f"LogisticRegression(max_iter={args.max_iter}, class_weight=balanced, solver=liblinear)",
        },
        "trainingSeconds": round(time.time() - start, 3),
    }

    (output_dir / "label_to_id.json").write_text(json.dumps(label_to_id, ensure_ascii=False, indent=2), encoding="utf-8")
    (output_dir / "id_to_label.json").write_text(json.dumps(id_to_label, ensure_ascii=False, indent=2), encoding="utf-8")
    (output_dir / "metadata.json").write_text(json.dumps(metadata, ensure_ascii=False, indent=2), encoding="utf-8")
    (output_dir / "dev_metrics.json").write_text(json.dumps(dev_metrics, ensure_ascii=False, indent=2), encoding="utf-8")

    print(json.dumps({
        "modelVersion": args.model_version,
        "outputDir": str(output_dir),
        "trainSamples": len(train_records),
        "devSamples": len(dev_records),
        "devAccuracy": dev_metrics["accuracy"],
        "devMacroF1": dev_metrics["macroF1"],
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
