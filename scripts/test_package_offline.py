import hashlib
import zipfile
from pathlib import Path

import pytest

import package_offline as offline


def test_android_brand_is_independent_of_model_source():
    module = Path(__file__).resolve().parents[1] / "app"
    manifest = (module / "src/main/AndroidManifest.xml").read_text()
    assert 'android:label="${kikuLabel}"' in manifest
    labels = [line.strip() for line in (module / "build.gradle.kts").read_text().splitlines()
              if 'manifestPlaceholders["kikuLabel"]' in line]
    assert labels == ['manifestPlaceholders["kikuLabel"] = "Kiku"']

def test_only_full_includes_the_q4_embedding_and_never_the_downloadable_q8():
    def embeddings(full):
        return {k: v for k, v in offline.pins(full).items() if k.startswith("notes/embeddinggemma")}

    assert embeddings(False) == {}
    assert embeddings(True) == {
        "notes/embeddinggemma-2.Q4_K_M.gguf": (
            "b4cbc2f1035be555f2a98fdf93fe707d5cca75c8b94a30841199ca6de2f465bb", 181_694_752),
    }


@pytest.mark.parametrize("full,count,size", [(False, 32, 899_069_504), (True, 34, 1_613_281_376)])
def test_both_editions_include_only_the_pinned_playback_models(full, count, size):
    pins = offline.pins(full)
    assert {name: pin for name, pin in pins.items() if name.startswith(("aed/", "ser/"))} == {
        "aed/yamnet.tflite": (
            "4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf", 4_126_810),
        "ser/emotion2vec/emotion2vec-dynamic.onnx": (
            "27387c435c0b73794b50821a9cd76bbf10dabf74da36a3325c2aa22a7cf4a245", 117_818_985),
        "ser/emotion2vec/emotion2vec_head.json": (
            "69666ff0d2873f016f5a8187b685e32a2c419130876bf97b069c981c44cfe02c", 128_472),
    }
    physical = dict(pins.values())
    assert len(physical) == count and sum(physical.values()) == size


@pytest.mark.parametrize("full", [False, True])
def test_only_the_verified_diarizen_conversion_is_bundled(full):
    assets = offline.pins(full)
    assert {name: pin for name, pin in assets.items() if name.startswith("diarizen/")} == {
        "diarizen/segment-int8.onnx": (
            "85ea7339fde270aa7ae736de4ff55cf64e81dccadef6bd588e57d85ede343fa7", 109_386_067),
    }


@pytest.mark.parametrize("full", [False, True])
def test_only_verified_sensevoice_int8_and_vocabulary_are_bundled(full):
    assert {name: pin for name, pin in offline.pins(full).items() if name.startswith("sensevoice/")} == {
        "sensevoice/int8/model.int8.onnx": (
            "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51", 239_233_841),
        "sensevoice/int8/tokens.txt": (
            "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc", 315_894),
    }


@pytest.mark.parametrize("edition", ["speech", "full"])
def test_staging_includes_attribution_and_verify_rejects_missing_or_modified_notices(
        edition, tmp_path, monkeypatch, capsys):
    licence = tmp_path / "kroko/LICENSE-2.1.txt"
    licence.parent.mkdir()
    licence.write_bytes(b"test licence")
    monkeypatch.setattr(offline, "LICENSE", hashlib.sha256(licence.read_bytes()).hexdigest())
    monkeypatch.setattr(offline, "pins", lambda full: {})
    offline.stage(tmp_path, edition)
    staged = Path(capsys.readouterr().out.strip())
    notice = staged / "diarizen-notice.txt"
    text = notice.read_text(encoding="utf-8")
    assert "non-commercial" in text.lower()
    assert "BUT Speech@FIT" in text and "Jiangyu Han" in text
    assert "https://creativecommons.org/licenses/by-nc/4.0/" in text

    sense = (staged / "sensevoice-notice.txt").read_text(encoding="utf-8")
    assert "FunAudioLLM" in sense and "Alibaba Group" in sense and "csukuangfj" in sense
    assert "FunASR Model License v1.1" in sense
    assert "https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE" in sense
    assert "2365baeacb507f821a0c8120fcee3d484dba7a07" in sense
    assert "4fc3c8672be577c524b60dc91b119a70f164ded1" in sense

    yamnet = (staged / "yamnet-notice.txt").read_text(encoding="utf-8")
    assert "Google" in yamnet and "YAMNet" in yamnet and "Apache-2.0" in yamnet
    assert "https://storage.googleapis.com/mediapipe-models/audio_classifier/yamnet/float32/1/yamnet.tflite" in yamnet
    apache = (staged / "yamnet-license.txt").read_bytes()
    assert hashlib.sha256(apache).hexdigest() == "074e6e32c86a4c0ef8b3ed25b721ca23aca83df277cd88106ef7177c354615ff"

    emotion = (staged / "emotion2vec-notice.txt").read_text(encoding="utf-8")
    assert "emotion2vec+ Base" in emotion and "Ziyang Ma" in emotion
    assert "https://huggingface.co/emotion2vec/emotion2vec_plus_base" in emotion
    assert "pankotaro/emotion2vec-plus-base-onnx/tree/334d4376993c381f059cc36d2c6ed05cbfec5ca1" in emotion
    assert "Kiku" in emotion and "INT8" in emotion
    assert "FunASR Model License v1.1" in emotion
    assert "https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE" in emotion

    apk = tmp_path / f"{edition}.apk"
    notices = {
        "diarizen-notice.txt": "DiariZen", "sensevoice-notice.txt": "SenseVoice",
        "yamnet-notice.txt": "YAMNet", "yamnet-license.txt": "YAMNet", "emotion2vec-notice.txt": "emotion2vec",
    }

    def verify_with_notices(tamper=None, replacement=None):
        with zipfile.ZipFile(apk, "w") as package:
            package.write(staged / "kroko-license.txt", "assets/kroko-license.txt")
            if edition == "full":
                package.writestr("lib/arm64-v8a/libkiku_llm.so", b"test")
            for name in notices:
                content = replacement if name == tamper else (staged / name).read_bytes()
                if content is not None:
                    package.writestr(f"assets/{name}", content)
        offline.verify(apk, edition)

    verify_with_notices()
    for name, model in notices.items():
        for invalid in (b"changed", None):
            with pytest.raises(ValueError, match=model):
                verify_with_notices(name, invalid)
