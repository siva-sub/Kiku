<p align="center"><img src="docs/images/kiku.png" width="100" alt="Kiku cat and speech bubble"></p>
<h1 align="center">Kiku</h1>
<p align="center"><strong>Record a meeting. Follow the conversation. Fix the transcript in place.</strong></p>
<p align="center">Android 12+ · arm64 · English, Mandarin, Malay and Tamil</p>
<p align="center"><a href="docs/BUILD.md">Build</a> · <a href="docs/GUIDE.md">User guide</a> · <a href="docs/ARCHITECTURE.md">Architecture</a> · <a href="docs/BENCHMARKS.md">Benchmarks</a> · <a href="docs/MODELS.md">Model credits</a></p>

Kiku is an offline-first Android meeting recorder. Follow live captions, tap a line to correct it, then replay just those words or drag the waveform to fix their timing. Your audio stays on your phone unless you choose to share it or approve online transcription.

| Live captions | Inline editing | Library | Notes |
|:---:|:---:|:---:|:---:|
| ![Overlap and a live draft](docs/images/live.png) | ![Waveform and timing handles](docs/images/transcript.png) | ![Meetings and filters](docs/images/sessions.png) | ![Personal notes and summary versions](docs/images/notes.png) |

*Phone screenshots with fictional meetings. The editor image shows the transcript pane.*

## What you can do

- Record or queue audio files. Search by speaker, date or tag and export audio, text or captions.
- Review simultaneous voices on separate timelines. Correct a name once or across the meeting. Saving a voice profile requires permission.
- Re-transcribe without losing an earlier version. Keep personal notes separate from optional summaries, titles, tags and answers with citations.

## How speech becomes a transcript

```mermaid
flowchart LR
    A[Mic or playback] --> B[Speech detection]
    B --> C[Live multilingual draft]
    B --> D[Language and overlap checks]
    D --> E[Specialist recognition per voice]
    E --> F[Speaker matching]
    C -. provisional .-> G[Editable transcript]
    F --> G
```

The first words can appear before language selection and speaker checks finish. Kiku replays the buffered audio for the final pass. If it cannot separate voices reliably, it marks mixed audio rather than inventing a speaker.

## Get started

With JDK 21 and Android SDK 36 on Linux, set `ANDROID_HOME` and run:

```sh
./scripts/fetch-sherpa.sh
./gradlew :app:assembleDebug
```

This builds the app **without bundled weights**. Choose compatible models in Settings, or [build a private offline edition](docs/BUILD.md#offline-editions) from licensed files. No API key is required for local use.

## Thanks

Kiku builds on sherpa-onnx, ONNX Runtime, llama.cpp and the work of the VoxNexus, Scicom, Silero, SpeechBrain, CAM++, DiariZen, FunASR, Qwen and Gemma teams, among others. See the [full credits and model terms](docs/MODELS.md).

[AGPL-3.0 source](LICENSE) · [Contributing](CONTRIBUTING.md) · [Privacy and security](SECURITY.md)
