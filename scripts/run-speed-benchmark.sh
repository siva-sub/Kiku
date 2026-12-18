#!/usr/bin/env bash
# Report-only speed benchmark. Builds and installs the app, pushes fixture audio and the catalogue models,
# times every deliverable through the real pipeline, and prints per-stage ms, time-to-first-utterance,
# throughput and peak PSS. Asserts nothing about the numbers; fails only if the pipeline errors.
#
# TWO RULES, both learned the hard way:
#
#  1. TIME IN THREE PHASES, NEVER ONE. Write / run / read. On a GPU the run call returns after a few
#     milliseconds and the read waits for the device, so a single timer attributes GPU time to the wrong
#     phase (measured in eg2-transcribe: encoder write 1.0, run 37.2, read 388.3 ms on a Pixel 8a).
#  2. EMULATOR NUMBERS ARE NOT PHONE NUMBERS. Never paste them into a PR without saying so.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
FIXTURES="$REPO_ROOT/scripts/speed-fixtures"
DEVICE_DIR="/data/local/tmp/kiku-speed"
APP_ID="com.kiku.app"
TAG="SpeedBenchmark"

usage() {
  cat <<'USAGE'
Usage: $0 [--skip-build] [--only=<substring>]

Fixtures (gitignored, never committed):
  $FIXTURES/audio/*.wav         16 kHz mono recordings. Do NOT commit real conversations.
  $FIXTURES/models/             Catalogue deliverables, downloaded on first run.

  --skip-build   Reuse the installed APK.
  --only=<sub>   Push and time only the deliverables whose file name contains <sub>.
USAGE
}

SKIP_BUILD=0
ONLY=""
for arg in "$@"; do
  case "$arg" in
    --skip-build) SKIP_BUILD=1 ;;
    --only=*)     ONLY="${arg#--only=}" ;;
    -h|--help)    usage; exit 0 ;;
    *) printf 'Unknown flag: %s\n' "$arg" >&2; usage >&2; exit 2 ;;
  esac
done

cd "$REPO_ROOT"
command -v adb >/dev/null || { echo 'adb is not in PATH' >&2; exit 1; }

if [ -z "${ANDROID_SERIAL:-}" ]; then
  devices="$(adb devices | awk 'NR > 1 && $2 == "device" { print $1 }')"
  case "$(printf '%s' "$devices" | grep -c .)" in
    0) echo 'No ready device. Connect a phone or start an emulator, then retry.' >&2; exit 1 ;;
    1) export ANDROID_SERIAL="$devices" ;;
    *) printf 'More than one device; set ANDROID_SERIAL to one of:\n%s\n' "$devices" >&2; exit 1 ;;
  esac
fi

SOC="$(adb shell getprop ro.soc.model | tr -d '\r')"
echo "Device: $ANDROID_SERIAL ($(adb shell getprop ro.product.model | tr -d '\r'), $(adb shell getprop ro.product.cpu.abi | tr -d '\r'), soc ${SOC:-unknown})"

if [ "$SKIP_BUILD" -eq 0 ]; then
  ./gradlew :app:assembleDebug -Pkiku.abis=arm64-v8a
  adb install -r app/build/outputs/apk/debug/app-debug.apk
fi

mkdir -p "$FIXTURES/audio" "$FIXTURES/models"
adb shell mkdir -p "$DEVICE_DIR/audio" "$DEVICE_DIR/models"
for wav in "$FIXTURES"/audio/*.wav; do
  [ -e "$wav" ] || { echo "No fixtures in $FIXTURES/audio — put 16 kHz mono .wav files there." >&2; exit 1; }
  adb push "$wav" "$DEVICE_DIR/audio/"
done

adb logcat -c
adb shell am instrument -w -e class com.kiku.app.SpeedBenchmarkTest \
  -e deviceDir "$DEVICE_DIR" -e only "$ONLY" \
  "$APP_ID.test/androidx.test.runner.AndroidJUnitRunner" | tee /tmp/kiku-benchmark.txt

echo
echo '--- per-stage report (from the instrumented run) ---'
adb logcat -d -s "$TAG" | sed 's/^.*'"$TAG"' *: //'
cat <<'NOTE'

Report these numbers in the PR, with the device named:
  stage            write ms   run ms   read ms   total ms   peak PSS   delegate
  live_asr         ...        ...      ...       ...        ...        cpu/gpu/npu
  diarization      ...        ...      ...       ...        ...        cpu/gpu/npu
  final_asr        ...        ...      ...       ...        ...        cpu/gpu/npu
  notes            ...        ...      ...       ...        ...        cpu/gpu/npu
Time to first utterance, and throughput as x-realtime, alongside.
The `delegate` column is what actually took the graph, not what was requested (ADR-0019).
NOTE
