# Live knowledge retrieval and narrowly scoped Voyage approval

This amends [ADR-0009](0009-retrieval-is-local-and-bm25-backed.md) and
[ADR-0022](0022-api-providers-are-opt-in-and-off-by-default.md). The normal embedding setting is still
on-device or the user’s explicitly selected LAN service. A new, independent, optional path permits two
fixed HTTPS endpoints, not a configurable hosted embedding base URL. No change to microphone, speech,
assistant, search or storage permissions.

## Local path

- Read only linked Android document trees. Accept Markdown and plain text recursively; ignore other
  extensions. A heading remains a citation boundary even for sections shorter than the 80-word target.
  Never join two unrelated headings to hit a quota. Sections over 500 words use overlapping windows.
  The version in the cache key changes with the heading rules. A Refresh action rescans the folder.
- The noncausal encoder must receive at most one native microbatch. Reject larger token counts before
  decoding, split a long passage near word boundaries, pool by character length and renormalize. Keep
  one document identity and one citation. The split has a bounded work limit; BM25 remains available.
- Follow-up questions can use the recent topic and preceding turn locally. Rank up to 12 hits using
  lexical overlap, heading, topic, normalized BM25 and cosine; keep the original RRF citation scores.
  An independent LLM evaluates proactive usefulness before generation. A challenge requires the same
  contradiction in gate and answer. Alias unsafe citation IDs for the model and restore them before display.

## Opt-in path

- Files → Index with Voyage sends only new or changed document bodies and headings, not path metadata,
  to [voyage-4-lite](https://docs.voyageai.com/reference/embeddings-api). Four documents or chunks at a
  time, 8,192 characters per chunk, 128 KiB maximum encoded request. The key is in memory for one pass.
  A separate private cache and model ID isolate 512-dimensional hosted vectors. The folder fingerprint
  and per-file hashes must match. A recording cannot upload an edited or missing document for indexing.
- A fresh approval is needed for spoken questions, claims, decisions, other triggers and Ask. Visible
  text only; no derived topic or previous-turn hints are sent as search terms. At most 12 eligible
  lookups per meeting. No automatic use by library search, post-meeting Ask or an on-device retry.
- [rerank-2.5-lite](https://docs.voyageai.com/reference/reranker-api) additionally requires an explicit
  checkbox. It receives the request and up to 12 filtered excerpts of at most 2,500 characters. A valid
  response may only reorder the existing IDs. It cannot fabricate a quotation or change the gate score.
  Rerank-only approval can reorder local results without granting a document upload.
- The gateway validates shape and dimensions, enforces 4-second request deadlines and revokes in-flight
  calls. No keys are stored on disk. Index traffic uses the nonmeeting audit log; meeting traffic uses
  the normal session journal. Failures fall back to local or lexical results with a visible status.
  Authorizing Voyage does not authorize the web, the assistant provider or any other meeting.

## Stop and discard

Stop & save follows normal finalization. Discard confirms the current session identifier and freezes that
choice before writing. The service must close the tracks before the journaled move to recoverable Trash.
No new transcription queue entry or automatic notes. Old notification or confirmation actions cannot stop
a later recording. Restore and permanent deletion remain separate explicit Sessions actions.
