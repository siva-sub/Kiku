# Retrieval is local embeddings with a lexical fallback, and never a hosted reranker

OpenOats offers Voyage AI, Ollama, or any OpenAI-compatible `/v1/embeddings` endpoint. None of those
survive [ADR-0001](0001-everything-runs-on-the-phone.md).

## Decision

Two retrieval stages, both local:

1. **Recall — hybrid.** Dense cosine over [[chunk]] embeddings, fused with BM25 over the same chunks. The
   lexical half is not a fallback only: it is what makes names, product codes and numbers retrievable,
   which dense vectors handle badly.
2. **Precision — optional local rerank.** A cross-encoder small enough to justify its slot, or none. If no
   rerank deliverable fits the budget, top-k from stage 1 is used unchanged and the gate sees lower scores.

**BM25 alone is a supported configuration.** On a low-RAM device, with no embedding deliverable at all,
retrieval degrades to lexical search and the feature still works. That is a deliberate floor: suggestions
must not require 270 MB of weights to exist.

## Chunking

Adopted from OpenOats' behaviour because it produces the breadcrumb the UI needs:

- Split on markdown headings, 80–500 words per chunk.
- Prepend the header breadcrumb (`Pricing > Unit Economics`) to the embedded text, but display the chunk
  text without it.
- Cache by file content hash; re-embed only changed files.

## Considered Options

- **Dense only.** Rejected: it cannot retrieve `SKU-4417` or a person's name reliably, which is exactly what
  a business meeting asks about.
- **BM25 only.** Rejected: it misses paraphrase ("how do we price it" vs "the pricing model").
- **Hybrid + optional rerank. (Chosen.)**

## Consequences

- Indexing is a background job with visible progress, and it is incremental.
- The embedding deliverable is a *slot* like any other, and its absence is a supported mode, not an error.
- Reranking is where quality would most improve with more RAM, so it is the first thing a high-end device
  gets and the last thing a low-end device keeps.
- Reciprocal rank fusion (k=60) combines the two recall lists; the fused score, not the raw scores, is what
  the gate thresholds against.
