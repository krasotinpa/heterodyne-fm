import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from zipfile import ZipFile

SCRIPT = Path(__file__).resolve().parents[2] / "research-tools" / "compare_fm_series.py"


class CompareFmSeriesTest(unittest.TestCase):
    def write(self, folder, receiver, ident, rows, paired=None, members=()):
        path = Path(folder) / f"{ident}.zip"
        stage = "City"
        with ZipFile(path, "w") as archive:
            archive.writestr("session.json", json.dumps({
                "format_version": 1, "session_id": ident, "stage": stage,
                "receiver": receiver, "created_utc": f"2026-12-27T12:{'01' if paired else '00'}:00Z",
                "paired_session_id": paired, "sample_rate_pairs_per_second": 240000,
                "scenario": [{"id": "Strong-1-Usual"}, {"id": "Weak-1-Usual"}],
                "attempts": rows,
            }))
            for filename, contents in members:
                archive.writestr(filename, contents)
        return path

    def attempt(self, step="Strong-1-Usual", antenna="Usual", **changes):
        return dict(id="first", step_id=step, requested_khz=90300, antenna=antenna,
                    decision="Next", rating={"quality": "Clear", "presence": "STATION"},
                    conditions_note="KEEP_PRIVATE", capture={
                        "end_reason": "Complete", "confirmed_khz": 90300,
                        "tune_confirmed_elapsed_ms": 1000, "ended_elapsed_ms": 31000,
                    }) | changes

    def run_report(self, *args):
        return subprocess.run([sys.executable, SCRIPT, *args], capture_output=True, text=True, check=True).stdout

    def test_paired_legacy_and_conflicting_repeats_are_reported_without_private_text(self):
        with tempfile.TemporaryDirectory() as folder:
            frames = [
                {"phase": "Confirmation", "elapsed_ms": 1000, "type": 34, "name": "PRIVATE_NAME", "name_state": "Transition"},
                {"phase": "Stable", "elapsed_ms": 1200, "type": 34, "name": "PRIVATE_NAME", "name_state": "Carryover",
                 "attributed_khz": 90300},
                {"phase": "Stable", "elapsed_ms": 1500, "type": 35, "message": "PRIVATE_MESSAGE", "message_state": "Observed",
                 "attributed_khz": 90300},
                {"phase": "Stable", "elapsed_ms": 1600, "type": 36, "byte6": 0, "byte7": 99, "length": 9,
                 "attributed_khz": 90300},
                {"phase": "Stable", "elapsed_ms": 1700, "type": 34, "name": "PRIVATE_NEW", "name_state": "Observed",
                 "attributed_khz": 90300},
            ]
            raw = "".join(json.dumps(row) + "\n" for row in frames).encode()
            row = self.attempt()
            row["capture"] |= {"file": "rx/first.jsonl", "bytes": len(raw), "sha256": hashlib.sha256(raw).hexdigest()}
            module = self.write(folder, "Super Radio", "module", [row, self.attempt(id="repeat", decision="Repeat")],
                                members=[("rx/first.jsonl", raw)])
            iq = bytes((120, 139)) * 120000
            reference = self.attempt()
            reference["capture"] |= {"file": "rx/first.cu8", "bytes": len(iq), "sha256": hashlib.sha256(iq).hexdigest()}
            sdr = self.write(folder, "SDR6 V4", "sdr", [reference, self.attempt("Weak-1-Usual", "Center", decision="Skip")],
                             "module", [("rx/first.cu8", iq)])
            legacy = self.write(folder, "SDR6 V4", "legacy", [self.attempt()])
            report = self.run_report("--antenna-confirmed", module, sdr, legacy)
            self.assertIn("Сопоставимо", report)
            self.assertIn("Непарная серия", report)
            self.assertIn("Недоступно", report)
            self.assertIn("60,0 с", report)
            self.assertIn("повтор прежнего поля 1", report)
            self.assertIn("исчезновение/замена 0,7 с", report)
            self.assertIn("фрагментов 1", report)
            self.assertIn("без единиц", report)
            self.assertIn("Repeat", report)
            self.assertNotIn("PRIVATE", report)
            self.assertNotIn("legacy.zip", report)
            self.assertIn("Совместимость антенны не подтверждена", self.run_report(module, sdr))

    def test_wrong_antenna_conflict_and_corrupt_capture_are_distinguished(self):
        with tempfile.TemporaryDirectory() as folder:
            module = self.write(folder, "Super Radio", "module", [self.attempt()])
            row = self.attempt(antenna="Center")
            row["capture"] |= {"file": "rx/first.cu8", "bytes": 5, "sha256": "0" * 64}
            sdr = self.write(folder, "SDR6 V4", "sdr", [row], "module", [("rx/first.cu8", b"raw")])
            report = self.run_report("--antenna-confirmed", module, sdr)
            self.assertIn("Несопоставимо", report)
            self.assertIn("разное положение", report)
            self.assertIn("целостность", report)

    def test_comparison_does_not_count_equal_text_for_different_frequencies(self):
        import runpy
        report = runpy.run_path(str(SCRIPT))["report"]
        row = self.attempt(telemetry={"audio_before": {"elapsed_ms": 750, "long_pauses": 1},
                                      "audio_last_sample": {"elapsed_ms": 31500, "long_pauses": 3}})
        row["analysis"] = ([{"phase": "Stable", "elapsed_ms": 1700, "attributed_khz": 90300,
                             "name": "PRIVATE", "name_state": "Observed"}], [], None)
        other = self.attempt(requested_khz=90400, telemetry={
            "rds": [{"observed_elapsed_ms": 1400, "ps": "PRIVATE"}]})
        other["capture"]["confirmed_khz"] = 90400
        other["analysis"] = ([], [], None)
        data = [{"stage": "City", "receiver": name, "session_id": ident, "attempts": [item]}
                for name, ident, item in (("Super Radio", "one", row), ("SDR6 V4", "two", other))]
        data[1]["paired_session_id"] = "one"
        output = report(data, True)
        self.assertIn("разная частота", output)
        self.assertNotIn("совпавших разных строк", output)
        self.assertIn("счётчики звука −0,2…30,5 с от подтверждения", output)

    def test_known_signal_and_clipping_use_the_modelled_m2m4_window(self):
        import runpy
        estimator = runpy.run_path(str(SCRIPT))["snr_window"]
        # Constant complex amplitude with random independent Gaussian noise.
        import random
        rng = random.Random(554)
        window = bytes(v for _ in range(120000) for v in
                       (round(147.5 + rng.gauss(0, 10)), round(127.5 + rng.gauss(0, 10))))
        self.assertAlmostEqual(3.0, estimator(window), delta=0.25)
        self.assertIsNone(estimator(b"\x00" + window[1:]))
