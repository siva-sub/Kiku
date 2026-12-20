"""The public APK may contain only the reviewed weights and the original licence notices."""
import hashlib
import zipfile

import pytest

import package_public as kiku


def test_release_profile():
    assets = kiku.assets()
    assert len(assets) == 10
    assert sum(a["size"] for a in assets.values()) == 839_190_378
    assert hashlib.sha256("".join(sorted(assets)).encode()).hexdigest() == (
        "eff8e2621270f96d11efcf93700668e13212a80e7d0653a6f1d81badbd913bef"
    )
    assert set(a["licence"] for a in assets.values()) == {"Apache-2.0", "CC-BY-4.0", "MIT"}


@pytest.mark.parametrize("fault", [None, "unexpected", "extra-on-disk", "corrupt", "notice", "native"])
def test_reject_extra_model_or_tampered_bytes(tmp_path, monkeypatch, fault):
    digest = hashlib.sha256(b"data").hexdigest()
    monkeypatch.setattr(kiku, "assets", lambda: {digest: {"size": 4}})
    apk = tmp_path / "Kiku.apk"
    with zipfile.ZipFile(apk, "w") as z:
        if fault != "native":
            z.writestr("lib/arm64-v8a/libkiku_llm.so", b"test")
        z.writestr(f"assets/kiku/{digest}.bin", b"data" if fault != "corrupt" else b"fake")
        if fault == "unexpected":
            z.writestr("assets/kiku/extra.bin", b"private")
        if fault == "extra-on-disk":
            z.writestr("assets/environment/bonus.onnx", b"model")
        for name, body in kiku.notices().items():
            z.writestr("assets/" + name, body if fault != "notice" else b"bad")
    if fault is None:
        kiku.verify(apk)
    else:
        with pytest.raises(ValueError):
            kiku.verify(apk)
