#!/usr/bin/env python
"""
Download a Hugging Face base model into a local directory with explicit progress.

Using a local directory avoids hiding network download delays inside the training command.
"""

from __future__ import annotations

import argparse
import os
from pathlib import Path

from huggingface_hub import hf_hub_download


DEFAULT_FILES = [
    "config.json",
    "model.safetensors",
    "tokenizer.json",
    "tokenizer_config.json",
    "vocab.txt",
]


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--repo-id", default="bert-base-chinese")
    parser.add_argument("--output-dir", default="models/base/bert-base-chinese")
    args = parser.parse_args()

    os.environ.setdefault("HF_HUB_DOWNLOAD_TIMEOUT", "120")
    os.environ.setdefault("HF_HUB_ETAG_TIMEOUT", "120")

    output_dir = Path(args.output_dir)
    output_dir.mkdir(parents=True, exist_ok=True)

    for filename in DEFAULT_FILES:
        print(f"downloading {args.repo_id}/{filename}")
        cached_path = hf_hub_download(
            repo_id=args.repo_id,
            filename=filename,
            local_dir=str(output_dir),
            local_dir_use_symlinks=False,
            resume_download=True,
        )
        path = Path(cached_path)
        print(f"ok {path} {path.stat().st_size} bytes")

    print(f"base model ready: {output_dir}")


if __name__ == "__main__":
    main()
