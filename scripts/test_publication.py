"""Synthetic values only: never test a real credential, even if expired."""

from pathlib import Path
from tempfile import TemporaryDirectory
import subprocess
import unittest

import check_publication as gate


class PublicationTests(unittest.TestCase):
    def test_rejects_keys_including_in_tests_and_examples_without_echoing_them(self):
        for prefix, n in [("sk" + "-", 32), ("sk" + "_", 48), ("hf" + "_", 37), ("ghp" + "_", 36)]:
            credential = prefix + "A" * n
            for path in ("app/src/test/Example.kt", "README.md", "scripts/trial.sh"):
                findings = list(gate.inspect_file(path, credential.encode()))
                self.assertTrue(findings)
                self.assertNotIn(credential, str(findings))

    def test_secret_context_is_distinct_from_a_revision_or_model_digest(self):
        hex40 = "af09" * 10
        for key in ("api_key = ", "DEEPGRAM_API_KEY=", "Token ", "Authorization: Bearer ", "xi-api-key: "):
            self.assertTrue(list(gate.inspect_file("app/Test.kt", (key + hex40).encode())))
        for line in ("revision = " + hex40, "sha256 = " + "1" * 64,
                     "client.setKey(\"dummy-only\")", "Authorization: Bearer $apiKey"):
            self.assertEqual([], list(gate.inspect_file("x.kt", line.encode())))

    def test_no_private_material_and_no_arbitrary_binary_files(self):
        for path in (".env", "keys/dev.jks", "gradle.properties.local", "recording.wav",
                     "models/a.gguf", "app/live.apk", "x.aab", "secret.pem", "local.properties",
                     "app/build/trace.txt", "keys.json", "src/debug.log", ".kotlin/errors/out.txt"):
            self.assertTrue(list(gate.inspect_file(path, b"")), path)
        self.assertTrue(list(gate.inspect_file("safe.txt", b"\0private")))
        self.assertTrue(list(gate.inspect_file("docs/images/icon.png", b"\0private")))

    def test_index_is_checked_even_when_worktree_was_cleaned(self):
        with TemporaryDirectory() as folder:
            def git(*args):
                return subprocess.run(["git", *args], cwd=folder, capture_output=True, check=True)
            git("init", "-q")
            doc = Path(folder) / "test.txt"
            value = "sk" + "_" + "8" * 48
            doc.write_text(value)
            git("add", "test.txt")
            doc.write_text("safe")
            result = gate.scan(Path(folder))
            self.assertTrue(result)
            self.assertNotIn(value, str(result))
            git("add", "test.txt")
            self.assertEqual([], gate.scan(Path(folder)))
