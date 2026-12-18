# Model credits and redistribution

Kiku’s [AGPL-3.0 licence](adr/0015-kiku-is-agpl-open-source.md) covers its source code. The public
repository lists model files and their checksums. It does not include the weights or grant rights to them.

**Keep both bundled APKs private and for noncommercial evaluation only.** Obtain each model under
its own terms. Do not publish either APK or mirror the weights. Turning a feature off leaves its files
in the APK. Before any public release, resolve the conditions below or remove the affected files,
and include all required licence texts, copyright notices, credits and descriptions of changes.

[The packager](../scripts/package_offline.py) selects a subset of the [catalogue](../catalogue/models.json)
and adds the locally prepared files below. Kiku Speech (`speech`) contains 32 distinct model assets.
Kiku Offline (`full`) contains 34: the same files plus two text models. These counts include labels,
configuration, tokens and the classification head. Identical Scicom files count once.

The model catalogue distinguishes continuous meeting recognition (`LIVE_ASR` and `FINAL_ASR`) from
the `DICTATION` slot for post-recognition cleanup. It is not an extra required download.

## Speech recognition and language detection · both editions

| Model and source | What Kiku uses | Terms |
| --- | --- | --- |
| VoxNexus ASR v1: [English 24M](https://huggingface.co/voxnexusai/VoxNexus-ASR-en-24M-v1) and [Mandarin 28M](https://huggingface.co/voxnexusai/VoxNexus-ASR-zh-28M-v1) | Streaming INT8 ONNX transducers and tokens for live speech. | Powered by VoxNexus. Gated VoxNexus ASR Community License 1.0. [Register before commercial use](https://www.voxnexus.ai/community-license/register); confirm bundling rights separately. |
| [Scicom International Tiny Malaysian STT Transducer](https://huggingface.co/Scicom-intl/Tiny-Malaysian-STT-Transducer/tree/2468e86fe1110cf9ce546ec97a5923b30db9183e) | INT8 ONNX, 640 ms streaming for multilingual drafts and offline v6 for final passes, including Malay, Tamil and mixed speech. | Apache-2.0 |
| [Kroko ASR XL English Offline](https://huggingface.co/Banafo/Kroko-ASR-XL-EN-Offline) | Optional English final check. Banafo’s mixed-precision ONNX transducer and tokens. | Speech recognition by Kroko.ai. © 2026 Banafo EOOD. Gated [Community Model License 2.1](https://huggingface.co/Banafo/Kroko-ASR-XL-EN-Offline/blob/ed4e1293ec57ee878b493420f63d92fca5d4d998/LICENSE-2.1.txt). Check registration and §3.7: explicit acceptance before access, with version and date recorded. No standalone mirroring. |
| [SenseVoiceSmall](https://huggingface.co/FunAudioLLM/SenseVoiceSmall/blob/4fc3c8672be577c524b60dc91b119a70f164ded1/README.md) by FunAudioLLM, Alibaba Group | Mandarin final check with [csukuangfj’s sherpa-onnx INT8 export](https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/blob/2365baeacb507f821a0c8120fcee3d484dba7a07/README.md) and tokens. | FunASR Model License 1.1 (see below). |
| [SpeechBrain VoxLingua107 ECAPA](https://huggingface.co/speechbrain/lang-id-voxlingua107-ecapa) | Live language detection. [doanhlt’s INT8 ONNX export](https://huggingface.co/doanhlt/cabin-lid-ecapa-voxlingua107-onnx/tree/44f3fb4facf01d97d1c3342807eaf15150b271d2) and labels. | Apache-2.0 |
| [NVIDIA NeMo AmberNet](https://catalog.ngc.nvidia.com/orgs/nvidia/teams/nemo/models/langid_ambernet) | Second language check for uncertain speech. Kiku repacks [surogate’s ONNX export](https://huggingface.co/surogate/ambernet-langid/tree/3b7b3fbfcc51753745f1d9abd107c9530c391d5b) with 8-bit weights (W8). The APK keeps the 107 labels but omits the catalogue’s FP32 graph. | [NVIDIA NGC Terms of Use](https://ngc.nvidia.com/legal/terms). Redistribution of the converted weights is unresolved. |

## Voices and overlapping speech · both editions

| Model and source | What Kiku uses | Terms |
| --- | --- | --- |
| [Silero VAD v5](https://github.com/snakers4/silero-vad) | [soniqo’s ONNX version](https://huggingface.co/soniqo/Silero-VAD-v5-ONNX/tree/23bcfdd8febd30b8da793514290f42f1a08c18e1) detects speech boundaries. | MIT |
| [3D-Speaker CAM++, Chinese–English](https://modelscope.cn/models/iic/speech_campplus_sv_zh_en_16k-common_advanced) by iic | [csukuangfj’s sherpa-onnx export](https://huggingface.co/csukuangfj/speaker-embedding-models/tree/7829dca2f727a909e19d85983779c16db91a8f98) produces 192-dimensional voice embeddings for speaker matching. | The catalogue lists Apache-2.0 for the original. Verify the exact export’s terms before redistribution. |
| [pyannote segmentation 3.0](https://huggingface.co/pyannote/segmentation-3.0) | [onnx-community’s full-context graph](https://huggingface.co/onnx-community/pyannote-segmentation-3.0/tree/733a93b6473d019a773298e08cefa686894b1854) detects overlapping voices. | MIT. Access to the original checkpoint is gated. |
| [DiariZen WavLM Large S80 MD v2](https://huggingface.co/BUT-FIT/diarizen-wavlm-large-s80-md-v2/blob/027b3e221b9d81dce2be794084f1dbd3ba2da403/README.md) by BUT Speech@FIT, Jiangyu Han et al. | Speaker timing and overlap. Kiku exported only the segmentation model to ONNX with dynamic INT8 projection weights. | [CC BY-NC 4.0](https://creativecommons.org/licenses/by-nc/4.0/). Noncommercial only. Excluded by the [general release policy](adr/0012-licence-policy.md). |
| [Joris Cosentino’s Conv-TasNet Libri2Mix clean 16 kHz](https://huggingface.co/JorisCos/ConvTasNet_Libri2Mix_sepclean_16k/blob/e1ef95ab7a037950f3a606b9a56760cf94701d3d/README.md) | Short two-voice overlaps. Kiku converted [welcomyou’s ONNX graph](https://huggingface.co/welcomyou/convtasnet-libri2mix-16k-onnx/blob/da50e0fa7789356790994bc898290134fef5d42d/README.md) to W8. | The original notice says [CC BY-SA 3.0](https://creativecommons.org/licenses/by-sa/3.0/); its metadata and the export say [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). Confirm the applicable version, credit the authors, identify changes and honour ShareAlike for the adaptation. |
| [SpeechBrain SepFormer WSJ0-2Mix](https://huggingface.co/speechbrain/sepformer-wsj02mix) | Fallback two-voice separation with [dellusional’s INT8 ONNX graph](https://huggingface.co/dellusional/sepformer-wsj02mix-int8-onnx/tree/183c54cd3d3b791a8acb7fc1defb83106865f26b). | Apache-2.0. The exporter did not retain the conversion script. |

## Playback checks · both editions

- [Google MediaPipe YAMNet v1](https://developers.google.com/edge/mediapipe/solutions/audio/audio_classifier) classifies sound events on a selected passage. Kiku uses the unmodified [AudioSet TFLite model](https://huggingface.co/litert-community/MediaPipe-AudioClassifier-YAMNet/blob/main/README.md) (Apache-2.0).
- [emotion2vec+ Base](https://huggingface.co/emotion2vec/emotion2vec_plus_base/blob/b318240bfe67db81a8c572ecb37ce9c3759b81c9/README.md) by Ziyang Ma et al. estimates vocal expression, not a speaker’s mental state. Kiku applied dynamic INT8 quantization to the projection weights in [pankotaro’s ONNX export](https://huggingface.co/pankotaro/emotion2vec-plus-base-onnx/blob/334d4376993c381f059cc36d2c6ed05cbfec5ca1/README.md) and kept the supplied nine-class JSON head.

The [FunASR Model License 1.1](https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE) applies to both SenseVoiceSmall and emotion2vec+ Base.
It allows sharing subject to its terms, including crediting sources and authors and retaining model names.
Review §3 (“for reference and learning purposes only”) and each export’s terms before public distribution.

## Local text models · Kiku Offline only

- [Qwen3.5-0.8B](https://huggingface.co/Qwen/Qwen3.5-0.8B) by the Qwen Team, Alibaba Cloud. [Unsloth’s Q4_K_M GGUF](https://huggingface.co/unsloth/Qwen3.5-0.8B-GGUF/tree/6ab461498e2023f6e3c1baea90a8f0fe38ab64d0) generates notes and chat replies. Apache-2.0.
- [EmbeddingGemma 2](https://huggingface.co/google/embeddinggemma-2) by Google DeepMind. [ggml-org’s Q8_0 GGUF](https://huggingface.co/ggml-org/embeddinggemma-2-GGUF/tree/58faf90940886df2d62be555c8765d00dac362c5) embeds text for semantic search. Apache-2.0. Kiku Speech uses keyword search.

## Runtimes

[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache-2.0) runs speech recognition and speaker embeddings.
[Microsoft ONNX Runtime](https://github.com/microsoft/onnxruntime) (MIT) runs specialist graphs, and [Google LiteRT](https://github.com/google-ai-edge/LiteRT)
(Apache-2.0) runs YAMNet. Kiku Offline uses [llama.cpp](https://github.com/ggml-org/llama.cpp) (MIT) for both GGUF files.
[Google ML Kit summarization](https://developers.google.com/ml-kit/genai/summarization/android) depends on device support; its system model is not bundled.
