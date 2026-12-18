# Repository review, verified against the upstream repositories

Every finding below was checked against the live source: the Maven and JitPack indexes, the released
artefacts themselves (downloaded and opened), and the upstream `build.gradle.kts` / `libs.versions.toml` files.
Where a check **refuted** an earlier version of this review, that is stated — a review that only adds
findings is not being honest.

Checked 2026-10-25.

## The dependency we cannot get the way it was written

### B1. The sherpa-onnx coordinate does not exist, and neither does any official Maven group

Declared in `ml/build.gradle.kts`:

```kotlin
implementation("com.k2-fsa.sherpa.onnx:sherpa-onnx:1.12.40")
```

| Check | Result |
|---|---|
| `repo1.maven.org/…/com/k2-fsa/sherpa/onnx/sherpa-onnx/1.12.40/sherpa-onnx-1.12.40.pom` | **404** |
| Maven Central groups `com.k2-fsa`, `com.k2fsa`, `io.github.k2-fsa` | **none exist** |
| JitPack `com.github.k2-fsa:sherpa-onnx:1.12.40` | **200, build "ok"** |
| JitPack `…:v2.0.0` | **"Error"** — the current release **cannot** be built by JitPack |
| JitPack history | `v1.12.33`–`v1.12.36` also **"Error"**; clean only from `v1.12.37` |

So JitPack works today but is both fragile *and* blocks the latest release. **The real distribution channel is
the release asset**, which the project documents in `android/SherpaOnnxAar/README.md`:

| Release | `sherpa-onnx-<v>.aar` | sha256 (published by GitHub) |
|---|--:|---|
| **v2.0.0** (2026-10-23) | **46 MB** | `f0f8716982d27cb4ce695e3934018b1342d9d3d6fdb6ef1f1658fe8bad50b4fc` |
| v1.13.8 | 47 MB | `633c24321e06b1fe79feafa03ea16cbc0f8a286641e2da3559bac91bdb13bd96` |
| v1.12.40 | 53 MB | — |
| `sherpa-onnx-static-link-onnxruntime-2.0.0.aar` | **36 MB** | `59366e37cf2760b419e895d2872aa1664027fd721f6e4c827cdb0e805088fcbe` |
| `sherpa-onnx-2.0.0-rknn.aar` | 25 MB | `0f9bb5e66bdd6f8c84d3790bfb8321cc148b1e72b8edabb80d54659e69070ba6` |

**Opened the v2.0.0 AAR (47 MB).** It contains, per ABI: `libonnxruntime.so`,
`libsherpa-onnx-c-api.so`, `libsherpa-onnx-cxx-api.so`, `libsherpa-onnx-jni.so`; and 123 classes in
`com.k2fsa.sherpa.onnx`. Two consequences:

1. **ONNX Runtime is bundled** — `onnxruntime-android` is not a separate dependency, contrary to what
   ADR-0011 implies.
2. **The Java package is `com.k2fsa`** (no hyphen), which is what any code imports will say.

**Decision: vendor the AAR, content-addressed, exactly like a model deliverable.** Download
`sherpa-onnx-static-link-onnxruntime-2.0.0.aar` (36 MB, statically linked ORT, no ABI conflict surface) at
build time from the pinned release URL, verify the sha256 against the value above, and add it as a
`fileTree` `implementation`. This is the same rule ADR-0005 already applies to weights, applied to the
runtime — and it removes JitPack from the build entirely.

**Why v2.0.0 and not the pinned 1.12.40:** the 2.0.0 release notes list `Add GetEmbedding to
SpeakerEmbeddingManager` (needed for speaker naming),
`jni: convert C++ exceptions in recognizer/punctuation constructors to Java exceptions` (ADR-0018's
no-crash rule), `Support modified_beam_search with hotwords for streaming NeMo transducer models` and
`Support HLG decoding for offline CTC`. It also **removes espeak-ng and piper-phonemize**, which is why
2.0.0 is 46 MB where 1.12.40 was 53 MB.

### B5. AGP 8.5.0 cannot build `compileSdk = 36` — this is the harder blocker

| AGP | Maximum API level (from its own release notes) |
|---|---|
| **8.5.0** | **API 34** |
| 8.6.0 / 8.7.0 | API 35 |
| **8.9.x** | **Android 16 / API 36** |

`app/build.gradle.kts` and `ml/build.gradle.kts` both set `compileSdk = 36` while the root pins AGP **8.5.0**.
That cannot work. **Fixed in the tree:** AGP is now **8.9.1**, which is also what eg2-transcribe builds with
(verified: its `gradle/libs.versions.toml` sets `agp = "8.9.1"`, `kotlin = "2.2.21"`).

### B2. `ml/` cannot compile: the CMake target has no source

`add_library(kiku_llm SHARED kiku_llm.cpp)` names a file that does not exist, against `ml/llama.cpp` which
does not exist, and the directory has never been `git init`'d so `.gitmodules` is inert.

**Verified correct, though:** Kiku's CMake option list matches Yomu's real `ml/src/main/cpp/CMakeLists.txt`
line for line, and all 13 options still exist in llama.cpp master
(`GGML_CPU_ALL_VARIANTS`, `GGML_CPU_KLEIDIAI`, `GGML_BACKEND_DL`, `LLAMA_BUILD_COMMON`, `LLAMA_SUBPROCESS`,
`LLAMA_OPENSSL`, `LLAMA_NATIVE`, … — each confirmed present in `CMakeLists.txt` + `ggml/CMakeLists.txt`).
The configuration is copied from a working project and is not stale.

### B3. CI cannot start, and detekt is not wired

`gradlew` and `gradle/wrapper/` are absent, so step one of `.github/workflows/android-ci.yml` fails.
`run: ./gradlew detekt` also has nothing to run: the root declares detekt `apply false` and no module applies
it, and `config/detekt/detekt.yml` does not exist.

**Yomu's actual wiring, verified:** the detekt plugin is applied **once at the root**
(`id("io.gitlab.arturbosch.detekt") version "1.23.7"`), configured there with
`detekt { config.setFrom("config/detekt/detekt.yml") }`, and the config file exists. Kiku should mirror that
exactly rather than configure it per module. detekt **1.23.5** (Kiku's pin) and **1.23.7** (Yomu's) both
resolve on the plugin portal (HTTP 200) — match Yomu for consistency.

### B4. Missing files

`AndroidManifest.xml` for all four modules, `app/proguard-rules.pro`, `LICENSE` (promised by README and
ADR-0015), and the Gradle wrapper.

## Corrected: what I got wrong

### C4. "Kotlin 1.9.22 + LiteRT 2.2.0 is probably a metadata failure" — **refuted**

I downloaded `litert-2.2.0.aar` (12 MB) and opened it:

- `classes.jar` contains **12 classes, all Java**, all `org.tensorflow.lite.*`, **zero** `Companion`/`Kt`
  classes. It is a Java API surface, so Kotlin 1.9.22 consumes it without a metadata problem.
- Its `jni/` holds only **`libLiteRt.so`** and **`libLiteRtClGlAccelerator.so`** per ABI.
- Its manifest declares **no permissions** — so my repeated claim that the AAR injects
  `FOREGROUND_SERVICE`/`WAKE_LOCK`/`ACCESS_NETWORK_STATE`/`RECEIVE_BOOT_COMPLETED` is **wrong for 2.2.0**
  (it came from eg2's README, not from the artefact). Corrected in `app/build.gradle.kts`.

The Kotlin-version lesson survives, but attaches to AGP and Compose, not to LiteRT. And **sherpa's** AAR is
built by its own project with `kotlin = "1.7.20"`, `agp = "8.4.0"`, `compileSdk = 34`, `minSdk = 21` — older
metadata than Kiku's, so no conflict either.

**Verified for the record:** LiteRT is on Google's Maven (2.2.0, 2.3.0 both HTTP 200), and `litert-gpu`
exists **only from 2.3.0** — which confirms eg2's own comment *"From 2.3.0 the GPU accelerator is its own
artifact"* against the `group-index.xml`, and confirms there is no separate GPU artefact to add on 2.2.0.

## Still open, and still matters

### C1. Download size ≠ resident size, and `FitBudget` reads resident

sherpa publishes compressed archives; the fit budget must use the uncompressed files.

| Deliverable | Archive | Resident `.onnx` |
|---|--:|--:|
| Nemotron 3.5 streaming int8 | 453 MB | 627 + 14 + 9.1 ≈ **650 MB** |
| Parakeet TDT v3 int8 (sherpa) | 464 MB | 622 + 17 ≈ **639 MB** |
| Parakeet Ultra int8 (HF files) | n/a | **652.8 MB** ✓ only this one was right |

A 453-vs-650 error under-states a live session by **197 MB**. Fix `Deliverable` with `downloadBytes` +
`residentBytes`, test `resident >= download`, correct the README's "about 700 MB".

### C3. The default final-pass model has no meeting benchmark

Parakeet Ultra's AMI figure appears in **no** source located; Phonon-2.5 English posts **8.76** at 157.6 MB
and Bark 3.0 **7.82** at 163 MB. Either measure Ultra on meeting fixtures or default to Phonon-2 and mark
Ultra Experimental (ADR-0012).

### C2. ADR-0004's factor

"Roughly 40%" is 13.43 vs 9.37 (+43%). Against the best offline tier, 13.43 vs 7.82 is **+72%** — the number
that actually justifies the second pass.

### G1–G4. Contract gaps

EMBEDDING, VAD and the `clean`/`meeting`/`notes` slots have no interface; `AsrSlot.prepare`'s KDoc
contradicts itself; `SurfacingGate` tests novelty twice and compares angles by exact string (paraphrases pass);
`Utterance` has no `sessionId`.

## Unverified claims still in shipped text

| Claim | Where |
|---|---|
| "roughly 6× real time per stream" on a phone | README — derived from a desktop RTF; delete until measured |
| "Tested against an 8 GB reference class" | README — nothing has been tested |

## What holds up

- ADR cross-references: **all resolve**, numbering 0001–0019 contiguous.
- `CONTEXT.md` vocabulary holds across the ADRs.
- The llama.cpp CMake configuration (B2) and the LiteRT/Google-Maven assumption (C4) are both correct.
- `docs/research/eg2-transcribe-analysis.md`'s NPU recipe matches eg2's real `Npu.kt` and build files, and the
  fact that LiteRT's AAR carries **no NPU dispatch library** is now confirmed by opening the AAR — the NPU
  libraries really do have to be fetched separately, as ADR-0019 says.

## Order of work, revised

1. **B5 + B1 + B3 + B4** — AGP 8.9.1 (done), vendor the sherpa AAR with a verified digest, wire detekt at the
   root, add manifests and the wrapper, `LICENSE`.
2. **B2** — `git init`, llama.cpp submodule, JNI stub.
3. **C1** — split the size fields before the catalogue type spreads.
4. **C3** — measure Ultra's AMI or demote it.
5. **G1–G4** — contract completion alongside the capture work.

## Resolution — build-fix PR

Every blocking finding below was closed and verified by running the build, not by reading it.

| Finding | Resolution | Evidence |
|---|---|---|
| **B1** sherpa coordinate does not exist | Vendored the release asset instead: `scripts/fetch-sherpa.sh` downloads `sherpa-onnx-static-link-onnxruntime-2.0.0.aar` into a local Maven repo and **refuses to install it unless the sha256 is `59366e37…`**. JitPack removed from `settings.gradle.kts` entirely | download verified end to end; AAR 37 MB, contains `libsherpa-onnx-jni.so` with ONNX Runtime statically linked |
| **B2** `ml/` could not compile | Native build is now gated: `-Pkiku.native=true` plus the llama.cpp submodule. Without it the module builds, and sherpa/LiteRT paths are unaffected | `:app:assembleDebug` succeeds |
| **B3** CI died on step one | Wrapper pinned to Gradle **8.11.1**; detekt applied at the root with a config file; CI runs contracts → standards → detekt → tests → APKs | all steps run locally |
| **B4** missing files | `LICENSE` (AGPL-3.0, 661 lines), `app/src/main/AndroidManifest.xml` with the permissions each ADR requires, `app/proguard-rules.pro`, `gradle/libs.versions.toml` | present |
| **B5** AGP 8.5 could not build compileSdk 36 | AGP **8.9.1** + Kotlin **2.2.21** (the combination eg2-transcribe ships) | `:app:assembleDebug` produces a 64 MB debug APK |
| **C1** download vs resident sizes | `Deliverable` now carries `downloadBytes` **and** `residentBytes`, with `init` invariants; `FitBudget` reads resident | `DeliverableTest` (6 tests) |

### What compiling actually found

The review predicted that "reviewed by construction" was not the same as "compiles". It was right — six defects
surfaced the moment the code was built and run, none of which reading would have caught:

| Defect | Kind |
|---|---|
| `SessionResources` referenced its own loop variable inside the declaration of that loop | does not compile |
| `Reconciler.quarantine` renamed bad bytes **onto a directory path it never created**, so the evidence landed as a file and the reason log threw `FileNotFoundException` | production bug: quarantine lost both the bytes and the explanation |
| A cancelled install left no state at all (`Absent` instead of a resumable `CANCELLED`) | behaviour gap |
| `TitleDeriver` built the rejected-alternatives list and then dropped it from the returned title | logic bug: the "auto" chip would have had nothing to show |
| `android.R.drawable.stat_sys_mic` does not exist (cascaded into `setContentTitle` unresolved) | wrong platform constant |
| A `SurfacingGate` test asserted that 0.62 fails the quiet threshold, which is 0.55 | test arithmetic |

Two further test-design faults were fixed rather than papered over: `ReconcilerTest` observed the store's
*second* reconcile (after the constructor already cleaned up), and so proved nothing — it now drives the
`Reconciler` directly for a single pass.

### Final state

```
./scripts/fetch-sherpa.sh            sherpa-onnx 2.0.0 verified 59366e37cf27…
./gradlew :core:test :pipeline:test  64 tests, 0 failures (14 core + 50 pipeline)
./gradlew detekt                     clean (no baseline needed)
./gradlew :app:assembleDebug         64 MB debug APK
./gradlew :app:assembleDebugAndroidTest   817 KB probe APK
./scripts/check-contracts.sh         contracts OK
```
