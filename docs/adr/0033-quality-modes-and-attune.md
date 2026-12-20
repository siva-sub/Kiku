# Keep capture reversible and reserve large models for explicit local work

## Decision

For private Full builds amend ADR-0012, ADR-0027 and ADR-0032. Include marked, pinned offline audio graphs. Require explicit consent to use research-only separation. No automatic downloads, new providers or changes to sharing. Keep the original tapes, recording and remote channel. A derived WAV is not a replacement recording.

- Live noise suppression still uses DPDFNet2. A one-start Personal mic choice replaces the regular local filter with NearField and never persists. Discard degraded personal audio, even if the fallback alone is playable.
- For saved audio, run FRCRN on the original, retain only the hop-aligned center of each window and publish the exact-length result separately after a clean end. Preserve the existing choice on error. Playback and on-device transcript versions have separate choices; external reruns can send only the original after approval.
- With fast separation enabled, eligible simultaneous 0.5–4 s spans may use FLA before Conv-TasNet and SepFormer. Require the separate research switch. Preserve the pair and timing guards and ASR verification. No biometric use of separated FLA output. Keep one separator session at a time.
- The private specialist pack replaces the E2B file with Attune E4B v2 for local notes and library chat, after import. Keep native schema/grammar, explicit BOS, no thought prefix, no adapter, finite deadlines and memory admission. Preserve the standard local option, live suggestion engine, user-selected remote routes and review-only corrections. Post-failure cache retirement allows a fresh attempt.

## Evidence and costs

On eight synthetic meetings, Attune kept 30/32 fields and six usable notes, versus 29 and five for an earlier E2B QAT test. Two Attune cases ran on Linux and six on Android. On the historical 16-question strict test, Attune passed all 16 and E2B 12. This is a small screen, not a matched comparison against a previous APK. One Attune owner was unsupported. On a 16 GB-class ARM phone, the six extra notes took a median 22.3 s at 1,024 context, peaking at 5,137 MiB process RSS. One real native 8,192-context short notes prompt took 45.9 s.

The original four 4 s public mixtures gave median +12.62 dB SI-SDR improvement for FLA versus +11.57 for Conv-TasNet on host. Quantizing MossFormer2 Linear weights did not make it interactive. On one phone clip the FRCRN export needed 8.70 s after load. NearField suppressed distant voices in earlier tests. These costs and errors rule out automatic promotion of the offline filters. See the [setup guide](../reversible-cleanup.md), [pinned manifest](../../catalogue/specialists.json) and [terms](../../scripts/licenses/quality/quality-notices.txt).
