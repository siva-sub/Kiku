import hashlib
import json
import re
import tempfile
import unittest
import zipfile
from pathlib import Path

from package_specialists import ROOT, put_parts, verify_prefix


class BundleTest(unittest.TestCase):
    def test_split_and_verify(self):
        with tempfile.TemporaryDirectory() as temp:
            source = Path(temp) / "x.bin"
            source.write_bytes(b"abcdefg")
            artifact = dict(id="a", filename="x.bin", size=7, sha256=hashlib.sha256(b"abcdefg").hexdigest())
            output = Path(temp) / "bundle.zip"
            with zipfile.ZipFile(output, "w") as archive:
                put_parts(archive, source, artifact, 3)
                archive.writestr("installer.apk", b"not a model")
            with zipfile.ZipFile(output) as archive:
                self.assertEqual(archive.namelist()[:3], ["models/a.0", "models/a.1", "models/a.2"])
                verify_prefix(archive, [artifact], 3)
                with self.assertRaises(ValueError):
                    verify_prefix(archive, [dict(artifact, sha256="00" * 32)], 3)
            source.write_bytes(b"abcdef!")
            with zipfile.ZipFile(output, "w") as archive, self.assertRaises(ValueError):
                put_parts(archive, source, artifact, 3)

    def test_app_pins_and_catalogue_must_match(self):
        catalogue = json.loads((ROOT / "catalogue/specialists.json").read_text())
        app = ROOT / "app/src/main/kotlin/com/kiku/app/specialists"
        manifest = (app / "SpecialistStore.kt").read_text()
        pattern = r'SpecialistPin[(]"([a-z0-9]+)", ([0-9]+)L,\s+"([0-9a-f]{64})"[)]'
        self.assertEqual(re.findall(pattern, manifest), [
            (c["id"], str(c["size"]), c["sha256"]) for c in catalogue["components"]
        ])
        self.assertEqual(catalogue["slice_bytes"], 512 * 1024 * 1024)

    def test_quality_release_pins_the_actual_models(self):
        import package_specialists as pack
        meta = json.loads((ROOT / "catalogue/specialists.json").read_text())
        quality = {p["id"]: p for p in meta["components"]}
        self.assertNotIn("gemma", quality)
        self.assertEqual(quality["attune"]["size"], 5163127712)
        self.assertEqual(set(pack.FOLDERS), set(quality))
        self.assertEqual(pack.INSTALLER, "Kiku-Full-0.1.3-arm64.apk")

    def test_compressed_asset_is_not_mappable(self):
        from package_specialists import verify_audio
        import io
        pin = {"filename": "filter.onnx", "size": 3, "sha256": hashlib.sha256(b"abc").hexdigest()}
        stream = io.BytesIO()
        with zipfile.ZipFile(stream, "w", compression=zipfile.ZIP_DEFLATED) as z:
            z.writestr("assets/environment/filter.onnx", b"abc")
        with zipfile.ZipFile(stream) as z, self.assertRaises(ValueError):
            verify_audio(z, [pin])

    def test_embedded_audio_requires_all_pinned_graphs(self):
        from package_specialists import verify_audio
        import io
        data = {"filename": "model.onnx", "size": 3, "sha256": hashlib.sha256(b"abc").hexdigest()}
        for payload in (None, b"xxx", b"abc"):
            stream = io.BytesIO()
            with zipfile.ZipFile(stream, "w") as z:
                if payload:
                    z.writestr("assets/environment/model.onnx", payload)
            with zipfile.ZipFile(stream) as z:
                if payload == b"abc":
                    verify_audio(z, [data])
                else:
                    with self.assertRaises(ValueError):
                        verify_audio(z, [data])
