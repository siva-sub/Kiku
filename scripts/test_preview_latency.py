"""No device: validate the pinned layout and model an interrupted isolated install."""

import hashlib
import shutil
import unittest
from pathlib import Path
from unittest.mock import patch

import preview_latency as probe


class LatencyTest(unittest.TestCase):
    @unittest.skipUnless(probe.ROOT.is_dir(), "requires cached public fixtures")
    def test_fixture_on_real_sample_clock(self):
        pcm = probe.fixture()
        self.assertEqual(hashlib.sha256(pcm).hexdigest(),
                         "69b8bdcac19f8055d139bc6dd936fb3ff34244ab45391cc0885c083dce1158a7")
        self.assertEqual((len(pcm) // 2, (len(pcm) // 2) % 4096), (1_076_352, 3200))
        self.assertEqual(pcm[5 * 32000:11_144 * 32], bytes(6_144 * 32))
        self.assertEqual(pcm[:160000], pcm[22_288 * 32:27_288 * 32])
        self.assertEqual(pcm[-9 * 32000:-6 * 32000], pcm[-3 * 32000:])

    @unittest.skipUnless(shutil.which("flite") and shutil.which("ffmpeg"), "requires Flite and FFmpeg")
    def test_matched_speech_is_exact_and_not_a_general_audio_import(self):
        import preview_speech_pair as pair
        data = pair.fixture()
        self.assertEqual(len(data), 665260)
        self.assertEqual(hashlib.sha256(data).hexdigest(), probe.FOUR_TURNS)
        with patch.object(probe, "output") as call:
            with self.assertRaises(ValueError):
                probe.run("serial", Path("app.apk"), Path("test.apk"), data[:-1] + b"X")
            call.assert_not_called()

    def test_matched_speech_scores_anonymous_permutations_and_missing_words(self):
        import preview_speech_pair as pair
        rows = [{"text": text, "cluster": 2 - i % 2} for i, (_, text) in enumerate(pair.TURNS)]
        self.assertEqual(pair.score(rows), (0, 51))
        rows[1]["cluster"] = 2
        self.assertEqual(pair.score(rows), (0, 35))
        rows[1]["text"] = rows[1]["text"][4:]
        self.assertEqual(pair.score(rows), (1, 35))

    def test_reject_release_or_wrong_app(self):
        with patch.object(probe, "output", return_value="package: name='com.kiku.app.offline.speech'"):
            with self.assertRaises(ValueError):
                probe.guard("aapt", "app.apk", "test.apk")
        with patch.object(probe, "output", return_value="package: name='com.kiku.app'\napplication-debuggable"):
            with self.assertRaises(ValueError):
                probe.guard("aapt", "app.apk", "test.apk")

    def test_unverified_input_never_contacts_device(self):
        with patch.object(probe, "output") as call:
            with self.assertRaises(ValueError):
                probe.run("serial", Path("app.apk"), Path("test.apk"), b"bad")
            call.assert_not_called()

    @patch.object(probe, "DIGEST", hashlib.sha256(b"test fixture").hexdigest())
    def test_refuse_existing_packages(self):
        for installed in (probe.APP, probe.TEST):
            with patch.object(probe, "output", return_value="package:" + installed) as call:
                with self.assertRaises(ValueError):
                    probe.run("serial", Path("app.apk"), Path("test.apk"), b"test fixture")
                self.assertFalse(any("install" in c.args for c in call.call_args_list))

    @patch.object(probe, "DIGEST", hashlib.sha256(b"test fixture").hexdigest())
    def test_failed_second_install_only_removes_new_app(self):
        def adb(*args, **kwargs):
            if "install" in args and "test.apk" in args:
                raise RuntimeError("installation failed")
            return "Success" if "install" in args or "uninstall" in args else "package:com.kiku.app"

        with patch.object(probe, "output", side_effect=adb) as call:
            with self.assertRaisesRegex(RuntimeError, "installation failed"):
                probe.run("serial", Path("app.apk"), Path("test.apk"), b"test fixture")
        removed = [c.args[-1] for c in call.call_args_list if "uninstall" in c.args]
        self.assertEqual(removed, [probe.APP])

    @patch.object(probe, "DIGEST", hashlib.sha256(b"test fixture").hexdigest())
    def test_cleanup_is_attempted_for_both_even_if_first_removal_fails(self):
        def adb(*args, **kwargs):
            if "uninstall" in args and args[-1] == probe.TEST:
                raise RuntimeError("test removal failed")
            if "install" in args or "uninstall" in args:
                return "Success"
            if "instrument" in args:
                return "FAILURES!!!"
            return "package:com.kiku.app"

        with patch.object(probe, "output", side_effect=adb) as call:
            with self.assertRaisesRegex(RuntimeError, "test removal failed"):
                probe.run("serial", Path("app.apk"), Path("test.apk"), b"test fixture")
        removed = [c.args[-1] for c in call.call_args_list if "uninstall" in c.args]
        self.assertEqual(removed, [probe.TEST, probe.APP])

    def test_reject_misdirected_instrumentation(self):
        metadata = [f"package: name='{p}'\napplication-debuggable" for p in (probe.APP, probe.TEST)]
        manifest = 'android:targetPackage(0x01010021)="com.kiku.app" androidx.test.runner.AndroidJUnitRunner'
        with patch.object(probe, "output", side_effect=metadata + [manifest]):
            with self.assertRaisesRegex(ValueError, "target"):
                probe.guard("aapt", "app.apk", "test.apk")

    @patch.object(probe, "DIGEST", hashlib.sha256(b"test fixture").hexdigest())
    def test_speech_debug_happy_path(self):
        metadata = [f"package: name='{p}'\napplication-debuggable" for p in (probe.APP, probe.TEST)]
        manifest = f'android:targetPackage(0x01010021)="{probe.APP}" androidx.test.runner.AndroidJUnitRunner'
        with patch.object(probe, "output", side_effect=metadata + [manifest]):
            probe.guard("aapt", "app.apk", "test.apk")

        def adb(*args, **kwargs):
            if "install" in args:
                self.assertIn("-R", args)
                return "Performing Streamed Install\nSuccess"
            if "instrument" in args:
                self.assertIn(probe.CLASS, args)
                return "Time: 139.76\nOK (1 test)"
            if "of=files/latency.pcm" in args:
                self.assertEqual(kwargs["input"], b"test fixture")
            if "if=files/latency.json" in args:
                return '{"runs":[{"samples":1076352}]}'
            return "package:com.kiku.app"

        with patch.object(probe, "output", side_effect=adb) as call:
            report = probe.run("serial", Path("app.apk"), Path("test.apk"), b"test fixture")
        self.assertEqual(report, {"runs": [{"samples": 1_076_352}]})
        removed = [c.args[-1] for c in call.call_args_list if "uninstall" in c.args]
        self.assertEqual(removed, [probe.TEST, probe.APP])
