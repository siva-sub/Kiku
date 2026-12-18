# How Kiku follows a meeting

A live caption has two jobs that compete for time: show the first words quickly, then get the words, timing and speaker right. Kiku separates those jobs. Both passes read the same sample clock. The speaker pass can take longer without blocking the microphone or inventing timestamps.

## One clock, two passes

1. **Capture.** The foreground service receives the microphone and, where Android and the source allow it, playback audio. A 16 kHz PCM tape keeps sample positions stable. Silero V5 examines 256 ms blocks. The app can prepare the likely decoder on the Now screen without recording.
2. **Draft.** If the regular decoder is still blank, a temporary regional decoder can try a first draft after 512 ms of voiced audio. This is an eligibility threshold, not a latency promise. A draft can change.
3. **Route.** Once there is enough speech for a language vote (normally at least 1.5 s), ECAPA helps select English or Mandarin VoxNexus, or Scicom for Malay, Tamil and mixed speech. AmberNet can check the vote. The selected language is a hint, not a permanent lock on Auto.
4. **Resolve turns.** A buffered worker checks the endpoint and commits in sample order. pyannote proposes speaker activity. DiariZen rechecks disputed spans instead of running on every block. A handoff gets chronological rows. A plausible collision can trigger Conv-TasNet, with a SepFormer fallback, and independent decoding of the two signals. Unresolved collisions keep a mixed row.
5. **Attribute and save.** CAM++ embeddings help group speakers. A temporary speaker label is not enrollment. Persisting a voice for future meetings requires consent. A guarded SenseVoice pass can improve Mandarin finals. The original audio remains available for replay, correction and new transcript versions.

| Question | Where to start reading |
| --- | --- |
| What is an utterance, stream or model slot? | [Core types](../core/src/main/java/com/kiku/core) |
| Which decoder runs, and in what order? | [Specialist routing](../pipeline/src/main/java/com/kiku/pipeline/asr/SpecialistAsr.kt) and [buffered worker](../pipeline/src/main/java/com/kiku/pipeline/asr/BufferedSpeechWorker.kt) |
| What runs on the device? | [Android ML adapters](../ml/src) and [model inventory](MODELS.md) |
| How are human edits applied? | [Inline editor](../app/src/main/kotlin/com/kiku/app/ui/session/InlineTurnEditor.kt) and [meeting editor](../pipeline/src/main/java/com/kiku/pipeline/session/MeetingEditor.kt) |
| What crosses a network boundary? | [Provider adapters](../pipeline/src/main/java/com/kiku/pipeline/gateway) and [privacy policy](../SECURITY.md) |

## After the meeting

Personal notes and generated summaries have separate histories. Speech and text providers are selected independently. The Speech edition supports lexical search; Full adds local Qwen generation and EmbeddingGemma retrieval through llama.cpp. Archived, trashed and unfinished meetings stay out of general AI retrieval.

The optional audio check uses YAMNet for sound events and emotion2vec+ for vocal cues. It reads the audio rather than asking a language model to infer a mood from the words. Treat these suggestions as uncertain, never as diagnoses.

[User guide](GUIDE.md) · [Measured timing](BENCHMARKS.md) · [Design decisions](adr)
