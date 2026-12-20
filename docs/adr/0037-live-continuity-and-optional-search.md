# Keep live speech moving and limit meeting search

Amends [live inference](0036-durable-audio-and-live-inference.md) and [network boundaries](0022-api-providers-are-opt-in-and-off-by-default.md).

## Capture and live text

A slow optional voice check could stop new drafts when a fourth turn arrived. An armed Android recorder did not mean captions were current. Keep 20 ms reads with a larger hardware reserve and preserve buffered PCM across scheduler delays. A second detector state listens for quiet onsets on local routed recognition. Only the detector sees its amplified copy. Do not request the communication preset, close-talk filter or denoiser as a fallback. Show the recorder’s actual input rather than the user’s saved preference. Explicit choices must not silently change devices.

In live capture only, retire a saturated batch in chronological order using its first-pass text. Never submit unscreened audio for identification. Ignore late progress and join native work before model release. Imports, terminal reads and replays still drain fully. A sealed draft remains visible until all its siblings have arrived.

Separating sources and screening a solo voice are distinct operations. When a compatible voiceprint exists, disabling separation still permits the detector to screen solo turns. Neither handoffs nor simultaneous voices can earn a name on that path. Keep the existing evidence thresholds. A provisional room number is not proof of a new person.

## Recovery

While committed, checkpoint changed tapes about once per second on one worker without holding the write lock during sync. This is not a power-loss guarantee. On idle startup, reconcile interrupted recordings through the session store. Seal a playable WAV before marking completion. Retain original PCM, committed turns and pending cleanup choices. Never promote an orphan pre-roll or start transcription on recovery. Deferred recognition reads retained channels separately and remains an explicit local action.

## Knowledge and search

With resources reserved for live speech, admit local query embeddings only against previously indexed vectors. Do not compute missing document vectors during capture or overwrite the durable cache with a lexical-only snapshot. Fall back to lexical search when memory or compatible vectors are unavailable. Rerank a bounded set of candidates against the recent visible turn and topic, then require the existing evidence and model gates. Never use derived terms for LAN embeddings or web searches.

The assistant remains offline by default. A separate per-meeting confirmation may send a short explicit lookup or supported current-information question to one fixed HTTPS service. Local suggestions can pair with Context.dev; a configured DeepSeek suggestions profile can pair with DeepSeek Search. Search permission is not text-model permission and does not authorize audio, transcript history, folder contents or arbitrary URL fetches. Spoken lookup words can themselves be sensitive. Basic filters are not anonymization. Limit searches, cap excerpts, treat them as untrusted evidence, audit egress and revoke on stop, deferral, AI disable or explicit withdrawal. No durable grant.

## Verification

Exercise backpressure, late callbacks, clock jitter, two speakers, competing identities, interrupted recordings, unrelated-session isolation, heading retrieval, query privacy and grant revocation. Use public speech in an isolated package. A physical microphone test requires separate consent. Do not publish device logs, enrollment material, recordings or credentials.
