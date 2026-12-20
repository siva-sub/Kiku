#!/usr/bin/env python3
"""Stage only verified public/model assets, never cache metadata, credentials, tests or recordings."""

import argparse
import hashlib
import json
import shutil
import tempfile
import zipfile
from pathlib import Path

BASE = Path(__file__).resolve().parents[1]
LICENSE = "955c9f8da4323e9c6b71fcc92a4e12448d3df7c88a25aa6bd523c4fce2ce87e4"
DIARIZEN_NOTICE = (
    b"DiariZen WavLM Large S80 MD v2 by BUT Speech@FIT, Jiangyu Han et al.\n"
    b"https://huggingface.co/BUT-FIT/diarizen-wavlm-large-s80-md-v2/tree/027b3e221b9d81dce2be794084f1dbd3ba2da403\n"
    b"Converted by Kiku to ONNX with dynamic INT8 projection weights.\n"
    b"CC BY-NC 4.0 - non-commercial use only. https://creativecommons.org/licenses/by-nc/4.0/\n"
)
SENSEVOICE_NOTICE = (
    b"SenseVoiceSmall by FunAudioLLM, Alibaba Group. Sherpa-ONNX INT8 export by csukuangfj.\n"
    b"https://huggingface.co/FunAudioLLM/SenseVoiceSmall/tree/4fc3c8672be577c524b60dc91b119a70f164ded1\n"
    b"https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/tree/"
    b"2365baeacb507f821a0c8120fcee3d484dba7a07\n"
    b"FunASR Model License v1.1 - https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE\n"
)
YAMNET_NOTICE = (
    b"Google MediaPipe YAMNet v1 (Google / TensorFlow AudioSet), unmodified.\n"
    b"https://storage.googleapis.com/mediapipe-models/audio_classifier/yamnet/float32/1/yamnet.tflite\n"
    b"Apache-2.0 - see yamnet-license.txt.\n"
)
EMOTION_NOTICE = (
    b"emotion2vec+ Base by Ziyang Ma et al. https://huggingface.co/emotion2vec/emotion2vec_plus_base\n"
    b"ONNX export and classification head by pankotaro. Dynamic INT8 projection weights by Kiku.\n"
    b"https://huggingface.co/pankotaro/emotion2vec-plus-base-onnx/tree/334d4376993c381f059cc36d2c6ed05cbfec5ca1\n"
    b"FunASR Model License v1.1 - https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE\n"
)
NOTICES = {
    "DiariZen": DIARIZEN_NOTICE, "SenseVoice": SENSEVOICE_NOTICE,
    "YAMNet": YAMNET_NOTICE, "emotion2vec": EMOTION_NOTICE,
}
SPEECH = {"live-voxnexus-en-zh-int8", "final-scicom-v6-ambernet", "speaker-campplus-zh-en", "vad-silero-v5"}
TEXT = {"notes-qwen3.5-0.8b-q4"}
FOLDERS = {
    "voxnexusai/VoxNexus-ASR-en-24M-v1": "vox-en",
    "voxnexusai/VoxNexus-ASR-zh-28M-v1": "vox-zh",
    "Scicom-intl/Tiny-Malaysian-STT-Transducer": "sg",
    "csukuangfj/speaker-embedding-models": "speaker",
    "onnx-community/pyannote-segmentation-3.0": "osd",
    "dellusional/sepformer-wsj02mix-int8-onnx": "separator",
    "doanhlt/cabin-lid-ecapa-voxlingua107-onnx": "lid",
    "soniqo/Silero-VAD-v5-ONNX": "vad",
    "surogate/ambernet-langid": "ambernet",
    "unsloth/Qwen3.5-0.8B-GGUF": "notes",
}


def pins(full: bool) -> dict[str, tuple[str, int]]:
    """Map the physical file to its immutable digest and length. Deduplicate identical Scicom bytes."""
    packs = {p["id"]: p for p in json.loads((BASE / "catalogue/models.json").read_text())["packs"]}
    selected = SPEECH | TEXT if full else SPEECH
    items = {
        "kroko/encoder.onnx": ("3e864308027e5ed5c37e02e00d428135dc77327f1c77d83d4e8c58c568527c36", 154671466),
        "kroko/decoder.onnx": ("5ae0ea55c5f1c1c721292d14e4927ba354fa523389f3a02c4f1c0ed809049f32", 1560525),
        "kroko/joiner.onnx": ("268ebdb431c1d82d3fa3a7166b7404524461ef7ed784a1c121b3a0c7665ba8d4", 1026998),
        "kroko/tokens.txt": ("5dc1d3409f4092a5b896284c2f51c00b654241a1a93a126e0409c852eace8051", 10572),
        "lightsep/convtasnet_w8.onnx": (
            "69d055ac85b2f9238d96f86866cc81da75b98f8ecf8e95159504838c688c016c", 5_722_909),
        "diarizen/segment-int8.onnx": (
            "85ea7339fde270aa7ae736de4ff55cf64e81dccadef6bd588e57d85ede343fa7", 109_386_067),
        "sensevoice/int8/model.int8.onnx": (
            "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51", 239_233_841),
        "sensevoice/int8/tokens.txt": (
            "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc", 315_894),
        "ambernet/ambernet_w8.onnx": (
            "2fb0bc876814f7c3d97a330b96a2dfaf1ef0d2772d93d8546e63cb15ef39aa31", 30_926_026),
        "aed/yamnet.tflite": (
            "4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf", 4_126_810),
        "ser/emotion2vec/emotion2vec-dynamic.onnx": (
            "27387c435c0b73794b50821a9cd76bbf10dabf74da36a3325c2aa22a7cf4a245", 117_818_985),
        "ser/emotion2vec/emotion2vec_head.json": (
            "69666ff0d2873f016f5a8187b685e32a2c419130876bf97b069c981c44cfe02c", 128_472),
    }
    if full:
        # ADR-0038: private Full only. The downloadable catalogue still supplies Q8.
        items["notes/embeddinggemma-2.Q4_K_M.gguf"] = (
            "b4cbc2f1035be555f2a98fdf93fe707d5cca75c8b94a30841199ca6de2f465bb", 181_694_752)
    for pack in sorted(selected):
        for a in packs[pack]["artifacts"]:
            if a["id"] != "ambernet-lid-onnx":
                items[FOLDERS[a["repo"]] + "/" + a["file"]] = (a["sha256"], a["size"])
    return items


def notices():
    for model, content in NOTICES.items():
        yield model, f"{model.lower()}-notice.txt", content
    apache = (BASE / "scripts/licenses/Apache-2.0.txt").read_bytes()
    if hashlib.sha256(apache).hexdigest() != "074e6e32c86a4c0ef8b3ed25b721ca23aca83df277cd88106ef7177c354615ff":
        raise ValueError("YAMNet Apache licence version mismatch")
    yield "YAMNet", "yamnet-license.txt", apache


def stage(root: Path, edition: str) -> None:
    # A new directory for each build prevents stale or user-supplied extras entering the APK.
    out = Path(tempfile.mkdtemp(prefix="apk-" + edition + "-", dir=root)).resolve()
    (out / "kiku").mkdir()
    notice = (root / "kroko/LICENSE-2.1.txt").read_bytes()
    if hashlib.sha256(notice).hexdigest() != LICENSE:
        raise ValueError("Kroko licence version mismatch")
    (out / "kroko-license.txt").write_bytes(notice)
    for _, name, content in notices():
        (out / name).write_bytes(content)
    for name, (digest, size) in pins(edition == "full").items():
        src = root / name
        target = out / "kiku" / (digest + ".bin")
        if target.exists():
            continue
        if not src.resolve().is_relative_to(root.resolve()) or src.is_symlink() or src.stat().st_size != size:
            raise ValueError("Unexpected asset: " + name)
        shutil.copyfile(src, target)
        with target.open("rb") as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
                raise ValueError("Unexpected SHA-256: " + name)
    print(out)


def verify(apk: Path, edition: str) -> None:
    sizes = dict(pins(edition == "full").values())
    with zipfile.ZipFile(apk) as package:
        if hashlib.sha256(package.read("assets/kroko-license.txt")).hexdigest() != LICENSE:
            raise ValueError("Missing or modified offline licence")
        for model, name, content in notices():
            notice = f"assets/{name}"
            if package.namelist().count(notice) != 1 or package.read(notice) != content:
                raise ValueError(f"Missing or modified {model} notice")
        names = [p for p in package.namelist() if p.startswith("assets/kiku/")]
        if sorted(names) != sorted(f"assets/kiku/{sha}.bin" for sha in sizes):
            raise ValueError("Wrong model set or extra assets inside APK")
        for sha, size in sizes.items():
            path = f"assets/kiku/{sha}.bin"
            with package.open(path) as stream:
                if package.getinfo(path).file_size != size or hashlib.file_digest(stream, "sha256").hexdigest() != sha:
                    raise ValueError("Invalid packaged model: " + sha)
        native = "lib/arm64-v8a/libkiku_llm.so" in package.namelist()
        if native != (edition == "full"):
            raise ValueError("Offline text runtime does not match edition")
    print(f"{edition}: {len(sizes)} assets, {sum(sizes.values())} model bytes, {apk.stat().st_size} APK bytes")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("root", type=Path, help="Local model cache (not packaged directly)")
    parser.add_argument("edition", choices=("speech", "full"))
    parser.add_argument("--verify", type=Path, metavar="APK")
    args = parser.parse_args()
    if args.verify:
        verify(args.verify, args.edition)
    else:
        stage(args.root, args.edition)
