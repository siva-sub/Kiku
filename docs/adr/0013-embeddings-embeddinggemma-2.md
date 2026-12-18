# Retrieval uses EmbeddingGemma 2 (text, 270M); its audio-transcription variant is not the ASR slot

Two different questions get confused here, so this ADR settles both.

## Question 1: what embeds the knowledge base?

**Decision: `embeddinggemma-2` text, 270M class, as the default embedding deliverable.**

The family is well served on this platform, which matters more than any single benchmark:

| Artefact | Target | Size class |
|---|---|--:|
| `mlboydaisuke/…` audio variant (see below) | LiteRT | 562 + 369 MB |
| `litert-community/embeddinggemma-2-text-270m-litert-lm` | LiteRT-LM | ~270 MB |
| `litert-community/embeddinggemma-2-740m-litert-lm` | LiteRT-LM | 740 MB |
| `litert-community/embeddinggemma-2-text-vision-440m-litert-lm` | LiteRT-LM | 440 MB |
| `Arm/embeddinggemma-300m-int8-litert` | LiteRT, Arm-optimised | ~300 MB |
| `VelociQ8/embeddinggemma-2-Q8A64-GGUF`, `Jundot/embeddinggemma-2-oQ8e` | llama.cpp / ggml | quantised |

The 270M text model is chosen because retrieval quality plateaus while latency and resident memory do not:
an embedding call happens on every retrieval, inside a 90 s cooldown budget, on a phone that is also
running ASR. It is a **slot**, and its absence degrades to BM25 rather than breaking
([ADR-0009](0009-retrieval-is-local-and-bm25-backed.md)).

## Question 2: should the audio-embedding transcription route replace the ASR slot?

**Decision: no. Kept as an Experimental deliverable to watch, never the default.**

`mlboydaisuke/EmbeddingGemma-2-Transcribe-LiteRT` (Apache-2.0) is a genuinely interesting design: the
*frozen* EmbeddingGemma 2 audio encoder turns each 40 ms of audio into a 512-d vector, and a small 19.6M
CTC reader picks one of 200,000 English words per vector. The author measured it properly, on real
Android phones with LiteRT 2.2.0 `CompiledModel`:

| Phone | Route | Encoder / 30 s | Reader / 30 s | Throughput | WER | Peak memory |
|---|---|---:|---:|---:|---:|---:|
| Pixel 8a (Tensor G3) | GPU fp32 | 1,510 ms | 989 ms | 10.8× realtime | 3.812 % | **5.27 GB** |
| Galaxy S26 (SM8850) | GPU fp32 | 318 ms | 787 ms | 23.1× realtime | 3.812 % | 4.47 GB |
| Galaxy S26 | **NPU (Hexagon)**, 10 s windows | 92 ms | 131 ms | **45.8× realtime** | 4.328 % | 3.67 GB |

That is excellent engineering and real acceleration — and it is still the wrong choice here, for three
independent reasons:

1. **Peak memory.** 5.27 GB VmHWM on an 8 GB phone is outside the fit budget before anything else is
   loaded ([ADR-0005](0005-deliverables-and-fit-budget.md)). The NPU route's 3.67 GB is still more than
   the entire live ASR + diarizer stack.
2. **Domain.** The 3.812 % WER is on a 54-minute LibriVox audiobook with the printed text available — one
   clean speaker, read prose. Meeting audio is the case that this metric says nothing about.
3. **English only, and a 200,000-word closed vocabulary.** Business meetings are where out-of-vocabulary
   names and product terms concentrate.

It is also worth naming what is *right* about it: an audio encoder that is shared with a text embedder is
an elegant answer to "one family, many slots", and the NPU path shows what LiteRT's accelerator delegates
can do on a phone. If the memory profile ever drops into the budget, this becomes a serious low-power
option for long single-speaker recordings.

## Consequences

- The embedding slot and the ASR slot are separate deliverables from the same *family*, which is fine and
  intended.
- Kiku must never infer that "it embeds audio" implies "it transcribes meetings".
- The Transcribe variant is tracked in the research document with its measurements, so a future revisit
  starts from evidence rather than from memory.
