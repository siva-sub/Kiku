# Privacy and security

Record only with permission. Audio, transcripts and speaker labels can identify people even without names.

- Local speech needs no provider key. An online speech service receives audio only when selected and approved for the recording. Text assistance is a separate choice and may send meeting text. Review the provider’s retention terms first.
- Recordings and transcripts use Android app-private storage. That is not a promise of end-to-end encryption. Provider keys use Android Keystore-backed protection. Exported copies are under your control.
- Voice profiles require consent. A speaker match is a suggestion, not proof of identity. Privileged capture is optional; only grant access you understand.

## Reporting a vulnerability

Use GitHub’s private vulnerability reporting feature if available, or contact the maintainer privately. Send reproduction steps with fictional data, never tokens, meetings, voiceprints or raw device logs. If you exposed a key, revoke it immediately, then remove it from affected files and history.

## Before publishing

- Stage only reviewed source. Run `bash scripts/check-secrets.sh` on Linux x86-64. The check inspects the Git **index**, not your whole disk or old commits. A clean scan is not proof that no secret exists.
- Inspect screenshots, archives and commit identities. Use a GitHub no-reply address. Enable GitHub secret scanning and push protection where available.
- Never push a private development history or a model cache. The bundled previews include restricted models. See [model terms](docs/MODELS.md).
