# One runtime per job: sherpa-onnx for speech, LiteRT where a device accelerator exists, llama.cpp for text

Three runtimes is uncomfortable. Four would be unjustifiable. The split below is the smallest set that
covers what actually is optimised for ARM64 Android, and each choice is evidence-backed in
[research/on-device-models.md](../research/on-device-models.md).

## Decision

| Job | Runtime | Why not the others |
|---|---|---|
| VAD, streaming ASR, streaming diarization | **sherpa-onnx** (`onnxruntime`, arm64 prebuilts, Kotlin API) | LiteRT has no streaming ASR models at all ("none of the models supported currently are streaming models"); llama.cpp is not a speech runtime |
| Offline diarization, per-SoC accelerated ASR | **LiteRT** (`CompiledModel`) | XNNPACK + KleidiAI reaches Arm SME2 automatically; first-party NPU delegates for Tensor G-series, Snapdragon HTP and MediaTek, with per-SoC pre-compiled artefacts published |
| Notes LLM, embeddings, grammar sampling | **llama.cpp** (ggml) | GGUF breadth, grammar-constrained decoding, `GGML_CPU_ALL_VARIANTS` + `GGML_CPU_KLEIDIAI` + weight repacking — proven in Yomu on arm64 Android |

## Considered Options

- **sherpa-onnx everywhere.** Rejected: it cannot use the NPU paths that are the entire point of LiteRT on
  a Pixel or a Snapdragon, and its LLM story is a side feature.
- **LiteRT everywhere.** Rejected: no true streaming ASR, which the live transcript and the suggestions
  trigger both depend on.
- **llama.cpp everywhere.** Rejected: it is not a speech runtime, and the ggml ASR "GGUF" files that float
  around Hugging Face are one app's private container format, not a portable one.
- **Three runtimes, one per job. (Chosen.)**

## Consequences

- Three native dependencies to build, keep in sync and keep out of the APK's 16 KB-page-alignment trouble.
- The `ml/` module is the only place that knows about runtimes; `pipeline/` speaks slot interfaces.
- A runtime change is a measurement ([AGENTS.md](../../AGENTS.md)), not a refactor.
- Because LiteRT's per-SoC artefacts are chosen at download time, the catalogue needs a device-profile field
  (`soc_model`, `soc_manufacturer`) in the deliverable gate.

## Amendment: how sherpa-onnx is actually consumed

No Maven group exists for sherpa-onnx (Maven Central has nothing under `com.k2-fsa`, `com.k2fsa` or
`io.github.k2-fsa`), and JitPack cannot build the current release — v2.0.0 reports `Error` there, and versions
`v1.12.33`–`v1.12.36` failed too. Depending on someone else's build service is not a pin, so the runtime is
**vendored from the release asset**:

- `scripts/fetch-sherpa.sh` downloads `sherpa-onnx-static-link-onnxruntime-2.0.0.aar` and **refuses to install it
  unless the sha256 matches `59366e37cf2760b419e895d2872aa1664027fd721f6e4c827cdb0e805088fcbe`** (the digest
  GitHub publishes for that asset), then writes a minimal POM into `ml/libs/m2/` so Gradle resolves it as a
  normal coordinate.
- The AAR is **not committed** (37 MB), and `ml/libs/` is gitignored; CI runs the script before building.
- The static-link variant is chosen because it bundles ONNX Runtime inside `libsherpa-onnx-jni.so`: no separate
  `onnxruntime-android` dependency, and therefore no chance of two ORT versions on the class path.
- The AAR carries **arm64-v8a only**, which is why the project's ABI filter is arm64 in CI and why x86_64
  emulator runs are not a supported test path for ASR.
