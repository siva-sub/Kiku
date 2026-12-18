# Notes try the system model first, then a local LLM, in that order

The notes stage is the most expensive thing the app does: a 30-minute transcript is ~4k tokens in, ~1k out,
and a phone's sustainable decode rate is single-digit to low-double-digit tokens per second.

## Decision

Three rungs, tried in order at the moment the reader asks for notes:

1. **System-provided model**, where the device exposes one. On Android that is ML Kit's GenAI APIs via
   AICore (Gemini Nano) on Tensor/Snapdragon/Dimensity devices, including a summarisation API intended for
   *conversations*. Zero download, zero RAM budget, vendor-optimised.
2. **Local LLM deliverable** (default: Qwen3.5 0.8B Q4_K_M at ~505 MB) through llama.cpp with
   grammar-constrained output.
3. **No model.** Stage 1+2 output only — a clean transcript and a fallback title. A valid, complete
   meeting file.

The rung actually used is recorded in the file's frontmatter (`x_kiku_notes_engine`), never inferred.

## Grammar-constrained output

The action-items section is generated under a grammar, not free-form prose:

- Every line is a task, an owner and an optional due date.
- `owner` is restricted to the participants array.
- `due` is a date or absent.
- The model cannot emit a malformed action item, because malformed action items are the one output a reader
  will act on without checking.

## Considered Options

- **Always ship an LLM.** Rejected: it is 505 MB–1 GB of download and a 1 GB resident peak for a task the
  OS may already do better.
- **Always use the system model.** Rejected: AICore is absent on most devices and its availability is a
  device property, not a Kiku property.
- **Chain, with the transcript-only path as a real outcome. (Chosen.)**

## Consequences

- The reader's first "generate notes" may download a model. That is announced before it starts.
- Output quality varies by rung, and the file says which rung produced it.
- The prompt is a **note template** ([ADR-0016](0016-note-templates-and-auto-title.md)), so the sections and
  their rules are data, not code.
