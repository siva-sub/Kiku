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

## Build the GitHub APK

There is one public Android package, `com.kiku.app`. The source-only build above is for developers. The [GitHub installer](https://github.com/siva-sub/Kiku/releases) adds the [reviewed local model set](MODELS.md) to that package. Never sign a release with the Android debug key.

1. Install the NDK and CMake 3.22.1. Run `git submodule update --init -- ml/llama.cpp` (revision `620d2225cc436ab0b001e3200e590e3b286ef9ab`). For a source ZIP, clone [llama.cpp](https://github.com/ggml-org/llama.cpp) into that directory and check out that revision.
2. Run `python3 -B scripts/package_public.py --sources` to list the ten distinct files. Review the licences before downloading the pinned exports. Use `hf download REPO FILE --revision REVISION` for each entry, then copy the file into an external cache as `SHA256.bin`, substituting the digest from the manifest. Keep downloaded files outside Git.
3. Set `CACHE` to that directory and `ASSETS` to a **new**, absolute directory outside this checkout. Build without any provider credentials.

```sh
set -eu
python3 -B scripts/package_public.py --stage "${CACHE:?}" "${ASSETS:?}"
./gradlew -Pkiku.abis=arm64-v8a -Pkiku.publicBundle=true -Pkiku.native=true \
  -Pkiku.offlineAssets="$ASSETS" :app:assembleRelease :app:lintRelease
APK=app/build/outputs/apk/release/app-release-unsigned.apk
python3 -B scripts/package_public.py --verify "$APK"
```

4. Check `zipalign -c -P 16 4` on the unsigned APK. Sign a copy with the release keystore outside the repository. Verify the finished copy using `apksigner verify --verbose --print-certs`, check alignment again and repeat `python3 -B scripts/package_public.py --verify` on the signed APK. Keep the same signing certificate for future upgrades.

The first run verifies and unpacks the models on the phone. No access token or second network download is required. The research-only [packager](../scripts/package_offline.py) is not a release path. Its model selection has different licence requirements.
