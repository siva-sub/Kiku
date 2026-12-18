# Small pretrained ASR specialists for Kiku

Checked **2026-12-18** with `hf models list`, `info` and `card`. Byte counts sum the named files
from the Hub trees, not RAM. Scores are from the linked authors, not Kiku or phone measurements.

**Shortlist:** start with the public English and Mandarin Zipformers to exercise routing and test
VoxNexus as the accuracy candidate if access and licence terms permit. For Singapore English, Malay,
Tamil and switches between them, test one shared Scicom transducer. Its regional results are more
relevant than English read-speech scores. Neither Mandarin nor language ID substitutes for a Cantonese
or Hokkien recognizer.

## English and Mandarin on the same benchmark

On [Open VN public v1](https://github.com/VoxNexusAI/voxnexus-asr-bench/blob/main/docs/open-vn.md),
each component counts equally: 27 for English, 20 for Mandarin. Lower is better **within a column**.
These are not Singapore-only tests. Chunk length is not end-to-end delay.

| Model | Mode / audio chunk | EN WER % | Mandarin CER % |
|---|---|---:|---:|
| VoxNexus EN 24M / ZH 28M | streaming 0.96 s | **13.09** | **12.76** |
| X-ASR zh-en (~154M) | streaming 0.96 s | 13.96 | 14.44 |
| Xiaomi Zipformer Small (~35M) | streaming 1.28 s | 22.59 | 16.39 |
| asr4all-s EN / Zipformer Small CTC ZH | streaming 0.64 s | 22.76 | 24.38 |
| Moonshine Streaming Tiny EN / ZH | streaming 0.50 s | 29.12 | 32.85 |
| sherpa Zipformer EN 20M / ZH 14M | streaming 0.32 s | 47.11 | 28.22 |
| VoxNexus EN 24M / ZH 28M | offline, full utterance | **11.81** | **11.35** |

Sources: [EN card](https://huggingface.co/voxnexusai/VoxNexus-ASR-en-24M-v1), [ZH card](https://huggingface.co/voxnexusai/VoxNexus-ASR-zh-28M-v1) and
[technical report §5](https://arxiv.org/html/2612.14803#S5). VoxNexus leads the reported ≤35M streaming
models on both tracks. The scores are **FP32 for VoxNexus**, not blanket claims for INT8 conversions.
[Table 11](https://arxiv.org/html/2612.14803#S5.T11) compares streaming FP32 → INT8 on subsets:
EN 9.18 → 9.35 WER (7 sets), Mandarin 11.48 → 11.60 CER (16 components). Do not extrapolate those
deltas to all components or apply the other models’ scores to untested quantizations.

## sherpa-onnx options

- **Public monolingual baseline, Apache-2.0:** [EN](https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17/tree/d42f2d9f7ca24806fb667456a18a9f1b60f70d16) (43,649,301 B) and
  [ZH](https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23/tree/204ad334e2e683fd295359930cc16fc0432a23ac) (25,354,625 B). Both use
  `{encoder,decoder,joiner}-epoch-99-avg-1.int8.onnx` with `tokens.txt`. Each provides
  `test_wavs/0.wav` and `test_wavs/1.wav` for smoke tests. Good for integration, weak on Open VN.
- **VoxNexus:** both cards above specify `int8/{encoder,decoder,joiner}.onnx` and `int8/tokens.txt`
  (EN 26.02 MiB; ZH 28.25 MiB). Use 16 kHz mono, 80 features, modified beam search, four paths,
  blank penalty 0 (EN) or 0.6 (ZH). Flush with 1.5 s of zeros before finishing; `offline-int8/`
  has a different encoder. Both repos are **gated**. Community 1.0 requires commercial registration
  and attribution. Do not treat the engine licence as permission to ship the weights.
- **Bilingual controls, Apache-2.0:** [Xiaomi](https://huggingface.co/pkufool/zipformer-small-streaming/tree/bd3eaf0a8d400d869fab7b600bc4c626a6bebf56) supplies `data/{en,zh}.wav`.
  The [scored recipe](https://github.com/VoxNexusAI/voxnexus-asr-bench/blob/main/recipes/xiaomi-zipformer-small-streaming-c64.yaml)
  uses `{encoder,decoder,joiner}-chunk-64-left-256.onnx` and `data/tokens.txt` (140,005,478 B),
  not its smaller INT8 CTC graph. [X-ASR](https://huggingface.co/GilgameshWind/X-ASR-zh-en/tree/689ff18c584d29910da37b6fe904db0c1489c9d1) has the matching-duration
  `deployment/models/chunk-960ms-model/` set (614,595,317 B). Neither is as small on disk as the public pair.

For a second monolingual comparison, test the Apache-2.0 [Mandarin Zipformer2 CTC](https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-small-ctc-zh-int8-2025-04-01/tree/763e4e5169ede1a08c65ee03b20ee6adb797ad0a)
(`model.int8.onnx`, `tokens.txt`; 26,355,706 B). Its [Open VN recipe](https://github.com/VoxNexusAI/voxnexus-asr-bench/blob/main/recipes/sherpa-zipformer-small-ctc-zh-streaming.yaml)
used FP32. [English asr4all-s](https://huggingface.co/futo-org/asr4all-s) needs a different ONNX Runtime adapter,
`onnx/{stream_c16r4.onnx,asr4all.onnx.data,metadata.json}` (108,722,095 B) and review of FUTO’s use restrictions.

## Singapore and neighbouring languages

**Scicom** publishes an Apache-2.0 [41.7M transducer](https://huggingface.co/Scicom-intl/Tiny-Malaysian-STT-Transducer) and
[36.8M CTC](https://huggingface.co/Scicom-intl/Tiny-Malaysian-STT-CTC) for Malay, English, Mandarin and Tamil, trained in part on IMDA calls and conversations.
The table compares their INT8 greedy results, not Open VN. IMDA is the publisher’s private held-out split.

| Test (WER %, except where marked) | Transducer 640 ms | Transducer offline | CTC 640 ms | CTC offline |
|---|---:|---:|---:|---:|
| Singapore English conversations (IMDA) | 23.5 | 18.2 | 24.9 | 20.5 |
| FLEURS Malay | 15.0 | 11.9 | 20.5 | 16.2 |
| FLEURS Tamil | 18.8 | 16.5 | 23.4 | 20.5 |
| FLEURS Mandarin (CER %) | 20.0 | 17.7 | 21.0 | 18.8 |

Use [`streaming/640ms/`](https://huggingface.co/Scicom-intl/Tiny-Malaysian-STT-Transducer/tree/2468e86fe1110cf9ce546ec97a5923b30db9183e/streaming/640ms) with `{encoder,decoder,joiner}.int8.onnx` and `tokens.txt`
(49,306,131 B). Scicom’s live example uses 16 kHz mono, 80 features and a 0.66 s zero flush.
The root v6 set (49,883,642 B) is **offline** for VAD turns up to about 30 s.
The decoder, joiner and tokens are identical; only the encoder changes. The CTC alternative uses
`model.int8.onnx` and `tokens.txt` in the same layout. Prefer the transducer for these four languages.

- **Malay and local English:** [Malaysian Whisper Tiny](https://huggingface.co/mesolitica/malaysian-whisper-tiny) includes IMDA training data but
  supplies Transformers weights, no sherpa export and no clear licence. Keep it out of the catalogue.
- **Tamil only:** [IndicConformer](https://huggingface.co/csndhanasekar/sherpa-onnx-indicconformer-ta-int8/tree/a41ba03ed8e489eda5e108cb49099b7c9cf83e8b), MIT, offline NeMo CTC, `model.int8.onnx` and `tokens.txt`
  (137,567,017 B). The [converter](https://huggingface.co/csndhanasekar/sherpa-onnx-indicconformer-ta-int8) reports 33.5 WER / 16.7 CER (%) on
  only the first 100 distinct FLEURS `ta_in` test sentences. Not comparable to a full test split.
- **Cantonese:** [WeNet CTC](https://huggingface.co/csukuangfj/sherpa-onnx-wenetspeech-yue-u2pp-conformer-ctc-zh-en-cantonese-int8-2025-09-10/tree/c911764e8227cf372ee60adc75f7f407e5b8c905), offline, `model.int8.onnx` and `tokens.txt` (134,783,861 B),
  `test_wavs/yue-0.wav`. The [Apache-2.0 source](https://huggingface.co/ASLP-lab/WSYue-ASR) reports 5.05 / 8.89%
  [mixed error rate](https://arxiv.org/html/2509.03959v2) on WSYue-eval short / long, not on this INT8
  CTC export. Verify the export’s missing licence declaration before distribution.
- **Hokkien:** no verified tiny Singapore Hokkien sherpa pack found. [BlackBear Flash](https://huggingface.co/OpenFormosa/blackbear-flash-asr) (47.6M)
  takes Taiwanese `nan` speech, outputs Chinese and has no published Taiwanese test score. Its Apache-2.0
  [browser export](https://huggingface.co/cormort/blackbear-flash-asr-onnx/tree/01aaee88809d65aec9865f74cc243ace67b797a5) (`model_int8.onnx`, `prompts.json`, `vocab.json`, 48,776,678 B)
  needs custom preprocessing and decoding. Do not relabel this as Singapore Hokkien support.
- **Other options:** [Indonesian Zipformer2](https://huggingface.co/spacewave/sherpa-onnx-streaming-zipformer2-id/tree/4e5a13cbe3e9cd4e3775447d86178ef51759096f) (MIT, 70,908,694 B) is a streaming transducer:
  `{encoder,decoder,joiner}-iter-100000-avg-15-chunk-32-left-256.int8.onnx` and `tokens.txt`. Not Malay.
  Moonshine Streaming Tiny [Vietnamese](https://huggingface.co/moonshine-ai/moonshine-streaming-tiny-vi) and [Tagalog](https://huggingface.co/moonshine-ai/moonshine-streaming-tiny-tl) are 27M each (MIT),
  with 10.98% and 15.05% WER on respective seeded 400-utterance FLEURS samples, batch one. These repos
  provide Transformers weights, not sherpa packs; the Tagalog checkpoint is unfinished.

Before promoting a route, compare the exact exports on the same local, consented speech, including
mid-turn switches and short responses. Measure missed words at switches, per-language error, latency
and peak RAM on the target phone. Keep audio and transcripts out of logs.
