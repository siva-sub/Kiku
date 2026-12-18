#!/usr/bin/env python3
"""Scan the Git index, not ignored caches or the working copy. Never print matched content."""

import hashlib
from pathlib import Path
import re
import subprocess
import sys

WRAPPER = "2db75c40782f5e8ba1fc278a5574bab070adccb2d21ca5a6e5ed840888448046"
PRIVATE = re.compile(
    r"(?:^|/)(?:build|\.kotlin|\.gradle|\.idea|\.cxx|__pycache__|speed-fixtures|node_modules|captures)(?:/|$)"
    r"|(?:^|/)(?:\.env(?:\..*)?|local\.properties|gradle\.properties\.local|(?:keys|credentials|secrets)\.json)$"
    r"|\.(?:apk|aab|key|pem|pfx|p12|jks|keystore|wav|pcm|mp3|m4a|flac|ogg|mp4|log|pyc|gguf|onnx|tflite|bin)$",
    re.I,
)
CREDENTIAL = re.compile(
    rb"(?<![A-Za-z0-9])(?:sk[-_]|gh[pousr]_|github_pat_|AIza|xox[baprs]-)[a-zA-Z0-9_-]{16,}"
    rb"|(?<![A-Za-z0-9])hf_[a-zA-Z0-9]{30,}"
    rb"|(?:api[_-]?key|access[_-]?token|client[_-]?secret|password|authorization)[\"\x27 ]{0,3}[:=][ \t\"\x27]{0,6}"
    rb"(?:bearer |token )?[a-zA-Z0-9._+/=-]{20,}"
    rb"|(?:bearer|token) +[a-zA-Z0-9._+/=-]{25,}|-----BEGIN [^-\r\n]{0,24}PRIVATE KEY-----",
    re.I,
)


def clean_png(data):
    """Only simple screenshots without EXIF, annotations, profiles, or data after IEND."""
    if not data.startswith(b"\x89PNG\r\n\x1a\n"):
        return False
    pos = 8
    while pos + 12 <= len(data):
        size = int.from_bytes(data[pos:pos + 4], "big")
        kind = data[pos + 4:pos + 8]
        pos += size + 12
        if kind == b"IEND":
            return pos == len(data) and size == 0
        if kind not in {b"IHDR", b"IDAT"}:
            return False
    return False


def inspect_file(path, data):
    if PRIVATE.search(path) or len(data) > 4 * 1024 * 1024:
        yield "private path or oversized file"
    if path == "gradle/wrapper/gradle-wrapper.jar":
        if hashlib.sha256(data).hexdigest() != WRAPPER:
            yield "unrecognized Gradle wrapper"
        return
    if path.startswith("docs/images/") and path.endswith(".png"):
        if not clean_png(data):
            yield "unexpected PNG data"
        return
    if b"\0" in data:
        yield "unreviewed binary"
    for number, line in enumerate(data.splitlines(), 1):
        if CREDENTIAL.search(line):
            yield f"possible credential at line {number}"


def scan(root):
    listing = subprocess.check_output(["git", "ls-files", "--stage", "-z"], cwd=root)
    issues = []
    objects = []
    for row in listing.split(b"\0"):
        if not row:
            continue
        info, name = row.split(b"\t", 1)
        mode, oid, stage = info.split()
        if mode == b"160000" and name == b"ml/llama.cpp":
            continue
        if mode not in (b"100644", b"100755") or stage != b"0":
            issues.append("unexpected file mode or unresolved merge")
            continue
        objects.append((oid, name.decode()))
    with subprocess.Popen(["git", "cat-file", "--batch"], cwd=root, stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE) as git:
        for oid, path in objects:
            git.stdin.write(oid + b"\n")
            git.stdin.flush()
            header = git.stdout.readline().split()
            if len(header) != 3 or header[:2] != [oid, b"blob"]:
                raise RuntimeError("Could not read staged blob")
            size = int(header[2])
            if size > 4 * 1024 * 1024:
                git.kill()
                raise RuntimeError("Oversized file in staged content")
            data = git.stdout.read(size)
            if len(data) != size or git.stdout.read(1) != b"\n":
                raise RuntimeError("Incomplete Git object")
            label = "[redacted path]" if CREDENTIAL.search(path.encode()) else ascii(path)
            issues.extend(f"{label}: {reason}" for reason in inspect_file(path, data))
        git.stdin.close()
        if git.wait() != 0:
            raise RuntimeError("Git inspection failed")
    return issues


if __name__ == "__main__":
    findings = scan(Path(__file__).resolve().parents[1])
    for issue in findings:
        print(issue, file=sys.stderr)
    if findings:
        sys.exit("Publication blocked. Review locally; never paste secret values in CI.")
    print("Git index: no blocked paths or credential patterns found.")
