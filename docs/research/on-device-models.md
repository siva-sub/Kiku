# On-device models for Android: measured evidence

Everything the catalogue claims traces back to this file. Numbers are as published by each model's card or
by a named independent measurement; the device or harness is stated, and where a number comes from a
desktop it says so.

> **Do not compare across rows from different sources.** Two organisations score the *same* reference model
> differently on the *same* seven English sets: Fermion Research reports `parakeet-tdt-0.6b-v3` at **4.96**
> average WER, Moondream reports it at **6.26**. Different AMI and text-normalisation configurations. Each
> block below is internally comparable; across blocks only orders of magnitude are safe.

## Automatic speech recognition

### Streaming (live transcript)

| Model | Size on device | Meeting WER | Notes | Licence |
|---|--:|--:|---|---|
| **Nemotron 3.5 ASR Streaming 0.6B** int8 (sherpa-onnx) | **453 MB** (enc 627 f32 / 453 int8 + dec + joiner) | AMI **13.43** | native cache-aware streaming, 40 locales, chunks 80/160/320/560/1120 ms, language per stream | OpenMDW-1.1 |
| Nemotron Speech Streaming EN 0.6B int8 | 442 MB | — | English-only sibling, 4 chunk sizes | OpenMDW-1.1 |
| `nemo-streaming-fast-conformer-ctc-en` **80 ms** int8 | **94 MB** | — | the small end of true streaming | CC-BY-4.0 |
| Parakeet Unified EN 0.6B int8 | 478 MB | AMI **10.14** @ 1.12 s | **one checkpoint, streaming *and* offline** (240/560/1120 ms) | CC-BY-4.0 |

Measured throughput: sherpa-onnx reports **RTF 0.16 at 560 ms chunks, 1 thread, desktop CPU**. That is not a
phone number — bench it.

### Offline (final pass)

One consistent harness (Open ASR Leaderboard, 7 English sets, as tabulated by Fermion Research and Moondream):

| Model | Download | LS-clean | LS-other | **AMI** | Earnings-22 | GigaSpeech | SPGI | VoxPopuli | Avg |
|---|--:|--:|--:|--:|--:|--:|--:|--:|--:|
| Underdog Bark 3.0 | 163 MB | 1.89 | 4.08 | **7.82** | 7.05 | 7.95 | 3.72 | 2.05 | 4.94 |
| Phonon-2.5 English | 157.6 MB | 1.64 | 3.56 | 8.76 | 6.22 | 7.99 | 3.31 | 2.28 | **4.82** |
| Phonon-2.5 (25 langs) | 156.2 MB | 1.60 | 3.41 | 9.12 | 6.72 | 8.04 | 3.31 | 3.23 | 5.06 |
| Phonon-2 | 158 MB | 1.72 | 3.92 | 9.37 | 6.96 | 8.35 | 3.70 | 2.46 | 5.21 |
| Parakeet TDT v3 (reference) | 2,508 MB | 1.52 | 3.13 | 9.42 | 5.85 | 7.99 | 3.63 | 3.19 | 4.96 |
| Whisper large-v3-turbo | 1,618 MB | 2.13 | 3.71 | 13.88 | 8.09 | 8.47 | 2.79 | 7.02 | 6.58 |
| Voxtral Mini 4B Realtime | ~8,000 MB | 1.62 | 4.94 | 13.34 | 9.31 | 8.80 | 2.23 | 2.60 | 6.12 |

Moondream's harness (`parakeet-tdt-0.6b-v3` = 6.26 baseline) shows what the two post-trains buy:

| Model | Open ASR LB | FLEURS 25-lang | Business speech | **Noise (MUSAN)** | **Long-form TED** |
|---|--:|--:|--:|--:|--:|
| parakeet-tdt-0.6b-v3 | 6.26 | 11.62 | 6.15 | 6.72 | 2.71 |
| **Parakeet Ultra** | **5.80** | **9.55** | **5.79** | **5.82** | **1.94** |
| Parakeet Redux (ternary, 169 MB) | 6.55 | 10.56 | 6.96 | 9.04 | 2.51 |

Parakeet Ultra's noise and long-form gains are the ones that matter for a meeting room, which is why it is
the accuracy tier despite its size.

### What can actually run on Android today

| Deliverable | Android path | Size | Evidence |
|---|---|--:|---|
| **Parakeet Ultra int8** | sherpa-onnx `nemo_transducer` (community ONNX export, `MatMulNBits` weight-only int8) | **653 MB** | Ultra's accuracy; export is 4 days old with no adoption — validate first |
| **Parakeet TDT v3 int8** | sherpa-onnx 464 MB; or LiteRT DRQ 587 MB with **per-SoC NPU artefacts** (Tensor G5/G6, SM8450–SM8850, MT6877–MT6993) | 464–587 MB | AMI 9.42; the only NPU path |
| **Phonon-2** | **official NDK arm64-v8a library** (0.2.11): `i8mm`/`dotprod` runtime dispatch, NEON baseline variants, 16 KB-aligned, bionic-clean | **164 MB** | AMI 9.37; BYO log-mel front end |
| **Phonon-2.5 / Bark 3.0** | none — MLX/CoreML only | 156–163 MB | best WER, not yet portable |
| Nemotron 3.5 streaming | sherpa-onnx int8 | 453 MB | live only |

LiteRT measured on device: Parakeet TDT v3 DRQ on **Exynos 2100, 4 threads, background priority ≈ RTF 0.33**.
LiteRT's own ASR README: *"None of the models supported currently are streaming models"* — chunked with
overlap, merged by edit distance.

### Multilingual, if needed

| Model | Size | Meeting quality | Licence |
|---|--:|---|---|
| Fun-ASR-Nano 0.8B (GGUF: encoder 447 MB + Qwen3-0.6B q4 462 MB ≈ **910 MB**) | 31 languages | WenetSpeech-Meeting **6.60**, **farfield 5.79** | Apache-2.0 |
| Qwen3-ASR 0.6B int8 (sherpa) | 937 MB | GigaSpeech 8.88, Tedlium 3.85, VoxPopuli 9.96 | Apache-2.0 |
| Omnilingual CTC 300M int8 (sherpa) | 278 MB | 1,600 languages, no meeting claim | Apache-2.0 (the LiteRT port is **CC-BY-NC — do not ship**) |
| Phonon-2.5 (25 langs) | 156 MB | AMI 9.12 — **no Android build** | CC-BY-4.0 |

Fun-ASR-Nano's **farfield 5.79 against Whisper-large-v3's 22.21** is the strongest published evidence for
table/room microphones.

## Speaker diarization

| Deliverable | Size | Mode | Measured | Licence |
|---|--:|---|---|---|
| **LiteRT WeSpeaker ResNet34 (fp16) + pyannote-seg 3.0** | **18 MB** (12.7 + 5.65) | offline clustering | Pixel 8a: 108/108 nodes GPU-resident, ~1.2 ms/window, cosine **0.99997** vs PyTorch; Galaxy S26 **1.99 ms p50 on QNN/HTP** | MIT + CC-BY-4.0 |
| Nemotron 3 Diarization | 70 MB (ONNX q4f16) / 102 MB (q8 GGUF) | streaming, ≤8 speakers | 0.32 s input-buffer latency; recommended 1.04 s | OpenMDW-1.1 |
| Streaming Sortformer 4spk v2.1 | 469 MB | streaming, 4 speakers | older, heavier | CC-BY-4.0 |
| pyannote-seg 3.0 + CAM++ (sherpa-onnx) | 6 + 26 MB | offline clustering | the Apache-only embedding option | MIT + Apache-2.0 |

Der numbers are not published for every device, so diarization is the stage most in need of the on-device
benchmark.

## Retrieval and notes

| Slot | Deliverable | Size | Evidence |
|---|---|--:|---|
| Embeddings | embeddinggemma-2 text 270M (LiteRT-LM) | ~270 MB | Arm ships `embeddinggemma-300m-int8-litert`; GGUF Q8 quants exist |
| Notes | **Qwen3.5 0.8B Q4_K_M, Arm-optimised, llama.cpp** | **505 MB** | **44.79 tok/s, 442 ms TTFT, 1,109 MB peak** on a **vivo X300, Android 16** (Arm Ltd's own measurement, SME2) |
| Notes | Qwen3.5 2B Q4_K_M | 1.28 GB | fallback where RAM allows |
| Notes | ML Kit GenAI / AICore | 0 | device-provided; summarisation API targets conversations |

SME2 is Armv9.2 C1 cores — flagship only. Treat 45 tok/s as a ceiling; 10–15 tok/s is the mid-range
expectation. KleidiAI in ggml is what makes the SME2 path reachable at all.

## Single-pass (diarization + ASR in one model)

| Model | Size | AliMeeting cpCER | Android | Licence |
|---|--:|--:|---|---|
| **Qwen3-ASR-0.6B / 1.7B** (Apache-2.0) | 690 MB GGUF (Android-proven) · 937 MiB ONNX int8 · 2.6 GB LiteRT 1.7B | **LibriSpeech 4.42 % → AMI SDM 48.48 %** (11× degradation, one harness); beats Parakeet on clean read speech (5.08 vs 5.45) | dictation model, not a meeting model. Catalogued `MULTILINGUAL_ASR`, Experimental — [ADR-0020](../adr/0020-qwen3-asr-is-a-dictation-model-not-a-meeting-model.md), [qwen3-asr.md](qwen3-asr.md) |
| **kitten-asr-small-enhanced** / **tiny** (KittenML) | 1 203 MiB int8 / 701 MiB int8 | **no benchmark on real audio** (tiny: 20.7 % WER fp32, 27.8 % int8, on 6 synthetic items) | **no licence and no model card** — default copyright, never ships; no timestamps, no streaming, Go-only engine. See [kitten-asr.md](kitten-asr.md) |
| **TinyMOSS-Diarize** (0.9B @ 2.911 bits) | **316 MiB** | **21.86** | **no runtime** — PyTorch extension only; spike gated ([ADR-0014](../adr/0014-tinymoss-single-pass-is-a-gated-experiment.md)) | Apache-2.0 |
| MOSS-Transcribe-Diarize 0.9B (BF16) | 1,733 MB | 22.17 | no | Apache-2.0 |
| Gemini 3 Pro (reference) | — | 32.84 | — | — |

Author's stated limits: *meeting-room diarization is the weakest regime, AliMeeting timestamp error averages
6.22 s*; LibriSpeech clean 3.48 % WER against 0.92 % BF16.

## Rejected, with reasons

| Candidate | Reason |
|---|---|
| `mlboydaisuke/EmbeddingGemma-2-Transcribe-LiteRT` | 5.27 GB peak VmHWM on a Pixel 8a; English-only closed 200k vocabulary; 3.81 % WER measured on read-aloud audiobooks ([ADR-0013](../adr/0013-embeddings-embeddinggemma-2.md)) |
| `soniqo/Omnilingual-ASR-CTC-300M-LiteRT` | CC-BY-NC — incompatible with the app licence |
| `OpenASR/firered2-llm` | 4.86 GB at q4 |
| `handy-computer/*-gguf` speech files | one app's private container format, not a portable runtime |
| Qwen3-ASR 1.7B | ~2.4 GB; phone-hostile |
| `cstr/phonon2-GGUF` | throws away the ARM-specific kernels that are Phonon-2's entire point |

## Runtime notes that shaped the design

- **XNNPACK (LiteRT)** is the most ARM-tuned CPU path on Android: hand-written ARM64/ARMv7-NEON kernels with
  **KleidiAI**, reaching **Arm SME2 at runtime**. LiteRT also has first-party NPU delegates with
  **pre-compiled per-SoC artefacts** already published.
- **ggml (llama.cpp)** has KleidiAI too, plus per-CPU-variant `dlopen` and weight repacking — the configuration
  Yomu ships for arm64 Android.
- **ONNX Runtime (sherpa-onnx)** gets neither KleidiAI nor pre-compiled NPU artefacts out of the box, but it
  is the only one of the three with **genuinely streaming speech models**, and it has QNN/RKNN/Ascend builds
  if you are willing to compile against the vendor SDKs.
