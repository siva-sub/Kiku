# eg2-transcribe: the Android LiteRT reference implementation

`john-rocky/eg2-transcribe` (MIT) is the app that runs `EmbeddingGemma-2-Transcribe-LiteRT` on a phone. We
rejected its *model* ([ADR-0013](../adr/0013-embeddings-embeddinggemma-2.md)) — 5.27 GB peak VmHWM is
incompatible with a meeting app. We should take its *engineering*, because it is a working, measured,
honestly-documented LiteRT application on Android, and it is the best evidence available for four decisions
Kiku has taken on architecture.

## What the app is

Android + iOS. The Android side is 4,797 lines of Kotlin, no Hilt, no Compose-heavy framework — a
process-wide `Engine` object, named executors, and one activity. Pipeline:

```
mic / audio file -> log-mel (Kotlin, MelFrontEnd.kt) -> Encoder (LiteRT: CPU / GPU / Qualcomm NPU)
                 -> TfliteReader (LiteRT, 200k-word table in-graph) -> CTC-free greedy word pick -> transcript
```

## The NPU recipe, which [ADR-0011](../adr/0011-runtime-selection.md) claimed was hard

`Npu.kt` is the whole answer, and it is not long. What it does, in order:

1. **SoC to Hexagon version, explicitly** — `SM8550→V73, SM8650→V75, SM8750→V79, SM8850→V81`, guarded by
   `NpuCompatibilityChecker.Qualcomm.isDeviceSupported()`. No guessing from marketing names.
2. **Library presence is checked before the attempt**, and the failure is a *sentence*, not a boolean:
   *"This build of the app does not carry the Qualcomm NPU libraries for Hexagon V81 (missing 2: …)"*.
   Required set: `libLiteRtDispatch_Qualcomm.so`, `libLiteRtCompilerPlugin_Qualcomm.so`, `libQnnHtp.so`,
   `libQnnSystem.so`, `libQnnHtpPrepare.so`, `libQnnIr.so`, `libQnnSaver.so`, plus
   `libQnnHtp{V}Stub.so` and `libQnnHtp{V}Skel.so`.
3. **Packaging that actually works**: `useLegacyPackaging = true` (the libraries are loaded **by path** from
   the extracted native lib dir) and `keepDebugSymbols += "**/*.so"` (stripping changes some of them).
4. **A JIT cache keyed by the model file's bytes**: `cache/npu_jit/<model stem>/<hash of the model's bytes>/`.
   The app hands LiteRT a `ContextWrapper` whose `getCacheDir()` returns that root, so LiteRT's cache does not
   pollute the app's own cache. A file with other bytes under the same name gets a new entry, the old one is
   removed.
5. **The compile cost, measured**: **121.6 s** to compile the 10 s graph on a Galaxy S26, leaving a **620 MB**
   cache entry; **0.6 s** on later starts. The *30 s* graph could not compile at all — it needed more memory
   than the 12 GB phone had free (6.8 GB available, run stopped). **So NPU means short windows.**
6. **A run is only counted as NPU when LiteRT's log says its dispatch delegate took the graph.** Without that
   check a graph the compiler could not take silently runs on the CPU and the app reports NPU falsely.
7. **Licence reality**: Qualcomm's terms allow its runtime libraries only *inside an application*, so they are
   not in the repo. `tools/fetch_npu_libs.sh v81` pulls LiteRT 2.2.0's dispatch library and JIT compiler
   plugin plus QAIRT 2.47.0 (~2.4 GB) into `jniLibs/arm64-v8a/`.

**What Kiku should copy:** items 1–4 and 6 verbatim in shape. Item 5 is the number that decides the design:
an NPU path needs a 2-minute first-run compile and a 620 MB cache, so it can never be on the critical path of
"open the app and start recording". It is a *second* session's benefit at earliest — which is another reason
the offline diarization stage, not the live ASR, is where NPU belongs.

## Measured results (all on real phones, debug builds, LiteRT 2.2.0)

| Phone | Backend | 54 min audio | Speed | WER | Peak VmHWM |
|---|---|---:|---:|---:|---:|
| Pixel 8a (Tensor G3) | GPU fp32 | 300.8 s | 10.8× RT | 3.812 % | **5.27 GB** |
| Galaxy S26 (SM8850) | GPU fp32 | 140.8 s | 23.1× RT | 3.812 % | 4.47 GB |
| Galaxy S26 | NPU encoder + GPU reader | 71.1 s | **45.8× RT** | 4.328 % | 3.67 GB |
| Pixel 8a | CPU, 4 threads, 20 fixtures | 158.0 s | — | identical outputs | — |
| Galaxy S26 | CPU, 4 threads, 20 fixtures | 32.3 s | — | identical outputs | — |

Correctness is pinned to a PyTorch reference on **all 81,436 tokens**, not just WER. That is the standard
Kiku's ASR slot should be held to.

## Where naive timing lies — the most useful single lesson

The app splits every window's cost into **write / run / read**, and reports medians for each. On a Pixel 8a
GPU run: encoder `write 1.0`, `run 37.2`, **`read 388.3` ms**; reader `write 0.9`, `run 9.1`, `read 208.8` ms.

> *"On the GPU the run call returns after a few milliseconds and the read waits for the GPU, so the GPU's time
> shows up in the read."*

A benchmark that times `model.run(...)` would have reported the GPU as 10× faster than it is. **Kiku's
`run-speed-benchmark.sh` must use the same three-phase split**, or its numbers will be wrong in the direction
that flatters the GPU.

## Threading model worth copying

- `work` (single) — load, decode, transcribe in order; `mel` (prep) — log-mel for window k+1 while window k is
  being encoded; `decode` (single) — labels and collapse, so words emerge in order; `scan` (4) — hashing and
  file work.
- When the encoder is on the NPU, **the reader runs on its own thread on GPU fp32**, pipeline depth 2: the
  reader reads window k while the NPU encodes window k+1. Verified bit-for-bit equal to the one-thread order,
  and the encoder waited 21.5 s total for the reader — i.e. **the reader was the bottleneck, not the NPU**.
- A warm-up run of a silent window immediately after compile, to keep first-token latency out of the numbers.

## The window contract, for any non-streaming model

`Windowing.kt` states it precisely, and it is the same contract we need for the final pass
([ADR-0004](../adr/0004-two-pass-transcription.md)):

- Token `j` reads frames `4j−3 … 4j+3` (two stride-2 convolutions), and the encoder keeps **no state** across
  calls — hence the overlap.
- Left: a window's first ~96 tokens are wrong because it lacks prior context; window 0 keeps from 0, later
  windows keep from 96.
- Right: every window but the last drops 1 token; the next window keeps it.
- `step = T − overlap − dropLast` (653 of 750 for 30 s), so **`computeFactor = T/step = 1.149×`**. The overlap
  is not free and the app says so.
- The log-mel is computed on the *whole* recording and windows are slices of those frames — a window cut from
  exactly 30 s of audio would lose the last frame of its last token.

## Testing patterns we should adopt

| Pattern | Why it matters |
|---|---|
| **`ReplayTest`** — run the pipeline on encoder outputs computed on a computer (`-Peg2.replay=<dir>`) | The pipeline becomes testable in CI **without a model on the device**. This is how a phone-only project gets real coverage. |
| **Golden token records** — 20 LibriSpeech test-clean fixtures, compared token-for-token against a PyTorch run | WER hides errors; token equality does not. |
| **`FlacTest`** — validate the decoder against ffmpeg's samples | A decoder bug sounds like a model bug. |
| **A stub reader** — 1,000 placeholder words, identity embedding, disclosed on screen | The app is developable and demoable without 1.18 GB of weights. Kiku should ship the same concept for the ASR slot. |
| **Refusals with reasons** — "TOO SHORT" (<1 s), "NO SPEECH" (RMS < 0.005, −46 dBFS, a floor set above two measured silent recordings) | An empty transcript must name its cause. |

## Build facts we should carry over

- `com.google.ai.edge.litert:litert:2.2.0`. From **2.3.0** the GPU accelerator becomes a separate
  `litert-gpu` artifact, and the 2.3.0 classes carry **Kotlin 2.4 metadata** which Kotlin 2.2.21 only reads
  with `-Xskip-metadata-version-check`. Version pinning here is not incidental — it changes the compile flags.
- `abiFilters += "arm64-v8a"` only, `minSdk 26`, `compileSdk 36`, JDK 17.
- The LiteRT AAR declares `FOREGROUND_SERVICE`, `WAKE_LOCK`, `ACCESS_NETWORK_STATE` and
  `RECEIVE_BOOT_COMPLETED` for Google Play model delivery, which this app does not use — they land in the
  merged manifest. Kiku should check its merged manifest for the same surprise.
- **The app has no `INTERNET` permission at all.** That is the strongest possible statement of
  [ADR-0001](../adr/0001-everything-runs-on-the-phone.md), and Kiku cannot do it (it downloads deliverables) —
  so Kiku must instead make its single network choke point auditable.

## Interaction patterns

- **A fixed top block that never scrolls**: app name, state, progress line, per-window detail, and after a run
  the result in two lines — *"Read 54 min 17 s of audio in 140.8 s"* / *"23× real time · encoder on GPU fp32,
  reader on GPU fp32"*. The transcript scrolls beneath it.
- **Backend fallback is stated, in red, under the buttons**: "the GPU could not compile the graph, so the
  encoder ran on the CPU" / "the NPU is unavailable on this phone's chip". Never a silent downgrade.
- **Every loaded artefact shows its identity**: filename, size, and the first 12 hex digits of its SHA-256,
  plus compile time — *"Reader on GPU fp32 · reader_w30.tflite (387 MB, sha256 129d6aa2d829) · 200,000 words ·
  compiled in 4.06 s"*. This is the UI that makes [ADR-0005](../adr/0005-deliverables-and-fit-budget.md)'s
  content-addressing visible to the reader.
- **Model files are placed by the reader** (adb push or the file picker copying into app storage), and the app
  explains the directory rule that trips people up: *"a directory made by `adb shell` before the app has started
  once is not one the app can read."*

## The number that justifies our rejection

Same app, same model, two routes on the same phone:

| Route | Speed | Peak memory |
|---|--:|---:|
| NPU encoder + GPU reader | 45.8× real time | 3.67 GB |
| GPU fp32 | 23.1× real time | 4.47 GB |

**Twice as fast, at 84% of the memory** — and even the fast route needs 3.67 GB before anything else runs. A
phone that is simultaneously holding a call, a meeting app and Kiku's own capture cannot spend that. Confirmed:
the engineering is excellent, the model is not ours.
