#!/usr/bin/env bash
# Provision the two real GGUFs the text/embedding instrumented tests use. They live under
# scripts/speed-fixtures/ (gitignored) and are never committed.
#
#   ./scripts/fetch-text-fixtures.sh
#   adb shell mkdir -p /data/local/tmp/kiku-text-models
#   adb push scripts/speed-fixtures/text/Qwen3.5-0.8B-Q4_K_M.gguf /data/local/tmp/kiku-text-models/
#   adb push scripts/speed-fixtures/text/embeddinggemma-2-Q8_0.gguf /data/local/tmp/kiku-text-models/
#
# Both are pinned by revision and by the Hugging Face LFS oid (the file's sha256). A digest mismatch is
# refused, as with scripts/fetch-sherpa.sh.
set -euo pipefail
cd "$(dirname "$0")/.."

DEST="scripts/speed-fixtures/text"
mkdir -p "$DEST"

fetch() {
  local name="$1" url="$2" sha="$3"
  local target="${DEST}/${name}"
  if [ -f "$target" ] && [ "$(sha256sum "$target" | cut -d' ' -f1)" = "$sha" ]; then
    echo "${name}: already present and verified"
    return
  fi
  echo "downloading ${name}…"
  curl -fsSL --retry 3 --retry-delay 2 -o "${target}.part" "$url"
  local actual
  actual="$(sha256sum "${target}.part" | cut -d' ' -f1)"
  if [ "$actual" != "$sha" ]; then
    rm -f "${target}.part"
    printf 'REFUSING to install %s: digest mismatch\n  expected %s\n  actual   %s\n' \
      "$name" "$sha" "$actual" >&2
    exit 1
  fi
  mv "${target}.part" "$target"
  echo "${name}: verified ${sha:0:12}…"
}

# Qwen3.5 0.8B Q4_K_M, the ADR-0010 default (Apache-2.0).
fetch "Qwen3.5-0.8B-Q4_K_M.gguf" \
  "https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/resolve/6ab461498e2023f6e3c1baea90a8f0fe38ab64d0/Qwen3.5-0.8B-Q4_K_M.gguf" \
  "bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517"

# EmbeddingGemma-2 Q8_0 at the ggml-org conversion (Apache-2.0): 768 output dimensions, mean pooling.
fetch "embeddinggemma-2-Q8_0.gguf" \
  "https://huggingface.co/ggml-org/embeddinggemma-2-GGUF/resolve/58faf90940886df2d62be555c8765d00dac362c5/embeddinggemma-2-Q8_0.gguf" \
  "2188ac1deca4b77dffefd603c2776a9d76d9d74ec01841392982ebb840b09135"
