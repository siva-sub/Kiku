#!/usr/bin/env python3
"""Eight paired English collision probes from the verified AMI distant microphone recording.

From specialists/, after building the isolated Speech debug APKs:
    python3 -B scripts/preview_overlap.py SERIAL AAPT
No models or transcripts are returned. Only aggregate counts, clip positions and timings.
"""

import argparse
import hashlib
import json
import re
import struct
import unicodedata
import wave
from contextlib import ExitStack
from itertools import groupby
from pathlib import Path
from xml.etree import ElementTree
from zipfile import ZipFile

from preview_latency import APK, APP, ROOT, TEST, guard, output

WAV = ROOT / "longmix/IN1013.Array1-01.wav"
XML = ROOT / "longmix/ami_public_manual_1.6.2.zip"
CLASS = "com.kiku.app.models.NaturalOverlapTest"
DIGEST = "d3195cb28eab31897dafcd9cc5d81bf5d0530f429339e55de5c61b5edad69b87"


def labels():
    # Same word intervals and NFKC/casefold/punctuation policy as benchmark_hf_longmix._labels.
    words = []
    with ZipFile(XML) as archive:
        for speaker in "ABCD":
            root = ElementTree.fromstring(archive.read(f"words/IN1013.{speaker}.words.xml"))
            for word in root.findall("w"):
                if word.get("punc"):
                    continue
                a, b = [round(float(word.attrib[k]) * 100) for k in ("starttime", "endtime")]
                text = unicodedata.normalize("NFKC", word.text or "").casefold()
                units = "".join(c for c in text if not unicodedata.category(c).startswith("P")).split()
                words.append((speaker, a, b, units))
    return sorted(words, key=lambda row: row[1])


def collision(words, lo):
    """One four-second block (10ms ticks). No selection based on models, text hypotheses or energy."""
    active = {}
    refs = {}
    for lane, a, b, units in words:
        if b <= lo or a >= lo + 400:
            continue
        active.setdefault(lane, set()).update(range(max(a - lo, 0), min(b - lo, 400)))
        if 2 * lo <= a + b < 2 * (lo + 400):
            refs.setdefault(lane, []).extend(units)
    if len(active) != 2 or len(refs) != 2 or min(map(len, refs.values())) < 2:
        return None
    both = set.intersection(*active.values())
    run = max((sum(1 for _ in seq) for dual, seq in groupby(i in both for i in range(400)) if dual), default=0)
    if run >= 24:
        return run, [refs[k] for k in sorted(refs)]
    return None


def fixture():
    for path, expected in ((WAV, "eb816bccdf45820a56d47d1f9ea9c3eb17f9555d4f859a9e2ee1e5c72df61151"),
                           (XML, "b56e5babb2496b8795deeeda7e71178d7fbc9963f94276cf2a3f4b56ebbc9f9d")):
        with path.open("rb") as f:
            if hashlib.file_digest(f, "sha256").hexdigest() != expected:
                raise ValueError("Unexpected AMI fixture")
    words = labels()
    with wave.open(str(WAV)) as audio:
        if audio.getparams()[:4] != (1, 2, 16000, 50_276_779):
            raise ValueError("Unexpected mono AMI input")
        eligible = [(lo, row) for lo in range(0, audio.getnframes() // 160 - 399, 400)
                    if (row := collision(words, lo)) is not None]
        if len(eligible) < 8:
            raise ValueError("Too few eligible collisions")
        data = bytearray(struct.pack(">I", len(eligible)))
        for i in range(8):
            lo, (run, refs) = eligible[round(i * (len(eligible) - 1) / 7)]
            data.extend(struct.pack(">II", lo * 10, run * 10))
            for tokens in refs:
                lane = " ".join(tokens).encode()
                data.extend(struct.pack(">H", len(lane)) + lane)
            audio.setpos(lo * 160)
            data.extend(audio.readframes(64000))
    return bytes(data)


def summarize(rows):
    words = sum(row["words"] for row in rows)
    duration = 4000 * len(rows)
    mono = sum(row["monoEdits"] for row in rows)
    totals = dict(words=words, audioMs=duration, monoEdits=mono, monoWerPct=round(100 * mono / words, 2),
                  monoMs=sum(row["monoMs"] for row in rows))
    for arm in ("compact", "sepformer"):
        metrics = {k: sum(row[arm][k] for row in rows) for k in ("edits", "guardedEdits", "splitMs", "totalMs")}
        metrics.update(werPct=round(100 * metrics["edits"] / words, 2),
                       guardedWerPct=round(100 * metrics["guardedEdits"] / words, 2),
                       fallbacks=sum(row[arm]["fallback"] for row in rows),
                       totalRtf=round(metrics["totalMs"] / duration, 4),
                       splitRtf=round(metrics["splitMs"] / duration, 4),
                       warmSplitMs=sum(row[arm]["splitMs"] for row in rows[1:]))
        totals[arm] = metrics
    return totals


def run(serial, apk, test, data):
    if hashlib.sha256(data).hexdigest() != DIGEST:
        raise ValueError("Expected the eight pinned public AMI collisions")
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
        output(*adb, "shell", "-T", "run-as", APP, "dd", "of=files/overlap.bin", input=data)
        result = output(*adb, "shell", "am", "instrument", "-w", "-e", "kiku.overlap", "1",
                        "-e", "class", CLASS, TEST + "/androidx.test.runner.AndroidJUnitRunner", timeout=1200)
        if not re.search(r"OK [(]1 test[)]", result):
            raise RuntimeError("Overlap instrumentation failed; no transcript or device log exported")
        # Shell v2 keeps dd statistics on stderr, including on devices without status=none.
        report = output(*adb, "shell", "-T", "run-as", APP, "dd", "if=files/overlap.json")
        result = json.loads(report)
        result["totals"] = summarize(result["cases"])
        return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("aapt", type=Path)
    args = parser.parse_args()
    app_apk = APK / "debug/app-debug.apk"
    test_apk = APK / "androidTest/debug/app-debug-androidTest.apk"
    guard(args.aapt, app_apk, test_apk)
    print(json.dumps(run(args.serial, app_apk, test_apk, fixture()), indent=2))
