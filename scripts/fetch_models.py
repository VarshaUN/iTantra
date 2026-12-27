#!/usr/bin/env python3
"""
Download the offline speech models and (optionally) push them to a USB-connected Android phone.

  python scripts/fetch_models.py                 # download + adb push (phone connected, USB debugging on)
  python scripts/fetch_models.py --no-push       # only download into ./models_cache
  python scripts/fetch_models.py --only tts      # only the Piper voices (~130 MB)
  python scripts/fetch_models.py --only stt      # only IndicConformer INT8 (~380 MB for hi + kn)

Run the iTantra app once first (so Android creates its data folder), or just let this script create it.
Requires: Python 3.8+, and `adb` on PATH for the push step.
"""
import argparse
import os
import subprocess
import sys
import tarfile
import urllib.request

PACKAGE = "com.itantra.transceiver"
DEVICE_ROOT = f"/sdcard/Android/data/{PACKAGE}/files/models"

# Same source as modules/offline-stt-benchmark (ModelSpec.kt, INDIC_CONFORMER_INT8).
HF_STT = "https://huggingface.co/parismitaglobalsolutions/indicconformer-sherpa-onnx/resolve/main"
STT_LANGS = ["hi", "kn"]

# Pre-packaged Piper voices published by sherpa-onnx (the voices benchmarked by the TTS teammate).
GH_TTS = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models"
TTS_VOICES = ["vits-piper-hi_IN-rohan-medium", "vits-piper-en_US-lessac-medium"]


def download(url, dest):
    if os.path.isfile(dest) and os.path.getsize(dest) > 0:
        print(f"  already have {os.path.basename(dest)}")
        return
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    part = dest + ".part"
    print(f"  downloading {url}")
    with urllib.request.urlopen(url) as resp, open(part, "wb") as out:
        total = int(resp.headers.get("Content-Length") or 0)
        done = 0
        last = -1
        while True:
            block = resp.read(1 << 20)
            if not block:
                break
            out.write(block)
            done += len(block)
            if total:
                pct = done * 100 // total
                if pct != last and pct % 5 == 0:
                    print(f"    {pct}%", end="\r", flush=True)
                    last = pct
    os.replace(part, dest)
    print(f"    saved {os.path.basename(dest)} ({os.path.getsize(dest) / 1e6:.0f} MB)")


def safe_extract(tar_path, target_dir):
    target_dir = os.path.abspath(target_dir)
    with tarfile.open(tar_path, "r:*") as tar:
        for member in tar.getmembers():
            path = os.path.abspath(os.path.join(target_dir, member.name))
            if not path.startswith(target_dir + os.sep) and path != target_dir:
                raise RuntimeError(f"Refusing to extract unsafe path: {member.name}")
        tar.extractall(target_dir)


def fetch_stt(models_dir, cache_dir):
    print("Speech-to-text (IndicConformer INT8)")
    tokens = os.path.join(cache_dir, "downloads", "stt_tokens.txt")
    download(f"{HF_STT}/tokens.txt", tokens)
    for lang in STT_LANGS:
        lang_dir = os.path.join(models_dir, "stt", lang)
        os.makedirs(lang_dir, exist_ok=True)
        download(f"{HF_STT}/{lang}/model.int8.onnx", os.path.join(lang_dir, "model.int8.onnx"))
        with open(tokens, "rb") as src, open(os.path.join(lang_dir, "tokens.txt"), "wb") as dst:
            dst.write(src.read())


def fetch_tts(models_dir, cache_dir):
    print("Text-to-speech (Piper voices)")
    for name in TTS_VOICES:
        target = os.path.join(models_dir, "tts", name)
        if os.path.isdir(os.path.join(target, "espeak-ng-data")):
            print(f"  already extracted {name}")
            continue
        archive = os.path.join(cache_dir, "downloads", f"{name}.tar.bz2")
        download(f"{GH_TTS}/{name}.tar.bz2", archive)
        safe_extract(archive, os.path.join(models_dir, "tts"))
        print(f"  extracted {name}")


def adb(*args, check=True):
    return subprocess.run(["adb", *args], check=check)


def push(models_dir, subdirs):
    print(f"Pushing to {DEVICE_ROOT} (this can take a few minutes)")
    adb("shell", "mkdir", "-p", DEVICE_ROOT)
    for sub in subdirs:
        local = os.path.join(models_dir, sub)
        if os.path.isdir(local):
            adb("push", local, DEVICE_ROOT + "/")
    # Ensure app UID can read directories created by adb shell on Android 11+ (e.g. HyperOS/OneUI).
    adb("shell", "chmod", "-R", "775", DEVICE_ROOT, check=False)
    print("Done. Open the app > Voice tab > the model status lines should show 'ready'.")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--cache", default="models_cache", help="local download folder (default: ./models_cache)")
    ap.add_argument("--only", choices=["stt", "tts"], help="fetch only speech-to-text or only text-to-speech")
    ap.add_argument("--no-push", action="store_true", help="download only, do not adb push")
    args = ap.parse_args()

    models_dir = os.path.join(args.cache, "models")
    os.makedirs(models_dir, exist_ok=True)
    subdirs = []
    if args.only in (None, "stt"):
        fetch_stt(models_dir, args.cache)
        subdirs.append("stt")
    if args.only in (None, "tts"):
        fetch_tts(models_dir, args.cache)
        subdirs.append("tts")

    if args.no_push:
        print(f"Models are in {models_dir}. Push later with:  adb push {models_dir}/<stt|tts> {DEVICE_ROOT}/")
        return
    try:
        push(models_dir, subdirs)
    except FileNotFoundError:
        sys.exit("adb not found. Install Android platform-tools, or re-run with --no-push and copy the files manually.")
    except subprocess.CalledProcessError as exc:
        sys.exit(f"adb failed ({exc}). Is the phone connected with USB debugging enabled? (adb devices)")


if __name__ == "__main__":
    main()
