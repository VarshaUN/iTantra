#!/usr/bin/env python3
"""
Compute normalized Word Error Rate (WER) and Character Error Rate (CER)
for Hindi (Devanagari) and Kannada transcripts, matching the Kotlin WerCalculator logic.
"""

import argparse
import re
import unicodedata

PUNCT_AND_SYMBOLS_RE = re.compile(r"[\u0964\u0965.,!?;:'\"()\[\]{}<>/\\|`~@#$%^&*_+=–—-]+")
WHITESPACE_RE = re.compile(r"\s+")


def normalize_text(text: str) -> str:
    nfc = unicodedata.normalize("NFC", text)
    cleaned = PUNCT_AND_SYMBOLS_RE.sub(" ", nfc)
    cleaned = WHITESPACE_RE.sub(" ", cleaned).strip().lower()
    return cleaned


def levenshtein_ops(ref: list, hyp: list) -> tuple[int, int, int]:
    m, n = len(ref), len(hyp)
    dp = [[0] * (n + 1) for _ in range(m + 1)]
    for i in range(m + 1):
        dp[i][0] = i
    for j in range(n + 1):
        dp[0][j] = j

    for i in range(1, m + 1):
        for j in range(1, n + 1):
            cost = 0 if ref[i - 1] == hyp[j - 1] else 1
            dp[i][j] = min(
                dp[i - 1][j - 1] + cost,
                dp[i - 1][j] + 1,
                dp[i][j - 1] + 1,
            )

    i, j = m, n
    subs = ins = dels = 0
    while i > 0 or j > 0:
        if i > 0 and j > 0 and ref[i - 1] == hyp[j - 1] and dp[i][j] == dp[i - 1][j - 1]:
            i -= 1
            j -= 1
        elif i > 0 and j > 0 and dp[i][j] == dp[i - 1][j - 1] + 1:
            subs += 1
            i -= 1
            j -= 1
        elif i > 0 and dp[i][j] == dp[i - 1][j] + 1:
            dels += 1
            i -= 1
        else:
            ins += 1
            j -= 1
    return subs, ins, dels


def evaluate(reference: str, hypothesis: str) -> dict:
    norm_ref = normalize_text(reference)
    norm_hyp = normalize_text(hypothesis)
    ref_words = norm_ref.split(" ") if norm_ref else []
    hyp_words = norm_hyp.split(" ") if norm_hyp else []
    s, i, d = levenshtein_ops(ref_words, hyp_words)
    n = len(ref_words)
    wer = (s + i + d) / n if n > 0 else (0.0 if not hyp_words else 1.0)

    ref_chars = list(norm_ref.replace(" ", ""))
    hyp_chars = list(norm_hyp.replace(" ", ""))
    cs, ci, cd = levenshtein_ops(ref_chars, hyp_chars)
    cn = len(ref_chars)
    cer = (cs + ci + cd) / cn if cn > 0 else (0.0 if not hyp_chars else 1.0)

    return {
        "wer_percent": wer * 100.0,
        "cer_percent": cer * 100.0,
        "substitutions": s,
        "insertions": i,
        "deletions": d,
        "reference_words": n,
        "hypothesis_words": len(hyp_words),
        "normalized_reference": norm_ref,
        "normalized_hypothesis": norm_hyp,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="Compute WER/CER for Hindi or Kannada STT output.")
    parser.add_argument("--ref", required=True, help="Reference transcript string.")
    parser.add_argument("--hyp", required=True, help="Hypothesis transcript string.")
    args = parser.parse_args()

    res = evaluate(args.ref, args.hyp)
    print(f"WER: {res['wer_percent']:.2f}% (S={res['substitutions']}, I={res['insertions']}, D={res['deletions']}, N={res['reference_words']})")
    print(f"CER: {res['cer_percent']:.2f}%")
    print(f"Normalized Ref: {res['normalized_reference']}")
    print(f"Normalized Hyp: {res['normalized_hypothesis']}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
