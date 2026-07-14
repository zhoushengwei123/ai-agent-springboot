#!/usr/bin/env python
"""
Fine-tune a Hugging Face Transformer intent classifier on GPU.

This is the real deep-learning training path for the intent classifier track. It reads
the same JSONL split files as the lightweight sklearn baseline, but saves a deployable
Transformers model directory: tokenizer, config, weights, label maps, metadata and metrics.
"""

from __future__ import annotations

import argparse
import json
import math
import os
import random
import time
from collections import Counter
from pathlib import Path

os.environ.setdefault("TORCH_CUDNN_SDPA_ENABLED", "0")

import numpy as np
import torch
from sklearn.metrics import accuracy_score, classification_report, f1_score
from torch.utils.data import DataLoader, Dataset
from tqdm.auto import tqdm
from transformers import AutoModelForSequenceClassification, AutoTokenizer, get_linear_schedule_with_warmup


def set_seed(seed: int) -> None:
    random.seed(seed)
    np.random.seed(seed)
    torch.manual_seed(seed)
    torch.cuda.manual_seed_all(seed)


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


class IntentDataset(Dataset):
    def __init__(self, records: list[dict], tokenizer, label_to_id: dict[str, int], max_length: int):
        self.records = records
        self.tokenizer = tokenizer
        self.label_to_id = label_to_id
        self.max_length = max_length

    def __len__(self) -> int:
        return len(self.records)

    def __getitem__(self, index: int) -> dict[str, torch.Tensor]:
        record = self.records[index]
        encoded = self.tokenizer(
            record["text"],
            truncation=True,
            padding="max_length",
            max_length=self.max_length,
            return_tensors="pt",
        )
        item = {key: value.squeeze(0) for key, value in encoded.items()}
        item["labels"] = torch.tensor(self.label_to_id[record["primaryIntent"]], dtype=torch.long)
        return item


def move_to_device(batch: dict[str, torch.Tensor], device: torch.device) -> dict[str, torch.Tensor]:
    return {key: value.to(device, non_blocking=True) for key, value in batch.items()}


@torch.no_grad()
def evaluate(model, dataloader: DataLoader, id_to_label: dict[int, str], device: torch.device, use_amp: bool) -> dict:
    model.eval()
    y_true: list[str] = []
    y_pred: list[str] = []
    total_loss = 0.0
    total_batches = 0

    for batch in tqdm(dataloader, desc="eval", leave=False):
        batch = move_to_device(batch, device)
        with torch.autocast(device_type="cuda", dtype=torch.float16, enabled=use_amp):
            outputs = model(**batch)
        total_loss += float(outputs.loss.detach().cpu())
        total_batches += 1
        predictions = outputs.logits.argmax(dim=-1).detach().cpu().tolist()
        labels = batch["labels"].detach().cpu().tolist()
        y_pred.extend(id_to_label[int(prediction)] for prediction in predictions)
        y_true.extend(id_to_label[int(label)] for label in labels)

    return {
        "loss": total_loss / max(total_batches, 1),
        "accuracy": accuracy_score(y_true, y_pred),
        "macroF1": f1_score(y_true, y_pred, average="macro"),
        "weightedF1": f1_score(y_true, y_pred, average="weighted"),
        "classificationReport": classification_report(y_true, y_pred, output_dict=True, zero_division=0),
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--train-file", default="data/intent/splits-public-v0.2/train.jsonl")
    parser.add_argument("--dev-file", default="data/intent/splits-public-v0.2/dev.jsonl")
    parser.add_argument("--output-dir", default="models/intent/intent-cls-v0.3-macbert")
    parser.add_argument("--model-name", default="hfl/chinese-macbert-base")
    parser.add_argument("--model-version", default="intent-cls-v0.3-macbert")
    parser.add_argument("--dataset-version", default="ecommerce-intent-public-seed-v0.2.0")
    parser.add_argument("--epochs", type=int, default=2)
    parser.add_argument("--batch-size", type=int, default=16)
    parser.add_argument("--learning-rate", type=float, default=2e-5)
    parser.add_argument("--weight-decay", type=float, default=0.01)
    parser.add_argument("--warmup-ratio", type=float, default=0.06)
    parser.add_argument("--max-length", type=int, default=96)
    parser.add_argument("--seed", type=int, default=20260707)
    parser.add_argument("--no-amp", action="store_true")
    args = parser.parse_args()

    os.environ.setdefault("HF_HUB_DOWNLOAD_TIMEOUT", "120")
    os.environ.setdefault("HF_HUB_ETAG_TIMEOUT", "120")
    set_seed(args.seed)
    start = time.time()

    if not torch.cuda.is_available():
        raise RuntimeError("CUDA is not available. Use a CUDA-enabled PyTorch environment.")
    device = torch.device("cuda")
    use_amp = not args.no_amp
    if hasattr(torch.backends, "cuda"):
        torch.backends.cuda.enable_flash_sdp(False)
        torch.backends.cuda.enable_mem_efficient_sdp(False)
        torch.backends.cuda.enable_math_sdp(True)
    torch.backends.cudnn.enabled = False

    train_records = read_jsonl(Path(args.train_file))
    dev_records = read_jsonl(Path(args.dev_file))
    label_names = sorted({record["primaryIntent"] for record in train_records})
    label_to_id = {label: index for index, label in enumerate(label_names)}
    id_to_label = {index: label for label, index in label_to_id.items()}

    tokenizer = AutoTokenizer.from_pretrained(args.model_name)
    model = AutoModelForSequenceClassification.from_pretrained(
        args.model_name,
        num_labels=len(label_names),
        id2label={index: label for index, label in id_to_label.items()},
        label2id=label_to_id,
        attn_implementation="eager",
    )
    model.to(device)

    train_dataset = IntentDataset(train_records, tokenizer, label_to_id, args.max_length)
    dev_dataset = IntentDataset(dev_records, tokenizer, label_to_id, args.max_length)
    train_loader = DataLoader(train_dataset, batch_size=args.batch_size, shuffle=True, num_workers=0, pin_memory=True)
    dev_loader = DataLoader(dev_dataset, batch_size=args.batch_size, shuffle=False, num_workers=0, pin_memory=True)

    optimizer = torch.optim.AdamW(model.parameters(), lr=args.learning_rate, weight_decay=args.weight_decay)
    total_steps = len(train_loader) * args.epochs
    warmup_steps = math.ceil(total_steps * args.warmup_ratio)
    scheduler = get_linear_schedule_with_warmup(optimizer, num_warmup_steps=warmup_steps, num_training_steps=total_steps)
    scaler = torch.amp.GradScaler("cuda", enabled=use_amp)

    best_macro_f1 = -1.0
    best_metrics: dict | None = None
    output_dir = Path(args.output_dir)
    output_dir.mkdir(parents=True, exist_ok=True)

    for epoch in range(1, args.epochs + 1):
        model.train()
        running_loss = 0.0
        progress = tqdm(train_loader, desc=f"epoch {epoch}/{args.epochs}")
        for batch in progress:
            batch = move_to_device(batch, device)
            optimizer.zero_grad(set_to_none=True)
            with torch.autocast(device_type="cuda", dtype=torch.float16, enabled=use_amp):
                outputs = model(**batch)
                loss = outputs.loss
            scaler.scale(loss).backward()
            scaler.unscale_(optimizer)
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            scaler.step(optimizer)
            scaler.update()
            scheduler.step()

            running_loss += float(loss.detach().cpu())
            progress.set_postfix(loss=f"{running_loss / max(progress.n, 1):.4f}")

        dev_metrics = evaluate(model, dev_loader, id_to_label, device, use_amp)
        dev_metrics["epoch"] = epoch
        print(json.dumps({
            "epoch": epoch,
            "devLoss": dev_metrics["loss"],
            "devAccuracy": dev_metrics["accuracy"],
            "devMacroF1": dev_metrics["macroF1"],
        }, ensure_ascii=False))

        if dev_metrics["macroF1"] > best_macro_f1:
            best_macro_f1 = dev_metrics["macroF1"]
            best_metrics = dev_metrics
            model.save_pretrained(output_dir)
            tokenizer.save_pretrained(output_dir)

    metadata = {
        "modelVersion": args.model_version,
        "datasetVersion": args.dataset_version,
        "baseModel": args.model_name,
        "device": torch.cuda.get_device_name(0),
        "cudaVersion": torch.version.cuda,
        "torchVersion": torch.__version__,
        "trainFile": args.train_file,
        "devFile": args.dev_file,
        "trainSamples": len(train_records),
        "devSamples": len(dev_records),
        "labelCounts": Counter(record["primaryIntent"] for record in train_records),
        "hyperParams": {
            "epochs": args.epochs,
            "batchSize": args.batch_size,
            "learningRate": args.learning_rate,
            "weightDecay": args.weight_decay,
            "warmupRatio": args.warmup_ratio,
            "maxLength": args.max_length,
            "amp": use_amp,
        },
        "trainingSeconds": round(time.time() - start, 3),
    }

    (output_dir / "label_to_id.json").write_text(json.dumps(label_to_id, ensure_ascii=False, indent=2), encoding="utf-8")
    (output_dir / "id_to_label.json").write_text(
        json.dumps({str(index): label for index, label in id_to_label.items()}, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    (output_dir / "metadata.json").write_text(json.dumps(metadata, ensure_ascii=False, indent=2), encoding="utf-8")
    (output_dir / "dev_metrics.json").write_text(json.dumps(best_metrics, ensure_ascii=False, indent=2), encoding="utf-8")

    print(json.dumps({
        "modelVersion": args.model_version,
        "outputDir": str(output_dir),
        "device": metadata["device"],
        "trainSamples": len(train_records),
        "devSamples": len(dev_records),
        "bestDevMacroF1": best_macro_f1,
        "trainingSeconds": metadata["trainingSeconds"],
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
