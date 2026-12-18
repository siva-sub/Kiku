# A single-pass transcription-plus-diarization model is an experiment behind a go/no-go, not the architecture

`yongyizang/TinyMOSS-Diarize` is the most on-point artefact found for this product: `MOSS-Transcribe-Diarize`
0.9B quantised to **2.911 bits/value average** (1,733 MB → **316 MiB**), producing transcription,
timestamps **and** speaker labels in one pass over nine languages, under Apache-2.0.

Its measured quality on real meeting audio is the reason it is worth a spike:

| Model | AliMeeting cpCER |
|---|--:|
| **MOSS-Transcribe-Diarize 0.9B (BF16)** | **22.17** |
| TinyMOSS-Diarize (2.911 bits) | 21.86 |
| VIBEVOICE ASR | 29.33 |
| Gemini 3 Pro | 32.84 |
| ElevenLabs | 36.69 |
| Doubao | 37.57 |

A 0.9B open model beating every commercial API listed on speaker-attributed meeting transcription, at
316 MiB, would collapse this app's whole model stack into one file plus the notes model.

## Decision

**Spike it. Do not build on it yet.** The gate is an ExecuTorch custom-op wrapper for the MQF packed-GEMV
kernels that runs one real recording end to end on the reference phone. Only if that lands does TinyMOSS
become a candidate to *replace* the two-pass ASR + diarization path.

## Why it is not already the answer

1. **No Android runtime exists.** The kernels are portable by design — C++17, no third-party deps, NEON with
   runtime `getauxval` dispatch, `-march=armv8.2-a+dotprod+fp16` downgrading to `armv8-a`. But the
   end-to-end path is a **PyTorch extension** (`torchext/`), and the README says that is what produced every
   end-to-end number. There is no JNI, no `.so`, no ExecuTorch path.
2. **The author names the weakest regime as the one we care about:** *"Meeting-room diarization is the
   weakest regime; AliMeeting timestamp error averages 6.22 s."*
3. **Quantization costs clean single-speaker accuracy** — LibriSpeech clean 3.48 % WER against 0.92 % BF16 —
   and loses to Whisper-turbo on every FLEURS language.

## Considered Options

- **Adopt it now.** Rejected: unbuildable on Android without the port, and its weakest reported regime is
  meeting rooms.
- **Ignore it.** Rejected: it is the only `arm`-tagged diarizing model on Hugging Face, and its AliMeeting
  result is the strongest evidence in this repo's research that single-pass is the future.
- **Gate it behind a spike. (Chosen.)**

## Consequences

- `pipeline/` keeps its two-pass structure and its separate diarization stage; nothing is designed around a
  model that cannot run yet.
- The spike has a clear success criterion (one real recording, end to end, on the reference phone) and a
  clear owner (one issue).
- If the spike succeeds, the ASR and diarization slots merge into one and
  [ADR-0004](0004-two-pass-transcription.md) and [ADR-0006](0006-diarize-the-remote-stream-only.md) are
  revised, not quietly abandoned.
