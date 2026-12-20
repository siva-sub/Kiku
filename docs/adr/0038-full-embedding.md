# Bundle EmbeddingGemma 2 Q4_K_M in private Full

## Decision

Private Full keeps [EmbeddingGemma 2](0013-embeddings-embeddinggemma-2.md) and changes only the
quantization. The Q4_K_M file saves 128,160,704 bytes compared with Q8_0 and reduced the time to
the first embedding on the test phone. It did not improve warm encoding of a longer passage.
The downloadable catalogue keeps Q8_0. Speech remains lexical only.

Use [prithivMLmods’ GGUF](https://huggingface.co/prithivMLmods/EmbeddingGemma-2-GGUF/resolve/ca17235333e975cb5044987c18316b83258b57e4/embeddinggemma-2.Q4_K_M.gguf)
of [Google’s text model](https://huggingface.co/google/embeddinggemma-2), Apache-2.0, checked 2026-12-20.
The file is 181,694,752 bytes. SHA-256:
`b4cbc2f1035be555f2a98fdf93fe707d5cca75c8b94a30841199ca6de2f465bb`.
The pinned URL identifies the source. Full loads only the matching digest in the APK, never a network fallback.
The llama.cpp runtime, prompts, mean pooling and 768-dimensional unit vectors are unchanged.

## Phone evidence

OnePlus CPH2663, Android 16, native llama.cpp, four threads. The synthetic corpus had ten short English
documents, including similarly named Atlas products. Each quantization ranked the expected document first
for all 40 dense-only queries (ten each in English, Mandarin, Malay and Tamil). This small check does not
establish equal retrieval quality in general or measure the live reranker, grounding or speech pipeline.

| Quantization | First embedding (ms) | Ten documents including load (ms) | PSS increase after ten documents (KiB) | Warm 91-word passage (ms) |
| --- | ---: | ---: | ---: | ---: |
| Q4_K_M | 1,705 / 1,703 | 2,776 / 2,814 | 334,075 / 347,790 | 572 / 551 |
| Q5 | 1,686 / 1,647 | 2,852 / 2,861 | 393,529 / 392,304 | 591 / 635 |
| Q8_0 | 3,066 | 4,264 | 412,907 | 531 |

Slashes separate repeated observations. Q5 was slightly faster on the first embedding but used more
memory than Q4. For [admission](0005-deliverables-and-fit-budget.md), reserve 400,000,000 bytes for Q4,
above the largest sampled increase of 347,790 KiB. The samples are not peak RSS or a memory guarantee.

## Upgrades

The Full default pack is `embedding-embeddinggemma-2-q4-k-m`. A saved Q8 choice absent from Full falls
back to this default. The new deliverable ID `embeddinggemma-2-text-q4-k-m-gguf` prevents the store
from accepting a previous Q8 installation and the index from treating old vectors as compatible.
Full does not delete the previous 309,855,456-byte Q8 payload, so allow space for both on upgrades.
Refresh the knowledge folder outside capture to rebuild vectors. Until compatible vectors are present,
live local search uses [lexical retrieval](0037-live-continuity-and-optional-search.md).
