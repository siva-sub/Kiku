# Query, pushback and recall are one contract with three intents

## Context

ADR-0008 fixes *when* a suggestion may appear. It does not fix *what a suggestion is*, how an on-demand
question flows, or how an answer cites what it is based on. OpenOats' `SuggestionPanel` mixes "the model
noticed something", "you asked something" and "this was said earlier" into one card type, which is why its
cards are hard to trust.

## Decision

One request type, one result type, three intents.

```kotlin
enum class QueryIntent { ASK, PUSHBACK, RECALL }

data class QueryRequest(
    val intent: QueryIntent,
    val question: String?,          // ASK only
    val claim: String?,             // PUSHBACK only — the sentence being challenged
    val transcriptWindow: List<Long>,// utterance ids in scope
    val verbosity: Verbosity,
)

data class QueryResult(
    val text: String,
    val evidence: List<Evidence>,   // never empty for SURFACE/PUSHBACK/RECALL
    val providerId: ProviderId,
    val latencyMs: Long,
    val gate: SuggestionDecision,   // ADR-0008's decision, with its reason
)
```

### Intent rules

- **ASK** is user-invoked: it bypasses the surfacing gate entirely (the reader asked) but still obeys
  "evidence or say you don't know". An answer with no evidence must say so in its own words and offer the
  closest passages it found, rather than assert.
- **PUSHBACK** is model-initiated and must carry **at least one evidence item that disagrees with the claim**.
  With no contradicting evidence it is downgraded to `SURFACE` or suppressed with the reason recorded — never
  emitted as pushback. This is the mechanism that stops "pushback" from becoming a confident random opinion.
- **RECALL** resurfaces something already said or already in the knowledge base, with the speaker, the time,
  and a deep link into the transcript at that point.

### Grounding

Retrieval is ADR-0009's hybrid BM25 + dense over 80–500-word heading chunks. The prompt contract is fixed:

1. answer **only** from the supplied chunks and transcript window;
2. every claim in the answer cites chunk ids;
3. if the chunks do not contain the answer, return `insufficient_evidence` — which the UI renders as
   "I don't have that" plus the passages it did find. A wrong answer costs more than a missing one.

The same contract applies to every provider, on-device or network, which is what makes ADR-0022's providers
interchangeable without changing the trust story.

### Budgets (measured, not aspirational)

**Local runtime amendment (0.1.1).** A six-second decode budget timed out on both cold and warm manual
questions on the tested mid-range phone. Explicit on-device Ask and library chat now allow 45 seconds,
including native initialization. Automatic suggestions allow 18 seconds total, including an independent
9-second scoring call. Superseded and late results are discarded. These are safety limits, not target
latencies. Only the local path uses compact grammar-constrained answers. Cloud request limits and the
requirement to validate evidence do not change.

The original planning estimates were:

| Path | Answer cap | Deadline | On overrun |
|---|--:|--:|---|
| On-device 0.8B (~45 tok/s measured, flagship only) | 120 tokens | 6 s | return partial + "still thinking" affordance, never a truncated sentence |
| On-device on a mid-range phone (~10-15 tok/s expected) | 80 tokens | 10 s | as above |
| Network | 200 tokens | 8 s | fall back to on-device **and say so** (ADR-0022 rule 7) |

Latency is a product constraint, not an engineering detail: a pushback that arrives 20 seconds after the
moment has passed is noise. If the deadline misses, the card is discarded and the miss is counted, so the
verbosity can be tuned from data.

## Consequences

- `pipeline/suggest/SurfacingGate.kt` gains a `bypassGate` flag used only by `ASK`.
- Every card shows a `Why` affordance listing its evidence, provider and latency — the reader can always see
  which model spoke, on this device or not.
- "Not helpful" feedback raises that source's threshold for the session (ADR-0008) and records the provider.
- Recalled utterances deep-link into the transcript, so RECALL is a navigation feature as much as a
  retrieval one.
