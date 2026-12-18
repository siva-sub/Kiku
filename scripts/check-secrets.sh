#!/usr/bin/env bash
# Scan only the staged snapshot. Never scan a developer’s home directory, caches, or keys.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 -B scripts/check_publication.py
tmp=$(mktemp -d)
trap 'rm -rf -- "${tmp:?}"' EXIT
mkdir "$tmp/source"
git archive --format=tar "$(git write-tree)" | tar -xf - -C "$tmp/source"
if [[ $(uname -sm) != "Linux x86_64" ]]; then
  echo "For the pinned Gitleaks check use Linux x86-64 or GitHub Actions." >&2
  exit 1
fi
version=8.28.0
digest=a65b5253807a68ac0cafa4414031fd740aeb55f54fb7e55f386acb52e6a840eb
url="https://github.com/gitleaks/gitleaks/releases/download/v$version/gitleaks_${version}_linux_x64.tar.gz"
curl -qfsSL --proto "=https" --retry 3 "$url" -o "$tmp/scan.tgz"
echo "$digest  $tmp/scan.tgz" | sha256sum -c -
tar -xzf "$tmp/scan.tgz" -C "$tmp" gitleaks
"$tmp/gitleaks" dir --ignore-gitleaks-allow --redact=100 --no-banner --no-color "$tmp/source"
