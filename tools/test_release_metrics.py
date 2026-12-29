"""Exercise release comparisons with synthetic logs and in-memory release metadata."""
from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
import json
import os
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import release_metrics as metrics


class Directory:
    def __init__(self):
        self.files = {}

    def mkdir(self, **kwargs):
        pass

    def __truediv__(self, path):
        return SimpleNamespace(
            is_file=lambda: path in self.files,
            read_text=lambda **kwargs: self.files[path],
            write_text=lambda body, **kwargs: self.files.update({path: body}),
        )


def release(version):
    return {"tag_name": f"v0.5.0-alpha.{version}", "published_at": f"2026-12-{version:02d}T12:00:00Z",
            "assets": [{"name": f"app-{variant}-{abi}-release.apk", "state": "uploaded", "size": 1_000_000}
                       for abi in metrics.ABI for variant in metrics.VARIANTS]}


LAUNCH = f"Status: ok\nLaunchState: COLD\nActivity: {metrics.ACTIVITY}\nTotalTime: 280\n"


def fixture(missed=0, fps=60, calls=False, persisted=True):
    protocol = "NTgCalls protocol=true micRoutes=1 speakerRoutes=1\n" if calls else ""
    return ("start sdk=30 process64=false pageBytes=4096 pssKiB=20000 "
            "rxBytes=80 txBytes=100 batteryTenthsC=250 chargeUAh=2501000\n"
            "TDLib waitPhone=true isolated=true reuse=true closed=true "
            f"persisted={str(persisted).lower()} roundtripMs=900\n"
            f"{protocol}"
            f"chats512 start=0 end=40 frames={180 - missed} sampledFps={fps} "
            f"p95Us={14000 if missed else 8000} missedSamples={missed}\n"
            "messages96 start=90 end=40 frames=180 sampledFps=60 p95Us=8000 missedSamples=0\n"
            "end sdk=30 process64=false pageBytes=4096 pssKiB=44000 "
            "rxBytes=84 txBytes=106 batteryTenthsC=252 chargeUAh=2500900\nDONE\n")


class ReleaseMetricsTests(unittest.TestCase):
    def test_incomplete_or_mixed_runs_do_not_enter_the_comparison(self):
        log = fixture()
        for invalid in (
                log.replace("TDLib ", "JNI failure "),
                *(log.replace(flag + "=true", flag + "=false")
                  for flag in ("waitPhone", "isolated", "reuse", "closed", "persisted")),
                log.replace("start sdk=30", "start sdk=34"),
                log.replace("pageBytes=4096", "pageBytes=16384", 1),
                log.replace("process64=false", "process64=true", 1),
                log.replace("pssKiB=44000", "pssKiB=0"),
                log.replace("DONE", ""), log + log,
                log.replace("chats512", "messages96").replace("messages96 start=90", "chats512 start=90"),
                fixture(calls=True)):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                metrics.metrics(LAUNCH, invalid, "x86", 4096)

    def test_a_return_to_an_existing_task_is_not_a_cold_start(self):
        for launch in (LAUNCH.replace("COLD", "WARM"), LAUNCH + LAUNCH,
                       LAUNCH.replace(metrics.ACTIVITY, "another/.Test")):
            with self.subTest(launch=launch), self.assertRaises(ValueError):
                metrics.metrics(launch, fixture(), "x86", 4096)

    def test_initialization_and_calls_must_match_the_selected_sample(self):
        opts = dict(abi="x86", page=4096, flavor="calls", persisted=False)
        cold = fixture(calls=True, persisted=False)
        self.assertEqual(metrics.metrics(LAUNCH, cold, **opts)["total_ms"], 280)
        for log in (fixture(persisted=False), fixture(calls=True), cold.replace("protocol=true", "protocol=false")):
            with self.subTest(log=log), self.assertRaises(ValueError):
                metrics.metrics(LAUNCH, log, **opts)
        # Older Android releases can omit LaunchState.
        self.assertEqual(metrics.metrics("Status: ok\nTotalTime: 230", fixture(), "x86", 4096)["total_ms"], 230)

    def capture(self, *runs):
        directory = Directory()
        directory.files = {f"calls-{i}.txt": run for i, run in enumerate(runs, 1)}
        with patch.object(metrics, "adb", side_effect=AssertionError), \
                patch.object(metrics, "urlopen", side_effect=AssertionError), \
                patch("sys.argv", ["release_metrics.py", ".", "capture", "x86", "4096", "calls"]), \
                patch.object(metrics, "Path", return_value=directory), redirect_stdout(StringIO()) as output:
            metrics.main()
        self.assertEqual(len(directory.files), 3)
        return output.getvalue()

    def test_phone_capture_uses_local_counters_and_filters_frames_by_screen(self):
        first = LAUNCH + fixture(calls=True)
        second = LAUNCH.replace("280", "300") + fixture(missed=2, fps=30, calls=True)
        third = LAUNCH.replace("280", "800") + fixture(missed=1, fps=35, calls=True)
        report = self.capture(first, second, third)
        self.assertIn("Старт процесса, мс | 280 | 300 | 800 | 300", report)
        self.assertIn("Список чатов, FPS | 60 | 30 | 35 | нет данных", report)
        self.assertIn("Список чатов, пропуски | 0 | 2 | 1 | 1 |", report)
        self.assertIn("Переписка, FPS | 60 | 60 | 60 | 60", report)
        self.assertIn("Входящий трафик UID, байт | 4 | 4 | 4 | 4 |", report)
        self.assertIn("Исходящий трафик UID, байт | 6 | 6 | 6 | 6 |", report)
        self.assertIn("Температура в конце, °C | 25.2 | 25.2 | 25.2 | 25.2 |", report)
        self.assertIn("Изменение заряда устройства, мкА·ч | -100 | -100 | -100 | -100 |", report)
        self.assertIn("ABI x86 указан вручную", report)
        self.assertNotIn("CPU", report)

    def test_unavailable_and_reset_counters_are_not_treated_as_zero(self):
        run = LAUNCH + fixture(calls=True)
        missing = run.replace("chargeUAh=2501000", "chargeUAh=n/a").replace("rxBytes=80", "rxBytes=-1")
        reset = run.replace("rxBytes=84", "rxBytes=70").replace("batteryTenthsC=252", "batteryTenthsC=-1")
        report = self.capture(missing, reset, run.replace("chargeUAh=2500900", "chargeUAh=2501200"))
        self.assertIn("Входящий трафик UID, байт | нет данных | нет данных | 4 | нет данных |", report)
        self.assertIn("Температура в конце, °C | 25.2 | нет данных | 25.2 | нет данных |", report)
        self.assertIn("Изменение заряда устройства, мкА·ч | нет данных | -100 | 200 | нет данных |", report)

    def test_capture_rejects_mixed_android_versions_and_partial_logs(self):
        run = LAUNCH + fixture(calls=True)
        for invalid in (run.replace("sdk=30", "sdk=35"), run.replace("DONE", ""), LAUNCH + fixture()):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                self.capture(run, invalid, run)

    def test_ci_requires_a_fresh_install_then_three_reopened_profiles(self):
        directory = Directory()
        args = SimpleNamespace(abi="x86", page=4096, flavor="calls", side="candidate",
                               directory=directory, apk=SimpleNamespace(stat=lambda: SimpleNamespace(st_size=1)))
        replies = ["1"]
        for i in range(4):
            replies += [LAUNCH, str(100 + i), fixture(calls=True, persisted=i != 0)]
        with patch.dict(os.environ, GITHUB_ACTIONS="true", ANDROID_SERIAL="emulator-5554"), \
                patch.object(metrics, "adb", side_effect=replies), redirect_stdout(StringIO()), \
                patch.object(metrics, "background", return_value={"idle_ticks": 1}) as idle:
            metrics.sample(args)
        self.assertEqual(idle.call_count, 3)
        record = json.loads(directory.files["candidate-calls.json"])
        self.assertEqual(len(record["samples"]), 3)
        with patch.dict(os.environ, GITHUB_ACTIONS="false"), patch.object(metrics, "adb", side_effect=AssertionError):
            with self.assertRaises(SystemExit):
                metrics.sample(args)

    def compare(self, dropped, same=False, mixed=False):
        directory = Directory()
        versions = {}
        for revision, side in enumerate(("baseline", "candidate")):
            versions[side] = metrics.describe(release(6 + revision))
            samples = []
            for lost in dropped:
                missed = lost if revision else 0
                fps = 50 if revision else 60
                sample = metrics.metrics(LAUNCH, fixture(missed, fps), "x86", 4096)
                if mixed:
                    sample["sdk"] += revision
                samples.append(dict(sample, idle_ticks=0))
            record = dict(samples=samples, abi="x86", page_bytes=4096, benchmark_bytes=1_000_000)
            for variant in metrics.VARIANTS:
                directory.files[f"{side}-{variant}.json"] = json.dumps(record)
        directory.files["releases.json"] = json.dumps(versions)
        if same:
            directory.files["same-build.txt"] = ""
        with redirect_stdout(StringIO()) as output, patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": ""}):
            args = SimpleNamespace(directory=directory, abi="x86", page=4096)
            if mixed:
                with self.assertRaisesRegex(ValueError, "Different Android versions"):
                    metrics.report(args)
                self.assertNotIn("comparison.md", directory.files)
                return "", output.getvalue()
            metrics.report(args)
        return directory.files["comparison.md"], output.getvalue()

    def test_incompatible_versions_do_not_publish_spurious_warnings(self):
        _, events = self.compare([0, 0, 0], mixed=True)
        self.assertNotIn("::warning::", events)

    def test_missing_frame_reports_do_not_count_as_a_slowdown(self):
        table, events = self.compare([30, 30, 0])
        self.assertNotIn("::warning::", events)
        self.assertIn("неполная выборка", table)
        self.assertIn("Переписка, FPS | 60 | 60", table)

    def test_two_complete_runs_still_expose_a_slowdown_but_identical_apks_only_show_noise(self):
        table, events = self.compare([0, 30, 0])
        self.assertIn("::warning::x86 lite Список чатов, FPS", events)
        self.assertIn("Список чатов, P95 кадра, мс | 8 | 8", table)
        table, events = self.compare([0, 0, 0], same=True)
        self.assertNotIn("::warning::", events)
        self.assertIn("разброс", table)

    def test_releases_published_before_the_upload_finishes_use_the_completed_sizes(self):
        directory = Directory()
        current = release(7)
        current["assets"][0]["state"] = "new"
        event = {"release": current}
        env = dict(GITHUB_REF_NAME=current["tag_name"], GITHUB_REF_TYPE="tag", GITHUB_EVENT_NAME="release",
                   GITHUB_REPOSITORY=metrics.UPSTREAM, GITHUB_EVENT_PATH="event")
        with patch.dict(os.environ, env), patch.object(metrics.Path, "read_text", return_value=json.dumps(event)), \
                patch.object(metrics, "published", side_effect=[[current, release(6)], [release(7), release(6)]]), \
                patch.object(metrics.time, "sleep"), redirect_stdout(StringIO()):
            metrics.reference(directory)
        result = json.loads(directory.files["releases.json"])
        self.assertEqual(len(result["candidate"]["sizes"]), 8)
        self.assertEqual(result["baseline"]["name"], "v0.5.0-alpha.6")

    def test_incomplete_upload_is_bounded_and_never_uses_another_release(self):
        incomplete = release(7)
        incomplete["assets"][0]["size"] = 0
        with patch.dict(os.environ, {"GITHUB_EVENT_NAME": "release"}), \
                patch.object(metrics, "published", return_value=[release(8)]), \
                patch.object(metrics.time, "sleep") as pause, redirect_stderr(StringIO()) as errors:
            snapshot = metrics.release_sizes(incomplete)
        self.assertEqual(len(snapshot["sizes"]), 7)
        self.assertEqual(snapshot["name"], "v0.5.0-alpha.7")
        self.assertGreater(pause.call_count, 0)
        self.assertLessEqual(pause.call_count, 10)
        self.assertIn("::warning::", errors.getvalue())


if __name__ == "__main__":
    unittest.main()
