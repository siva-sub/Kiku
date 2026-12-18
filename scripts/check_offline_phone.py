#!/usr/bin/env python3
"""Run only new, isolated offline editions. Never upgrade/uninstall pre-existing installations."""

import argparse
import hashlib
import io
import re
import subprocess
import wave
from pathlib import Path


def output(*args, **options):
    return subprocess.run(args, check=True, capture_output=True, **options).stdout.decode().strip()


def package(aapt, apk):
    report = output(aapt, "dump", "badging", apk)
    return re.search(r"^package: name='([^']+)'", report, re.MULTILINE).group(1)


def main(args):
    app = package(args.aapt, args.apk)
    test = package(args.aapt, args.test)
    if app not in {"com.kiku.app.offline.speech", "com.kiku.app.offline.full"} or test != app + ".test":
        raise ValueError("Only isolated Kiku offline editions and their tests")
    adb = ("adb", "-s", args.serial)
    data = args.wav.read_bytes()
    if hashlib.sha256(data).hexdigest() != "6bc58a4efdf20daac252b6b1502632601a71efe0308f6757dc1eda34891a7e4f":
        raise ValueError("Expected public English fixture")
    before = set(output(*adb, "shell", "pm", "list", "packages", "com.kiku").splitlines())
    if any("package:" + p in before for p in (app, test)):
        raise ValueError("Package exists; refusing to install over it")
    installed = []
    try:
        for pkg, path in [(app, args.apk), (test, args.test)]:
            print(pkg, output(*adb, "install", "-t", str(path)), flush=True)
            installed.append(pkg)
        output(*adb, "shell", "run-as", app, "mkdir", "-p", "files")
        output(*adb, "shell", "-T", "run-as", app, "dd", "of=files/public-en.wav", input=data)
        staged = output(*adb, "shell", "run-as", app, "sha256sum", "files/public-en.wav")
        if staged.split()[0] != hashlib.sha256(data).hexdigest():
            raise ValueError("Public fixture did not transfer intact")
        classes = ["com.kiku.app.models.OfflineStartupTest"] + args.ui
        if args.continuous:
            with wave.open(str(args.continuous), "rb") as reader, io.BytesIO() as memory:
                with wave.open(memory, "wb") as writer:
                    writer.setparams(reader.getparams())
                    writer.writeframes(reader.readframes(4_800_000))
                data = memory.getvalue()
            if hashlib.sha256(data).hexdigest() != "2ccdfbf0c88f50baf0c34f0af3eb4c361724625d37123d36a8ebdb8a13994987":
                raise ValueError("Not the first 300s of AMI IN1013.Array1-01")
            output(*adb, "shell", "-T", "run-as", app, "dd", "of=files/public-ami.wav", input=data)
            if args.score_words:
                if not args.diarization:
                    raise ValueError("--score-words requires --diarization")
                import benchmark_hf_continuous as continuous
                root = args.continuous.parent.parent
                reference = continuous._reference(continuous.ami._labels(root, 50_276_779)[0], 4_800_000)
                if len(reference) != 798:
                    raise ValueError("Unexpected manual AMI transcript")
                output(*adb, "shell", "-T", "run-as", app, "dd", "of=files/reference.txt",
                       input="\n".join(token.text for token in reference).encode())
            classes = ["com.kiku.app.models.ContinuousImportTest"]
        for name in classes:
            if not re.fullmatch(r"com[.]kiku[.]app[.][.a-zA-Z0-9]+", name):
                raise ValueError("Invalid class name")
            result = output(*adb, "shell", "am", "instrument", "-w", "-e", "kiku.offlineProbe", "1",
                            "-e", "kiku.auto", "1" if args.auto else "0",
                            "-e", "kiku.diarization", "1" if args.diarization else "0",
                            "-e", "class", name, test + "/androidx.test.runner.AndroidJUnitRunner",
                            timeout=1800 if args.continuous else 500)
            print(result, flush=True)
            if not re.search(r"OK [(][1-9][0-9]* tests?[)]", result):
                raise RuntimeError("Instrumentation did not pass")
            if args.continuous:
                print(output(*adb, "exec-out", "run-as", app, "dd", "if=files/report.tsv", "status=none"))
    finally:
        for pkg in reversed(installed):
            print("Remove temporary", pkg, output(*adb, "uninstall", pkg))
        after = set(output(*adb, "shell", "pm", "list", "packages", "com.kiku").splitlines())
        if after != before:
            raise RuntimeError("Unexpected change to the list of Kiku packages")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("aapt", type=Path)
    parser.add_argument("apk", type=Path)
    parser.add_argument("test", type=Path)
    parser.add_argument("wav", type=Path)
    parser.add_argument("--ui", action="append", default=[])
    parser.add_argument("--auto", action="store_true", help="Use Auto instead of English only on the AMI import")
    parser.add_argument("--continuous", type=Path, help="Pinned AMI IN1013.Array1-01.wav; test the first five minutes")
    parser.add_argument("--diarization", action="store_true", help="Emit only anonymous turns on the AMI trial")
    parser.add_argument("--score-words", action="store_true", help="Compare against local AMI manual reference")
    main(parser.parse_args())
