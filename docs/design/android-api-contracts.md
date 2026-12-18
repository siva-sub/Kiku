# Android platform contracts Kiku binds to

Every row was read from the current platform documentation (fetched 2026-10-25) or from AOSP source. Where a
contract has a trap, the trap is written down here so nobody rediscovers it at 2 a.m. Anything marked
**TEST NEEDED** is not documented either way and must be measured on the reference phone before it is relied on.

## Foreground service types (mandatory since Android 14 / API 34)

| Type Kiku uses | Manifest permission | Runtime prerequisite (quoted) | Where |
|---|---|---|---|
| `microphone` | `FOREGROUND_SERVICE_MICROPHONE` | *"Request and be granted the `RECORD_AUDIO` runtime permission"* — and **the type is subject to while-in-use restrictions: you cannot create a microphone FGS while the app is in the background, nor from a `BOOT_COMPLETED` receiver** | Live capture, Basic tier |
| `mediaProjection` | `FOREGROUND_SERVICE_MEDIA_PROJECTION` | *"Call the `createScreenCaptureIntent()` method **before** starting the foreground service… After you have created the foreground service, you can call `MediaProjectionManager.getMediaProjection()`"* | Basic+playback tier |
| `dataSync` | `FOREGROUND_SERVICE_DATA_SYNC` | none. Its description explicitly includes **"Local file processing"** | Stage-2/3 re-decode and notes when the app is not visible |
| `mediaProcessing` | `FOREGROUND_SERVICE_MEDIA_PROCESSING` | none, but **limited to 6 hours per 24** and `Service.onTimeout(int,int)` (API 34+) must be honoured or the app ANRs | Alternative for very long offline passes |

Consequences Kiku must design around:

1. **A notification action cannot start mic capture directly.** Because `microphone` carries while-in-use
   restrictions, tapping "Start" in a notification while the app is backgrounded will throw
   `ForegroundServiceStartNotAllowedException`. ADR-0017's one-tap consent therefore has to *open the activity*
   (or a full-screen intent) and start the service from there. **TEST NEEDED** on the reference device for the
   exact OEM behaviour.
2. **A `shortService` is capped at ~3 minutes**, cannot be sticky, cannot start other services, and ANRs if not
   stopped (`Service.onTimeout`). Fine for "import a file", wrong for a 2-hour re-decode.
3. FGS types must be declared in the Play Console app-content page for any Play release (Android 14+ rule).

## MediaProjection: the consent lifecycle is single-use

| Contract | Detail |
|---|---|
| Consent | *"Your app must request user consent before each media projection session. A session is a single call to `createVirtualDisplay()`."* |
| Token reuse | On Android 14+, `createVirtualDisplay()` throws `SecurityException` if the same `createScreenCaptureIntent()` Intent is passed to `getMediaProjection()` **more than once**, or if `createVirtualDisplay()` is called **more than once** on one `MediaProjection` |
| Callback | **`MediaProjection.Callback#onStop()` must be registered** or `createVirtualDisplay()` throws `IllegalStateException` |
| Stop reasons | user taps the status-bar chip, **screen is locked**, another projection starts, app process killed |
| Auto-stop | On Android 15 QPR1+, *"screen projection automatically stops when the device screen is locked"*, with a prominent status-bar chip the user can tap |

**The consequence that matters:** under the Basic+playback tier, locking the phone very likely ends capture —
`AudioPlaybackCapture` consumes a `MediaProjection` token, and the token dies with the projection. So the
playback tier is a *screen-on* tier. **TEST NEEDED**: audio-only playback capture across screen lock, on the
reference device and on one OEM skin. If confirmed, the UI must say so before the meeting starts, and the
Privileged tier (Shizuku) becomes the only path that survives a locked screen.

Also from the API reference: capture only receives audio whose usage is `USAGE_MEDIA` / `USAGE_GAME` /
`USAGE_UNKNOWN` from apps whose capture policy allows it (voice communication defaults to
`ALLOW_CAPTURE_BY_SYSTEM`), which is why ADR-0003 keeps a Privileged tier at all.

## RecognitionService: Kiku can be the system's recogniser, and can drive the system's

The platform contract is richer than "speak now". From `RecognitionService` and `RecognizerIntent` (AOSP
`main`, fetched 2026-10-25):

| Contract | Value / behaviour |
|---|---|
| Service interface | `android.speech.RecognitionService`; abstract `onStartListening(Intent, Callback)`, `onStopListening(Callback)`, `onCancel(Callback)` |
| Discovery metadata | `android.speech` meta-data pointing at XML containing `<recognition-service>` or **`<on-device-recognition-service>`** |
| Attribution (required) | in `onStartListening`, build a context from `callback.getCallingAttributionSource()` and open the mic through **that** context, closing before returning the result — otherwise the caller is blamed and you collect an extra blame yourself |
| Concurrency | `getMaxConcurrentSessionsCount()` (API 34) defaults to **1**; override to allow more |
| Support check | `onCheckRecognitionSupport` (API 33/34) → `SupportCallback` |
| Model download | `onTriggerModelDownload` (API 33/34) → `ModelDownloadListener.onProgress/onSuccess/onScheduled/onError` — **this is exactly how Kiku's deliverable downloads should present themselves to the system** |

### The extras Kiku will actually use

| Extra | Why Kiku cares |
|---|---|
| `EXTRA_AUDIO_SOURCE` (**ParcelFileDescriptor**) + `EXTRA_AUDIO_SOURCE_CHANNEL_COUNT` / `_ENCODING` / `_SAMPLING_RATE` | Feed already-captured PCM into a recogniser instead of the mic. Kiku's captured meeting audio can be handed to the **system** recogniser with no mic contention |
| `EXTRA_SEGMENTED_SESSION` | Segmented mode: results via `onSegmentResults(Bundle)`, terminated by `onEndOfSegmentedSession()`. *"The recognition session will end when and only when the audio is closed"* — a live meeting becomes a stream of segments |
| `EXTRA_REQUEST_WORD_TIMING`, `EXTRA_REQUEST_WORD_CONFIDENCE` | **Word timestamps and per-word confidence** — the thing Parakeet/Phonon/Qwen3-ASR cannot give. If the system recogniser supports it, `openoats/v1` gets real word times |
| `EXTRA_BIASING_STRINGS`, `EXTRA_ENABLE_BIASING_DEVICE_CONTEXT` | Hotword biasing — enrolled participant names and glossary terms, for free, through the platform |
| `EXTRA_ENABLE_FORMATTING` (`quality` \| `latency`) | Punctuation/casing strategy; each result list carries **[formatted, raw]** in that order |
| `EXTRA_ENABLE_LANGUAGE_DETECTION`, `EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES`, `EXTRA_ENABLE_LANGUAGE_SWITCH` (`high_precision` \| `balanced` \| `quick_response`) | Multilingual meetings |
| `EXTRA_PREFER_OFFLINE` | Ask for the offline engine; **the platform does not promise the recogniser honours it**, so it is a preference, never a guarantee |
| `EXTRA_MASK_OFFENSIVE_WORDS` | **Defaults to `true`** — a meeting transcript must set it `false` or real speech gets asterisks |
| `EXTRA_PARTIAL_RESULTS`, `EXTRA_MAX_RESULTS`, `EXTRA_LANGUAGE`, `EXTRA_LANGUAGE_MODEL` (required) | Live transcript behaviour |

**Two design consequences.** First, Kiku ships its own `RecognitionService` so its on-device ASR is usable by
the whole system (keyboard dictation, other apps) — the strongest possible statement of ADR-0001, and a
legitimate reason for a user to keep the app installed. Second, the *system* recogniser becomes a
zero-configuration backend in the model gateway: no key, no download, and on a device with an offline engine
it satisfies the on-device rule. Both directions use the same `AsrSlot`.

## Shizuku (the Privileged tier)

| Contract | Detail |
|---|---|
| Dependency | `dev.rikka.shizuku:api` + `dev.rikka.shizuku:provider` (Maven Central) |
| Manifest | `<provider android:name="rikka.shizuku.ShizukuProvider" android:authorities="${applicationId}.shizuku" android:permission="android.permission.INTERACT_ACROSS_USERS_FULL" …/>` — the permission is what stops other apps reading it |
| Binder | `Shizuku.addBinderReceivedListener` / `addBinderDeadListener`; **any call with a dead binder throws `IllegalStateException`**, so every entry point checks liveness first |
| User service | `Shizuku.UserServiceArgs(ComponentName)` with `daemon(false)`, `processNameSuffix(…)`, `version(N)`; **a version mismatch starts a new service and calls `destroy()` on the old**, and the `tag` decides whether the existing service is reused |
| Sui | `Sui.init(packageName)` once per process; cheaper than Shizuku's ContentProvider initialisation |
| Reality check (from ShizuCallRecorder) | hidden-API dependent, OEM-brittle, and users must re-arm after every reboot. It is an **opt-in tier**, never the default |

## Names: contacts and calendar

Speaker identification needs a name to attach. Sources, in the priority ADR-0021 fixes:

1. the reader types it, or renames a cluster, during the meeting;
2. **`CalendarContract` attendees** of the meeting being recorded — no new permission, already used by ADR-0017;
3. **`ContactsContract` via `READ_CONTACTS`** (optional, asked for only when the user first names a person);
4. an **enrolled voiceprint** match;
5. otherwise `Speaker 2`.

`READ_CONTACTS` is a sensitive permission and must never be required: the app is fully usable with none of it.

## Platform changes that bite

| Change | Effect on Kiku |
|---|---|
| **16 KB memory pages** (Android 15 support, Android 16 compatibility mode + dialog) | Every native library must be 16 KB aligned: llama.cpp, sherpa-onnx, LiteRT, and any QNN libraries. ShizuCallRecorder hit this; Phonon-2 ships 16 KB-aligned libs deliberately. Build with a current NDK and verify with `check_elf_alignment.sh` |
| **JobScheduler quota** (Android 16) | *"jobs that are executing concurrently with a foreground service will adhere to the job runtime quota"*. Do not assume `WorkManager` gets a free pass because a FGS is running |
| **Ordered broadcast priority no longer global** (Android 16) | Kiku uses no ordered broadcasts; recorded so nobody adds one |
| **Intent redirection hardening** (Android 16) | `removeLaunchSecurityProtection()` only where genuinely needed; Kiku should need it nowhere |
| **`announceForAccessibility` deprecated** (Android 16) | Live-transcript updates use `liveRegion` semantics, not announcements |

## What must be verified on a device, and how

`scripts/probe-device-contracts.sh` runs the automatable probes through `DeviceContractTest`, renders this table,
and exits non-zero only when a documented behaviour is **contradicted** (a refusal that the docs promise is a
PASS). Verdicts: `PASS` reproduced · `FAIL` contradicted on this device · `SKIP` not testable, reason given ·
`NEEDS-TAP` needs one human interaction, which the script drives.

| # | Question | Probe | Automatic? |
|---|---|---|---|
| 1 | Does audio-only `AudioPlaybackCapture` survive screen lock? | `playback-lock` (guided) | NEEDS-TAP — the script locks the screen and reads `KikuCapture` markers |
| 2 | Can a `microphone` FGS start from the background, or is it refused as documented? | `mic-fgs-background` | yes |
| 3 | Is there an on-device recogniser, and which services are installed? | `recognizer` | yes |
| 4 | Does the recogniser accept `EXTRA_AUDIO_SOURCE` and return `EXTRA_REQUEST_WORD_TIMING`? | `word-timing` | yes, once a fixture is pushed to `scripts/probe-fixtures/probe.wav` |
| 5 | Is Kiku's own `RecognitionService` discoverable, with meta-data? | `own-recognition-service` | yes |
| 6 | Are all shipped `.so` files 16 KB aligned? | `alignment` | yes — the script parses ELF `PT_LOAD` `p_align` straight out of the APK |
| — | Are the store's filesystem assumptions true (atomic rename, digest sensitivity, free space)? | `storage` | yes |
| — | What is this device, exactly? | `platform` | yes |

Two probes exist so the table can never silently omit a question: `playback-lock` stays `NEEDS-TAP` until a
human grants the projection, and `own-recognition-service` asserts the declared component, binding permission and
XML metadata once Kiku ships the service.

### The capture layer's logging contract

Probe 1 is only answerable from the capture layer's own diagnostics, so those markers are part of the contract,
not a debugging nicety (and they follow the exhaustive-diagnostics pattern
[eg2-transcribe's analysis](../research/eg2-transcribe-analysis.md) recommends):

```
KikuCapture: playback=STARTED usage=USAGE_MEDIA uids=10234
KikuCapture: rms=-23.1dB t=12.0s
KikuCapture: playback=STOPPED reason=projection-stopped elapsed=41.2s
```

Without `playback=STOPPED` the script cannot distinguish "capture survived the lock" from "the capture layer was
never running", so a missing marker is reported as `NEEDS-TAP`, never as a pass.
