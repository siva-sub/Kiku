# Production setup, explicit task routing and a library Chat destination

## Decision and provenance

The user approved these changes after testing the installed APK: a dedicated fifth **Chat** tab; on-device inference by default; optional user-selected cloud chat that sends only retrieved excerpts from the chosen meeting scope with disclosure and consent; implementation in focused local feature worktrees while no GitHub remote is configured.

This amends the four-tab inventory in ADR-0025 and `design/ui-language.md`, and extends ADR-0022/0023 to manual library chat. It does not permit silent cloud fallback or automatic full-library upload. The reference behaviours remain OpenOats' cited evidence and meeting format, Yomu's explicit setup and fit budget, ShizuCallRecorder's Android permission/selection patterns, Steno's transcript-first workflow, and eg2's truthful runtime status.

## Essential user flows

1. Setup is consent → relevant permissions → task/provider choices and model downloads → first meeting. Downloads require an explicit action showing their total size; skip is allowed with a clear readiness consequence. Existing installations retain their models, meetings, settings and keys and get a non-destructive setup-review entry point.
2. Settings starts with compact task rows, not the entire catalogue. Transcription, summaries/titles, Chat, live assistance and retrieval each name their selected provider and applicable local model. Native-only VAD/diarization/speaker slots remain clearly identified as such.
3. The on-device and OpenAI-compatible endpoint configurations are real, independently selectable choices. Switching local/cloud must not discard the other configuration or reuse a credential for a different host. Unsupported provider classes are not offered for a role.
4. Downloaded, digest-verified, runtime-tested and failed are distinct states. A model is not called ready merely because its file exists. Checks must use the installed production package and content-addressed model lease, not only an isolated ML test APK.
5. All waits and failures name their stage and a safe cause code. User transcript, note text, prompts, output and API keys are never included in diagnostics. Existing notes and transcripts survive generation failure.
6. Navigation is Now · Sessions · Chat · Notes · Settings, with actual accessible icons. Layout follows the existing paper/ink tokens, ≥48 dp targets (≥56 dp record/stop), font scaling, keyboard-aware sheets, safe insets and predictable back behaviour. Floating overlay behaviour is a separate permission-bound surface, not simulated by an in-app dock.

## Library chat

- Scope is explicit: all active meetings or a selected set. Trash, hidden turns and provisional speech are excluded. Meeting edits and deletion invalidate retrieval; no index is an authority over the projected meeting file.
- Retrieve locally using a bounded index with a supported lexical floor; embeddings are optional. Context limits and incomplete searches are visible, never silently described as the whole library.
- Answers cite stable meeting/source identities. Transcript evidence includes the utterance id and actual timestamp; reader-note evidence is labelled as reader notes and has no invented audio timestamp. A deleted, hidden or changed source is shown as unavailable/changed without revealing hidden text.
- Conversations and messages persist locally and have explicit cancel/retry/delete actions. A transcript correction does not rewrite earlier chat answers. Deleting a meeting invalidates its source links, but does not pretend to delete text already quoted in a separately saved chat; that distinction is disclosed.
- Add a distinct manual `CHAT` provider role. Unsolicited live pushback remains under `SUGGESTIONS` and its evidence/cooldown/perspective gates; enabling cloud Chat does not enable background cloud suggestions or cloud embeddings.
- Cloud consent belongs to the current conversation, exact provider routing and selected source-scope identity. Changing endpoint, model, key or scope invalidates pending/active consent. Context selection, preview and transmission use the same frozen snapshot. New meeting ids entering an all-meetings scope require a new scope grant.
- Only the question, deliberately bounded history and retrieved excerpts go to the selected endpoint through the gateway. Audio and voiceprints are never chat context. A refused request sends nothing; a failure does not select another remote host.
- Chat egress is durably audited with the conversation and contributing meeting identities. It must not be dropped because a conversation id has no meeting markdown file.

## Validation and acceptance

Callback-only Compose tests are not sufficient acceptance. Required layers are model/grammar/parser contract tests, production-package model load and generation with a clearly synthetic fixture, endpoint validation and isolated OpenAI-compatible protocol tests, real controller/storage tests, retrieval/hidden/Trash/citation tests, and physical-device layout and keyboard checks. No capture test, real call, Shizuku grant or overlay permission is started silently during debugging.

The installed OnePlus CPH2663 is available for parent-controlled verification. Results must distinguish that phone from host and emulator evidence, and each model's load, inference, output validation and quality measurements. Model weights/quantization are not changed merely to obtain a green test.
