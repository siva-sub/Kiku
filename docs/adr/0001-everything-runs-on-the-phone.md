# Everything runs on the phone; there is no cloud path, not even a fallback

A meeting recording is the most sensitive artefact this app will ever hold: unfiltered speech about
pricing, hiring, incidents and customers, often recorded without the other side's active involvement. The
whole product premise is that it does not leave the device.

## Decision

Every audio byte, every embedding and every generated token is computed on the phone. Network use is
limited to downloading model deliverables, which is content-free, happens before a session, and is
pinned and checksummed.

## Considered Options

- **Local capture, cloud transcription** (the OpenOats default when OpenRouter is configured). Rejected:
  it moves the entire privacy claim onto a configuration checkbox, and the checkbox is the one thing a
  reader is most likely to get wrong.
- **Local by default with a cloud opt-in.** Rejected as a different product. A "cloud mode" doubles the
  support surface, the failure modes and the honest-audit surface (what exactly was sent, when), for a
  quality gain that the on-device models in this repo have largely closed
  ([research](../research/on-device-models.md)).
- **On-device only. (Chosen.)** One privacy statement that is true by construction, one set of failure
  modes, and no key management.

## Consequences

- The notes model is the slowest stage. Its quality is bounded by what fits in ~2 GB of RAM, which is why
  [ADR-0010](0010-notes-generation-chain.md) puts a system-provided model first.
- Retrieval cannot call a hosted reranker, so reranking is local or absent
  ([ADR-0009](0009-retrieval-is-local-and-bm25-backed.md)).
- Downloading deliverables is the only network code in the app, and it is a single choke point: a
  content-addressed `ModelManager`.

## Amendments

- **ADR-0022** (API providers are opt-in and off by default) defines the single permitted exception: an
  explicitly enabled `Network` or `LocalServer` provider for one role at a time, requiring a per-session
  consent and recorded in the session file. The device remains the default for every role, and every egress
  path goes through one audited choke point. Nothing in this ADR's reasoning changes; the boundary is now
  stated precisely instead of implied.
