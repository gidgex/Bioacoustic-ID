"""Run BirdNET across all wet_season_data/*.wav files.

Restricts reported species to the 26 in the reference catalogue and writes a
single CSV with one row per detection above the confidence threshold.
"""
from __future__ import annotations

import csv
import json
import sys
import time
from pathlib import Path

import numpy as np
import soundfile as sf
import librosa
import tensorflow as tf

ROOT = Path(__file__).resolve().parent.parent
DATA_DIR = ROOT / "wet_season_data"
OUT_DIR = ROOT / "output"
INDEX_PATH = OUT_DIR / "species_index.json"
CSV_PATH = OUT_DIR / "wet_season_detections.csv"
SUMMARY_PATH = OUT_DIR / "wet_season_summary.json"

import birdnetlib
BIRDNET_DIR = Path(birdnetlib.__file__).resolve().parent / "models" / "analyzer"
MODEL_PATH = BIRDNET_DIR / "BirdNET_GLOBAL_6K_V2.4_Model_FP32.tflite"
LABELS_PATH = BIRDNET_DIR / "BirdNET_GLOBAL_6K_V2.4_Labels.txt"

SAMPLE_RATE = 48000
CHUNK_SAMPLES = 144000  # 3 seconds
OUTPUT_TENSOR_INDEX = 546
CONFIDENCE_THRESHOLD = 0.5


def label_common(label: str) -> str:
    return label.split("_", 1)[1] if "_" in label else label


def load_audio_mono_48k(path: Path) -> np.ndarray:
    audio, sr = sf.read(str(path), always_2d=False)
    if audio.ndim > 1:
        audio = audio.mean(axis=1)
    audio = audio.astype(np.float32)
    if sr != SAMPLE_RATE:
        audio = librosa.resample(audio, orig_sr=sr, target_sr=SAMPLE_RATE)
    return audio


def main() -> None:
    with open(INDEX_PATH, encoding="utf-8") as f:
        idx = json.load(f)
    allowed_species = {s["common_name"] for s in idx["species"]}
    print(f"allowed species: {len(allowed_species)}")

    with open(LABELS_PATH, encoding="utf-8") as f:
        labels = [line.strip() for line in f if line.strip()]
    label_common_list = [label_common(l) for l in labels]
    allowed_label_idx = {
        i: label_common_list[i]
        for i in range(len(labels))
        if label_common_list[i] in allowed_species
    }
    print(f"allowed label indices: {len(allowed_label_idx)}")

    interp = tf.lite.Interpreter(model_path=str(MODEL_PATH))
    interp.allocate_tensors()
    in_idx = interp.get_input_details()[0]["index"]
    out_idx = interp.get_output_details()[0]["index"]

    files = sorted(
        p for p in DATA_DIR.iterdir()
        if p.suffix.lower() == ".wav" and not p.name.startswith("._")
    )
    print(f"files: {len(files)}")

    csv_f = open(CSV_PATH, "w", newline="", encoding="utf-8")
    writer = csv.writer(csv_f)
    writer.writerow(["filename", "start_sec", "end_sec", "species", "confidence"])

    species_totals: dict[str, int] = {s: 0 for s in allowed_species}
    file_summary = []

    t0 = time.time()
    for fi, fp in enumerate(files, 1):
        try:
            audio = load_audio_mono_48k(fp)
        except Exception as e:
            print(f"  [{fi}/{len(files)}] skip {fp.name}: {e}")
            continue

        n = len(audio)
        n_chunks = max(1, n // CHUNK_SAMPLES)
        file_hits = 0
        file_top_species: dict[str, float] = {}
        for c in range(n_chunks):
            s = c * CHUNK_SAMPLES
            e = s + CHUNK_SAMPLES
            chunk = audio[s:e]
            if len(chunk) < CHUNK_SAMPLES:
                pad = np.zeros(CHUNK_SAMPLES, dtype=np.float32)
                pad[: len(chunk)] = chunk
                chunk = pad
            x = chunk.reshape(1, CHUNK_SAMPLES).astype(np.float32)
            interp.set_tensor(in_idx, x)
            interp.invoke()
            logits = interp.get_tensor(out_idx).reshape(-1)
            # BirdNET V2.4 emits pre-sigmoid logits; convert to probabilities.
            scores = 1.0 / (1.0 + np.exp(-logits))

            for li, common in allowed_label_idx.items():
                conf = float(scores[li])
                if conf >= CONFIDENCE_THRESHOLD:
                    writer.writerow([
                        fp.name,
                        c * 3.0,
                        c * 3.0 + 3.0,
                        common,
                        f"{conf:.4f}",
                    ])
                    species_totals[common] += 1
                    file_hits += 1
                    file_top_species[common] = max(file_top_species.get(common, 0.0), conf)

        elapsed = time.time() - t0
        print(
            f"  [{fi}/{len(files)}] {fp.name} chunks={n_chunks} hits={file_hits} "
            f"elapsed={elapsed:.0f}s",
            flush=True,
        )
        file_summary.append({
            "filename": fp.name,
            "duration_sec": round(n / SAMPLE_RATE, 2),
            "detections": file_hits,
            "species_max_conf": {
                s: round(c, 4) for s, c in sorted(
                    file_top_species.items(), key=lambda kv: -kv[1]
                )
            },
        })
        csv_f.flush()

    csv_f.close()
    print(f"wrote {CSV_PATH}")

    SUMMARY_PATH.write_text(json.dumps({
        "files_analyzed": len(file_summary),
        "total_detections": sum(species_totals.values()),
        "confidence_threshold": CONFIDENCE_THRESHOLD,
        "species_totals": dict(
            sorted(species_totals.items(), key=lambda kv: -kv[1])
        ),
        "per_file": file_summary,
    }, indent=2))
    print(f"wrote {SUMMARY_PATH}")


if __name__ == "__main__":
    main()
