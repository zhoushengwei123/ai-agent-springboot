#!/usr/bin/env python
"""
Evaluate the trained intent classifier and write an auditable Markdown report.
"""

from __future__ import annotations

import argparse
import json
import time
from pathlib import Path

import joblib
import numpy as np
from sklearn.metrics import accuracy_score, classification_report, confusion_matrix, f1_score, recall_score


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


def predict_with_scores(model, texts: list[str], labels: list[str]) -> tuple[np.ndarray, list[dict[str, float]]]:
    predictions = model.predict(texts)
    if hasattr(model, "predict_proba"):
        probabilities = model.predict_proba(texts)
        classes = list(model.classes_)
        score_rows = []
        for row in probabilities:
            score_rows.append({label: round(float(row[classes.index(label)]), 6) for label in labels if label in classes})
        return predictions, score_rows
    return predictions, [{label: 1.0 if label == prediction else 0.0 for label in labels} for prediction in predictions]


def evaluate_split(model, records: list[dict], labels: list[str]) -> dict:
    texts = [record["text"] for record in records]
    y_true = [record["primaryIntent"] for record in records]
    y_pred, score_rows = predict_with_scores(model, texts, labels)
    report = classification_report(y_true, y_pred, labels=labels, output_dict=True, zero_division=0)
    matrix = confusion_matrix(y_true, y_pred, labels=labels)
    errors = []
    for record, predicted, scores in zip(records, y_pred, score_rows):
        if record["primaryIntent"] != predicted:
            errors.append({
                "id": record.get("id"),
                "text": record["text"],
                "actual": record["primaryIntent"],
                "predicted": str(predicted),
                "scores": scores,
                "source": record.get("source"),
                "sourceLabel": record.get("sourceLabel"),
            })

    return {
        "accuracy": accuracy_score(y_true, y_pred),
        "macroF1": f1_score(y_true, y_pred, average="macro"),
        "weightedF1": f1_score(y_true, y_pred, average="weighted"),
        "oosRecall": recall_score(y_true, y_pred, labels=["UNKNOWN"], average="macro", zero_division=0)
        if "UNKNOWN" in y_true else None,
        "complaintRecall": recall_score(y_true, y_pred, labels=["COMPLAINT"], average="macro", zero_division=0)
        if "COMPLAINT" in y_true else None,
        "classificationReport": report,
        "confusionMatrix": {
            "labels": labels,
            "matrix": matrix.tolist(),
        },
        "errors": errors,
    }


def markdown_report(metrics: dict, model_dir: Path, test_file: str, stress_file: str | None) -> str:
    test = metrics["test"]
    model_name = model_dir.name
    lines = [
        f"# Intent Classifier {model_name} 离线评估报告",
        "",
        "## 1. 结论",
        "",
        f"- 模型目录：`{model_dir.as_posix()}`",
        f"- 测试集：`{test_file}`",
        f"- Test accuracy：`{test['accuracy']:.4f}`",
        f"- Test macroF1：`{test['macroF1']:.4f}`",
        f"- OOS recall：`{test['oosRecall']:.4f}`" if test["oosRecall"] is not None else "- OOS recall：`N/A`",
        f"- COMPLAINT recall：`{test['complaintRecall']:.4f}`"
        if test["complaintRecall"] is not None else "- COMPLAINT recall：`N/A`",
        "",
        "提醒：本报告只证明当前离线数据集上的分类效果；线上真实泛化仍需要人工复核样本和 SHADOW 流量验证。",
        "",
        "## 2. 每类指标",
        "",
        "| intent | precision | recall | f1 | support |",
        "|---|---:|---:|---:|---:|",
    ]
    for label in metrics["labels"]:
        row = test["classificationReport"].get(label, {"precision": 0, "recall": 0, "f1-score": 0, "support": 0})
        lines.append(
            f"| `{label}` | {row['precision']:.4f} | {row['recall']:.4f} | {row['f1-score']:.4f} | {int(row['support'])} |"
        )

    lines.extend([
        "",
        "## 3. 混淆矩阵",
        "",
        "标签顺序：",
        "",
        "```text",
        ", ".join(metrics["labels"]),
        "```",
        "",
        "矩阵：",
        "",
        "```text",
    ])
    for row in test["confusionMatrix"]["matrix"]:
        lines.append(" ".join(f"{value:3d}" for value in row))
    lines.extend(["```", ""])

    if stress_file and metrics.get("stress"):
        stress = metrics["stress"]
        lines.extend([
            "## 4. Stress 集结果",
            "",
            f"- Stress 集：`{stress_file}`",
            f"- Stress accuracy：`{stress['accuracy']:.4f}`",
            f"- Stress macroF1：`{stress['macroF1']:.4f}`",
            f"- Stress 错误数：`{len(stress['errors'])}`",
            "",
        ])

    lines.extend([
        "## 5. 错误样本",
        "",
        f"- Test 错误数：`{len(test['errors'])}`",
        "- Test + Stress 错误明细已导出到命令指定的 error output 文件。",
    ])
    return "\n".join(lines) + "\n"


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--model-dir", default="models/intent/intent-cls-v0.1")
    parser.add_argument("--test-file", default="data/intent/splits/test.jsonl")
    parser.add_argument("--stress-file", default="data/intent/splits/stress.jsonl")
    parser.add_argument("--metrics-output", default="models/intent/intent-cls-v0.1/test_metrics.json")
    parser.add_argument("--report-output", default="docs/intent/intent-model-v0.1-eval-report.md")
    parser.add_argument("--error-output", default="data/intent/exports/error_cases_v0.1.jsonl")
    args = parser.parse_args()

    start = time.time()
    model_dir = Path(args.model_dir)
    model = joblib.load(model_dir / "model.joblib")
    labels = sorted(json.loads((model_dir / "label_to_id.json").read_text(encoding="utf-8")).keys())

    test_records = read_jsonl(Path(args.test_file))
    metrics = {
        "modelDir": str(model_dir),
        "testFile": args.test_file,
        "labels": labels,
        "test": evaluate_split(model, test_records, labels),
    }

    stress_path = Path(args.stress_file)
    if stress_path.exists():
        metrics["stressFile"] = args.stress_file
        metrics["stress"] = evaluate_split(model, read_jsonl(stress_path), labels)

    metrics["evaluatedAtEpochSeconds"] = int(time.time())
    metrics["evaluationSeconds"] = round(time.time() - start, 3)

    Path(args.metrics_output).parent.mkdir(parents=True, exist_ok=True)
    Path(args.metrics_output).write_text(json.dumps(metrics, ensure_ascii=False, indent=2), encoding="utf-8")
    error_records = [
        {"split": "test", **record}
        for record in metrics["test"]["errors"]
    ]
    if metrics.get("stress"):
        error_records.extend({"split": "stress", **record} for record in metrics["stress"]["errors"])
    write_jsonl(Path(args.error_output), error_records)
    Path(args.report_output).parent.mkdir(parents=True, exist_ok=True)
    Path(args.report_output).write_text(markdown_report(metrics, model_dir, args.test_file, args.stress_file), encoding="utf-8")

    print(json.dumps({
        "metricsOutput": args.metrics_output,
        "reportOutput": args.report_output,
        "errorOutput": args.error_output,
        "testAccuracy": metrics["test"]["accuracy"],
        "testMacroF1": metrics["test"]["macroF1"],
        "testErrors": len(metrics["test"]["errors"]),
        "stressErrors": len(metrics.get("stress", {}).get("errors", [])),
        "stressAccuracy": metrics.get("stress", {}).get("accuracy"),
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
