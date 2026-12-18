# Qwen3-ASR is a dictation model, not a meeting model

## Context

Qwen3-ASR (Apache-2.0, 30 languages + 22 dialects, 845 k downloads) is the strongest open small ASR family
by reputation, and it has real ARM implementations: an official `ggml-org` GGUF, an ONNX export with the most
thorough public experiment log of any ASR model, a Google `litert-community` Android sample, two Snapdragon
QNN ports, and a shipping Android dictation app that recommends the 0.6B at 690 MB.

The only same-harness meeting measurement available says it falls apart there: LibriSpeech test-other 4.42 %
→ **AMI SDM 48.48 %** for 0.6B, 3.79 % → **45.05 %** for 1.7B, an 11–12× degradation
([research/qwen3-asr.md](../research/qwen3-asr.md)).

## Decision

1. **Qwen3-ASR does not enter the `FINAL_ASR` slot.** `Parakeet Ultra int8` and `Phonon-2` keep it.
2. **It is catalogued as `MULTILINGUAL_ASR`, Experimental**, for a possible future multilingual or dictation
   mode — route **GGUF via `transcribe.cpp`**, ~690 MB, the only path with a shipping Android arm64 app.
   Not the ONNX int4 build (2.0 GB), not the LiteRT 1.7B (2.6 GB), not the QNN ports (self-declared
   experimental).
3. **`Qwen3-ForcedAligner-0.6B` is not adopted.** Word timestamps for `openoats/v1` continue to come from VAD
   segment boundaries ([ADR-0004](0004-two-pass-transcription.md)); a second 0.6B model that cannot be
   resident alongside the ASR is not affordable.
4. **Kiku's benchmark rig owns the final word.** The AMI number is one developer's harness with no VAD and no
   speaker handling. Before any catalogue change, the same AMI fixture runs through Parakeet Ultra,
   Phonon-2 and Qwen3-ASR-0.6B-GGUF on the reference phone.

## Why not simply "the bigger model wins"

Because the failure is not size-shaped. The 1.7B is only 3 points better than the 0.6B on AMI (45.05 vs
48.48) while being four times larger and 2× slower — the degradation is in the **domain**, not the capacity.
A meeting model needs far-field, overlapping, multi-speaker robustness; Qwen3-ASR was trained toward
short-utterance dictation and its own card reports no meeting benchmark at all.

## Considered Options

- **Adopt Qwen3-ASR 0.6B GGUF as FINAL_ASR** (690 MB, one runtime fewer than sherpa+llama.cpp). Rejected: 11×
  degradation on the exact audio class Kiku exists for, plus no timestamps without a second model.
- **Adopt the 1.7B for accuracy.** Rejected: 4× the memory, 2× the time, and only 3 points better on AMI.
- **Adopt Fun-ASR-Nano instead for multilingual meetings.** Kept as the better multilingual *meeting* option
  on its published far-field numbers (5.79 %), but not adopted yet either — same re-measurement rule applies.
- **Ignore Qwen3-ASR entirely.** Rejected: it is the best-documented small ASR on ARM and the correct choice
  for dictation; recording it with a precise reason is more useful than pretending it was never considered.

## Consequences

- The catalogue gains a `MULTILINGUAL_ASR` slot that ships **nothing** until a multilingual mode is a real
  feature; an empty slot is honest, a speculative 690 MB download is not.
- If a multilingual mode is built, `ml/` gains a ggml speech runtime (`transcribe.cpp`, MIT) alongside
  llama.cpp — a second native dependency, which is a real cost and why it waits for the feature.
- The reusable engineering findings from the ONNX experiment log — **fuse before quantizing** (−4.2 % time,
  zero WER cost, versus +0.59 pp WER the other way), **never an FP16 encoder for a CPU kernel** (+8.7 %
  overhead), **int8 damages more than int4** — become rules for every future deliverable, not just this one.
