#!/usr/bin/env python
"""
Download public intent datasets used by the intent classifier track.

This script deliberately uses direct Hugging Face file URLs instead of the `datasets`
package so it can run in a plain Python environment. It downloads only source CSV files
and leaves all label mapping decisions to `normalize_public_intent_dataset.py`.
"""

from __future__ import annotations

import argparse
import json
import urllib.request
from pathlib import Path


PUBLIC_DATASETS = [
    {
        "name": "bitext_customer_support",
        "url": "https://huggingface.co/datasets/bitext/Bitext-customer-support-llm-chatbot-training-dataset/resolve/main/Bitext_Sample_Customer_Support_Training_Dataset_27K_responses-v11.csv",
        "output": "bitext_customer_support.csv",
        "sourceUrl": "https://huggingface.co/datasets/bitext/Bitext-customer-support-llm-chatbot-training-dataset",
        "license": "cdla-sharing-1.0",
    },
    {
        "name": "bitext_retail_ecommerce",
        "url": "https://huggingface.co/datasets/bitext/Bitext-retail-ecommerce-llm-chatbot-training-dataset/resolve/main/bitext-retail-ecommerce-llm-chatbot-training-dataset.csv",
        "output": "bitext_retail_ecommerce.csv",
        "sourceUrl": "https://huggingface.co/datasets/bitext/Bitext-retail-ecommerce-llm-chatbot-training-dataset",
        "license": "apache-2.0",
    },
]


def download(url: str, output: Path) -> None:
    output.parent.mkdir(parents=True, exist_ok=True)
    with urllib.request.urlopen(url, timeout=120) as response:
        output.write_bytes(response.read())


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output-dir", default="data/intent/raw")
    args = parser.parse_args()

    output_dir = Path(args.output_dir)
    manifest = []
    for dataset in PUBLIC_DATASETS:
        output = output_dir / dataset["output"]
        print(f"downloading {dataset['name']} -> {output}")
        download(dataset["url"], output)
        manifest.append({
            **dataset,
            "localPath": str(output),
            "bytes": output.stat().st_size,
        })

    manifest_path = output_dir / "public_dataset_manifest.json"
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({"downloaded": manifest, "manifest": str(manifest_path)}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
