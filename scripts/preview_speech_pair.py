"""Reproduce the four synthetic speech turns from hf-speech-services.md on the isolated Speech app."""

import argparse
import hashlib
import itertools
import json
import re
import subprocess
import tempfile
from pathlib import Path

import preview_latency as probe

TURNS = [
    ("slt", "I can send the project report on Friday. Could you review the cost estimate before the meeting?"),
    ("kal16", "Yes, I will check the numbers tomorrow. We still need a decision about the launch date."),
    ("slt", "Thanks. Please send the updated numbers to the team."),
    ("kal16", "I will send everyone the final estimate before lunch."),
]


def fixture():
    data = bytearray()
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "voice.wav"
        for voice, text in TURNS:
            subprocess.run(["flite", "-voice", voice, "-t", text, "-o", path], check=True)
            data.extend(subprocess.check_output([
                "ffmpeg", "-nostdin", "-loglevel", "error", "-i", path,
                "-ar", "16000", "-ac", "1", "-f", "s16le", "-",
            ]))
            data.extend(bytes(25600))
    if hashlib.sha256(data).hexdigest() != probe.FOUR_TURNS:
        raise ValueError("Speech engine output differs from the pinned fixture")
    return bytes(data)


def words(text):
    return re.findall("[a-z]+", text.lower())


def score(rows):
    """Align words by edit distance. Credit exact words with the best one-to-one voice assignment."""
    ref = [(w, i % 2) for i, (_, t) in enumerate(TURNS) for w in words(t)]
    hyp = [(w, r["cluster"]) for r in rows for w in words(r["text"])]
    prev = [(i, []) for i in range(len(hyp) + 1)]
    for i, (target, voice) in enumerate(ref):
        cur = [(i + 1, [])]
        for j, (word, label) in enumerate(hyp):
            edits, matches = prev[j]
            diag = (edits, matches + [(voice, label)]) if target == word else (edits + 1, matches)
            cur.append(min(diag, (prev[j + 1][0] + 1, prev[j + 1][1]),
                           (cur[-1][0] + 1, cur[-1][1]), key=lambda entry: (entry[0], -len(entry[1]))))
        prev = cur
    edits, aligned = prev[-1]
    # Two unmapped placeholders allow zero or one real label. Unknown words never earn credit.
    labels = list({label for _, label in aligned if label is not None}) + [object(), object()]
    return edits, max(sum(pair[voice] == label for voice, label in aligned)
                      for pair in itertools.permutations(labels, 2))


def measure(serial, aapt, app, test):
    probe.guard(aapt, app, test)
    report = probe.run(serial, app, test, fixture())
    for trial in report["runs"]:
        trial["edits"], trial["labeledMatches"] = score(trial["commits"])
    return report


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("serial")
    parser.add_argument("aapt", type=Path)
    args = parser.parse_args()
    print(json.dumps(measure(args.serial, args.aapt, probe.APK / "debug/app-debug.apk",
                             probe.APK / "androidTest/debug/app-debug-androidTest.apk"), indent=2))
