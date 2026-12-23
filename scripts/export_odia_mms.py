#!/usr/bin/env python3
"""
Export Meta's Odia MMS-TTS (facebook/mms-tts-ory) to ONNX for sherpa-onnx (character frontend),
with optional dynamic quantization (--int8) for size-vs-speed comparison.

Requires:
  pip install torch transformers onnx onnxruntime
"""
import argparse
import os

import onnx
import torch
import torch.nn as nn
from transformers import VitsModel, VitsTokenizer


class MmsVitsOnnx(nn.Module):
    def __init__(self, vits: VitsModel):
        super().__init__()
        self.vits = vits

    def forward(self, x: torch.Tensor, x_length: torch.Tensor, scales: torch.Tensor):
        noise_scale = scales[0]
        length_scale = scales[1]
        noise_scale_w = scales[2]

        max_len = x.shape[1]
        ids = torch.arange(max_len, device=x.device, dtype=x_length.dtype)
        attention_mask = (ids.unsqueeze(0) < x_length.unsqueeze(1)).to(x.dtype)

        mask_dtype = self.vits.text_encoder.embed_tokens.weight.dtype
        input_padding_mask = attention_mask.unsqueeze(-1).to(mask_dtype)

        text_encoder_output = self.vits.text_encoder(
            input_ids=x,
            padding_mask=input_padding_mask,
            attention_mask=attention_mask,
            return_dict=False,
        )
        hidden_states = text_encoder_output[0].transpose(1, 2)
        input_padding_mask = input_padding_mask.transpose(1, 2)
        prior_means = text_encoder_output[1]
        prior_log_variances = text_encoder_output[2]

        if self.vits.config.use_stochastic_duration_prediction:
            log_duration = self.vits.duration_predictor(
                hidden_states,
                input_padding_mask,
                None,
                reverse=True,
                noise_scale=noise_scale_w,
            )
        else:
            log_duration = self.vits.duration_predictor(
                hidden_states, input_padding_mask, None
            )

        duration = torch.ceil(torch.exp(log_duration) * input_padding_mask * length_scale)
        predicted_lengths = torch.clamp_min(torch.sum(duration, [1, 2]), 1).long()

        indices = torch.arange(
            predicted_lengths.max(), dtype=predicted_lengths.dtype, device=x.device
        )
        output_padding_mask = indices.unsqueeze(0) < predicted_lengths.unsqueeze(1)
        output_padding_mask = output_padding_mask.unsqueeze(1).to(input_padding_mask.dtype)

        attn_mask = torch.unsqueeze(input_padding_mask, 2) * torch.unsqueeze(
            output_padding_mask, -1
        )
        batch_size, _, output_length, input_length = attn_mask.shape
        cum_duration = torch.cumsum(duration, -1).view(batch_size * input_length, 1)
        indices2 = torch.arange(output_length, dtype=duration.dtype, device=x.device)
        valid_indices = indices2.unsqueeze(0) < cum_duration
        valid_indices = valid_indices.to(attn_mask.dtype).view(
            batch_size, input_length, output_length
        )
        padded_indices = valid_indices - nn.functional.pad(
            valid_indices, [0, 0, 1, 0, 0, 0]
        )[:, :-1]
        attn = padded_indices.unsqueeze(1).transpose(2, 3) * attn_mask

        prior_means = torch.matmul(attn.squeeze(1), prior_means).transpose(1, 2)
        prior_log_variances = torch.matmul(
            attn.squeeze(1), prior_log_variances
        ).transpose(1, 2)

        prior_latents = (
            prior_means
            + torch.randn_like(prior_means) * torch.exp(prior_log_variances) * noise_scale
        )
        latents = self.vits.flow(
            prior_latents, output_padding_mask, None, reverse=True
        )
        spectrogram = latents * output_padding_mask
        return self.vits.decoder(spectrogram, None)


def export_odia(out_dir: str, also_int8: bool):
    os.makedirs(out_dir, exist_ok=True)
    model_id = "facebook/mms-tts-ory"
    tokenizer = VitsTokenizer.from_pretrained(model_id)
    model = VitsModel.from_pretrained(model_id).eval()
    wrapper = MmsVitsOnnx(model).eval()

    inputs = tokenizer("ନମସ୍କାର! ଏହା ଅଫଲାଇନ ପରୀକ୍ଷା ଅଟେ।", return_tensors="pt")
    x = inputs["input_ids"].to(torch.int64)
    x_length = torch.tensor([x.shape[1]], dtype=torch.int64)
    scales = torch.tensor([0.667, 1.0, 0.8], dtype=torch.float32)

    onnx_path = os.path.join(out_dir, "mms-tts-ory.onnx")
    with torch.no_grad():
        torch.onnx.export(
            wrapper,
            (x, x_length, scales),
            onnx_path,
            opset_version=14,
            input_names=["x", "x_length", "scales"],
            output_names=["y"],
            dynamic_axes={
                "x": {0: "batch_size", 1: "text_length"},
                "x_length": {0: "batch_size"},
                "y": {0: "batch_size", 2: "audio_length"},
            },
            dynamo=False,
        )

    m = onnx.load(onnx_path)
    meta = {
        "model_type": "vits",
        "comment": "coqui",
        "frontend": "characters",
        "language": "Odia",
        "n_speakers": "1",
        "sample_rate": str(model.config.sampling_rate),
        "add_blank": "1",
        "blank_id": str(tokenizer.pad_token_id),
        "pad_id": str(tokenizer.pad_token_id),
        "use_eos_bos": "0",
    }
    for k, v in meta.items():
        p = m.metadata_props.add()
        p.key = k
        p.value = v
    onnx.save(m, onnx_path)

    tokens_path = os.path.join(out_dir, "tokens.txt")
    with open(tokens_path, "w", encoding="utf-8", newline="\n") as f:
        for sym, idx in sorted(tokenizer.get_vocab().items(), key=lambda kv: kv[1]):
            if sym == "<unk>" or len(sym) != 1:
                continue
            f.write(f"{sym} {idx}\n")

    print(f"Exported {onnx_path} ({os.path.getsize(onnx_path) / 1048576:.2f} MiB)")

    if also_int8:
        from onnxruntime.quantization import QuantType, quantize_dynamic

        uint8_path = os.path.join(out_dir, "mms-tts-ory.uint8.onnx")
        quantize_dynamic(onnx_path, uint8_path, weight_type=QuantType.QUInt8)
        print(f"Quantized {uint8_path} ({os.path.getsize(uint8_path) / 1048576:.2f} MiB)")


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--out-dir", default="models_cache/models/tts/vits-mms-ory")
    ap.add_argument("--int8", action="store_true", help="Also emit dynamic QUInt8 quantized ONNX")
    args = ap.parse_args()
    export_odia(args.out_dir, args.int8)


if __name__ == "__main__":
    main()
