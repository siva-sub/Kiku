"""Public AMI fixture and guard tests; never invokes adb."""

import hashlib
import unittest
from unittest.mock import patch

import preview_overlap as probe


class OverlapTest(unittest.TestCase):
    def test_exactly_two_and_consecutive_dual(self):
        words = [(0, 0, 200, ["a"]), (0, 200, 400, ["b"]),
                 (1, 0, 12, ["a"]), (1, 200, 212, ["b"])]
        self.assertIsNone(probe.collision(words, 0))
        words[2] = (1, 0, 24, ["a"])
        self.assertEqual(probe.collision(words, 0), (24, [["a", "b"], ["a", "b"]]))
        self.assertIsNone(probe.collision(words + [(2, 399, 401, ["c"])], 0))

    def test_midpoint_words_and_time_boundaries(self):
        words = [(0, 399, 401, ["left"]), (0, 410, 480, ["middle"]), (0, 799, 801, ["right"]),
                 (1, 409, 435, ["x"]), (1, 440, 450, ["y"]), (2, 300, 400, ["before"])]
        self.assertEqual(probe.collision(words, 400), (25, [["left", "middle"], ["x", "y"]]))

    @unittest.skipUnless(probe.WAV.is_file(), "requires pinned AMI recording")
    def test_pinned_public_windows(self):
        self.assertEqual(hashlib.sha256(probe.fixture()).hexdigest(), probe.DIGEST)

    def test_reject_before_device(self):
        with patch.object(probe, "output") as call:
            with self.assertRaises(ValueError):
                probe.run("serial", "app", "test", b"not public")
            call.assert_not_called()

    def test_weight_by_reference_and_charge_rejected_windows(self):
        rows = []
        for n in (2, 8):
            split = dict(edits=n, guardedEdits=1, fallback=True, splitMs=1000, totalMs=1500)
            rows.append(dict(words=n, monoEdits=1, monoMs=150, compact=split, sepformer=split))
        totals = probe.summarize(rows)
        self.assertEqual(totals["monoWerPct"], 20.0)
        self.assertEqual(totals["compact"]["werPct"], 100.0)
        self.assertEqual(totals["compact"]["guardedWerPct"], 20.0)
        self.assertEqual(totals["sepformer"]["totalRtf"], 0.375)
        self.assertEqual(totals["sepformer"]["fallbacks"], 2)

    @patch.object(probe, "DIGEST", hashlib.sha256(b"fixture").hexdigest())
    def test_existing_install_never_touched(self):
        for package in (probe.APP, probe.TEST):
            with patch.object(probe, "output", return_value="package:" + package) as adb:
                with self.assertRaises(ValueError):
                    probe.run("test", "app", "test", b"fixture")
                self.assertEqual(adb.call_count, 1)
