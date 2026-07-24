"""Modify the BirdNET TFLite model to expose the 1024-d penultimate embedding
as a second graph output, then copy the modified model into the Android app's
assets directory.

Android's TFLite runtime cannot read intermediate tensors at inference time
(experimental_preserve_all_tensors is Python-only), so we add the embedding
tensor's index to the subgraph's `outputs` array directly in the flatbuffer.
"""
from __future__ import annotations

import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
# Locate the BirdNET model files inside the installed birdnetlib package,
# so this works for anyone who `pip install birdnetlib` regardless of user/OS.
import birdnetlib
_BIRDNET_DIR = Path(birdnetlib.__file__).resolve().parent / "models" / "analyzer"
SRC_MODEL = _BIRDNET_DIR / "BirdNET_GLOBAL_6K_V2.4_Model_FP32.tflite"
SRC_LABELS = _BIRDNET_DIR / "BirdNET_GLOBAL_6K_V2.4_Labels.txt"
OUT_MODEL = ROOT / "app" / "app" / "src" / "main" / "assets" / "birdnet.tflite"
OUT_LABELS = ROOT / "app" / "app" / "src" / "main" / "assets" / "birdnet_labels.txt"

EMBEDDING_TENSOR_INDEX = 545  # GLOBAL_AVG_POOL/Mean -> 1024-d


def add_output_via_schema() -> None:
    """Use TensorFlow's bundled schema to round-trip the flatbuffer."""
    # Import the generated schema bindings from TensorFlow.
    from tensorflow.lite.python import schema_py_generated as schema

    buf = SRC_MODEL.read_bytes()
    model = schema.ModelT.InitFromPackedBuf(buf, 0)
    if not model.subgraphs:
        raise RuntimeError("model has no subgraphs")

    sg = model.subgraphs[0]
    out_list = list(sg.outputs)
    if EMBEDDING_TENSOR_INDEX in out_list:
        print("embedding tensor already exposed")
    else:
        out_list.append(EMBEDDING_TENSOR_INDEX)
        sg.outputs = out_list
        print(f"appended tensor {EMBEDDING_TENSOR_INDEX} to subgraph outputs")

    import flatbuffers
    builder = flatbuffers.Builder(len(buf) + 1024)
    builder.Finish(model.Pack(builder), b"TFL3")
    new_buf = bytes(builder.Output())

    OUT_MODEL.parent.mkdir(parents=True, exist_ok=True)
    OUT_MODEL.write_bytes(new_buf)
    print(f"wrote {OUT_MODEL} ({len(new_buf):,} bytes)")


def copy_labels() -> None:
    OUT_LABELS.write_text(SRC_LABELS.read_text(encoding="utf-8"), encoding="utf-8")
    print(f"wrote {OUT_LABELS}")


def verify_modified_model() -> None:
    import tensorflow as tf

    interp = tf.lite.Interpreter(model_path=str(OUT_MODEL))
    interp.allocate_tensors()
    outs = interp.get_output_details()
    print(f"modified model has {len(outs)} outputs:")
    for o in outs:
        print(f"  idx={o['index']:>4}  name={o['name']:50s}  shape={o['shape']}")
    in_d = interp.get_input_details()[0]
    print(f"input: idx={in_d['index']} name={in_d['name']} shape={in_d['shape']}")


if __name__ == "__main__":
    add_output_via_schema()
    copy_labels()
    verify_modified_model()
