#!/usr/bin/env bash
# Verify every catalogue pin against the Hugging Face registry, using metadata only for the big files.
#
#   ./scripts/verify-catalogue.sh [--report report.json]
#
# For LFS files the registry's oid is the SHA-256 of the content; for small non-LFS files (tokens.txt)
# the file is downloaded and hashed. Model weights are never downloaded here. Exits non-zero on the
# first mismatch, so a changed upstream revision is a visible catalogue failure rather than a silent
# install-time checksum failure.
set -euo pipefail
cd "$(dirname "$0")/.."

report="${2:-}"
python3 - "$report" <<'PY'
import json
import hashlib
import sys
import urllib.error
import urllib.request
from pathlib import Path

catalogue = json.loads(Path("catalogue/models.json").read_text())
report_path = sys.argv[1] if len(sys.argv) > 1 else ""
api = catalogue["registry"]
download_cap = 2 * 1024 * 1024
rows = []
failures = []

def get(url, binary=False):
    request = urllib.request.Request(url, headers={"User-Agent": "Kiku-catalogue-verifier/1"})
    with urllib.request.urlopen(request, timeout=45) as response:
        return response.read() if binary else response.read().decode("utf-8")

for pack in catalogue["packs"]:
    total = 0
    for artifact in pack["artifacts"]:
        name = f'{pack["id"]}/{artifact["name"]}'
        url = artifact["url"]
        expected = f'https://huggingface.co/{artifact["repo"]}/resolve/{artifact["revision"]}/{artifact["file"]}'
        if url != expected:
            failures.append(f"{name}: URL is not the pinned revision URL")
            continue
        if "/resolve/main/" in url:
            failures.append(f"{name}: /resolve/main/ is mutable")
            continue
        try:
            tree = json.loads(get(f'{api}/{artifact["repo"]}/tree/{artifact["revision"]}?recursive=true&expand=true'))
        except urllib.error.HTTPError as error:
            failures.append(f"{name}: registry returned HTTP {error.code} for revision {artifact['revision']}")
            continue
        match = next((entry for entry in tree if entry.get("path") == artifact["file"]), None)
        if match is None:
            failures.append(f"{name}: {artifact['file']} is not present at revision {artifact['revision']}")
            continue
        actual_size = int(match.get("size", -1))
        if actual_size != artifact["size"]:
            failures.append(f'{name}: size {actual_size} != pinned {artifact["size"]}')
        lfs = match.get("lfs") or {}
        if lfs:
            if lfs.get("oid") != artifact["sha256"]:
                failures.append(f'{name}: LFS oid {lfs.get("oid")} != pinned {artifact["sha256"]}')
        else:
            if actual_size > download_cap:
                failures.append(f"{name}: non-LFS file is too large to hash ({actual_size} bytes)")
            else:
                digest = hashlib.sha256(get(url, binary=True)).hexdigest()
                if digest != artifact["sha256"]:
                    failures.append(f"{name}: sha256 {digest} != pinned {artifact['sha256']}")
        total += artifact["size"]
        rows.append({
            "pack": pack["id"], "name": artifact["name"], "repo": artifact["repo"],
            "revision": artifact["revision"], "size": actual_size, "sha256": artifact["sha256"],
            "licence": artifact["licence"],
        })
    if total != sum(a["size"] for a in pack["artifacts"]):
        failures.append(f'{pack["id"]}: pack total is not the sum of its files')

for row in rows:
    print(f'OK {row["pack"]}/{row["name"]} {row["size"]} {row["sha256"]} {row["licence"]}')
if report_path:
    Path(report_path).write_text(json.dumps({"checkedOn": catalogue["checkedOn"], "artifacts": rows}, indent=2) + "\n")
if failures:
    for failure in failures:
        print(f"FAIL {failure}", file=sys.stderr)
    sys.exit(1)
print(f'catalogue OK: {len(rows)} pinned files in {len(catalogue["packs"])} packs')
PY
