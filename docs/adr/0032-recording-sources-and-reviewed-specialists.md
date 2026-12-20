# Processing is distinct from recording, and model edits are proposals

## Decision

Amend ADR-0003: do not request Android communication preprocessing unless the user asks. Prefer unprocessed input where supported, then voice recognition. Route explicit microphones strictly. A Bluetooth microphone needs a connected communication endpoint and a matching input. Only Automatic may roam. Preserve full original microphone and remote samples on their existing tapes.

The optional local denoiser tails the original microphone tape on a bounded worker. Audio is processed in order; latency is compensated before mixing and the remote channel is never sent to the model. Cleaned playback is a separate, verified PCM WAV in the private meeting directory. Never infer the recording policy from a later global switch. On storage failure retain the original. Local replay defaults to the selected capture policy, not to a mutable global option.

Amend ADR-0018 and ADR-0031: the additional specialist passes are explicit post-meeting review, never an automated rewrite. The existing raw ASR field is immutable through this operation. The accepted display changes create a journal branch (ADR-0028). A stale preview fails rather than overwriting edits. Use a distinct, isolated Gemma runtime for on-device notes only, without changing reader notes, explicit provider choices or the chat model (ADR-0027).

Extend ADR-0024 for the private ZIP: import the fixed, hash-pinned prefix from a local document stream. Never extract untrusted names. Verify every component into a staging directory before publishing it atomically. Recheck each model on first use in a new process. No remote fallback or automatic model fetch.

## Evidence and consequences

See [installation and evidence](../reversible-cleanup.md) and the [pinned manifest](../../catalogue/specialists.json). The specialist package occupies another 5.37 GB. Raw sources increase storage cost, but make rollback possible. Do not publish these private bundles. Headset firmware can preprocess the signal even when Kiku’s controls are off.
