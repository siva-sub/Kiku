#!/usr/bin/env bash
# Ask the phone the questions the architecture cannot answer on paper, and print the answers as a table.
#
#   ./scripts/probe-device-contracts.sh                  # build, install, probe, print table
#   ./scripts/probe-device-contracts.sh --skip-build     # reuse what is installed
#   ./scripts/probe-device-contracts.sh --only=word      # run probes whose name matches
#   ./scripts/probe-device-contracts.sh --json out.json  # also write machine-readable results
#   ./scripts/probe-device-contracts.sh --no-guided      # skip the screen-lock step that needs a tap
#
# Verdicts: PASS documented behaviour reproduced (a refusal can be a PASS) · FAIL documentation contradicted
# on this device · SKIP not testable here, reason given · NEEDS-TAP one human interaction required.
# Exits non-zero only when a probe FAILs, so it can gate a PR.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$REPO_ROOT"

APP_PKG="com.kiku.app"
TEST_PKG="com.kiku.app.test"
RUNNER="androidx.test.runner.AndroidJUnitRunner"
TEST_CLASS="com.kiku.app.DeviceContractTest"
APK="app/build/outputs/apk/debug/app-debug.apk"
FIXTURE_SRC="scripts/probe-fixtures/probe.wav"

SKIP_BUILD=0
ONLY=""
JSON_OUT=""
GUIDED=1

usage() {
  sed -n '2,14p' "$0" | sed 's/^# \{0,1\}//'
  exit "${1:-0}"
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --skip-build) SKIP_BUILD=1 ;;
    --only=*)     ONLY="${1#--only=}" ;;
    --json)
      JSON_OUT="probe.json"
      if [ "$#" -gt 1 ] && [[ "$2" != --* ]]; then shift; JSON_OUT="$1"; fi ;;
    --json=*)     JSON_OUT="${1#--json=}" ;;
    --no-guided)  GUIDED=0 ;;
    -h|--help)    usage 0 ;;
    *) printf 'Unknown flag: %s\n' "$1" >&2; usage 2 ;;
  esac
  shift
done

command -v adb >/dev/null || { echo 'adb is not in PATH' >&2; exit 1; }
command -v python3 >/dev/null || { echo 'python3 is required (ELF + JSON parsing)' >&2; exit 1; }

if [ -z "${ANDROID_SERIAL:-}" ]; then
  devices="$(adb devices | awk 'NR > 1 && $2 == "device" { print $1 }')"
  case "$(printf '%s' "$devices" | grep -c .)" in
    0) cat >&2 <<'MSG'
No ready device — nothing was probed, so treat this run as "not run", never as "passed".
  Boot an emulator:   simvyn device boot avd:<name>    (or: emulator -avd <name> &)
  Or plug in a phone: adb devices should list it as "device", then unlock it and accept the USB-debugging prompt.
  Emulator caveat:    the platform probes work on an x86_64 AVD if you build with -Pkiku.abis=x86_64, but the
                      screen-lock, bluetooth and mic-theft answers are only meaningful on the reference phone.
MSG
       exit 1 ;;
    1) export ANDROID_SERIAL="$devices" ;;
    *) printf 'Several devices; set ANDROID_SERIAL:\n%s\n' "$devices" >&2; exit 1 ;;
  esac
fi

PROBE_TSV="$(mktemp)"
trap 'rm -f "$PROBE_TSV"' EXIT
record() { printf '%s\t%s\t%s\n' "$1" "$2" "$3" >> "$PROBE_TSV"; }

wanted() { [ -z "$ONLY" ] || case "$1" in *"$ONLY"*) true ;; *) false ;; esac; }

printf 'Device: %s (%s, %s, API %s, soc %s)\n\n' \
  "$ANDROID_SERIAL" \
  "$(adb shell getprop ro.product.model | tr -d '\r')" \
  "$(adb shell getprop ro.product.cpu.abi | tr -d '\r')" \
  "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" \
  "$(adb shell getprop ro.soc.model | tr -d '\r')"

# Build first, so alignment is measured on the APK actually installed below, not yesterday's artefact.
if [ "$SKIP_BUILD" -eq 0 ] && [ -f app/src/main/AndroidManifest.xml ]; then
  device_abi="$(adb shell getprop ro.product.cpu.abi | tr -d '\r')"
  ./gradlew :app:installDebug :app:installDebugAndroidTest "-Pkiku.abis=${KIKU_ABIS:-$device_abi}"
fi

# ---------------------------------------------------------------- 16 KB alignment
# Android 15 introduced 16 KB pages; Android 16 runs 4 KB-aligned apps in a compatibility mode that shows the
# user a dialog. Every shipped .so (llama.cpp, sherpa-onnx, LiteRT, QNN) must be aligned.
if wanted alignment; then
  if [ ! -f "$APK" ]; then
    record alignment SKIP "no APK at $APK (build first, or pass --skip-build after installing)"
  else
    work="$(mktemp -d)"
    if python3 scripts/check-apk-alignment.py "$APK" > "$work/report.txt" 2>&1; then
      record alignment PASS "$(head -1 "$work/report.txt")"
    else
      status=$?
      if [ "$status" -eq 2 ]; then
        record alignment SKIP "APK supplies no native libraries; alignment was not verified"
      else
        record alignment FAIL "$(grep -c BAD "$work/report.txt" || true) library/libraries are not 16 KB aligned: $(grep BAD "$work/report.txt" | tr '\n' ' ' | cut -c1-200)"
      fi
    fi
    rm -rf "$work"
  fi
fi

# ---------------------------------------------------------------- app probes
if [ ! -f app/src/main/AndroidManifest.xml ]; then
  record app-probes SKIP "app/src/main does not exist yet; only device-level probes ran"
else
  # The probes need these; granting them here keeps the test deterministic on a fresh device.
  for perm in android.permission.RECORD_AUDIO android.permission.POST_NOTIFICATIONS; do
    adb shell pm grant "$TEST_PKG" "$perm" >/dev/null 2>&1 || true
  done

  adb shell run-as "$APP_PKG" rm -f "files/probe-results.txt" >/dev/null 2>&1 || true

  if [ -f "$FIXTURE_SRC" ]; then
    adb shell mkdir -p "/sdcard/Android/data/$APP_PKG/files" || true
    adb push "$FIXTURE_SRC" "/sdcard/Android/data/$APP_PKG/files/probe.wav" >/dev/null
  fi

  adb logcat -c || true
  set +e
  adb shell am instrument -w -e class "$TEST_CLASS" "$TEST_PKG/$RUNNER" > /tmp/kiku-probe-instrument.txt 2>&1
  instrument_status=$?
  set -e
  if [ "$instrument_status" -ne 0 ] || ! grep -q 'OK (' /tmp/kiku-probe-instrument.txt; then
    printf 'Instrumentation run failed:\n'; tail -30 /tmp/kiku-probe-instrument.txt
    record app-probes FAIL "instrumentation exited $instrument_status (see /tmp/kiku-probe-instrument.txt)"
  fi

  pulled="$(adb shell run-as "$APP_PKG" cat files/probe-results.txt 2>/dev/null | tr -d '\r' || true)"
  if [ -z "$pulled" ]; then
    record app-probes SKIP "no results file: did the test run, and is the app debuggable?"
  else
    printf '%s\n' "$pulled" | while IFS='|' read -r tag name verdict detail; do
      [ "$tag" = "KIKU_PROBE" ] || continue
      wanted "$name" && printf '%s\t%s\t%s\n' "$name" "$verdict" "$detail" >> "$PROBE_TSV"
    done
  fi
fi

# ---------------------------------------------------------------- guided: capture across screen lock
if [ "$GUIDED" -eq 1 ] && wanted playback-lock; then
  cat <<'GUIDE'

--- guided step: does playback capture survive a locked screen? -------------------------------
  1. Start a playback-tier session in Kiku (Basic + playback) with something audible playing.
  2. Wait until the transcript is updating.
  3. Press Enter here; the script locks the screen, waits 10 s, and unlocks.
  4. It then reads the capture layer's own logcat markers:
        KikuCapture: playback=STARTED usage=... / playback=STOPPED reason=... / rms=...
----------------------------------------------------------------------------------------------
GUIDE
  read -r -p 'Press Enter to lock the screen...' _
  adb shell input keyevent KEYCODE_SLEEP || adb shell input keyevent 26 || true
  sleep 10
  adb shell input keyevent KEYCODE_WAKEUP || true
  markers="$(adb logcat -d -s KikuCapture | tr -d '\r' | tail -20 || true)"
  if [ -z "$markers" ]; then
    record playback-lock NEEDS-TAP "no KikuCapture markers: the capture layer is not implemented yet"
  elif printf '%s' "$markers" | grep -q 'playback=STOPPED.*projection-stopped'; then
    record playback-lock PASS "projection stopped on lock as documented; playback tier is screen-on only"
  else
    record playback-lock NEEDS-TAP "no definitive projection-stop marker; frame continuity still needs verification"
  fi
fi

# ---------------------------------------------------------------- render
python3 - "$PROBE_TSV" "${JSON_OUT:-}" <<'PY'
import json, sys
tsv, json_out = sys.argv[1], (sys.argv[2] if len(sys.argv) > 2 else "")

rows, seen = [], set()
with open(tsv) as handle:
    for line in handle:
        parts = line.rstrip("\n").split("\t")
        if len(parts) < 3:
            continue
        name, verdict, detail = parts[0], parts[1], "\t".join(parts[2:])
        if name in seen:
            continue
        seen.add(name)
        rows.append((name, verdict, detail))

order = {"FAIL": 0, "PASS": 1, "NEEDS_TAP": 2, "SKIP": 3}
rows.sort(key=lambda r: (order.get(r[1], 9), r[0]))

width = max([len(r[0]) for r in rows] + [8])
print()
print(f"{'PROBE'.ljust(width)}  {'VERDICT'.ljust(9)}  DETAIL")
print(f"{'-' * width}  {'-' * 9}  {'-' * 60}")
for name, verdict, detail in rows:
    print(f"{name.ljust(width)}  {verdict.ljust(9)}  {detail}")

fails = [r for r in rows if r[1] == "FAIL"]
taps = [r for r in rows if r[1] == "NEEDS_TAP"]
print()
print(f"{len(rows)} probes · {sum(1 for r in rows if r[1] == 'PASS')} pass · "
      f"{len(fails)} fail · {len(taps)} need a tap · {sum(1 for r in rows if r[1] == 'SKIP')} skipped")
if taps:
    print("Needs a tap: " + ", ".join(r[0] for r in taps))

if json_out:
    with open(json_out, "w") as handle:
        json.dump({"probes": [{"name": n, "verdict": v, "detail": d} for n, v, d in rows]}, handle, indent=2)
    print(f"wrote {json_out}")

sys.exit(1 if fails else 0)
PY
