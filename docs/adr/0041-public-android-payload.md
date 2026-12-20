# One Android installer, with a reviewed local model set

The GitHub release uses the package `com.kiku.app` and the label **Kiku**. It does not offer a
choice of editions. Internal build properties for previously distributed research packages preserve
those Android update paths. A package name or signing key cannot migrate existing app-private data.

## Decision

Amend ADR-0005 and ADR-0038 for the public installer. Use the two Scicom transducers without the
gated routing pack. Their streaming and final encoders differ but share the decoder, joiner and tokens.
Retain both speaker packs because enrolment and diarization need different leases on the same
WeSpeaker file. Include pyannote segmentation, Silero VAD, Qwen3.5-0.8B and the measured Q4
EmbeddingGemma 2 export. No hosted token, account or model download is needed to get started.

[Model credits](../MODELS.md) identify the sources. Ten physical files account for 839,190,378 bytes.
The [packager](../../scripts/package_public.py) checks a closed set of hashes, includes notices and
rechecks the APK. The Android pack list is tested independently. Start-up verifies and opens model
files in app-private storage. Model selection still depends on available memory.

The model distribution policy (ADR-0012) applies to every file in the package, whether its option
is enabled or not. No community-gated English verifier or restricted speech routing weights are
shipped. Results from experimental speech configurations do not establish accuracy for this one.
No on-device training is implied. The published Kiku teacher is a research checkpoint.

## Consequences

The larger installer trades network setup for storage and first-launch verification. Without a
specialist, the UI should not offer its consent flow or promise its output. Separation, recognition
and speaker labels remain fallible; phone audio depends on the source app and Android policy.
