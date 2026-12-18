#!/usr/bin/env bash
# Vendor the sherpa-onnx Android AAR, verified by digest, into a local Maven repository (ADR-0011, ADR-0024).
#
# Why not a repository coordinate: sherpa-onnx publishes no Maven group (com.k2-fsa, com.k2fsa and
# io.github.k2-fsa all return nothing on Maven Central), and JitPack cannot build the current release — v2.0.0
# reports "Error". The release asset is the only channel that carries 2.0.0, and GitHub publishes its digest.
#
# The AAR is not committed: 36 MB of binaries in git is a repository nobody wants to clone.
set -euo pipefail
cd "$(dirname "$0")/.."

VERSION="2.0.0"
ASSET="sherpa-onnx-static-link-onnxruntime-${VERSION}.aar"
URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v${VERSION}/${ASSET}"
SHA256="59366e37cf2760b419e895d2872aa1664027fd721f6e4c827cdb0e805088fcbe"

GROUP="com.k2fsa"
NAME="sherpa-onnx"
DEST="ml/libs/m2/${GROUP//.//}/${NAME}/${VERSION}"
TARGET="${DEST}/${NAME}-${VERSION}.aar"

if [ -f "$TARGET" ] && [ "$(sha256sum "$TARGET" | cut -d' ' -f1)" = "$SHA256" ]; then
  echo "sherpa-onnx ${VERSION}: already present and verified"
else
  mkdir -p "$DEST"
  echo "downloading ${ASSET} (~36 MB)…"
  curl -qfsSL --proto "=https" --retry 3 --retry-delay 2 -o "${TARGET}.part" "$URL"
  ACTUAL="$(sha256sum "${TARGET}.part" | cut -d' ' -f1)"
  if [ "$ACTUAL" != "$SHA256" ]; then
    rm -f "${TARGET}.part"
    printf 'REFUSING to install: digest mismatch\n  expected %s\n  actual   %s\n' "$SHA256" "$ACTUAL" >&2
    exit 1
  fi
  mv "${TARGET}.part" "$TARGET"
fi

cat > "${DEST}/${NAME}-${VERSION}.pom" <<POM
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>${GROUP}</groupId>
  <artifactId>${NAME}</artifactId>
  <version>${VERSION}</version>
  <packaging>aar</packaging>
  <name>sherpa-onnx (vendored)</name>
  <description>Static-link ONNX Runtime build, pinned by sha256 from the official release asset.</description>
</project>
POM

echo "sherpa-onnx ${VERSION}: verified ${SHA256:0:12}… and installed into ml/libs/m2"
