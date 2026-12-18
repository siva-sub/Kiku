# Capture has three honest tiers, and the app states which one it is on

Android does not let an ordinary app record another app's call audio. This is a deliberate platform
policy, not a bug, and it has been re-tightened repeatedly since Android 4.4. The public
`AudioPlaybackCapture` API only captures players whose usage is `USAGE_MEDIA`, `USAGE_GAME` or
`USAGE_UNKNOWN` *and* whose capture policy allows it; voice-communication audio is system-only by default.
So Zoom/Teams/Meet remote audio is usually silent without elevated access.

Two independent FOSS projects prove the two halves of the answer:

- **ShizuCallRecorder** (GPL-3.0) runs a helper in Shizuku's shell process (UID 2000) and records
  `VOICE_UPLINK`/`VOICE_DOWNLINK` via `AudioRecord`, plus an `AudioPolicy`-level playback capture with
  `voiceCommunicationCaptureAllowed(true)` and `allowPrivilegedPlaybackCapture(true)`. Its own table:
  Android 11 limited, 12–13 no VoIP, **14+ works including VoIP**.
- **OpenOats** (MIT) shows the product built on two clean streams.

## Decision

Three tiers, chosen automatically from what the device grants, and shown to the reader:

| Tier | Streams | Requires |
|---|---|---|
| **Basic** | Me (microphone) | nothing |
| **Basic+playback** | Me + Them (eligible app media) | Android 10+, one MediaProjection consent |
| **Privileged** | Me + telephony downlink | Android 14+, Shizuku helper |

Privileged capture is opt-in per session, is stopped when the session ends, and the onboarding states the
elevated risk in plain language (ADB enabled, banking apps may object).

The shipped Privileged source is a shell-UID `AudioRecord(VOICE_DOWNLINK)`: it has no uplink capture, no
`VOICE_CALL`, and no hidden `AudioPolicy` playback capture. It therefore must not be described as recording
"both sides" of a VoIP call, and VoIP playback is expected to stay silent. The reference project's
`AudioPolicy`/`VOICE_CALL` technique is recorded above as evidence for a future, separately authorised spike,
not as behaviour this app has implemented. The public playback tier captures app media only; it is not a call
tier either. [ADR-0030](0030-scoped-app-audio.md) records the explicit per-app scope and the honest source
projection.

## Considered Options

- **Basic only.** Rejected: it makes the app useless for the online meetings people actually have.
- **Require root.** Rejected: not a phone app then.
- **Require Shizuku for everything.** Rejected: an in-person meeting — the case where diarization is
  most valuable — needs no elevated access at all, and most readers will never set Shizuku up.
- **Three tiers. (Chosen.)**

## Consequences

- The app must never silently record silence. A tier that produced no audio is a visible failure with a
  named cause, not an empty transcript.
- Capture is the least testable code in the project. It gets device tests with real calls, and the
  per-OEM breakage is expected, documented, and reported rather than hidden.
- Kiku must not copy ShizuCallRecorder's code: it is GPL-3.0 and Kiku is AGPL-3.0, so reuse is a licence
  decision, not an import. The *technique* (which Android APIs, which permissions, which version gates) is
  what transfers, and it is cited here.
- The playback tier can be narrowed to explicitly selected apps with the public UID filter. The selection is
  resolved at prepare, never widened silently, and never turns a media filter into a call-capture privilege
  (ADR-0030).
