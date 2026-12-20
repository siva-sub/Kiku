#!/usr/bin/env python3
"""Make or verify the Kiku release payload. Input: hash-named files, never an entire model cache."""
import argparse
import hashlib
import json
import shutil
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PACKS = {
    "final-scicom-v6-int8", "vad-silero-v5", "diarization-wespeaker-pyannote",
    "speaker-embedding-wespeaker", "notes-qwen3.5-0.8b-q4",
}
LIVE = "live-voxnexus-en-zh-int8"
GEMMA = dict(repo="prithivMLmods/EmbeddingGemma-2-GGUF", file="embeddinggemma-2.Q4_K_M.gguf",
             revision="ca17235333e975cb5044987c18316b83258b57e4", licence="Apache-2.0",
             size=181_694_752, sha256="b4cbc2f1035be555f2a98fdf93fe707d5cca75c8b94a30841199ca6de2f465bb")


def assets():
    catalogue = json.loads((ROOT / "catalogue/models.json").read_text())
    by_id = {p["id"]: p["artifacts"] for p in catalogue["packs"]}
    pieces = [item for pack in sorted(PACKS) for item in by_id[pack]]
    pieces.extend(a for a in by_id[LIVE] if a["name"].startswith("sg-") and
                  a["repo"] == "Scicom-intl/Tiny-Malaysian-STT-Transducer")
    pieces.append(GEMMA)
    pins = {a["sha256"]: a for a in pieces}
    # The two transducers and the two speaker packs share files. No implicit licence additions.
    if hashlib.sha256("".join(sorted(pins)).encode()).hexdigest() != (
        "eff8e2621270f96d11efcf93700668e13212a80e7d0653a6f1d81badbd913bef"
    ) or any(a["licence"] not in {"Apache-2.0", "CC-BY-4.0", "MIT"} for a in pins.values()):
        raise ValueError("Review the release allowlist, model licences and Android pins")
    return pins


def notices():
    credits = {name: (ROOT / "scripts/licenses" / name).read_bytes()
               for name in ("Kiku-models.txt", "Apache-2.0.txt")}
    sources = [{k: item[k] for k in ("repo", "revision", "file", "sha256", "size", "licence")}
               for item in assets().values() if "repo" in item]
    credits["model-sources.json"] = json.dumps(sources, indent=2, sort_keys=True).encode()
    return credits


def check(stream, digest, size):
    if stream.seek(0, 2) != size:
        raise ValueError("Unexpected length for " + digest)
    stream.seek(0)
    if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
        raise ValueError("Invalid packaged model: " + digest)


def stage(cache, target):
    if target.resolve().is_relative_to(ROOT) or target.exists():
        raise ValueError("Use a fresh staging directory outside this repository")
    target.mkdir(parents=True)
    (target / "kiku").mkdir()
    for digest, meta in assets().items():
        source = cache / (digest + ".bin")
        if source.is_symlink() or not source.is_file():
            raise ValueError("Missing or invalid source: " + digest)
        dest = target / "kiku" / source.name
        shutil.copyfile(source, dest)
        with dest.open("rb") as f:
            check(f, digest, meta["size"])
    for name, data in notices().items():
        (target / name).write_bytes(data)


def verify(apk):
    pins = assets()
    expected = {f"assets/kiku/{sha}.bin" for sha in pins}
    with zipfile.ZipFile(apk) as z:
        paths = z.namelist()
        if len(paths) != len(set(paths)) or "lib/arm64-v8a/libkiku_llm.so" not in paths:
            raise ValueError("Duplicate ZIP member or missing local text runtime")
        models = {p for p in paths if p.startswith("assets/") and (p.startswith("assets/kiku/") or
                  p.lower().endswith((".bin", ".onnx", ".tflite", ".gguf", ".litertlm")))}
        if models != expected:
            raise ValueError("Wrong model payload: " + str(models ^ expected))
        for key, meta in pins.items():
            path = f"assets/kiku/{key}.bin"
            if z.getinfo(path).compress_type != zipfile.ZIP_STORED:
                raise ValueError("Weights must be stored without compression")
            with z.open(path) as f:
                check(f, key, meta["size"])
        for name, data in notices().items():
            if "assets/" + name not in paths or z.read("assets/" + name) != data:
                raise ValueError("Missing or damaged attribution: " + name)
    print(f"Kiku: {len(pins)} verified payloads, {sum(a['size'] for a in pins.values())} model bytes")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_mutually_exclusive_group(required=True)
    commands.add_argument("--verify", type=Path, metavar="APK")
    commands.add_argument("--stage", type=Path, nargs=2, metavar=("CACHE", "OUTPUT"))
    commands.add_argument("--sources", action="store_true")
    options = parser.parse_args()
    if options.verify:
        verify(options.verify)
    elif options.sources:
        print(notices()["model-sources.json"].decode())
    else:
        stage(*options.stage)
