#!/usr/bin/env python3
"""
Download an official Piper voice from rhasspy/piper-voices and package it for sherpa-onnx 1.13.8.

Why needed:
  Pre-built archives on sherpa-onnx's `tts-models` release cover hi_IN, en_US, ml_IN, etc., but
  Kannada (kn_IN), Marathi (mr_IN), Tamil (ta_IN), and Telugu (te_IN) are only hosted as raw
  Piper files on Hugging Face (without `tokens.txt`, `espeak-ng-data/`, or embedded ONNX metadata).

Example:
  python scripts/package_piper_voice.py --lang kn --locale kn_IN --speaker google --quality medium \
      --espeak-data models_cache/models/tts/vits-piper-hi_IN-rohan-medium/espeak-ng-data \
      --out-dir models_cache/models/tts
"""
import argparse
import json
import os
import shutil
import urllib.request

import onnx

HF_PIPER = "https://huggingface.co/rhasspy/piper-voices/resolve/main"

PRESETS = {
    "kn": ("kn", "kn_IN", "google", "medium"),
    "mr": ("mr", "mr_IN", "google", "medium"),
    "ta": ("ta", "ta_IN", "google", "medium"),
    "te": ("te", "te_IN", "maya", "medium"),
    "hi": ("hi", "hi_IN", "rohan", "medium"),
    "en": ("en", "en_US", "lessac", "medium"),
}


def download(url: str, dest: str):
    if os.path.isfile(dest) and os.path.getsize(dest) > 0:
        return
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    part = dest + ".part"
    print(f"Downloading {url}")
    urllib.request.urlretrieve(url, part)
    os.replace(part, dest)


def generate_tokens(config: dict, tokens_path: str):
    id_map = config["phoneme_id_map"]
    is_lt = config.get("language", {}).get("code") == "lt_LT"
    with open(tokens_path, "w", encoding="utf-8", newline="\n") as f:
        for sym, idx in id_map.items():
            if sym == "\n" or len(sym) > 1:
                continue
            val = idx[0] if isinstance(idx, list) else idx
            if is_lt and sym == "ʂ":
                val = id_map["s"][0]
            f.write(f"{sym} {val}\n")


def embed_metadata(onnx_path: str, config: dict):
    sample_rate = config["audio"]["sample_rate"]
    if sample_rate == 22500:
        sample_rate = 22050
    voice = config.get("lang_code") or config["espeak"]["voice"]
    if voice == "pt-PT":
        voice = "pt"
    lang_name = config.get("language", {}).get("name_english", voice)

    meta = {
        "model_type": "vits",
        "comment": "piper",
        "language": lang_name,
        "voice": voice,
        "version": 1,
        "has_espeak": 1,
        "has_g2pw": 0,
        "n_speakers": config["num_speakers"],
        "sample_rate": sample_rate,
    }
    model = onnx.load(onnx_path)
    while len(model.metadata_props):
        model.metadata_props.pop()
    for k, v in meta.items():
        p = model.metadata_props.add()
        p.key = k
        p.value = str(v)
    onnx.save(model, onnx_path)
    return meta


def package_voice(lang: str, locale: str, speaker: str, quality: str, espeak_data: str, out_dir: str):
    stem = f"{locale}-{speaker}-{quality}"
    voice_dir = os.path.join(out_dir, f"vits-piper-{stem}")
    os.makedirs(voice_dir, exist_ok=True)

    onnx_path = os.path.join(voice_dir, f"{stem}.onnx")
    json_path = os.path.join(voice_dir, f"{stem}.onnx.json")
    download(f"{HF_PIPER}/{lang}/{locale}/{speaker}/{quality}/{stem}.onnx", onnx_path)
    download(f"{HF_PIPER}/{lang}/{locale}/{speaker}/{quality}/{stem}.onnx.json", json_path)

    with open(json_path, "r", encoding="utf-8") as f:
        config = json.load(f)

    generate_tokens(config, os.path.join(voice_dir, "tokens.txt"))
    meta = embed_metadata(onnx_path, config)

    if espeak_data:
        dst_espeak = os.path.join(voice_dir, "espeak-ng-data")
        if not os.path.isdir(dst_espeak):
            shutil.copytree(espeak_data, dst_espeak)

    print(f"Packaged {voice_dir} -> metadata={meta}")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--preset", choices=sorted(PRESETS.keys()), help="Shortcut preset (kn, mr, ta, te, hi, en)")
    ap.add_argument("--lang", help="Language family (e.g. kn)")
    ap.add_argument("--locale", help="Locale (e.g. kn_IN)")
    ap.add_argument("--speaker", help="Speaker name (e.g. google)")
    ap.add_argument("--quality", default="medium", help="Quality tier (low, medium, high)")
    ap.add_argument("--espeak-data", default="", help="Path to espeak-ng-data folder to copy into the bundle")
    ap.add_argument("--out-dir", default="models_cache/models/tts", help="Output parent directory")
    args = ap.parse_args()

    if args.preset:
        lang, locale, speaker, quality = PRESETS[args.preset]
    else:
        if not (args.lang and args.locale and args.speaker):
            ap.error("Provide either --preset or all of --lang, --locale, --speaker")
        lang, locale, speaker, quality = args.lang, args.locale, args.speaker, args.quality

    package_voice(lang, locale, speaker, quality, args.espeak_data, args.out_dir)


if __name__ == "__main__":
    main()
