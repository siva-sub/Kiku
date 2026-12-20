# Keep recording independent of inference

Amend [speaker and cleanup policy](0032-recording-sources-and-reviewed-specialists.md), [Attune selection](0033-quality-modes-and-attune.md), [room recovery](0034-room-recovery-and-turn-editing.md) and [model lifetimes](0035-sequential-model-lifetimes.md).

## Problem

A durable meeting could be visible while its optional notes job still owned the capture request. A new press could be ignored and a cancelled press could enter Stopping without a recording. The speech worker could lose preroll around its mandatory cut. A stereo renderer poll could copy an empty buffer into itself. A saved specialist bundle could also silently select a multi-gigabyte chat engine.

## Decision

- Prepare, commit, grant, cancel and stop belong to one request ID. The release gesture cannot acquire a different session. Only a started session may enter Stopping. A finished capture result starts the drain even if the collector missed Recording. Publish the durable result and register optional notes in one main-thread handoff. Yield only automatic notes for the next start. Keep the model lane occupied through native teardown.
- Record-only and mid-record deferral keep the original tapes. Finish the audio first, retain committed lines and mark the meeting in its private audio directory. The marker stores a processing option, not a path or text. Replay is user-initiated, local only, rechecks the route and publishes a version before removing the marker. A failed replay remains queued. Removing a queue entry does not delete audio.
- For local dual input only, room recovery uses the phone channel as a reference. Guard the delay, preserve the reference clock and fall back to original speech when unstable. It replaces competing mic filters. Original tapes and the preferred playback version are independent. A zero-byte Media3 poll is not an audio frame. Retry a broken derived file once on the original.
- Keep both streams’ drafts, terminal tails and a bounded pending view. Skip speculative preview work, not samples, while behind. A buffered verification yields the shared decoder lock between VAD blocks. A strong stable single switch can request a guarded handoff. Preserve the original when two reliable outputs are not available. Isolated speech may contribute identity evidence; an unscreened mix may not fall through to raw owner matching. A diarization track is not a person.
- Acquire required speech and speaker components before optional language hints. Skip the speaker model for provider diarization and for routed speech without screening. The label follows the accepted words, not the model catalogue or a rejected retry. Kroko XL remains an optional English verifier behind its own license action. Closed file leases leave the registry immediately.
- Do not open another local embedding graph during live recognition. Use lexical knowledge retrieval and recent meeting evidence; saved-meeting search can still use embeddings. Local chat and notes have separate choices. Preserve explicit pre-upgrade picks. With no explicit selection, importing the pack adds Attune for notes but leaves Qwen3.5 for chat. Neither changes an external provider selection. Horizon, Spokenly and glossary cleanup remain separate reviewed operations, never an automatic chain.

## Prompts

Amend [the gate](0008-suggestions-pass-a-surfacing-gate.md) and [the query contract](0023-query-and-pushback-are-one-contract.md). The comparison is [OpenOats 1.x](https://github.com/yazinsai/OpenOats/tree/1.x), not its post-meeting 2.x workflow. Kiku still requires its own evidence checks and role-specific network consent.

Trigger on usable turns from either stream. A pending trigger may be superseded by another trigger, not by filler. Freeze the bounded visible window through the triggering utterance. Expire stale queued work. An open decision may invite a neutral follow-up without inferring the listener’s identity; factual recall and contradiction still require grounding. No periodic cloud polling. Only validated cards appear. Errors and consent prompts have content-free states. Close live Ask admission before teardown and recheck ownership under the query lock.

## Verification and limits

Use unit tests for state ownership, safe fallback, no double release, exact PCM boundaries, separation and identity, evidence and simulated DeepSeek requests. The opt-in laboratory instrumentation requires the distinct `.lab116` debug suffix and two pinned public Sherpa WAVs. It exercises real Media3 with silence and checks speech, speaker inference, queue replay and reservation release without a microphone or cloud keys. Test recordings, reports and model files do not belong in source control. Synthetic joins cannot establish real-room diarization accuracy or parity with a cloud recognizer.
