#!/usr/bin/env python
"""
FastAPI inference service for the trained intent classifier.

This service is intentionally small: it loads the saved Transformers model directory and
exposes one prediction endpoint for Spring Boot. The Java side still owns business risk
policy, fallback and routing decisions.
"""

import argparse
import json
import os
import time
from pathlib import Path
from typing import Any

os.environ.setdefault("TORCH_CUDNN_SDPA_ENABLED", "0")

import torch
import uvicorn
from fastapi import Body, FastAPI
from pydantic import BaseModel, Field
from transformers import AutoModelForSequenceClassification, AutoTokenizer


class PredictRequest(BaseModel):
    text: str = Field(min_length=1)
    history: list[str] = Field(default_factory=list)


class PredictResponse(BaseModel):
    primaryIntent: str
    confidence: float
    scores: dict[str, float]
    modelVersion: str
    datasetVersion: str
    latencyMs: int


class HealthResponse(BaseModel):
    status: str
    modelVersion: str
    datasetVersion: str
    device: str


def create_app(model_dir: Path) -> FastAPI:
    metadata = json.loads((model_dir / "metadata.json").read_text(encoding="utf-8"))
    label_to_id = json.loads((model_dir / "label_to_id.json").read_text(encoding="utf-8"))
    id_to_label = {index: label for label, index in label_to_id.items()}
    labels = [id_to_label[index] for index in sorted(id_to_label.keys())]

    if not torch.cuda.is_available():
        raise RuntimeError("CUDA is not available. Use the GPU training environment to start inference.")
    if hasattr(torch.backends, "cuda"):
        torch.backends.cuda.enable_flash_sdp(False)
        torch.backends.cuda.enable_mem_efficient_sdp(False)
        torch.backends.cuda.enable_math_sdp(True)
    torch.backends.cudnn.enabled = False

    tokenizer = AutoTokenizer.from_pretrained(model_dir, local_files_only=True)
    model = AutoModelForSequenceClassification.from_pretrained(
        model_dir,
        local_files_only=True,
        attn_implementation="eager",
    ).to("cuda")
    model.eval()

    app = FastAPI(title="Intent Classifier Inference Service", version=metadata["modelVersion"])

    @app.get("/health", response_model=HealthResponse)
    def health() -> HealthResponse:
        return HealthResponse(
            status="UP",
            modelVersion=metadata["modelVersion"],
            datasetVersion=metadata["datasetVersion"],
            device=torch.cuda.get_device_name(0),
        )

    @app.post("/api/v1/intent/predict", response_model=PredictResponse)
    @torch.no_grad()
    def predict(request: PredictRequest = Body(...)) -> PredictResponse:
        started = time.perf_counter()
        encoded = tokenizer(
            request.text,
            truncation=True,
            padding="max_length",
            max_length=96,
            return_tensors="pt",
        )
        encoded = {key: value.to("cuda") for key, value in encoded.items()}
        logits = model(**encoded).logits.squeeze(0)
        probabilities = torch.softmax(logits, dim=-1).detach().cpu().tolist()
        best_index = int(max(range(len(probabilities)), key=probabilities.__getitem__))
        scores = {
            labels[index]: round(float(probability), 6)
            for index, probability in enumerate(probabilities)
        }
        latency_ms = int((time.perf_counter() - started) * 1000)
        return PredictResponse(
            primaryIntent=labels[best_index],
            confidence=round(float(probabilities[best_index]), 6),
            scores=scores,
            modelVersion=metadata["modelVersion"],
            datasetVersion=metadata["datasetVersion"],
            latencyMs=latency_ms,
        )

    return app


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--model-dir", default="models/intent/intent-cls-v0.3-bert-gpu")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=18081)
    args = parser.parse_args()
    app = create_app(Path(args.model_dir))
    uvicorn.run(app, host=args.host, port=args.port)


if __name__ == "__main__":
    main()
