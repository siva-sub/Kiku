# Detect meeting starts, then ask; never begin recording on a guess

OpenOats detects a meeting from three signals — microphone activation, camera activation, and a known
meeting app holding the mic — and then raises a notification with accept / not-a-meeting / dismiss.
Kiku reproduces the *prompt*, not the *start*.

## Decision

**Detection signals (Android):**

| Signal | API | Notes |
|---|---|---|
| An app is capturing audio | `AudioManager.registerAudioRecordingCallback` (API 29+) | Gives the recording configs and the **UIDs**; the cleanest signal available without privileges |
| A known meeting app is foreground | `UsageStatsManager` (with the usage-access grant) or an accessibility event | Package allowlist, extensible |
| A calendar event is due | `CalendarContract` with read permission | Supplies the *title* ([ADR-0016](0016-note-templates-and-auto-title.md)) |
| Screen on, unlocked, device not idle | standard APIs | Suppresses prompts when the reader cannot see them |

**Then**: one notification, at most one per detected event, with *Start*, *Not a meeting* (which suppresses
that package for a while), and *Dismiss*. **Recording never starts without an explicit tap.**

## Considered Options

- **Auto-start on detection.** Rejected on two grounds: legally, recording consent differs by jurisdiction
  and the reader must be the one who decides; practically, a false positive means a file full of someone
  else's audio in app storage.
- **Manual start only, no detection.** Rejected: the reader is joining a call, not opening an app. Missing
  the first two minutes is the common complaint that OpenOats' detection exists to solve.
- **Detect and prompt. (Chosen.)**

## Consequences

- Detection is best-effort and its failures are silent by design: no prompt is a fine outcome.
- The notification channel is separate from the recording notification, so a reader can mute prompts without
  losing the recording indicator.
- Consent is surfaced once, at onboarding, in plain language — and the meeting file records which capture
  tier produced it (`x_kiku_capture_tier`).
