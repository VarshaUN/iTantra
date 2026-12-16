#!/usr/bin/env python3
"""
Download AI4Bharat IndicConformer INT8 models (and optional fallback model)
compatible with sherpa-onnx for Hindi and Kannada, and optionally push them
to a connected Android device via ADB.
"""

import argparse
import hashlib
import os
import shutil
import subprocess
import sys
import urllib.request
from pathlib import Path

PARISMITA_BASE = "https://huggingface.co/parismitaglobalsolutions/indicconformer-sherpa-onnx/resolve/main"
GOWTHAM_BASE = "https://huggingface.co/Gowtham-Docglasses-AI/indic-conformer-600m-sherpa-onnx-int8/resolve/main"

MODEL_SETS = {
    "compact": {
        "hi": {
            "folder": "indicconformer-int8-hi",
            "files": [
                ("model.int8.onnx", f"{PARISMITA_BASE}/hi/model.int8.onnx"),
                ("tokens.txt", f"{PARISMITA_BASE}/tokens.txt"),
            ],
        },
        "kn": {
            "folder": "indicconformer-int8-kn",
            "files": [
                ("model.int8.onnx", f"{PARISMITA_BASE}/kn/model.int8.onnx"),
                ("tokens.txt", f"{PARISMITA_BASE}/tokens.txt"),
            ],
        },
    },
    "600m": {
        "hi": {
            "folder": "indicconformer-600m-int8-hi",
            "files": [
                ("indicconformer-hi.int8.onnx", f"{GOWTHAM_BASE}/indicconformer-hi.int8.onnx"),
                ("indicconformer-tokens.txt", f"{GOWTHAM_BASE}/indicconformer-tokens.txt"),
            ],
        },
        "kn": {
            "folder": "indicconformer-600m-int8-kn",
            "files": [
                ("indicconformer-kn.int8.onnx", f"{GOWTHAM_BASE}/indicconformer-kn.int8.onnx"),
                ("indicconformer-tokens.txt", f"{GOWTHAM_BASE}/indicconformer-tokens.txt"),
            ],
        },
    },
    "fallback-whisper": {
        "shared": {
            "folder": "whisper-multilingual-swift-int8",
            "files": [
                ("encoder.int8.onnx", f"{PARISMITA_BASE}/whisper-multilingual-swift/encoder.int8.onnx"),
                ("decoder.int8.onnx", f"{PARISMITA_BASE}/whisper-multilingual-swift/decoder.int8.onnx"),
                ("tokens.txt", f"{PARISMITA_BASE}/whisper-multilingual-swift/tokens.txt"),
            ],
        }
    },
}

ANDROID_APP_ID = "com.itantra.offlinesttbenchmark"


def download_file(url: str, dest: Path) -> int:
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_suffix(dest.suffix + ".part")
    if tmp.exists():
        tmp.unlink()

    req = urllib.request.Request(url, headers={"User-Agent": "iTantra-ModelDownloader/1.0"})
    with urllib.request.urlopen(req, timeout=120) as resp:
        total = int(resp.headers.get("Content-Length", "0") or "0")
        downloaded = 0
        with open(tmp, "wb") as f:
            while True:
                chunk = resp.read(1024 * 256)
                if not chunk:
                    break
                f.write(chunk)
                downloaded += len(chunk)
                if total > 0:
                    pct = (downloaded / total) * 100
                    print(f"\r  -> {dest.name}: {downloaded / (1024*1024):.1f} / {total / (1024*1024):.1f} MB ({pct:.1f}%)", end="", flush=True)
        print()

    tmp.replace(dest)
    return dest.stat().st_size


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> int:
    parser = argparse.ArgumentParser(description="Download sherpa-onnx IndicConformer INT8 models.")
    parser.add_argument(
        "--out-dir",
        default=str(Path(__file__).resolve().parent.parent / "models"),
        help="Destination directory for downloaded model folders.",
    )
    parser.add_argument(
        "--variant",
        choices=["compact", "600m"],
        default="compact",
        help="IndicConformer INT8 variant: 'compact' (~198 MB/lang) or '600m' (~659 MB/lang).",
    )
    parser.add_argument(
        "--include-fallback",
        action="store_true",
        help="Also download the Whisper-small multilingual INT8 fallback model (~375 MB).",
    )
    parser.add_argument(
        "--adb-push",
        action="store_true",
        help="Push downloaded models to connected Android phone via adb.",
    )
    args = parser.parse_args()

    out_root = Path(args.out_dir)
    out_root.mkdir(parents=True, exist_ok=True)

    targets = dict(MODEL_SETS[args.variant])
    if args.include_fallback:
        targets.update(MODEL_SETS["fallback-whisper"])

    summary = []
    for key, spec in targets.items():
        folder_path = out_root / spec["folder"]
        folder_path.mkdir(parents=True, exist_ok=True)
        print(f"=== Downloading [{key}] -> {folder_path} ===")
        total_bytes = 0
        for filename, url in spec["files"]:
            dest = folder_path / filename
            if dest.exists() and dest.stat().st_size > 1024:
                size = dest.stat().st_size
                print(f"  [cached] {filename} ({size:,} bytes)")
            else:
                size = download_file(url, dest)
            total_bytes += size
            digest = sha256_file(dest)
            print(f"  [ok] {filename}: {size:,} bytes ({size / (1024*1024):.2f} MB), sha256={digest[:16]}...")
        summary.append((spec["folder"], total_bytes))

    print("\n=== Model Size Summary ===")
    for folder, total_bytes in summary:
        print(f"  {folder}: {total_bytes:,} bytes ({total_bytes / (1024*1024):.2f} MB)")

    if args.adb_push:
        adb = shutil.which("adb")
        if not adb:
            default_adb = Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk" / "platform-tools" / "adb.exe"
            if default_adb.exists():
                adb = str(default_adb)
        if not adb:
            print("ERROR: adb not found on PATH or default Android SDK location.", file=sys.stderr)
            return 1

        remote_base = f"/sdcard/Android/data/{ANDROID_APP_ID}/files/models"
        subprocess.run([adb, "shell", "mkdir", "-p", remote_base], check=True)
        for folder, _ in summary:
            local_dir = out_root / folder
            remote_dir = f"{remote_base}/{folder}"
            print(f"Pushing {local_dir} -> {remote_dir} ...")
            subprocess.run([adb, "shell", "mkdir", "-p", remote_dir], check=True)
            for item in local_dir.iterdir():
                if item.is_file():
                    subprocess.run([adb, "push", str(item), f"{remote_dir}/{item.name}"], check=True)

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
