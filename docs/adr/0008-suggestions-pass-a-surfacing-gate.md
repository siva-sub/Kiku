# Live suggestions must pass a surfacing gate, and pushback is a suggestion type

This is the feature Kiku exists for: while the meeting runs, the app surfaces **talking points drawn from
the reader's own notes** — and, as a distinct type, **pushback**: the thing you would want to say if you
remembered it. OpenOats calls this "a meeting note-taker that talks back".

The failure mode is not "too few suggestions". It is "the app is noise", and a reader who learns to ignore
it has lost the feature permanently. So the gate comes first and the generator second.

## Decision

A suggestion reaches the screen only if it passes **all** of the following, in order:

1. **A trigger** on the other side's utterance: `question`, `claim`, or `topic`. (OpenOats collapses eight
   trigger kinds into these three; Kiku keeps the collapse.)
2. **Retrieval** from the knowledge base returns ≥1 chunk above a floor score
   ([ADR-0009](0009-retrieval-is-local-and-bm25-backed.md)).
3. **The gate scores four axes** and requires every one above its threshold:
   - `relevance` — does the evidence answer this utterance?
   - `helpfulness` — would a competent colleague say this out loud?
   - `timing` — is the conversation still on this topic?
   - `novelty` — is this an [[angle]] already shown? (repeated angles are rejected outright)
4. **Cooldown** since the last shown suggestion: 90 s quiet, 45 s balanced, 15 s eager.
5. **Verbosity multiplier** applied to the thresholds: 1.0 quiet, 0.85 balanced, 0.70 eager.

The gate's `reason` is recorded with every decision — shown and suppressed — in the session store. A
suppressed suggestion that was *nearly* shown is the most useful debugging signal this feature has.

### Suggestion types

| Type | Trigger source | What it shows |
|---|---|---|
| `surface` | any trigger | A talking point with its evidence chunk and source file |
| `pushback` | `claim` or disagreement marker | The counter-argument the reader's notes support, phrased as something to say |
| `recall` | `question` | The answer, if the notes contain one, with the file and header it came from |

`pushback` is not a separate pipeline. It is a `surface` suggestion whose prompt asks for the *counter*
position and whose evidence is required to disagree with the claim — a pushback with no evidence is a
hallucination with confidence.

## Considered Options

- **Generate a suggestion for every utterance.** Rejected: it is the noise failure mode, and on a phone the
  LLM cost makes it unaffordable anyway.
- **Show top-k retrieval results without a gate.** Rejected: retrieval scores measure similarity, not
  usefulness; the reader gets "here is a chunk about pricing" during a conversation about headcount.
- **Gate with the same model that generates.** Rejected: one model both proposing and judging is
  self-confirming. Kiku may use one deliverable but must run it as two distinct calls with different
  prompts and no shared context beyond the evidence.
- **Gate, then generate. (Chosen.)** Cheap rejection first, expensive generation only on survivors.

## Consequences

- The gate is a pure function over (conversation state, evidence, recent angles). It is unit-testable
  without a model, and it must be — it is the part that decides whether the feature is bearable.
- Suggestions are **evidence-first**: every suggestion displays its source file and header breadcrumb. A
  suggestion the reader cannot verify is worse than silence.
- Feedback is captured (`helpful`, `not helpful`, `dismissed`) and stored. `not helpful` raises that
  source's effective threshold for the rest of the session.
- Battery cost is bounded by the cooldown, not by the trigger rate: at most one suggestion per cooldown
  window, whatever the conversation does.
- Latency budget: the gate and the generator share one loaded deliverable, kept resident only while
  suggestions are enabled. Enabling suggestions is a **RAM decision** the reader makes, and the fit budget
  says so ([ADR-0005](0005-deliverables-and-fit-budget.md)).
