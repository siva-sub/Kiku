# Model catalogue pins

Checked on **2026-10-25** from the Hugging Face model API. For every LFS file the registry's `oid` is
the SHA-256 of the file content; the small non-LFS `tokens.txt` files were downloaded and hashed. The
machine-readable snapshot is [`catalogue/models.json`](../../catalogue/models.json), and
`./scripts/verify-catalogue.sh` re-reads the same metadata and fails on any size or digest drift.

The snapshot lists **21 packs / 69 artifact entries**. A pack is the set of files one runtime opens; a
deliverable remains one model at one quantization (ADR-0005). A pack's `residentBytes` is the exact sum
of its installed weights unless the note says otherwise. That is a **lower bound**, not a phone RSS
measurement; only the notes model has a measured peak (Arm Ltd's vivo X300 result), and the catalogue
says so rather than disguising an estimate as a measurement.

## ASR

### `live-fastconformer-ctc-en-80ms-int8` — default live pass

| File | Bytes | SHA-256 |
|---|--:|---|
| `model.int8.onnx` | 132,048,406 | `bf402c371a293707e90413c5df85484c8bc3aaa7081289c0007aab5ee8ac8e22` |
| `tokens.txt` | 11,896 | `618dc110fc2213886b52e063ff42329bbdf37a266ca7705184090fa5f39f3131` |

Repository `csukuangfj/sherpa-onnx-nemo-streaming-fast-conformer-ctc-en-80ms-int8`, revision
`2253b9ace8a22074f5e5f0fe9102c248185c34dd`. Upstream NVIDIA NeMo FastConformer streaming CTC is
CC-BY-4.0. This is a true streaming CTC, not a chunked offline model and not an old Zipformer. It is
132 MB rather than the 663 MB Parakeet Unified export, which leaves the final pass and diarizer room in
the same session.

### `live-nemotron-3.5-asr-streaming-0.6b-int8` — Experimental, not default

Repository `csukuangfj2/sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-560ms-int8-2026-06-11`, revision
`ab43d895f5985b1bbab8b6eac8607fcdc05343f3`. Files: encoder 657,601,403
`012e9321373af99021415e0b0eb3ec827b4be3153be6f30d9b448fe65e896e68`; decoder 14,978,075
`19f9c98fc6d0a2c33a65a43b36fdb2e914c26c0aa9764be3aebc502a1e982fb0`; joiner 9,504,438
`4101c7c679a0bc30483794b27a059e34e79232aa2068d78d51231a22c8b0d7ce`; tokens 131,440
`729cc103155bafa785f9cd45746cd41cabe97eab7182fc04d594129587958f8a`.

OpenMDW-1.1. ADR-0012 keeps it Experimental until the licence review and a reference-phone run. The
actual int8 export is 682 MB, not the older 453 MB estimate; the pinned file sizes are the source of
truth.

### `final-parakeet-tdt-0.6b-v3-int8` — default final pass

Repository `csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8`, revision
`2bda32ec70b097a55adaa07d9a7173915b43cc78`. Files: encoder 652,184,281
`acfc2b4456377e15d04f0243af540b7fe7c992f8d898d751cf134c3a55fd2247`; decoder 11,845,275
`179e50c43d1a9de79c8a24149a2f9bac6eb5981823f2a2ed88d655b24248db4e`; joiner 6,355,277
`3164c13fc2821009440d20fcb5fdc78bff28b4db2f8d0f0b329101719c0948b3`; tokens 93,939
`d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d`.

NVIDIA Parakeet TDT 0.6B v3, CC-BY-4.0. It is the default final pack because it is the supported,
already-catalogued export; Ultra does not become default by being listed.

### `final-parakeet-ultra-int8` — Experimental

Repository `tpmaerk/parakeet-ultra-sherpa-onnx-int8`, revision
`b86784a3a5356cbd126f710b61cd90c5fe5898f1`. Files: encoder 652,282,347
`f4d06712d32431b1718eceba2153c314ac4425e8fe708a3534f5e56c5ad53697`; decoder 11,845,275
`94373c6405c8149d1c9d1e9862514e0e3e88dab1c7de18fac9d5df9c6ba5efdd`; joiner 6,355,277
`8a71aaccfdba3d451775507a889afd2257d2e754463fd81095a8c8f290f924c2`; tokens 93,939
`d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d`.

Parakeet Ultra by Moondream, built on NVIDIA Parakeet TDT 0.6B v3, CC-BY-4.0; the community export is
Experimental until it has run on the reference phone (ADR-0012, implementation-plan correction).

## Diarization and speaker embedding

### `diarization-wespeaker-pyannote` and `speaker-embedding-wespeaker`

The implemented, real-audio-tested runtime is **LiteRT for both graphs**, not the incompatible older
ONNX-segmentation / LiteRT-embedding combination. Total installed weights: **33,878,336 bytes**.

| File | Repository / revision | Bytes | SHA-256 | Licence |
|---|---|--:|---|---|
| `wespeaker-resnet34.tflite` | `soniqo/WeSpeaker-ResNet34-LM-LiteRT` / `553304ecf067b6bf0af7c48e899aa78fec276e1f` | 26,612,976 | `7ac73bda7f3911a32406bb14ae4797a663c2029b2ed634fb58e1873d5be95d69` | CC-BY-4.0 |
| `pyannote-segmentation.tflite` | `soniqo/Pyannote-Segmentation-LiteRT` / `8422f41c2d87cafe24be03d731b64c74eab2c126` | 7,265,360 | `0232d4098c5069d012b92cb4b5d8cf148807777aa214203e4706a282e640f259` | MIT |

Both FP32 graphs were downloaded and their digests verified. On 2026-10-25, the API 36 x86_64 emulator
ran WeSpeaker, the stateful `[1,1,16000]` + `[2,8,1,128]` pyannote graph, and their composed diarizer on
real four-speaker audio. The speech suite reported `OK (14 tests)` (12 executed, two optional ONNX /
transducer tests skipped). This proves loadability and pipeline execution, **not DER, ARM latency, NPU
speed or reference-phone peak RSS**. The final VAD-fork retest was interrupted by emulator shutdown.

The older 18 MB community pair remains a research reference only: `SherpaOfflineDiarization` also needs
an ONNX speaker embedding and cannot consume its `.tflite` embedding. The same current WeSpeaker file
is shared by `SPEAKER_EMBEDDING`, so installing both current packs does not download it twice. Old FP16
voiceprints are not compared across embedding model IDs; enrolment must explicitly use the current model.

## VAD, notes and embeddings

### `vad-silero-v5`

Repository `soniqo/Silero-VAD-v5-ONNX`, revision `23bcfdd8febd30b8da793514290f42f1a08c18e1`,
`silero-vad.onnx` 2,243,022 bytes,
`a4a068cd6cf1ea8355b84327595838ca748ec29a25bc91fc82e6c299ccdc5808`, MIT. Stored under the runtime's
expected `silero_vad.onnx` name.

### `notes-qwen3.5-0.8b-q4`

Repository `unsloth/Qwen3.5-0.8B-GGUF`, revision `6ab461498e2023f6e3c1baea90a8f0fe38ab64d0`,
`Qwen3.5-0.8B-Q4_K_M.gguf` 532,517,120 bytes,
`bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517`, Apache-2.0. The resident figure is
the measured 1,109 MB peak from Arm Ltd's vivo X300, Android 16, llama.cpp run in
[`on-device-models.md`](on-device-models.md); it is not a weights-only sum.

### `embedding-embeddinggemma-2-q8`

Repository `ggml-org/embeddinggemma-2-GGUF`, revision
`58faf90940886df2d62be555c8765d00dac362c5`, `embeddinggemma-2-Q8_0.gguf` 309,855,456 bytes,
`2188ac1deca4b77dffefd603c2776a9d76d9d74ec01841392982ebb840b09135`, Apache-2.0. ggml-org's llama.cpp
conversion is the runtime-compatible text artifact; the model's audio reader is not used
(ADR-0013).

## What is deliberately absent

- `MULTILINGUAL_ASR` ships nothing. Qwen3-ASR is a dictation model and is not in `FINAL_ASR`
  (ADR-0020).
- TinyMOSS has no Android runtime and no speculative download (ADR-0014).
- Parakeet Unified was considered as the streaming CC-BY alternative but is 663 MB and its NVIDIA
  model card is under the NVIDIA Open Model License, not CC-BY-4.0. The fast-conformer CTC is the
  smaller, correctly-labelled CC-BY choice.
- Old Zipformer exports are not in the live or final slots.

## dictation-speakoflow-mini-0-8b-q4-k-m

Checked 2026-11-01 against the Hugging Face tree API.

| | |
|---|---|
| Repository | `SpeakoFlow/speakoflow-mini` |
| Revision | `835431771f72820251fe6c6b4b07f12b000e2647` (2026-08-29) |
| File | `SpeakoFlow-Mini-0.8B-Q4_K_M.gguf` |
| Bytes | 541,903,616 |
| SHA-256 | `530e0a5d4e9314e3bae2c92aecf3ab39ca48e8cfecac41372058f9fcb742329d` (Hugging Face LFS oid) |
| Licence | Apache-2.0; credit "SpeakoFlow Mini by Abhishek Barali" |
| Runtime | llama.cpp, architecture `qwen35` — the same path as the notes pack; no new native op |
| Behaviour | Applies the correction the speaker made and otherwise returns the text unchanged; it does not punctuate, capitalise, format numbers or summarise |
| Evidence | `docs/research/model-bakeoff/speakoflow-cleanup.md` |

## speaker-embedding-futo-asr4all-sv

Checked 2026-11-01 against the Hugging Face tree API.

| | |
|---|---|
| Repository | `futo-org/asr4all-l-plus` |
| Revision | `229adef94973de1ee8d7ff8becec3278479cd4d3` (2026-10-19) |
| Graph | `onnx/sv.onnx`, 316,266 B, sha256 `bf4c1244…71ef9` |
| Weights | `onnx/asr4all.onnx.data`, 400,193,664 B, sha256 `6244044d…622841` (external data; must sit beside the graph) |
| I/O | `sv_pcm` float32 `[1, 48000]` (3 s at 16 kHz) → `sv_embedding` float32 `[1, 512]`, unit norm |
| Runtime | ONNX Runtime; Android build `com.microsoft.onnxruntime:onnxruntime-android:1.31.1` behind `-Pkiku.futo=true` |
| Licence | FUTO Ethical Use 1.0; graph/heads by FUTO (commercial use within ethical limits) |
| Evidence | JVM test runs the real graph on synthetic audio: unit-norm 512-d output, similar audio closer than different audio |

## live-asr-futo-asr4all-stream-c16r4

Checked 2026-11-01 against the Hugging Face tree API.

| | |
|---|---|
| Repository | `futo-org/asr4all-l-plus` @ `229adef9…` |
| Graph | `onnx/stream_c16r4.onnx`, 558,194 B, sha256 `4ca24b8f…88a3b` |
| Weights | `onnx/asr4all.onnx.data`, 400,193,664 B (shared with the sv head), sha256 `6244044d…622841` |
| Metadata | `onnx/metadata.json`, 91,195 B, sha256 `3b86876e…5cec` |
| I/O | `stream_c16r4_pcm [1,27520]` + `filter_cache [2545920]` + `attn_cache [822402]` → `[1,16,257]` log-probs + cache outputs |
| Tier | window 27,520 samples, hop 10,240, 16 committed frames/call, first result ~1.72 s |
| Runtime | ONNX Runtime, `-Pkiku.futo=true` |
| Host evidence | JFK sample: clean 0.0 % WER, 5 dB noise 4.5 % (streaming), and a JVM adapter test recovers the sentence through windowing/caches/flush |

## futo-asr4all-shared-weights

The 400,193,664 B `onnx/asr4all.onnx.data` external-data file is **shared by both FUTO packs** (speaker head
`sv.onnx` and streaming ASR `stream_c16r4.onnx`). It is one deliverable with one id, so installing both packs
stores it once.

| | |
|---|---|
| Repository | `futo-org/asr4all-l-plus` @ `229adef9…` |
| File | `onnx/asr4all.onnx.data`, 400,193,664 B |
| SHA-256 | `6244044d75815baa5103014176f4d6126a5fdead9908c978fad0ef659e622841` |
| Consumers | `speaker-embedding-futo-asr4all-sv`, `live-asr-futo-asr4all-stream-c16r4` |

## notes-lfm3-1.7b-int4

Checked 2026-11-01; the mixture-int4 file is the CPU-appropriate one (int8 was ~180 s per short call on the phone).

| | |
|---|---|
| Repository | `litert-community/LFM3-1.7B-LiteRT` @ `9bbda264…` |
| File | `LFM3-1.7B_mixed_int4_ekv4096.litertlm`, 1,441,629,120 B |
| SHA-256 | `327486bf01d0b1eefd727b7aadec8627a2b8db143349262857ac98403109d72b` |
| Runtime | LiteRT-LM `litertlm-android` 0.18.1 + `-Pkiku.litertlm=true` |
| Licence | LFM Open License 1.0 |
| Phone evidence | 36 s warm for ~700 words; **empty output at ~1,200 words**; adaptive chunk 3,000 chars; Qwen remains the long-transcript default |

## live-moonshine-medium

Moonshine Medium Streaming (245M, MIT) plus pyannote community-1 streaming diarization (CC-BY-4.0), from
`download.moonshine.ai` dated CDN directories. Sizes and SHA-256 were measured from the downloaded files on
2026-11-02. Android AAR `ai.moonshine:moonshine-voice:0.1.5` (MIT); phone API verified by
`MoonshinePhoneTest`.

## final-qwen3-asr-0.6b

Qwen3-ASR 0.6B (Apache-2.0) int8 `.litertlm` bundle from `litert-community/Qwen3-ASR-0.6B` at revision
`80384dfbad4a6cd0c698892395c4664fd122c081`. File `qwen3_asr_0.6b_5s_i8.litertlm`, 959,627,232 B,
sha256 `d4444d51f0c08142f57e16097673150f3ea02900a00b29a58a41f6e7578db251`. Five-second encoder window; final-pass
only. Android runtime path follows the LiteRT-LM ASR sample.

## final-polyglot-lion-0.6b

Polyglot-Lion 0.6B v1.5 (Knovel Engineering Lab, MIT; Qwen3-ASR-0.6B Apache-2.0 base), converted to a
generic-audio LiteRT-LM bundle by sivasub987 using the hf-to-litertlm Qwen3-ASR recipe. Repository
`sivasub987/polyglot-lion-0.6b-v1.5-litertlm` at commit
`50d374321f66455df6011162a601a015a2f34c00`, file `model.litertlm`, 1,144,174,464 B,
sha256 `fdb48ccc25f9780d034dd4d55a32291fcfd6d69dd816d5972bcbfc15ffbc3b67`. 5 s windows; final-pass only.

## notes-gemma4-e2b

Gemma 4 E2B (Apache-2.0) Q4_K_M GGUF from `unsloth/gemma-4-E2B-it-GGUF` at revision
`0314792d7f1f7e229411f620751375812bb9faf2`, file `gemma-4-E2B-it-Q4_K_M.gguf`, 3,106,738,272 B,
sha256 `740185b21d22ceb83a11c3aa62ad5842ef32c70f6096d756bbee85a1e4ec34b8`. Paired with the English live-notes
LoRA (`praveenvnktsh00/minutes-notes-gemma4-e2b` at `26e43164...`, `minutes-notes-lora-v3.gguf`, sha
`5f7d625017112df3c18df7bc1bd5a5ffe3b017946345c59aa6337eba8754d2c9`) and tidy LoRA
(`praveenvnktsh00/minutes-tidy-gemma4-e2b` at `99a97ae0...`, `minutes-tidy-lora.gguf`, sha
`1d96c706130435f2f29591e3b777acade419630f3b0e07d2f26b1fd1d4bb703d`). Experimental; phone benchmark pending.

## live-voxnexus-en-zh-int8

2026-12-18, opt-in. [VoxNexus English](https://huggingface.co/voxnexusai/VoxNexus-ASR-en-24M-v1) and
[Mandarin](https://huggingface.co/voxnexusai/VoxNexus-ASR-zh-28M-v1) streaming `int8/` ONNX,
[VoxLingua107 ECAPA](https://huggingface.co/doanhlt/cabin-lid-ecapa-voxlingua107-onnx) INT8 plus labels, and
[Scicom Tiny Malaysian](https://huggingface.co/Scicom-intl/Tiny-Malaysian-STT-Transducer) streaming 640 ms INT8.
Includes [full-context pyannote segmentation](https://huggingface.co/onnx-community/pyannote-segmentation-3.0) (MIT)
and [SepFormer INT8](https://huggingface.co/dellusional/sepformer-wsj02mix-int8-onnx), Apache-2.0,
on-demand two-source separation. 164,063,201 bytes combined, not runtime RSS.
Powered by VoxNexus. Gated Community 1.0; [commercial registration](https://voxnexus.ai/community-license/register)
and attribution required. LID and Scicom Apache-2.0. Only file downloads need the network.
Exact sizes, individual immutable revisions, digests and credits in `catalogue/models.json`.
See the [candidate survey](hf-specialist-survey.md) and [device measurements](../BENCHMARKS.md). For the opt-in pack, choose
Settings → Models → Live speech → Review access & download, accept both gates with one account
and enter a read token for that installation only. Routed text is retained on stop instead of
re-decoding a mixed recording through an unrelated final model.

## final-scicom-v6-int8

2026-12-18. [Scicom offline transducer](https://huggingface.co/Scicom-intl/Tiny-Malaysian-STT-Transducer/tree/2468e86fe1110cf9ce546ec97a5923b30db9183e)
INT8 root, Apache-2.0, 49,883,642 bytes, four files. Optional: install and select this Final ASR
pack with live specialists to retry non-overlapping regional spans on the ordered worker. The
live partial stays available; blank or failed second passes do not overwrite speech. The model
does not replace VoxNexus specialist results or run over a separated pair as a mixed turn.
See [the current architecture](../ARCHITECTURE.md) for the speech worker.

## final-scicom-v6-ambernet

2026-12-18. Optional **Final ASR — Scicom v6 + AmberNet**. Reuses the four regional v6 files
above and adds [AmberNet](https://huggingface.co/surogate/ambernet-langid/tree/3b7b3fbfcc51753745f1d9abd107c9530c391d5b)
FP32 (116,895,058 bytes) and its 107 labels (2,534 bytes), NVIDIA NGC Terms of Use;
166,781,234 bytes total before any shared-file reuse. This is the published graph, not a private
W8 derivative. The verifier and near-miss overlap check run only with the routed live pack. Other
live models get plain Scicom v6 final recognition. See [model credits](../MODELS.md). No default changed.

## speaker-campplus-zh-en

2026-12-18, opt-in. [3D-Speaker CAM++ Chinese-English export](https://huggingface.co/csukuangfj/speaker-embedding-models/blob/7829dca2f727a909e19d85983779c16db91a8f98/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx),
[upstream](https://modelscope.cn/models/iic/speech_campplus_sv_zh_en_16k-common_advanced) Apache-2.0.
28,281,165 bytes; 192 dimensions. This is a different embedding space from WeSpeaker.
The reported verification benchmarks are not measurements of bilingual meetings or this phone.
Select this pack before enrolment. Settings → Speaker profiles records three timed prompts.
Use the same speaker throughout; include languages they use. Six seconds of usable speech across
at least two prompts must survive clipping and outlier checks. Re-enrol after switching models.
