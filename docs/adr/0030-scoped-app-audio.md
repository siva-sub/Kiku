# Scoped app audio is explicit, frozen at prepare, and described honestly

## Context

Android's public playback capture accepts a UID filter, but the current APK never applies one: it adds the
platform's MEDIA/GAME/UNKNOWN usages and captures every eligible player. Selecting an app in the Android 14+
screen-share picker is a display choice; it does not filter audio. That is over-collection when the reader only
wants one meeting app, and it makes the "what did Kiku hear?" answer impossible to state.

The same audit found a second honesty problem. The Privileged tier is implemented as the microphone plus a
shell-UID `AudioRecord(VOICE_DOWNLINK)`, yet the product copy said it records both sides of telephony/VoIP
calls. It has no uplink capture, no `VOICE_CALL`, and no hidden `AudioPolicy` playback capture. VoIP calls are
not captured. The user approved fixing this slice: scoped public audio capture, the opt-in selection surface,
and an honest Shizuku setup backend. Real call/VoIP capture remains experimental until separately authorised
device tests.

## Decision

### 1. An explicit, immutable scope

The playback tier has exactly two scopes:

- `CaptureScope.AllEligible` — the platform's existing broad filter. It is the default for existing callers.
- `CaptureScope.SelectedApps(packages)` — package names only. An empty list is representable so a cleared or
  corrupt preference can be rejected; it must never be widened to all eligible apps.

The preference stores package names, never UIDs. At the visible-activity prepare, the app resolves each name
through `PackageManager` and freezes the result into `CaptureRequest.captureScope` as a `ResolvedCaptureScope`.
An empty, unavailable or changed selection is a named failure (`CAPTURE_SCOPE_EMPTY`,
`CAPTURE_SCOPE_UNAVAILABLE`, or `CAPTURE_SCOPE_CHANGED`). It is not a reason to record every app.

`PlaybackSource` applies each distinct frozen UID with `addMatchingUid`; repeated calls are OR. It keeps the
existing MEDIA/GAME/UNKNOWN usages and never mixes in `excludeUid`. Before consuming the single-use projection
grant it re-verifies every package-to-UID pair, so an uninstall/reinstall cannot silently capture the
replacement app's audio. The source is still one THEM stream and one ME stream: scope narrows which players are
heard, not the two-stream contract.

Consequences of the platform filter, not bugs in Kiku:

- the capturing app and the playing apps must be in the same Android user profile;
- package visibility limits what can be listed or resolved without `QUERY_ALL_PACKAGES`;
- one UID can cover several packages, so selecting one shared-UID app also captures its siblings;
- isolated process UIDs and apps without a launcher activity cannot be selected by the launcher catalog;
- protected/DRM audio and `USAGE_VOICE_COMMUNICATION` remain excluded; a UID filter is not a privilege.

The catalog uses `PackageManager.queryIntentActivities` for MAIN/LAUNCHER, so it needs no
`QUERY_ALL_PACKAGES`. The app manifest must declare the launch-intent query and the Shizuku manager package
query so the catalog and manager launch can see those packages. The manager application id is
`moe.shizuku.privileged.api` (the pinned provider's `ShizukuProvider.MANAGER_APPLICATION_ID`), not the
`moe.shizuku.manager.permission.API_V23` permission namespace:

```xml
<queries>
    <intent>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
    </intent>
    <package android:name="moe.shizuku.privileged.api" />
</queries>
```

Without the manager query, package visibility makes an installed manager indistinguishable from an absent one;
detection must report an unknown/not-running state rather than falsely claim the manager is missing. The catalog
labels the shared-UID consequence and never turns a missing launcher entry into an installed-app dump.

Capture diagnostics log a UID *count* (`uids=all` or `uids=2`), never UID values or package names. The marker
answers "was a filter applied?" without becoming a record of which apps the reader uses.

### 2. Honest source and capability projection

`CaptureProfiles` is the source-metadata API the controller consumes:

| Tier | ME | THEM | May claim |
|---|---|---|---|
| Microphone | microphone | absent | microphone only |
| Playback | microphone | eligible app playback | app media audio, not a call |
| Privileged | microphone | telephony downlink | cellular downlink, not VoIP or uplink |

`Ready` Shizuku status reports `capturesTelephonyDownlink = true`, `capturesVoipPlayback = false`,
`capturesUplink = false`, and `capturesBothSidesOfCalls = false`. No shipped tier claims VoIP or both sides.

The precise remaining gap is a separate experiment: hidden `AudioPolicy` playback capture with
`USAGE_VOICE_COMMUNICATION` plus `USAGE_MEDIA`, `voiceCommunicationCaptureAllowed(true)`,
`allowPrivilegedPlaybackCapture(true)` and `ROUTE_FLAG_LOOP_BACK_RENDER`, registered through
`AudioManager.registerAudioPolicyStatic`; and shell-UID `VOICE_CALL` / `VOICE_UPLINK` for a true split. Both need
the Android 14+ `CAPTURE_VOICE_COMMUNICATION_OUTPUT` path, hidden-API/OEM review, and real-call device tests.
This slice adds neither experiment and makes no claim that either works.

### 3. Interruption is not fake resume

`MediaProjection` consent is single-use and a projection stop (lock, status-bar chip, another projection) or a
dead Shizuku binder ends THEM. This slice does not implement a fresh-projection reattach: doing so safely needs
a new consent, clock/tape alignment proof, and stale-callback fencing. Instead `CaptureState.interruption`
names the reason, stream and required recovery (`STOP_AND_RESTART`), and marks whether a fresh projection is
needed. `resume()` restarts only the microphone; it never reopens a stopped remote source or silently falls back
to a mic-only recording. The UI must offer stop and restart, not a resume that leaves a half-silent session.

### 4. Shizuku setup is a real backend, not dead code

`ShizukuSetup` owns binder-received, binder-dead and permission-result listeners and exposes a
`StateFlow<ShizukuStatus>` plus `requestAccess()`, `refresh()` and `release()`. It never grants access, starts
the server, or launches an activity. `ShizukuIntents` returns manager-launch and app-settings intents for the
parent to launch when the state says the reader must act. Status distinguishes unsupported Android, missing
manager, stopped server, old server, missing app grant, missing `CAPTURE_AUDIO_OUTPUT`, non-shell server and a
failed check. `release()` removes every listener so a late callback cannot revive a dismissed surface.

## Considered options

- **Keep all-eligible only.** Rejected: over-collection is the default the user just asked to fix, and the
  selection surface is already approved.
- **Persist UIDs.** Rejected: UIDs change on reinstall and shared/isolated UIDs make a stale UID dangerous.
- **Fall back to all eligible when a selected app disappears.** Rejected: it silently records apps the reader
  did not choose. Fail closed and ask again.
- **Use `QUERY_ALL_PACKAGES` for a complete list.** Rejected: unnecessary privilege for a meeting app; the
  launcher catalog is the honest, visible set.
- **Reattach a projection in this slice.** Deferred: the safe implementation needs fresh consent, timebase and
  tape padding tests, and callback fencing. An explicit interruption is honest now; a broken resume is not.
- **Ship hidden AudioPolicy/VOICE_CALL.** Deferred: it needs a separate, separately authorised device-tested
  spike and a licence/technique review. This slice does not add it.

## Consequences

- `CaptureRequest.captureScope` defaults to `ResolvedCaptureScope.AllEligible`, so existing callers compile and
  behave as before; only a controller that resolves the preference narrows the filter.
- The manifest must gain the two package-visibility queries before the catalog and manager launch are usable on
  Android 11+. Without them the catalog is empty and the manager is reported missing; that is a visibility
  defect, not a statement that no apps can play audio.
- Device verification is still required for two-player UID filtering, shared-UID packages, uninstall/reinstall,
  screen lock, projection stop and OEM audio policy. No host test or emulator result is a phone claim.
- Source metadata is available to the parent as a profile plus the frozen request scope; audio content and
  transcript text are never part of diagnostics.
