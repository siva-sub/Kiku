# OpenOats parity

Kiku adapts OpenOats for Android, on-device by default with explicitly chosen external providers.
This is an implementation map, not a claim of complete feature parity or hardware verification.
For the current implementation, see the [app guide](../GUIDE.md) and [benchmarks](../BENCHMARKS.md).
Status meanings:

- **Shipped** — implemented in the current tree, not necessarily device-verified or distributed.
- **Adapted** — implemented with a different platform mechanism; acceptance evidence is separate.
- **Pending device tests** — implemented, but the relevant real-device behavior is not verified.
- **Deferred** — wanted, not implemented in this build.
- **Out of scope** — contradicts [ADR-0001](../adr/0001-everything-runs-on-the-phone.md) or the product.

## Capture and session

| OpenOats | Kiku | Status |
|---|---|---|
| Microphone + system audio as two streams | Mic + playback/privileged streams, `You`/`Them` ([ADR-0002](../adr/0002-two-streams-you-and-them.md)) | Shipped |
| Core Audio process tap for system audio | MediaProjection `AudioPlaybackCapture`, or Shizuku downlink ([ADR-0003](../adr/0003-capture-tiers.md)) | Adapted |
| Voice processing / AEC on the mic | `AudioSource.VOICE_COMMUNICATION` + platform AEC | Adapted |
| Input device selection | Uses Android's route; an explicit in-app Bluetooth/headset picker is not implemented | Deferred |
| Mute / pause capture | Same, on the capture service | Shipped |
| Audio level meter | Same, per stream | Shipped |
| Records to CAF then muxes to M4A | Records raw PCM per stream, writes a single AAC/M4A at stop | Adapted |
| Meeting detection (mic + camera + app) | `AudioRecordingCallback` UIDs + foreground app + calendar ([ADR-0017](../adr/0017-detect-meetings-and-never-auto-record.md)) | Adapted |
| Consent acknowledgement before first recording | Onboarding gate, plus the capture tier stated plainly | Shipped |
| Hidden from screen share | Main and floating windows use `FLAG_SECURE`; host-hidden overlays still need notification/in-app fallback | Adapted |
| Menu bar / mini bar | Persistent notification + opt-in `TYPE_APPLICATION_OVERLAY` recording controls; text previews separately opt-in | Pending device tests |

## Transcription

| OpenOats | Kiku | Status |
|---|---|---|
| Silero VAD, 256 ms chunks, 2-chunk preroll, 1 s minimum speech | Same numbers, same reasons ([ADR-0004](../adr/0004-two-pass-transcription.md)) | Shipped |
| Streaming ASR with partials | sherpa-onnx streaming transducer ([ADR-0011](../adr/0011-runtime-selection.md)) | Shipped |
| Backend protocol (`checkStatus`/`prepare`/`transcribe`/`clearModelCache`) | Same shape, one interface over three runtimes | Shipped |
| Model picker (Parakeet, Qwen3-ASR, Whisper, cloud) | Native deliverable picker plus per-task on-device, private-server or cloud routing; supported classes depend on the task | Adapted |
| Cloud backends (AssemblyAI, ElevenLabs, Cohere) | Opt-in OpenAI-compatible ASR, notes and manual Chat; cloud suggestions and embeddings remain forbidden. Consent and recorded egress apply ([ADR-0022](../adr/0022-api-providers-are-opt-in-and-off-by-default.md)) | Adapted |
| Cross-segment context priming (5 trailing words) | Same | Shipped |
| Batch re-transcription of imported files | Import a recording, run the final pass only | Shipped |
| Live cleanup (fillers, punctuation) + batch cleanup | Two cleaners ([ADR-0018](../adr/0018-transcript-cleanup-two-cleaners.md)) | Shipped |
| Acoustic echo filter | Per-utterance similarity drop, with a reason | Shipped |
| Diarization (LS-EEND, remote stream only) | LiteRT pyannote segmentation + WeSpeaker embeddings and local clustering; no DER claim ([ADR-0006](../adr/0006-diarize-the-remote-stream-only.md)) | Adapted |
| Speaker name seeding from calendar/contacts | Same: suggest a name for a cluster, reader confirms | Shipped |
| Timestamps per utterance | Same | Shipped |

## Live assistance

| OpenOats | Kiku | Status |
|---|---|---|
| Trigger detection (question / claim / topic) | Same collapse from eight kinds ([ADR-0008](../adr/0008-suggestions-pass-a-surfacing-gate.md)) | Shipped |
| KB retrieval (Voyage / Ollama / OpenAI-compatible) | Hybrid dense + BM25 with a BM25-only floor; local cross-encoder reranking is not implemented ([ADR-0009](../adr/0009-retrieval-is-local-and-bm25-backed.md)) | Adapted |
| Surfacing gate (relevance, helpfulness, timing, novelty) | Same four axes, thresholds, verbosity multiplier | Shipped |
| Cooldown 90 / 45 / 15 s by verbosity | Same | Shipped |
| **Pushback** as a suggestion flavour | First-class suggestion type, evidence-mandatory | Shipped |
| Evidence display (file + header breadcrumb) | Same | Shipped |
| Suggestion feedback (helpful / not helpful / dismissed) | Same; `not helpful` raises that source's threshold for the session | Shipped |
| Conversation state (topic, summary, open questions, tensions, decisions, their goals) | Same, computed locally | Shipped |
| Recently-shown angles (anti-repetition) | Same | Shipped |
| Sidecast (multi-persona sidebar) | — | Deferred |
| Webhook on suggestion | — | Out of scope |

## Notes and files

| OpenOats | Kiku | Status |
|---|---|---|
| `openoats/v1` markdown meeting file | Adopted unchanged ([ADR-0007](../adr/0007-adopt-the-openoats-meeting-format.md)) | Shipped |
| JSONL session store | Same, plus suggestion events | Shipped |
| Three stages (transcribe → clean → intelligence) | Same ([ADR-0010](../adr/0010-notes-generation-chain.md)) | Shipped |
| Note templates | Template store; `generic`, `customer-discovery`, `incident` ([ADR-0016](../adr/0016-note-templates-and-auto-title.md)) | Shipped |
| **Auto-title from conversation state / calendar** | Manual/calendar priority plus a pure topic heuristic, zero model calls | Shipped |
| Manual cross-meeting chat | Dedicated Chat tab, explicit scope, persistent conversations, cited local retrieval, optional consented cloud excerpts; full controller/cloud acceptance still pending | Adapted |
| Notes folder selection, colours, date-folder formats | Notes folder + date-folder format; colours deferred | Adapted |
| Rename / delete / cleanup sessions | Same | Shipped |
| Granola importer | — | Deferred |
| Apple Notes / Obsidian mirroring | Share sheet + SAF folder write | Adapted |
| Deep link to a session | App link + intent | Adapted |
| External command (CLI start/stop) | `adb` broadcast receiver, opt-in | Adapted |
| Auto-updater | Local APK delivery only; Obtainium/F-Droid distribution is not configured | Deferred |
| "What's new" | In-app changelog | Deferred |
| Onboarding wizard | Consent, permissions, task/provider choices, explicit model downloads and skip consequences; setup-review entry in Settings | Shipped |

## Deliberately not carried over

| OpenOats | Why not |
|---|---|
| OpenRouter / Requesty *as the default path* | Replaced by [ADR-0022](../adr/0022-api-providers-are-opt-in-and-off-by-default.md): any OpenAI-compatible endpoint can be a `Network` or `LocalServer` provider, but it is never the default and never standing-consented |
| Voyage AI embeddings | Not adopted as a service; embeddings stay on-device ([ADR-0013](../adr/0013-embeddings-embeddinggemma-2.md)). A user-supplied `LocalServer` embedding endpoint is permitted by ADR-0022 |
| API keys in Keychain | Keystore-backed encrypted files, keyed by task/class/normalized endpoint; never plaintext preferences or logs ([ADR-0022](../adr/0022-api-providers-are-opt-in-and-off-by-default.md)) |
| Recall.ai sponsorship surface | Not a product feature |
