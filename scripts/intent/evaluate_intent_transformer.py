#!/usr/bin/env python
"""
Evaluate a saved Transformers intent classifier on JSONL test/stress files.
"""

from __future__ import annotations

import argparse
import json
import os
from pathlib import Path

os.environ.setdefault("TORCH_CUDNN_SDPA_ENABLED", "0")

import numpy as np
import torch
from sklearn.metrics import accuracy_score, classification_report, confusion_matrix, f1_score, recall_score
from torch.utils.data import DataLoader, Dataset
from tqdm.auto import tqdm
from transformers import AutoModelForSequenceClassification, AutoTokenizer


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


class IntentEvalDataset(Dataset):
    def __init__(self, records: list[dict], tokenizer, label_to_id: dict[str, int], max_length: int):
        self.records = records
        self.tokenizer = tokenizer
        self.label_to_id = label_to_id
        self.max_length = max_length

    def __len__(self) -> int:
        return len(self.records)

    def __getitem__(self, index: int) -> dict:
        record = self.records[index]
        encoded = self.tokenizer(
            record["text"],
            truncation=True,
            padding="max_length",
            max_length=self.max_length,
            return_tensors="pt",
        )
        return {
            "inputs": {key: value.squeeze(0) for key, value in encoded.items()},
            "label": self.label_to_id[record["primaryIntent"]],
            "record": record,
        }


def collate(batch: list[dict]) -> dict:
    input_keys = batch[0]["inputs"].keys()
    return {
        "inputs": {key: torch.stack([item["inputs"][key] for item in batch]) for key in input_keys},
        "labels": torch.tensor([item["label"] for item in batch], dtype=torch.long),
        "records": [item["record"] for item in batch],
    }


@torch.no_grad()
def evaluate_split(model, tokenizer, records: list[dict], labels: list[str], label_to_id: dict[str, int],
                   device: torch.device, batch_size: int, max_length: int, split: str) -> dict:
    dataset = IntentEvalDataset(records, tokenizer, label_to_id, max_length)
    loader = DataLoader(dataset, batch_size=batch_size, shuffle=False, collate_fn=collate)
    id_to_label = {index: label for label, index in label_to_id.items()}
    y_true: list[str] = []
    y_pred: list[str] = []
    errors: list[dict] = []

    model.eval()
    for batch in tqdm(loader, desc=f"eval {split}"):
        inputs = {key: value.to(device) for key, value in batch["inputs"].items()}
        outputs = model(**inputs)
        probabilities = torch.softmax(outputs.logits, dim=-1).detach().cpu().numpy()
        predictions = np.argmax(probabilities, axis=-1).tolist()
        label_ids = batch["labels"].tolist()

        for record, actual_id, predicted_id, scores in zip(batch["records"], label_ids, predictions, probabilities):
            actual = id_to_label[int(actual_id)]
            predicted = id_to_label[int(predicted_id)]
            y_true.append(actual)
            y_pred.append(predicted)
            if actual != predicted:
                errors.append({
                    "split": split,
                    "id": record.get("id"),
                    "text": record["text"],
                    "actual": actual,
                    "predicted": predicted,
                    "scores": {label: round(float(scores[label_to_id[label]]), 6) for label in labels},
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
        "classificationReport": classification_report(y_true, y_pred, labels=labels, output_dict=True, zero_division=0),
        "confusionMatrix": {
            "labels": labels,
            "matrix": confusion_matrix(y_true, y_pred, labels=labels).tolist(),
        },
        "errors": errors,
    }


def markdown_report(metrics: dict, model_dir: Path) -> str:
    test = metrics["test"]
    lines = [
        f"# Intent Classifier {model_dir.name} Transformer 评估报告",
        "",
        "## 1. 结论",
        "",
        f"- 模型目录：`{model_dir.as_posix()}`",
        f"- Test accuracy：`{test['accuracy']:.4f}`",
        f"- Test macroF1：`{test['macroF1']:.4f}`",
        f"- OOS recall：`{test['oosRecall']:.4f}`" if test["oosRecall"] is not None else "- OOS recall：`N/A`",
        f"- COMPLAINT recall：`{test['complaintRecall']:.4f}`" if test["complaintRecall"] is not None else "- COMPLAINT recall：`N/A`",
        "",
        "## 2. 每类指标",
        "",
        "| intent | precision | recall | f1 | support |",
        "|---|---:|---:|---:|---:|",
    ]
    for label in metrics["labels"]:
        row = test["classificationReport"].get(label, {"precision": 0, "recall": 0, "f1-score": 0, "support": 0})
        lines.append(f"| `{label}` | {row['precision']:.4f} | {row['recall']:.4f} | {row['f1-score']:.4f} | {int(row['support'])} |")

    if metrics.get("stress"):
        stress = metrics["stress"]
        lines.extend([
            "",
            "## 3. Stress 集",
            "",
            f"- Stress accuracy：`{stress['accuracy']:.4f}`",
            f"- Stress macroF1：`{stress['macroF1']:.4f}`",
            f"- Stress errors：`{len(stress['errors'])}`",
        ])

    lines.extend([
        "",
        "## 4. 错误样本",
        "",
        f"- Test errors：`{len(test['errors'])}`",
        "- Test + Stress 错误样本见导出的 error JSONL。",
    ])
    return "\n".join(lines) + "\n"


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--model-dir", default="models/intent/intent-cls-v0.3-bert-gpu")
    parser.add_argument("--test-file", default="data/intent/splits-public-v0.2/test.jsonl")
    parser.add_argument("--stress-file", default="data/intent/splits/stress.jsonl")
    parser.add_argument("--metrics-output", default="models/intent/intent-cls-v0.3-bert-gpu/test_metrics.json")
    parser.add_argument("--report-output", default="docs/intent/intent-model-v0.3-bert-gpu-eval-report.md")
    parser.add_argument("--error-output", default="data/intent/exports/error_cases_v0.3-bert-gpu.jsonl")
    parser.add_argument("--batch-size", type=int, default=32)
    parser.add_argument("--max-length", type=int, default=96)
    args = parser.parse_args()

    if not torch.cuda.is_available():
        raise RuntimeError("CUDA is not available.")
    if hasattr(torch.backends, "cuda"):
        torch.backends.cuda.enable_flash_sdp(False)
        torch.backends.cuda.enable_mem_efficient_sdp(False)
        torch.backends.cuda.enable_math_sdp(True)
    torch.backends.cudnn.enabled = False

    model_dir = Path(args.model_dir)
    label_to_id = json.loads((model_dir / "label_to_id.json").read_text(encoding="utf-8"))
    labels = sorted(label_to_id.keys())
    tokenizer = AutoTokenizer.from_pretrained(model_dir, local_files_only=True)
    model = AutoModelForSequenceClassification.from_pretrained(
        model_dir,
        local_files_only=True,
        attn_implementation="eager",
    ).to("cuda")

    metrics = {
        "modelDir": str(model_dir),
        "labels": labels,
        "test": evaluate_split(
            model, tokenizer, read_jsonl(Path(args.test_file)), labels, label_to_id, torch.device("cuda"),
            args.batch_size, args.max_length, "test",
        ),
    }
    if Path(args.stress_file).exists():
        metrics["stress"] = evaluate_split(
            model, tokenizer, read_jsonl(Path(args.stress_file)), labels, label_to_id, torch.device("cuda"),
            args.batch_size, args.max_length, "stress",
        )

    Path(args.metrics_output).parent.mkdir(parents=True, exist_ok=True)
    Path(args.metrics_output).write_text(json.dumps(metrics, ensure_ascii=False, indent=2), encoding="utf-8")
    errors = metrics["test"]["errors"] + metrics.get("stress", {}).get("errors", [])
    write_jsonl(Path(args.error_output), errors)
    Path(args.report_output).parent.mkdir(parents=True, exist_ok=True)
    Path(args.report_output).write_text(markdown_report(metrics, model_dir), encoding="utf-8")

    print(json.dumps({
        "testAccuracy": metrics["test"]["accuracy"],
        "testMacroF1": metrics["test"]["macroF1"],
        "testErrors": len(metrics["test"]["errors"]),
        "stressAccuracy": metrics.get("stress", {}).get("accuracy"),
        "stressErrors": len(metrics.get("stress", {}).get("errors", [])),
        "reportOutput": args.report_output,
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
