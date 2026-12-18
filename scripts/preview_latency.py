#!/usr/bin/env python3
"""Run SpeechPreviewLatencyTest on a NEW disposable Speech debug app, without recording.

From specialists/, after assembling the offline speech debug and debugAndroidTest APKs:
  uv run --offline --no-project --python 3.12 --with pyarrow==26.0.1 python -B \
    scripts/preview_latency.py SERIAL AAPT

Print only JSON containing timing, counts, fixed condition labels and Android hardware.
Two real-time 67.272 s passes by default. No fixture paths accepted from callers.
"""

import argparse
import hashlib
import io
import json
import re
import wave
from contextlib import ExitStack
from pathlib import Path

from check_offline_phone import output

BASE = Path(__file__).resolve().parents[1]
ROOT = BASE.parent / "hf-eval"
APK = BASE / "app/build/outputs/apk"
APP = "com.kiku.app.offline.speech"
TEST = APP + ".test"
CLASS = "com.kiku.app.models.SpeechPreviewLatencyTest"
DIGEST = "69b8bdcac19f8055d139bc6dd936fb3ff34244ab45391cc0885c083dce1158a7"
FOUR_TURNS = "7beb89cf60ab72d0389ed064254aa37bc8e01d3eda8a7ed2a7662ebd25d3866d"


def fixtures(root: Path):
    yield root / "en/test_wavs/0.wav", "en.wav", "6bc58a4efdf20daac252b6b1502632601a71efe0308f6757dc1eda34891a7e4f"
    yield root / "zh/test_wavs/0.wav", "zh.wav", "668bf8df51a10027b84d5d8816a1ce11ae93545538dc05cfe2aa6811d399c250"


def regional_clips(root: Path) -> dict[str, bytes]:
    """Public language samples in file order. Never persist PCM on the host."""
    import pyarrow.parquet as pq

    clips = {}
    cases = [
        ("ta.wav", "asr_cv21_ta_30", 14, "1babce6ad783937ac07f1cf1464883b2269f86315351280aebdc22906e968387"),
        ("ms.wav", "asr_fleurs_ms_30", 14, "73f89083c3b0d646c2c7c88d587e8d4d8cff24d8e969db51800eb0c8ee6c9ca4"),
    ]
    for name, split, index, digest in cases:
        source = pq.ParquetFile(root / "sea" / split / "train-00000-of-00001.parquet")
        rows = source.iter_batches(index + 1, columns=["context"], use_threads=False)
        data = next(rows).column(0)[index].as_py()["bytes"]
        if hashlib.sha256(data).hexdigest() != digest:
            raise ValueError(f"Wrong SEA row for {split}")
        clips[name] = data
    return clips


def pcm(data: bytes) -> bytes:
    with wave.open(io.BytesIO(data)) as audio:
        if (audio.getnchannels(), audio.getframerate(), audio.getsampwidth()) != (1, 16000, 2):
            raise ValueError("Expected mono PCM16 at 16 kHz")
        return audio.readframes(audio.getnframes())


def fixture() -> bytes:
    # Hash-pinned Sherpa WAVs plus SEA public TA/MS row 14 (digest-checked in regional_clips).
    clips = regional_clips(ROOT)
    for path, name, expected in fixtures(ROOT):
        if name in ("en.wav", "zh.wav"):
            data = path.read_bytes()
            if hashlib.sha256(data).hexdigest() != expected:
                raise ValueError("Invalid public Sherpa WAV")
            clips[name] = data
    en, zh, ms, ta = (pcm(clips[lang + ".wav"]) for lang in ("en", "zh", "ms", "ta"))
    # First 5 s, with silence > the default 5 s endpoint. Then 2–5 s crops without gaps.
    second = 32000
    fast = en[2 * second:5 * second] + zh[2 * second:5 * second] + en[2 * second:5 * second]
    return bytes(24 * 4096 * 2).join((en[:5 * second], zh[:5 * second], en[:5 * second], ms, ta, fast))


def guard(aapt, apk, test):
    for name, path in ((APP, apk), (TEST, test)):
        report = output(aapt, "dump", "badging", path)
        if not report.startswith(f"package: name='{name}'") or (
                name == APP and "application-debuggable" not in report.splitlines()):
            raise ValueError("Only the isolated Speech debug app and matching tests are allowed")
    manifest = output(aapt, "dump", "xmltree", test, "AndroidManifest.xml")
    targets = re.findall(r'android:targetPackage[^=]*="([^"]+)"', manifest)
    if targets != [APP] or "androidx.test.runner.AndroidJUnitRunner" not in manifest:
        raise ValueError("Test must target only the offline Speech edition")


def run(serial, apk, test, data, repeats=2):
    if hashlib.sha256(data).hexdigest() not in (DIGEST, FOUR_TURNS):
        raise ValueError("Expected a pinned benchmark fixture")
    adb = ("adb", "-s", serial)

    def packages():
        rows = output(*adb, "shell", "pm", "list", "packages", "-u", "com.kiku").splitlines()
        if any(not row.startswith("package:") for row in rows):
            raise RuntimeError("Unable to confirm package state")
        return {row.removeprefix("package:") for row in rows}

    before = packages()
    if before & {APP, TEST}:
        raise ValueError("Existing speech app or test package; will not replace or remove it")

    def verify_cleanup():
        if packages() != before:
            raise RuntimeError("Temporary package cleanup incomplete or Kiku package list changed")

    with ExitStack() as cleanup:
        cleanup.callback(verify_cleanup)
        for pkg, path in ((APP, apk), (TEST, test)):
            result = output(*adb, "install", "-R", "-t", str(path))
            if "Success" not in result.splitlines():
                raise RuntimeError("Isolated installation failed")
            cleanup.callback(output, *adb, "uninstall", pkg)
        output(*adb, "shell", "run-as", APP, "mkdir", "-p", "files")
        output(*adb, "shell", "-T", "run-as", APP, "dd", "of=files/latency.pcm", input=data)
        result = output(*adb, "shell", "am", "instrument", "-w", "-e", "kiku.latency", str(repeats),
                        "-e", "class", CLASS, TEST + "/androidx.test.runner.AndroidJUnitRunner", timeout=1200)
        if not re.search(r"OK [(]1 test[)]", result):
            raise RuntimeError("Latency instrumentation failed; no transcript or device log exported")
        # Shell v2 keeps dd statistics on stderr, including on devices without status=none.
        report = output(*adb, "shell", "-T", "run-as", APP, "dd", "if=files/latency.json")
        return json.loads(report)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("aapt", type=Path)
    parser.add_argument("--repeats", type=int, default=2, choices=range(2, 5))
    args = parser.parse_args()
    app_apk = APK / "debug/app-debug.apk"
    test_apk = APK / "androidTest/debug/app-debug-androidTest.apk"
    guard(args.aapt, app_apk, test_apk)
    print(json.dumps(run(args.serial, app_apk, test_apk, fixture(), args.repeats), indent=2))
