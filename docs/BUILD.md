# Build and test

## Source build

Use Linux, JDK 21, Python 3.12, Android SDK Platform 36 and Build Tools 35.0.0. Set `ANDROID_HOME` to your SDK directory. The app targets arm64 devices on Android 12 or newer. The first build downloads dependencies, not models. It needs no provider credentials.

```sh
./scripts/fetch-sherpa.sh
./gradlew -Pkiku.abis=arm64-v8a :app:assembleDebug
```

The first command installs a checksum-verified AAR into an ignored local Maven repository. The second produces `app/build/outputs/apk/debug/app-debug.apk`. This debug APK has **no bundled weights**. Configure compatible models in the app. It does not require llama.cpp.

## Test without a phone

```sh
python3 -m venv .venv
.venv/bin/pip install pytest==8.4.2
.venv/bin/python -B -m pytest -q -p no:cacheprovider scripts
./scripts/check-contracts.sh
./gradlew -Pkiku.abis=arm64-v8a detekt :core:test :pipeline:test \
  :app:testDebugUnitTest :ml:testDebugUnitTest \
  :app:assembleDebug :app:assembleDebugAndroidTest
```

Without an Android SDK, use `./gradlew :core:test :pipeline:test`. Leave `KIKU_HF_EVAL` unset. Tests that need model caches, audio fixtures, Flite or FFmpeg may skip. CI compiles Android instrumentation. It does not run a phone, call an inference provider, sign a release or upload reports.

The [workflow](../.github/workflows/android-ci.yml) runs the [publication checks](../SECURITY.md) on a Git checkout. Existing long files have [size caps](../config/code-standards-baseline.txt). [Detekt’s baseline](../config/detekt/baseline.xml) records existing findings. Shrink both lists when fixing issues.

## Offline editions

These builds are for **private noncommercial evaluation**, not public releases. Review the [model terms](MODELS.md). You must already have the licensed files and specific conversions. The [packager](../scripts/package_offline.py) checks their hashes and never downloads or authenticates.

| Edition | On-device capabilities | Distinct assets | Model bytes |
| --- | --- | ---: | ---: |
| `speech` | Speech, speaker matching, overlap, sound checks and lexical search | 32 | 899,069,504 |
| `full` | Speech plus Qwen notes and EmbeddingGemma semantic retrieval | 34 | 1,741,442,080 |

Set `ROOT` to an absolute cache directory outside Git containing `kroko/LICENSE-2.1.txt` and the paths listed below. A Full cache builds both editions.

```sh
export ROOT=/absolute/path/to/licensed-cache
PYTHONPATH=scripts python3 -B -c 'from package_offline import pins; print(*sorted(pins(True)), sep="\n")'
```

Full also needs the Android NDK, CMake 3.22.1 and the pinned llama.cpp source. From a Git checkout:

```sh
git submodule update --init -- ml/llama.cpp
```

A source ZIP has no Git metadata. For Full, clone `https://github.com/ggml-org/llama.cpp` into `ml/llama.cpp` and check out `620d2225cc436ab0b001e3200e590e3b286ef9ab` there.

```sh
set -eu
EDITION=speech  # or full
NATIVE=false; if [ "$EDITION" = full ]; then NATIVE=true; fi
ASSETS=$(python3 -B scripts/package_offline.py "$ROOT" "$EDITION")
./gradlew --max-workers=3 -Pkiku.offline="$EDITION" -Pkiku.offlineAssets="$ASSETS" \
  -Pkiku.native="$NATIVE" -Pkiku.localPreview=true -Pkiku.abis=arm64-v8a :app:assembleRelease
python3 -B scripts/package_offline.py "$ROOT" "$EDITION" \
  --verify app/build/outputs/apk/release/app-release.apk
```

This creates a development-signed preview with its own package ID, **not** a production-signed app. Allow space for the APK, unpacked models and recordings. Keep staged files, signing material and installers outside Git.
