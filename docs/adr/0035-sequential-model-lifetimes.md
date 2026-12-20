# Sequence model work through native close

Amend [model admission](0005-deliverables-and-fit-budget.md), [notes](0010-notes-generation-chain.md), [final speech](0031-whole-stream-final-pass-and-cleanup-stages.md), [cleanup](0032-recording-sources-and-reviewed-specialists.md) and [Attune](0033-quality-modes-and-attune.md).

## Problem

The sum of estimated pack sizes is not a scheduler. A shared catalogue ID need not mean a shared native handle. An apparently idle device can still hold a warm recognizer, an embedder or a completed chat generator. A cancelled job can be inside native code after its progress indicator disappears. A blank model response is also not evidence of memory pressure.

## Decision

Use one cancellable FIFO lane per process environment, around whole lifetimes rather than model constructors. Do not enter under a cache lock. Queue the next independent job until the previous job returns from teardown. Drain speculative loads (including displaced producers), retired or opening queries and idle embedding state before the next admission. Keep only a matching warm recognition offer for live speech. Refuse new microphone actions when the device is already processing a model. Cold preflight discounts reclaimable caches; actual admission still charges the aggregate resident set and overhead.

1. Live/import owns the models needed together for low-latency audio and live assistance. Join buffered children and drain live assistance on cancellation. The filtered work tape, not a running filter, may pass to final speech.
2. If the route calls for a final pass, finish diarization, then recognition. Release the decoder, files and reservation before automatic text cleanup; do not budget an already-closed live stack twice. Keep speaker verification within its speech stage. A routed live result can go straight to save.
3. Return the speech slot **before** save can launch and await a separate automatic notes job. No job holds a stage while joining its successor.
4. Saved audio processing, replay, clip checks, model checks, manual cleanup, notes, library search, indexing, questions, local chat, enrolment and dictation share the lane. Release the library search embedder before opening chat. Close the local chat model even on success. Keep the history, not a warm chat model.
5. Preview generation is a job; waiting for the reader to approve changes is not. Spokenly and Lectio reuse one loaded session for valid independent turns. An unsafe, blank, invalidly encoded or token-limited response rejects that turn, never a truncated answer. A runtime failure, timeout, cancellation or missing files stops the pass without publishing a version. Independent turns reset native context. No silent retry or provider switch.

## Consequences

There can be queue time and slower first tokens, especially for consecutive Attune questions. Realtime components that depend on each other still coexist under the live fit check. The lane does not promise that one model fits a busy phone or cure system memory kills. Audio and text cleanup remain explicit choices, not new automatic edits. Generate fresh notes after accepting a manual correction.

Tests cover cancellation before admission, during verification and decode, failure during native close, eviction while an opener is suspended, and a bad turn in an otherwise valid batch. On a consenting test phone, measure per-stage memory and time with the actual build and compare a cold run with post-chat, cancelled-notes and interrupted-cleanup runs before drawing device conclusions.
