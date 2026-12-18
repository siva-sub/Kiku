# kitten-asr (KittenML) — evaluated, rejected for shipping

Checked 2026-10-25. Two repos exist, both with **no model card at all** (`README.md` → HTTP 404) and **no
licence** (`cardData.license` → `null`): `KittenML/kitten-asr-tiny` (471 M) and
`KittenML/kitten-asr-small-enhanced` (782 M).

## What it actually is (not documented upstream — derived from the config)

`architectures: KittenASRForConditionalGeneration`, `model_type: kitten_asr`, and a `thinker_config` wrapper.
That shape plus `WhisperFeatureExtractor` (128 mel, 30 s / 480 000 samples, hop 160, n_fft 400, `dither 0.0`)
identifies it as **Qwen2-Audio's encoder bolted to a Qwen3 decoder**:

| Part | kitten-asr-small-enhanced | Reference |
|---|---|---|
| Audio encoder | d_model **896**, **18** layers, **14** heads, ffn **3584**, `output_dim` 1024, `conv_chunksize` 500, `n_window` 50 | **identical to Qwen2-Audio's Whisper-style encoder** |
| Text decoder | hidden **1024**, **28** layers, **16** heads, **8** KV heads, ffn **3072**, vocab **151 936**, `rope_theta` 1e6, `tie_word_embeddings` **true**, max_pos 65536 | **every field identical to `Qwen/Qwen3-0.6B`** |
| Frontend | 128-mel log-mel, 16 kHz, 30 s hard window | Whisper |

`kitten-asr-tiny` is the same recipe scaled down: encoder d_model 640 (18 layers), text hidden 512 (28
layers), **untied** embeddings.

**The consequence that matters more than the model itself:** a 151 936-token vocabulary tied to a 1024-wide
decoder means the embedding table alone is **151 936 × 1024 × 4 B = 622 MB (593.5 MiB) in fp32**, and it is
*not* quantised in any published port ("a plain lookup table, not a compute graph"). That single matrix is
**3.6× the size of Phonon-2's entire 164 MB model.** Any Qwen2-Audio-derived ASR is therefore structurally
unable to be small, no matter how the graphs are quantised. Parakeet and Phonon stay tiny precisely because
they have a ~5 k-token vocabulary and no embedded LLM.

## Resident size (MiB, summed from the actual files)

| Variant | encoder | decoder | embed table | **total** |
|---|--:|--:|--:|--:|
| small-enhanced fp32 | 717.2 | 1 685.5 | 593.5 | **2 996** (2.9 GiB) |
| small-enhanced int8 | 184.5 | 425.1 | 593.5 | **1 203** (1.2 GiB) |
| tiny fp32 | 366.5 | 1 142.6 | 296.8 | **1 806** (1.8 GiB) |
| tiny int8 | 100.1 | 303.7 | 296.8 | **701** |

Small-enhanced int8 fits an 8 GB fit budget (4.8 GB) with room to spare. Tiny int8 at **701 MiB** is
genuinely interesting on size — it is roughly Parakeet TDT v3 int8 (639 MiB) while covering **30 languages**.

## Five disqualifiers, in order of severity

1. **No licence.** Not "restrictive" — *absent*. The upstream repos have no card and no licence field, so
   default copyright applies: all rights reserved. The unofficial ONNX exporters say it plainly: *"KittenML
   has not published license terms … check with KittenML directly before relying on them for anything beyond
   evaluation."* One of those exporter repos (`kitten-asr-tiny-onnx-int8`) nonetheless marks itself
   `apache-2.0`, which cannot grant rights it does not hold — an inconsistency, not a permission.
   Under [ADR-0012](../adr/0012-licence-policy.md) this **never ships**, full stop.
2. **No benchmark on real speech.** Of seven related repos, five mention WER not at all. The only numbers
   anywhere are `kitten-asr-tiny` on **6 synthetic espeak-ng items (237 reference words)**:
   **20.7 % WER fp32 → 27.8 % int8**. For small-enhanced: *"only had its disk size measured so far and
   real-world speech wasn't benchmarked at all."* A 20.7 % baseline on synthetic audio is also far outside
   the 5–13 % band every competing model reports.
3. **No timestamps.** The Go engine returns **HTTP 400 for `srt`/`vtt`**: *"this model has no per-segment
   timestamps to put in those."* `openoats/v1` needs segment times, so Kiku could only get them by chunking
   externally — and would then have no intra-chunk timing at all.
4. **No real streaming.** Stated explicitly: *"the model has no incremental/causal inference mode, so there's
   no such thing as true frame-by-frame streaming here."* Its WebSocket endpoint re-transcribes a sliding
   window (default 20 s, max 30 s, trigger at 1.5 s of new audio) and **each `partial` can revise the
   previous one** — the UI must replace, not append. That is the LiteRT 5 s-window pattern, not cache-aware
   streaming, so it cannot serve `LIVE_ASR` ([ADR-0004](../adr/0004-two-pass-transcription.md)).
5. **No Android runtime.** The only engine is `itamaker/kitten-asr-go` (**1 star**, MIT, Go) using
   `yalue/onnxruntime_go` with ONNX Runtime **dlopen'd at runtime, ≥ 1.24**. sherpa-onnx has no kitten
   architecture, so Kiku would need its own Kotlin driver: three graphs (encoder / decoder with explicit
   per-layer KV cache / embedding lookup), manual KV-cache management, and a 594 MiB fp32 table to memory-map —
   eg2-transcribe-scale work, for an unlicensed model.

## The int8 lesson, measured

Dynamic int8 on `kitten-asr-tiny`: **100.95 s → 99.32 s** for the same 6 items — *no speedup* — while WER went
**20.7 % → 27.8 %**. The exporter's own conclusion: *"a disk/download-size tool, not a speed or
default-inference optimization."* This generalises: **never assume int8 means faster**; measure per-artefact,
per-stage, with the three-phase split that [eg2-transcribe's analysis](eg2-transcribe-analysis.md) forces.

## What would beat it on every axis — and already exists

| | kitten-asr small-enhanced int8 | **Qwen3-ASR-0.6B int8 (sherpa-onnx)** | **Fun-ASR-Nano-2512** |
|---|--:|--:|--:|
| Resident | 1 203 MiB | **837 MiB** | ~910 MiB |
| Licence | **none** | **Apache-2.0** | **Apache-2.0** |
| Benchmarks | none on real audio | GigaSpeech 8.88, Tedlium 3.85, VoxPopuli 9.96, FLEURS-en 4.39 | WenetSpeech-Meeting **6.60**, farfield **5.79**, FLEURS-en 5.96 |
| Languages | 30 | multilingual | 31 |
| Runtime Kiku has | none | **sherpa-onnx** | sherpa-onnx / GGUF |
| Timestamps | none | via segments | via segments |

Qwen3-ASR is the same architectural idea (LLM decoder over an audio encoder) with 366 MiB less resident
memory, a real licence, published benchmarks, and a runtime already in the build. There is no axis on which
kitten-asr wins.

## Verdict

**Rejected for shipping. Not even Experimental** — Experimental in [ADR-0012](../adr/0012-licence-policy.md)
means "licence terms under review", and there are no terms to review.

Watch item, recorded because the vendor is clearly moving this way: `stellon-admin/kitten-asr-tiny-int4`
(239 MiB `quantized.safetensors`, no licence, 10 downloads) is published by **Stellon Labs, Inc.** — KittenML's
own legal name per kittenml.com's schema.org metadata. If KittenML publishes a licence and a real WER table
for a ~700 MiB 30-language model, `kitten-asr-tiny` becomes a legitimate multilingual fallback candidate and
this decision should be revisited with a new ADR.

Also worth keeping: the **tied-embedding export trick** from `kitten-asr-go` — because
`lm_head.weight == embed_tokens.weight`, the exporter skips exporting `lm_head` entirely and reuses the
embedding table for the final vocab projection, storing a 622 MB matrix once instead of twice. Any future
LLM-decoder ASR deliverable in Kiku must do the same.
