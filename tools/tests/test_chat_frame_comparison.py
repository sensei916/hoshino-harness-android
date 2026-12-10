import importlib.util
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest

benchmark = Path(__file__).resolve().parents[1] / "phone-bench"
sys.path.insert(0, str(benchmark))
spec = importlib.util.spec_from_file_location("compare_chat_frames", benchmark / "compare_chat_frames.py")
frames = importlib.util.module_from_spec(spec)
spec.loader.exec_module(frames)

WINDOW = "dev.hoshino.app/.MainActivity"


def capture(duration_ms=10, start_ns=100_000_000, count=40, header="Flags,IntendedVsync,FrameDeadline,FrameCompleted,"):
    lines = [f"Window: {WINDOW}", frames.PROFILE, header]
    for i in range(count):
        start = start_ns + i * 16_000_000
        lines.append(f"0,{start},{start + 16_000_000},{start + duration_ms * 1_000_000},")
    lines += [f"2,{start_ns},{start_ns + 15},{start_ns + 70},", f"0,1,{frames.MAX_INT64},0,", frames.PROFILE]
    return "\n".join(lines)


class ChatFramesTest(unittest.TestCase):
    def test_omits_invalid_and_special_frames_but_keeps_exact_deadline(self):
        self.assertEqual(frames.frame_metrics(capture(16), WINDOW), {
            "frames": 40, "omitted": 2, "p95_ms": 16.0, "deadline_miss_percent": 0.0,
        })
        self.assertEqual(frames.frame_metrics(capture(17), WINDOW)["deadline_miss_percent"], 100.0)

    def test_aosp_window_instance_suffix_does_not_change_the_selected_window(self):
        first = capture().replace(f"Window: {WINDOW}", f"\t{WINDOW}/android.view.ViewRootImpl@4ad2 (visibility=0)")
        second = capture(20).replace(f"Window: {WINDOW}", "\tInputMethod/android.view.ViewRootImpl@e5 (visibility=0)")
        self.assertEqual(frames.frame_metrics(first + "\n" + second, WINDOW)["p95_ms"], 10.0)

    def test_rejects_incomplete_and_ambiguous_captures(self):
        with self.assertRaisesRegex(ValueError, "at least 30"):
            frames.frame_metrics(capture(count=10), WINDOW)
        with self.assertRaisesRegex(ValueError, "exactly one"):
            frames.frame_metrics(capture() + "\n" + capture(16), WINDOW)
        with self.assertRaisesRegex(ValueError, "Unclosed"):
            frames.frame_metrics(capture().removesuffix(frames.PROFILE), WINDOW)
        with self.assertRaisesRegex(ValueError, "deadline"):
            frames.frame_metrics(capture(header="Flags,IntendedVsync,X,FrameCompleted,"), WINDOW)

    def test_requires_matched_conditions_and_uses_paired_trials(self):
        with TemporaryDirectory() as tmp:
            parent = Path(tmp)
            manifest = {"format":1, "window":WINDOW, "scenario":"long-thread-scroll"}
            for key, version, durations in (
                ("baseline", 255, (18, 19, 20)), ("candidate", 256, (13, 15, 18)),
            ):
                names = []
                for i, ms in enumerate(durations):
                    name = f"{key}-{i}.txt"
                    (parent / name).write_text(capture(ms, start_ns=version * 1000 + i + 100_000_000))
                    names.append(name)
                manifest[key] = {"device":"same phone", "os_build":"same OS", "refresh_hz":60,
                                 "version_code":version, "captures":names}
            report = frames.compare(manifest, parent)
            self.assertEqual(report["median_paired_delta_candidate_minus_baseline"], {
                "p95_ms": -4.0, "deadline_miss_percent": -100.0,
            })
            manifest["candidate"]["refresh_hz"] = 120
            with self.assertRaisesRegex(ValueError, "refresh rate"):
                frames.compare(manifest, parent)
            manifest["candidate"]["refresh_hz"] = 60
            manifest["candidate"]["captures"][0] = manifest["baseline"]["captures"][0]
            with self.assertRaisesRegex(ValueError, "reused"):
                frames.compare(manifest, parent)
