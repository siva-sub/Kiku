# Qwen3-ASR on ARM: what the experiments actually show

Checked 2026-10-25 against the Qwen cards, the ONNX export project's own experiment log, shipping Android
apps, and every ARM/NPU port found. Conclusion up front: **Qwen3-ASR is an excellent dictation model and a
poor meeting model**, and Kiku needs a meeting model.

## The models

| | Qwen3-ASR-0.6B | Qwen3-ASR-1.7B |
|---|---|---|
| Licence | **Apache-2.0** (390 likes, 845 k downloads) | Apache-2.0 (1.3 M downloads) |
| Encoder | d_model 896, 18 layers (Qwen3-Omni's) | d_model 1024, 24 layers |
| Decoder | hidden 1024, 28 layers, vocab 151 936 | hidden 2048, 28 layers, vocab 151 936 |
| Weights | 1 789 MiB bf16 | ~4 GB |
| Coverage | **30 languages + 22 Chinese dialects**, auto language ID | same |
| Modes | offline / streaming unified, long audio, singing | same |
| Timestamps | **not from the ASR model** — needs `Qwen3-ForcedAligner-0.6B` (a second 0.6B model, 11 languages, ≤5 min) | same |

Note the structural point already established in [kitten-asr.md](kitten-asr.md): a 151 936-token tied
embedding is **296 MiB in fp16 (594 MiB fp32)** before any compute graph exists. Qwen3-ASR cannot be small.

## The measurement that decides it: AMI meetings

`andrewleech/qwen3-asr-onnx` (★41, Apache-2.0) is the export project behind most community ports, and it
publishes its WER harness — including **AMI SDM**, the single-distant-microphone meeting corpus. Same
harness, same 200 samples per set:

| Model | LibriSpeech test-other | **AMI SDM** | degradation |
|---|--:|--:|--:|
| Qwen3-ASR 0.6B FP32 | 4.42 % | **48.48 %** | **11.0×** |
| Qwen3-ASR 0.6B INT8 | 6.75 % | **52.86 %** | 7.8× |
| Qwen3-ASR 1.7B FP32 | 3.79 % | **45.05 %** | 11.9× |
| Qwen3-ASR 1.7B INT8 | 11.73 % | **70.38 %** | 6.0× |
| Parakeet-TDT 0.6B INT8 | 5.45 % | not measured here | — |

**Read this carefully.** The Parakeet AMI figure that Kiku's catalogue uses (9.42–11.31 %) comes from a
*different* harness, so per the rule at the top of [on-device-models.md](on-device-models.md) it must not be
subtracted from 48 %. What is valid here is the **within-harness degradation**: on this harness Qwen3-ASR is
between 8× and 12× worse on meeting audio than on read speech. A model that does that is not the model for a
meeting app.

Caveats, stated honestly: 200 samples, raw windows with no VAD and no speaker handling, AMI SDM is the
hardest condition (overlapping speech, distant mic), and the harness is one developer's. But no setting of
those knobs turns 48 % into 11 %, and Qwen's own card reports **no AMI number at all** — only Chinese
benchmarks and internal sets. The absence is itself a signal.

**The same-harness comparison that does favour Qwen3-ASR** — clean read speech, where it *beats* Parakeet:

| Engine | WER | RTF 11 s | RTF 35 s | resident |
|---|--:|--:|--:|--:|
| Qwen3-ASR 1.7B int4 GPTQ+RTN | 4.25 % | 0.34× | — | ~4.0 GB |
| Qwen3-ASR 0.6B FP32 | 4.42 % | 0.29× | 0.32× | ~3.8 GB |
| **Qwen3-ASR 0.6B int4 RTN al4** | **5.08 %** | **0.17×** | — | 2.0 GB |
| Qwen3-ASR 0.6B AWQ INT8 α=0.2 | 5.21 % | 0.14× | 0.17× | 1.1 GB |
| **Parakeet-TDT 0.6B INT8** | **5.45 %** | 0.16× | 0.13× | **670 MB** |
| Qwen3-ASR 0.6B naive INT8 | 6.75 % | — | — | — |
| Qwen3-ASR 1.7B AWQ INT8 α=0.2 | **9.04 %** | — | — | — |

So: on LibriSpeech test-other, Qwen3-ASR 0.6B int4 **beats Parakeet** (5.08 vs 5.45) at comparable
throughput — and costs 3× the memory. On meetings it is 4–5× worse. That is the whole trade-off in one table.

### Two quantization traps, measured

- **Naive INT8 destroys the 1.7B.** LibriSpeech 3.79 % → **11.73 %**, AMI 45 % → **70.38 %**. If 1.7B is ever
  used, it must be int4 with `accuracy_level=4`, never plain int8. This is exactly the pattern
  [kitten-asr.md](kitten-asr.md) measured independently on a different model — int8 is not a free win.
- **Qwen3-ASR embeds `language English<asr_text>` in its output**, and llama.cpp did not strip it. Issue
  [ggml-org/llama.cpp#26749](https://github.com/ggml-org/llama.cpp/issues/26749) (closed) and PR #27567
  (open) both document clients receiving `language English<asr_text>` instead of a transcript. Any Kiku
  integration must strip it — a two-line bug that would otherwise corrupt every meeting file.

## What the ARM implementations actually are

| Route | Artifact | Resident | State |
|---|---|--:|---|
| **GGUF + transcribe.cpp** | `sakasegawa`/`ggml-org` Qwen3-ASR-0.6B GGUF (LLM Q8_0 767 MiB + `mmproj` audio encoder Q8_0 204 MiB) | **~690 MB** in the shipping Android app | **Shipping on Android arm64** — volitip (★32, AGPL-3.0) *recommends* "Qwen3-ASR 0.6B (690 MB)" as its on-device model on Android 8+ arm64, via `handy-computer/transcribe.cpp` (★2 084, MIT, ggml, 16+ model families) |
| GGUF + llama.cpp | `ggml-org/Qwen3-ASR-0.6B-GGUF` — **official ggml-org conversion**, `llama-server -hf` | 971 MiB Q8_0 | llama.cpp supports it through `mmproj` audio; the `asr_text` bug above applies |
| GGUF + speech.cpp | `sakasegawa/Qwen3-ASR-0.6B-GGUF` via `nyosegawa/speech.cpp` (★207, MIT) | — | single binary, "up to 20 minutes at once", **takes a prompt of names and terms** |
| ONNX int4 | `andrewleech` export, 2.0 GB uncompressed | **2.0 GB** | best-documented, best-benchmarked; encoder stays FP32 by design |
| ONNX int8 (sherpa) | `conv_frontend` 42 + `encoder.int8` 174 + `decoder.int8` 721 | **937 MiB** | what `local-whisper` (★35) wires as its "broader multilingual pack", **with Parakeet as the default** |
| LiteRT (1.7B) | `Qwen3-ASR-1.7B.litertlm` | **2 569 MiB** (+15 s variant 2 576) | Google's `litert-community`, ships an Android sample app; measured **Galaxy S26, CPU 4 threads: 6.4 s clip → 2.49 s** (1.79 s with the 15 s-window file) |
| QNN, Hexagon V81 | `drinnird/qwen3-asr-0.6b-snapdragon-sm8850-v81` | encoder 361 MiB + decoder 1 434 + embed 594 | **explicitly "experimental, not a validated Android deployment"**; needs Qualcomm HTP libs separately; author states CPU-only decoder |
| QNN, SM8650 | `luyii/Qwen3-ASR-0.6B-QNN-FP16-SM8650` | — | same shape, 19 downloads |
| ExecuTorch + XNNPACK int8 | `Arm/qwen3-asr-0-6b-int8-xnnpack-executorch-graviton-g4` | — | **Arm Ltd's own build, but for Graviton G4 (AWS server ARM)**, not Android |
| ExecuTorch | `mlboydaisuke/Qwen3-ASR-0.6B-ExecuTorch` | — | 37 downloads |
| C engine | `antirez/qwen-asr` (★632, MIT) | mmaps bf16 safetensors | pure C, zero deps beyond BLAS, **NEON-optimised**, `--stream` with prefix rollback, Q8 decode. No BLAS ships with Android, so this is a port, not a drop-in |

The pattern is unmistakable: **the only route with a shipping Android app is GGUF (~690 MB)**, and it is
used for *dictation*. Every ONNX/LiteRT route is 1–2.6 GB. The two NPU ports are self-declared experimental.
The Arm Ltd ExecuTorch build targets a server CPU, not a phone.

Notably, `local-whisper` — an independent Android developer wiring both models through sherpa-onnx — makes
**Parakeet-TDT v3 INT8 the default pack and Qwen3-ASR 0.6B INT8 the "broader multilingual pack"**. That is
the same conclusion this document reaches, arrived at from shipping experience rather than benchmarks.

## The experiment log, and what it teaches

`andrewleech/qwen3-asr-onnx`'s `INVESTIGATION.md` is the most useful artefact in this whole survey, because
it is a sequence of *failed* optimisations with numbers attached. Kiku should adopt all three findings:

| # | Experiment | Result | Lesson for Kiku |
|---|---|---|---|
| **113** | **Fuse RMSNorm → then quantize**, instead of quantize → fuse | Fuse-then-quantize: 5.13 % WER, 0.22× RTF, **−4.2 % time, zero WER cost**. Post-quantization fusion had cost **+0.59 pp WER** | **Order matters.** Quantize against the graph you will actually run. Applies to every int4/int8 deliverable in Kiku's catalogue. |
| **114** | Exclude first layer + last layer + `lm_head` from int4 (sensitivity hypothesis from arXiv 2505.02214) | **4.96 %** WER (−0.20 pp) but **+25 % slower**, and a **new failure mode**: 3 short utterances collapsed to the single token "ology" | Mixed-precision layer exclusion buys accuracy at a speed cost *and* creates distribution mismatch → early EOS on short inputs. Not worth it. |
| **112** | SkipLayerNorm + BiasGelu fusion on the encoder | 699 → 514 nodes (−26 %); ~4 % faster **only when decoders are int4** | Optimise the stage that is actually the bottleneck; with FP32 decoders the encoder gain is unmeasurable. |
| **110** | Native FP16 encoder storage | **+8.7 % inference overhead** on 0.6B from Cast nodes | **Never store weights in a dtype the kernel can't consume.** The int4 package ships a *FP32* encoder on purpose. |
| **109** | GPTQ calibration vs plain RTN | **No WER benefit** for either size | Skip calibration pipelines; RTN + `accuracy_level=4` is enough. |
| — | GPU via WebGPU / DirectML | WebGPU +24 % vs CPU on a GTX 1650; **DirectML produced garbage output on AMD**; FP16 models slow on all GPU EPs | GPU offload is not a safe default; validate per backend or don't ship it. |

The `accuracy_level=4` finding deserves its own line: ORT's higher-precision accumulation kernel is
**both faster and more accurate** than the default on x86 — a rare free win, and worth re-measuring on
arm64 where the kernel selection differs.

## Verdict for Kiku

1. **Qwen3-ASR does not join the FINAL_ASR slot.** It is better than Parakeet on clean read speech and
   catastrophically worse on meeting audio in the only same-harness evidence available (11× degradation,
   45–53 % AMI WER). It also has **no timestamps** without a second 0.6B aligner model, and the GGUF route
   needs a runtime Kiku does not have. `Parakeet Ultra int8` (653 MiB) and `Phonon-2` (164 MiB) keep the slot.
2. **Qwen3-ASR is the multilingual / dictation deliverable, if Kiku ever ships one.** Route: GGUF via
   `transcribe.cpp`, ~690 MB, the only Android-proven path. Recorded in the catalogue as
   `MULTILINGUAL_ASR`, Experimental.
3. **`Qwen3-ForcedAligner-0.6B` is not affordable** as a resident model. If Kiku later needs word timestamps
   for `openoats/v1`, the cheaper path is VAD segment boundaries + per-segment decode, as ADR-0004 already does.
4. **Re-measure on Kiku's own fixtures before any of this is final.** The AMI number is one harness. The rule
   in [on-device-models.md](on-device-models.md) exists precisely so this document is a starting position, not
   a verdict — Kiku's benchmark rig should run the same AMI fixture through Parakeet, Phonon-2 and
   Qwen3-ASR-0.6B-GGUF on the reference phone.

## The reusable findings, independent of the model

- **A 151 k-vocab tied decoder costs 296 MiB (fp16) before any compute.** LLM-decoder ASR is structurally
  bigger than a transducer ASR. Budget accordingly.
- **int8 ≥ int4 for damage.** Both this project and kitten-asr measured int8 costing accuracy for no speed.
- **Fuse before you quantize.** A free 4 % with zero WER cost, versus +0.59 pp WER doing it in the other order.
- **Never store an encoder in FP16 for a CPU kernel** — Cast nodes cost 8.7 %.
- **Strip `language …<asr_text>`.** llama.cpp's own bug reports show what happens if you don't.
- **Shipping apps, not benchmarks, tell you the deployment truth**: the model that appears in Android apps
  is the GGUF one at 690 MB, used for dictation, by developers who also ship Parakeet as their default.
