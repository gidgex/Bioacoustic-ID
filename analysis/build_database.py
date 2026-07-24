"""Build the per-species fingerprint database from the reference catalog.

For each reference recording:
  1. Resample to 48 kHz mono.
  2. Slide a 3-second window with 1.5 s overlap.
  3. Run BirdNET TFLite, capturing the 1024-dim penultimate embedding AND
     the 6522-class softmax.
  4. Keep only windows where the labelled species is in the top-5 of the
     softmax (filters background segments where the bird isn't vocalising).
  5. Mean-pool the kept embeddings -> the species fingerprint.

Outputs:
  output/species_fingerprints.json   (species -> 1024-dim mean embedding)
  output/species_index.json          (species list + sample counts)
"""
from __future__ import annotations

import json
import os
import re
import sys
from collections import defaultdict
from pathlib import Path

import numpy as np
import soundfile as sf
import librosa
import tensorflow as tf

ROOT = Path(__file__).resolve().parent.parent
REF_DIR = ROOT / "audio files for playlist"
OUT_DIR = ROOT / "output"
OUT_DIR.mkdir(exist_ok=True)

import birdnetlib
BIRDNET_DIR = Path(birdnetlib.__file__).resolve().parent / "models" / "analyzer"
MODEL_PATH = BIRDNET_DIR / "BirdNET_GLOBAL_6K_V2.4_Model_FP32.tflite"
LABELS_PATH = BIRDNET_DIR / "BirdNET_GLOBAL_6K_V2.4_Labels.txt"

SAMPLE_RATE = 48000
CHUNK_SAMPLES = 144000  # 3 seconds
HOP_SAMPLES = 72000     # 1.5 s hop
EMBED_TENSOR_INDEX = 545  # GLOBAL_AVG_POOL/Mean -> 1024-d
OUTPUT_TENSOR_INDEX = 546  # Identity -> 6522 classes


def parse_species_from_filename(name: str) -> tuple[str, str] | None:
    """'XC131586 - Spotted Antbird - Hylophylax naevioides.mp3' -> (common, sci)."""
    stem = Path(name).stem
    parts = [p.strip() for p in stem.split(" - ")]
    if len(parts) < 3:
        return None
    common = parts[1]
    sci = re.split(r"\s+", parts[2])
    sci_clean = " ".join(sci[:2])  # drop subspecies token
    return common, sci_clean


def load_audio_mono_48k(path: Path) -> np.ndarray:
    audio, sr = sf.read(str(path), always_2d=False)
    if audio.ndim > 1:
        audio = audio.mean(axis=1)
    audio = audio.astype(np.float32)
    if sr != SAMPLE_RATE:
        audio = librosa.resample(audio, orig_sr=sr, target_sr=SAMPLE_RATE)
    return audio


def windows(audio: np.ndarray):
    n = len(audio)
    if n < CHUNK_SAMPLES:
        pad = np.zeros(CHUNK_SAMPLES, dtype=np.float32)
        pad[:n] = audio
        yield pad
        return
    for start in range(0, n - CHUNK_SAMPLES + 1, HOP_SAMPLES):
        yield audio[start : start + CHUNK_SAMPLES]


def label_to_common(label: str) -> str:
    # 'Hylophylax naevioides_Spotted Antbird' -> 'Spotted Antbird'
    return label.split("_", 1)[1] if "_" in label else label


def main() -> None:
    print("loading model:", MODEL_PATH)
    interp = tf.lite.Interpreter(
        model_path=str(MODEL_PATH),
        experimental_preserve_all_tensors=True,
    )
    interp.allocate_tensors()
    in_idx = interp.get_input_details()[0]["index"]

    with open(LABELS_PATH, encoding="utf-8") as f:
        labels = [line.strip() for line in f if line.strip()]
    label_common = [label_to_common(l) for l in labels]
    print(f"labels: {len(labels)}")

    files = sorted(
        p for p in REF_DIR.iterdir()
        if p.suffix.lower() in {".mp3", ".wav"} and not p.name.startswith("._")
    )
    print(f"reference files: {len(files)}")

    embeddings_by_species: dict[str, list[np.ndarray]] = defaultdict(list)
    skipped_windows: dict[str, int] = defaultdict(int)
    species_sci: dict[str, str] = {}

    for fp in files:
        parsed = parse_species_from_filename(fp.name)
        if parsed is None:
            print(f"  skip (unparsable name): {fp.name}")
            continue
        common, sci = parsed
        species_sci[common] = sci

        try:
            audio = load_audio_mono_48k(fp)
        except Exception as e:
            print(f"  skip {fp.name}: {e}")
            continue

        kept = 0
        total = 0
        try:
            target_label_idx = label_common.index(common)
        except ValueError:
            target_label_idx = -1

        for chunk in windows(audio):
            total += 1
            x = chunk.reshape(1, CHUNK_SAMPLES).astype(np.float32)
            interp.set_tensor(in_idx, x)
            interp.invoke()
            emb = interp.get_tensor(EMBED_TENSOR_INDEX).reshape(-1).copy()
            scores = interp.get_tensor(OUTPUT_TENSOR_INDEX).reshape(-1)

            # Keep window if target species is in top-5
            if target_label_idx >= 0:
                top5 = np.argpartition(scores, -5)[-5:]
                if target_label_idx not in top5:
                    skipped_windows[common] += 1
                    continue
            kept += 1
            embeddings_by_species[common].append(emb)

        print(f"  {fp.name}: kept {kept}/{total} windows for {common}")

    fingerprints = {}
    samples = {}
    for species, embs in embeddings_by_species.items():
        arr = np.stack(embs, axis=0)
        mean = arr.mean(axis=0)
        # L2 normalise so the Android side can use a cheap dot product as cosine.
        norm = np.linalg.norm(mean)
        if norm > 0:
            mean = mean / norm
        fingerprints[species] = mean.tolist()
        samples[species] = len(embs)

    out_fp = OUT_DIR / "species_fingerprints.json"
    out_fp.write_text(json.dumps({
        "embedding_dim": 1024,
        "species": [
            {
                "common_name": species,
                "scientific_name": species_sci.get(species, ""),
                "sample_windows": samples[species],
                "fingerprint": fingerprints[species],
            }
            for species in sorted(fingerprints)
        ],
    }))
    print(f"wrote {out_fp} ({len(fingerprints)} species)")

    idx = OUT_DIR / "species_index.json"
    idx.write_text(json.dumps({
        "count": len(fingerprints),
        "species": [
            {
                "common_name": s,
                "scientific_name": species_sci.get(s, ""),
                "sample_windows": samples[s],
                "skipped_windows": skipped_windows.get(s, 0),
            }
            for s in sorted(fingerprints)
        ],
    }, indent=2))
    print(f"wrote {idx}")


if __name__ == "__main__":
    main()
