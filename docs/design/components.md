# Component inventory, icons, and where each pattern came from

Nothing in this list is invented. Each row names the file it was taken from, so implementation is a port and
review can diff against the original.

## Layout primitives

| Kiku component | Ported from | Behaviour to preserve |
|---|---|---|
| `QuietSurface` | Yomu `theme/PaperSurface.kt` | Raised container: border, corner, offset shadow, padding slot |
| `QuietScaffold` | Yomu `ui/home/HomeScreen.kt` | Bottom tabs, capped-width content column above 600 dp |
| `QuietSheet` | OpenOats `OverlayPanel.swift` | Popup surface with origin-anchored scale+fade |
| `SectionHeader` | Shizu `ui/screens/SettingsScreen.kt` | Section title + caption + optional trailing action |

## States

| Kiku component | Ported from | Behaviour to preserve |
|---|---|---|
| `QuietLoading` | Yomu `PaperStates.PaperLoading` | Skeleton shimmer, `LiveRegionMode.Polite`, and the caption states real progress |
| `QuietError` | Yomu `PaperStates.PaperError` | `error` 2 dp border, one retry button, plain language |
| `QuietEmpty` | Yomu `PaperStates.PaperEmpty` | Motif icon + one primary action |
| `QuietSuccess` | Yomu `PaperStates.PaperSuccess` | Self-dismiss timed by `AccessibilityManager.calculateRecommendedTimeoutMillis`, not a hardcoded 2.4 s |
| `QuietDisabled` | Yomu `PaperSurface` + `PaperAction` | Shadow dropped so the surface lies flat |

`QuietLoading` and `QuietSuccess` must keep Yomu's accessibility handling verbatim — it is the part most often
dropped when a component is reimplemented.

## Buttons and actions

| Kiku component | Ported from | Behaviour to preserve |
|---|---|---|
| `QuietPrimaryButton` | OpenOats `OpenOatsProminentButtonStyle.swift` | **Full five-way state matrix**: enabled, pressed (scale 0.985, 120 ms), disabled (fill 26–38% opacity, white 16% border, **no shadow**), size-dependent padding (mini 8/4, small 10/6, regular 12/7, large 14/9), corner radius per size (6/7/8/10) |
| `QuietSecondaryButton` | Yomu `PaperAction.kt` | Outlined `edge` button, sunken on press |
| `QuietIconAction` | Yomu `overlay/FloatingButtonView.kt` | Circular, 48 dp minimum target, long-press opens a menu |

The state matrix is the single most reused thing in this document. Most Android apps ship two of the five
states and look unfinished because of it.

## Lists, toggles, pickers

| Kiku component | Ported from | Behaviour to preserve |
|---|---|---|
| `QuietToggleRow` | **Shizu `ui/common/ToggleListItem.kt`** | Whole row toggles via `Modifier.toggleable(role = Role.Switch)`; switch's own `onCheckedChange = null`; `semantics(mergeDescendants = true)`; disabled alpha 0.38 |
| `QuietDropdown` | **Shizu `ui/common/DropdownComponents.kt`** | `OptionItem(key, label, description, enabled)`; M3 `ExposedDropdownMenuBox`; per-option description shown under the field |
| `QuietRadioGroup` | Shizu `SettingsScreen.kt` | Used for capture tier and suggestion verbosity |
| `SessionRow` | OpenOats `HomeTimelineEntryRow` | Title, relative time, duration, participant count, one-line summary |
| `SpeakerChip` | OpenOats `Speaker+Presentation.swift` | Stable colour per speaker label, derived from the label and not from position |

## Transcript and suggestions

| Kiku component | Ported from | Behaviour to preserve |
|---|---|---|
| `TranscriptLine` | OpenOats `TranscriptView.swift` | Timestamp `caption` + bold speaker + body text; new line animates in with `.easeOut(0.2)` opacity+scale; auto-scroll only when already at the bottom |
| `LiveTranscriptSheet` | OpenOats `TranscriptWindowView.swift` | Partial text rendered in `ink-muted`, replaced in place when the segment finalises; never a second line |
| `SuggestionCard` | **OpenOats `SuggestionPanelContent.swift`** | **Fade hierarchy by recency: index 0 = 1.0, 1 = 0.6, 2+ = 0.3**, animated at 0.3 s; card shows evidence breadcrumb first (file + header), then the text; a streaming suggestion shows a spinner + "synthesizing"; the primary card shows a match score in `mono` |
| `SuggestionTypeBadge` | new, from ADR-0008 | Distinguishes `surface` / `pushback` / `recall` — `pushback` uses `warn`, because it is the one the reader acts on |
| `SuggestionFeedbackRow` | OpenOats `SuggestionEngine` feedback | Helpful / Not helpful / Dismiss; the first two are one tap and never a dialog |
| `AudioLevelMeter` | OpenOats `ControlBar.swift`, `MiniBarContent.swift` | Per-stream RMS, animated 0.08–0.1 s ease-out, muted/paused reads zero |

Two rules to keep from OpenOats' suggestion panel: **the evidence breadcrumb is never hidden**, and **a
demoted suggestion is faded, not removed** — removal destroys the reader's ability to glance back at the last
point.

## Capture and permissions

| Kiku component | Ported from | Behaviour to preserve |
|---|---|---|
| `ConsentGate` | OpenOats `RecordingConsentView.swift` | Acknowledged once, before the first session; states the legal risk plainly |
| `PermissionRow` | Shizu `PermissionsScreen.kt` + `AppPermission.kt` | One row per permission: what it is, why, current state, and a single fix action |
| `CaptureTierCard` | new, from ADR-0003 | Names the tier, what it can hear, and what is missing — the honest-failure surface |
| `RecordingOverlay` | **Shizu `ui/common/RecordingOverlay.kt`** | Draggable floating chip with elapsed time, mic level, pause/stop, and drag-handle affordance; persists position |
| `RecordingNotification` | Shizu `RecordingNotificationHelper.kt` | Foreground-service notification with pause/stop actions, elapsed time as `setUsesChronometer`, low-importance channel |

## Icon library

**Decision: Material Symbols, vendored as vector drawables — not the `material-icons-extended` artifact.**

| Library | Licence | Verdict |
|---|---|---|
| **Material Symbols / Material Icons** (`google/material-design-icons`) | Apache-2.0 | **Chosen.** Canonical on Android, matches M3 shapes, already the set Yomu uses (`Icons.Default.Check/Warning/DateRange`) |
| Lucide (`lucide-icons/lucide`) | ISC | Rejected for consistency; excellent if Kiku ever wants a lighter, less Google-shaped set |
| Tabler (`tabler/tabler-icons`) | MIT | Rejected: 5,000+ icons, we need about 40 |
| Phosphor (`phosphor-icons/core`) | MIT | Rejected: heavier weights muddy at 20 dp |

**Implementation rule** (from Shizu, which ships `ic_mic.xml`, `ic_stop.xml`, `ic_baseline_pause.xml`,
`ic_play_arrow.xml`, `ic_audio_file.xml`, `ic_outline_drag_indicator.xml`): add `material-icons-core` for the
handful of icons Compose resolves by name, and vendor the rest as `<vector>` drawables in `res/drawable`.

Rationale: `material-icons-extended` adds roughly 10 MB of classes and forces R8 to keep them; Shizu's
approach keeps the APK small and the icon set auditable. Kiku's set is:

`mic`, `stop`, `pause`, `play`, `dot-live`, `waveform`, `speaker`, `transcript`, `note`, `check`, `warning`,
`error`, `info`, `settings`, `folder`, `download`, `trash`, `edit`, `share`, `chevron-*`, `drag-indicator`,
`clock`, `calendar`, `person`, `sparkle` (suggestion), `reply` (pushback), `search`.

## Provenance

| File | Origin | Licence | Obligation |
|---|---|---|---|
| `ui/theme/QuietColors.kt` | derived from Yomu `theme/YomuColors.kt` | AGPL-3.0 | header + NOTICE entry |
| `ui/theme/QuietMotion.kt` | derived from Yomu `theme/PaperMotion.kt` | AGPL-3.0 | header |
| `ui/components/QuietStates.kt` | derived from Yomu `theme/PaperStates.kt` | AGPL-3.0 | header |
| `ui/components/QuietToggleRow.kt`, `QuietDropdown.kt` | derived from Shizu `ui/common/*` | GPL-3.0 | header + NOTICE entry (GPLv3 §13 combination) |
| `ui/components/QuietPrimaryButton.kt` | behaviour derived from OpenOats `OpenOatsProminentButtonStyle.swift` | MIT | header (permissive, still credited) |
| `ui/live/SuggestionCard.kt`, `TranscriptLine.kt` | behaviour derived from OpenOats `SuggestionPanelContent.swift`, `TranscriptView.swift` | MIT | header |

Every derived file opens with a three-line header naming the origin, its licence, and the commit or tag it was
read at, so a future reviewer can check the port rather than trust it.

## Patterns taken from eg2-transcribe (the Android LiteRT reference)

`john-rocky/eg2-transcribe` (MIT) is analysed in
[research/eg2-transcribe-analysis.md](../research/eg2-transcribe-analysis.md). Four of its UI decisions are
cheaper to copy than to rediscover:

| Kiku component | Ported from | Behaviour to preserve |
|---|---|---|
| `RunStatusHeader` | eg2 `MainActivity` | **A fixed block that never scrolls**: app name, state, progress line ("Window 3 of 12"), per-window detail, and after a run the result as **two lines** — *"Read 54 min of audio in 140.8 s"* / *"23× real time · encoder on GPU fp32, reader on GPU fp32"*. The transcript scrolls beneath it. |
| `BackendFallbackNotice` | eg2 backend buttons + red line | A fallback is **stated in `error` colour directly under the control that caused it**, naming the reason: "the GPU could not compile the graph, so the encoder ran on the CPU"; "this phone's chip has no NPU path". Never a silent downgrade. |
| `ArtefactIdentityLine` | eg2 Encoder/Reader lines | Every loaded model shows **file name, size, and the first 12 hex digits of its sha256**, plus compile time: *"reader_w30.tflite (387 MB, sha256 129d6aa2d829) · compiled in 4.06 s"*. This is what makes [ADR-0005](../adr/0005-deliverables-and-fit-budget.md)'s content-addressing visible to the reader. |
| `RefusalMessage` | eg2 "TOO SHORT" / "NO SPEECH" | A refused input names its cause and its threshold: *"No speech detected (−60 dBFS, under the −46 dBFS floor)"*. Never an empty transcript. |

One more, structural rather than visual: eg2 ships a **disclosed stub reader** so the app is developable and
demoable without 1.18 GB of weights, and says plainly *"Stub reader: the words are placeholders"*. Kiku's ASR
slot should ship the same concept, and say the same thing.

## Components the provider and identity work adds

| Component | Contract it expresses |
|---|---|
| `ProviderRow` | One role, one chosen provider, its `ProviderClass` badge and its `Capabilities` summary. A class of `SYSTEM_RECOGNIZER` reads "System recogniser — may use the network" and is styled as a caution, not a success. |
| `EgressConsentSheet` | Lists what would leave for this role (bytes, one redacted sample line), the host, and two actions: "Allow for this meeting" / "Keep on device". No "remember" affordance exists. |
| `SpeakerDisambiguationCard` | "Speaker 2 — is this Ana?" with the top 3 candidates and their scores, plus "Not this person". Appears only for `Identification.Ambiguous`; the only place enrolment is offered. |
| `EgressAuditList` | The session's `x_kiku_egress` records, readable after the meeting: role, provider, bytes, duration. Proves the audit claim instead of asserting it. |

An important rule still applies: a provider that is not on-device never gets
the accent colour. Privacy-relevant state is shown in `info`/`warn`, never dressed as success.

## Components the live surface needs (ADR-0025)

| Component | Size | Behaviour |
|---|---|---|
| `LiveDock` | 88 dp | elapsed time · audio level meter · pause · stop. The only permanent chrome in a session |
| `SuggestionPeekBar` | 64 dp | one line of the current suggestion + evidence count; tap opens the sheet, swipe-up opens it too |
| `SuggestionSheet` | 55 % → 100 % | the full card, its evidence list and the `Why` line; two feedback icons |
| `JumpToLivePill` | 32 dp | appears only when the reader has scrolled away from the newest utterance |
| `SpeakerChip` | 48 dp target | opens the disambiguation card (ADR-0021); long-press renames |
| `TranscriptScrubber` | 56 dp | playback position over the session; highlights and scrolls to the playing utterance |
| `GenerateNotesBar` | 64 dp | Steno's pattern: notes are an explicit action after the meeting, with a chunk counter |
| `RecoveryCard` | inline | "this session ended without a stop" with the two options Meetily offers |

All eight are drawn from the three references named in
[research/interaction-patterns.md](../research/interaction-patterns.md); none is invented here.
