#!/usr/bin/env python3
"""Create a private, self-contained Full ZIP. Never download, recurse through a cache or publish."""

import argparse
import hashlib
import json
import os
import zipfile
from pathlib import Path

from package_offline import verify

ROOT = Path(__file__).resolve().parents[1]
CATALOGUE = ROOT / "catalogue/specialists.json"
INSTALLER = "Kiku-Full-0.1.3-arm64.apk"
FOLDERS = {"spokenly": "transcript-cleaners", "horizon": "transcript-cleaners",
           "tokenizer": "transcript-cleaners", "lectio": "fourb-meetings",
           "qwen35": "fourb-meetings", "attune": "fourb-meetings"}


def put_parts(archive, source, pin, limit):
    """Stored entries have known local-header sizes for Android stream readers."""
    if source.is_symlink() or source.stat().st_size != pin["size"]:
        raise ValueError("Wrong model file: " + pin["id"])
    total = hashlib.sha256()
    with source.open("rb") as src:
        for index, start in enumerate(range(0, pin["size"], limit)):
            left = min(limit, pin["size"] - start)
            name = f"models/{pin['id']}.{index}"
            with archive.open(name, "w") as out:
                while left:
                    data = src.read(min(left, 1024 * 1024))
                    if not data:
                        raise ValueError("Truncated model: " + name)
                    total.update(data)
                    left -= len(data)
                    out.write(data)
    if total.hexdigest() != pin["sha256"]:
        raise ValueError("Digest mismatch: " + pin["id"])


def verify_prefix(archive, pins, limit):
    entries = iter(archive.infolist())
    for pin in pins:
        digest = hashlib.sha256()
        for index, start in enumerate(range(0, pin["size"], limit)):
            member = next(entries, None)
            if (not member or member.filename != f"models/{pin['id']}.{index}" or
                    member.file_size != min(limit, pin["size"] - start) or member.compress_type != zipfile.ZIP_STORED):
                raise ValueError("Wrong archive structure")
            with archive.open(member) as stream:
                while data := stream.read(1024 * 1024):
                    digest.update(data)
        if digest.hexdigest() != pin["sha256"]:
            raise ValueError("Damaged model: " + pin["id"])


def verify_audio(package, pins):
    for pin in pins:
        name = "assets/environment/" + Path(pin["filename"]).name
        if package.namelist().count(name) != 1:
            raise ValueError("Missing or ambiguous audio graph: " + name)
        info = package.getinfo(name)
        if info.file_size != pin["size"] or info.compress_type != zipfile.ZIP_STORED:
            raise ValueError("Truncated or compressed audio graph: " + name)
        with package.open(name) as f:
            if hashlib.file_digest(f, "sha256").hexdigest() != pin["sha256"]:
                raise ValueError("Damaged audio graph: " + name)


def create(cache, apk, output):
    metadata = json.loads(CATALOGUE.read_text())
    pins, limit = metadata["components"], metadata["slice_bytes"]
    verify(apk, "full")
    with zipfile.ZipFile(apk) as package:
        verify_audio(package, [metadata["environment"], *metadata["audio"]])
    with apk.open("rb") as stream:
        installer_hash = hashlib.file_digest(stream, "sha256").hexdigest()
    if output.exists():
        raise FileExistsError(output)
    temp = output.with_suffix(".partial")
    with temp.open("xb") as dest:
        os.fchmod(dest.fileno(), 0o600)
        with zipfile.ZipFile(dest, "w", allowZip64=True) as archive:
            for pin in pins:
                source = cache / FOLDERS[pin["id"]] / pin["filename"]
                if not source.resolve().is_relative_to(cache.resolve()):
                    raise ValueError("Cache path escapes root")
                put_parts(archive, source, pin, limit)
            archive.write(apk, INSTALLER)
            archive.writestr("APK.sha256", f"{installer_hash}  {INSTALLER}\n")
            for path in ("docs/reversible-cleanup.md", "docs/MODELS.md", "LICENSE",
                         "scripts/licenses/quality/quality-notices.txt",
                         "scripts/licenses/Apache-2.0.txt", "catalogue/specialists.json"):
                archive.write(ROOT / path, "README.md" if path == "docs/reversible-cleanup.md" else Path(path).name)
    with zipfile.ZipFile(temp) as bundle:
        verify_prefix(bundle, pins, limit)
        with bundle.open(INSTALLER) as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != installer_hash:
                raise ValueError("Installer in bundle differs from verified APK")
    temp.rename(output)
    with output.open("rb") as stream:
        print(hashlib.file_digest(stream, "sha256").hexdigest(), output.name, output.stat().st_size)
    print(installer_hash, INSTALLER, apk.stat().st_size)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cache", type=Path)
    parser.add_argument("apk", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    create(args.cache, args.apk, args.output)
