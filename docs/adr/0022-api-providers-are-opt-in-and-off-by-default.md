# API models are a per-role, opt-in provider — and the default is still the device

This ADR **amends [ADR-0001](0001-everything-runs-on-the-phone.md)**: the network is no longer download-only.
It does not weaken ADR-0001's premise; it defines the one hole in it and the lock on that hole.

## Decision

### Four provider classes, per role

| Class | Examples | Network? | Consent |
|---|---|---|---|
| `OnDevice` | sherpa Nemotron, Parakeet, Phonon-2, llama.cpp, EmbeddingGemma | never | none |
| `SystemRecognizer` | Android's own `RecognitionService` via `SpeechRecognizer` + `EXTRA_PREFER_OFFLINE` | **unknown** — the platform does not promise the recogniser is offline | labelled "system recogniser (may use the network)" unless the device reports an offline engine |
| `LocalServer` | a llama.cpp / vLLM endpoint on the user's own LAN | yes, local | per-endpoint opt-in |
| `Network` | any OpenAI-compatible chat or ASR endpoint | yes | API key **and** per-session consent |

Roles are independent: `ASR`, `NOTES`, `SUGGESTIONS`, `EMBEDDINGS`. A user may run ASR on-device and
suggestions against their own server; the gateway never assumes one provider for all four.

### The rules that make this safe

1. **On-device is the default for every role, and stays the default** across upgrades. A provider is enabled
   only by an explicit action in Settings → Providers.
2. **`Network` requires per-session consent, every session**, showing what will leave: the role, the byte
   estimate and a one-line sample. No standing consent, no "remember this choice".
3. **One choke point.** All egress goes through `ModelGateway`, which owns the allowlist, the consent state,
   and the audit record. No other code path may open a socket — enforced by a lint rule and a unit test that
   asserts `okhttp` is constructed in exactly one class.
4. **Every egress is recorded** in the session file under `x_kiku_egress`: role, provider id, bytes out,
   duration, and whether the user consented in that session. The reader can audit any meeting afterwards.
5. **Keys live in `EncryptedSharedPreferences`** backed by the Keystore, are never written to a meeting file,
   never logged, and are redacted in crash reports. Clearing a key immediately disables the provider.
6. **`INTERNET` stays a single-purpose permission**: downloads (ADR-0005) plus gateway egress. A network
   security config forbids cleartext for everything except an explicit `LocalServer` host the user typed.
7. **Degradation is explicit.** If a `Network` provider fails, Kiku falls back to `OnDevice` and *says so* in
   the card, per the fallback rule in [components.md](../design/components.md). It never silently retries or
   spills to a different host.

### Why the system recogniser belongs in this list

`SpeechRecognizer` + `EXTRA_PREFER_OFFLINE` is a **zero-configuration, zero-key** backend that may satisfy the
on-device rule outright, and `EXTRA_AUDIO_SOURCE` + `EXTRA_SEGMENTED_SESSION` let Kiku feed it captured PCM
rather than the microphone (see [android-api-contracts.md](../design/android-api-contracts.md)). It also
brings `EXTRA_REQUEST_WORD_TIMING` and `EXTRA_BIASING_STRINGS`, which no local model in the catalogue offers.
Because the platform does not guarantee it is offline, it is labelled honestly and treated as `SystemRecognizer`,
not `OnDevice`.

### What this costs

- The "no network permission" purity of eg2-transcribe is unavailable to Kiku anyway (it downloads
  deliverables), so the honest position is a **single audited choke point**, not a claim of no network.
- A provider abstraction that no feature uses is dead weight: therefore only `ASR` and `NOTES` get a
  `Network` implementation in the first release. `SUGGESTIONS` and `EMBEDDINGS` ship `OnDevice` + `LocalServer`.

## Considered Options

- **Refuse API providers entirely.** Rejected: the reader asked for the option, and a phone with 8 GB cannot
  run the strongest notes model; a user with a workstation on the LAN should be able to use it.
- **One global provider for all roles.** Rejected: it forces a bad trade — an excellent local ASR with a
  network only for notes is the common case.
- **Standing consent with a settings toggle.** Rejected: a meeting transcript is the most sensitive artefact
  this app produces, and consent that is granted once is consent nobody remembers.

## Consequences

- `pipeline/gateway/` becomes the only module that may reference the HTTP client; detekt gets a rule for it.
- `x_kiku_egress` is a new extension field, so `openoats/v1` readers must ignore unknown `x_kiku_*` fields —
  which ADR-0007 already requires.
- The privacy page in Settings lists, per role, exactly what would leave the device, in the reader's own words.
- Every provider has a `capabilities` set (word timing, biasing, diarization, streaming, languages) so the UI
  never offers a control the chosen provider cannot honour.
