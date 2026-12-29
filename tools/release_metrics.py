"""Compare offline profiles in CI or summarize three saved Android benchmark runs."""
import argparse
import json
import os
from pathlib import Path
import re
from statistics import median
import subprocess
import sys
import time
from urllib.error import URLError
from urllib.request import Request, urlopen

UPSTREAM = "artkovalsky/Rusticsgram"
PACKAGE = "io.rustics.gram.benchmark"
ACTIVITY = PACKAGE + "/io.rustics.gram.BenchmarkActivity"
VARIANTS = ("lite", "calls")
ALPHA = re.compile(r"v(\d+)\.(\d+)\.(\d+)-alpha\.(\d+)")
VERSION = re.compile(r"v\d+\.\d+\.\d+(?:-(?:alpha|beta|rc)\.\d+)?")
ABI = ("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
SAMPLES = 3
IDLE_SECONDS = 10


def published():
    for page in range(1, 11):
        request = Request(f"https://api.github.com/repos/{UPSTREAM}/releases?per_page=100&page={page}",
                          headers={"Accept": "application/vnd.github+json",
                                   "User-Agent": "Rusticsgram-release-comparison"})
        if token := os.getenv("RUSTICS_RELEASE_TOKEN"):
            request.add_header("Authorization", "Bearer " + token)
        with urlopen(request, timeout=30) as data:
            releases = json.load(data)
        for release in releases:
            if not release.get("draft") and release.get("published_at"):
                yield release
        if len(releases) < 100:
            return


def describe(release):
    assets = {f"app-{variant}-{abi}-release.apk" for variant in VARIANTS for abi in ABI}
    return {"name": release["tag_name"], "published": release["published_at"],
            "sizes": {a["name"]: a["size"] for a in release["assets"]
                      if a.get("state") == "uploaded" and a["name"] in assets and a["size"] > 0}}


def release_sizes(current):
    """A release can become public while its APKs are still uploading."""
    snapshot = describe(current)
    if os.getenv("GITHUB_EVENT_NAME") == "release":
        deadline = time.monotonic() + 300
        for _ in range(10):
            if len(snapshot["sizes"]) == len(VARIANTS) * len(ABI):
                return snapshot
            if time.monotonic() + 30 > deadline:
                break
            time.sleep(30)
            try:
                updated = next((r for r in published() if r["tag_name"] == snapshot["name"]
                                and r["published_at"] == snapshot["published"]), None)
            except (URLError, TimeoutError):
                continue
            if updated:
                snapshot = describe(updated)
        if len(snapshot["sizes"]) != len(VARIANTS) * len(ABI):
            # stdout is used as the baseline tag by the workflow.
            print("::warning::Some release APKs are missing. Re-run the comparison after upload.", file=sys.stderr)
    return snapshot


def reference(directory):
    tag = os.environ.get("GITHUB_REF_NAME", "") if os.getenv("GITHUB_REF_TYPE") == "tag" else ""
    if tag and not VERSION.fullmatch(tag):
        raise SystemExit("Expected a published Rusticsgram version tag")
    releases = list(published())
    current = next((r for r in releases if r["tag_name"] == tag), None)
    if os.getenv("GITHUB_EVENT_NAME") == "release":
        event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text())
        if os.environ["GITHUB_REPOSITORY"] != UPSTREAM or event["release"]["tag_name"] != tag:
            raise SystemExit("Release event must identify an upstream tag")
        current = current or event["release"]
    if tag and not current:
        raise SystemExit("Published release not found")
    candidates = [r for r in releases if ALPHA.fullmatch(r["tag_name"]) and
                  (not current or r["published_at"] < current["published_at"])]
    if not candidates:
        raise SystemExit("No earlier published alpha to compare")
    baseline = max(candidates, key=lambda r: r["published_at"])
    head = release_sizes(current) if current else {"name": os.environ["GITHUB_SHA"][:12], "sizes": {}}
    info = {"baseline": describe(baseline), "candidate": head}
    directory.mkdir(exist_ok=True, parents=True)
    (directory / "releases.json").write_text(json.dumps(info), encoding="utf-8")
    print(baseline["tag_name"])


def adb(*args, timeout=30):
    result = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout)
    if result.returncode:
        raise RuntimeError(f"adb {args[0]} exited with {result.returncode}: {result.stderr[-500:]}")
    return result.stdout.strip()


def pid():
    result = adb("shell", "pidof", "-s", PACKAGE)
    if not result.isdigit():
        raise ValueError(f"Unexpected benchmark process: {result!r}")
    return result


def cpu_ticks(process):
    # /proc/pid/stat fields 14 (utime) and 15 (stime). The comm field may contain spaces.
    fields = adb("shell", "cat", f"/proc/{process}/stat").rsplit(")", 1)[1].split()
    return int(fields[11]) + int(fields[12])


def background(process):
    adb("shell", "input", "keyevent", "KEYCODE_HOME")
    for _ in range(20):
        activities = adb("shell", "dumpsys", "activity", "activities")
        resumed = [s for s in activities.splitlines() if re.search(r"(?:mResumedActivity|topResumedActivity)[:=]", s)]
        if resumed and all(PACKAGE not in s for s in resumed):
            break
        time.sleep(0.25)
    else:
        raise RuntimeError("The benchmark activity did not leave the foreground")
    before = cpu_ticks(process)
    start = time.monotonic()
    time.sleep(IDLE_SECONDS)
    after = cpu_ticks(process)
    seconds = time.monotonic() - start
    if pid() != process or after < before:
        raise RuntimeError("Benchmark process changed in the background")
    return {"idle_ticks": round((after - before) * IDLE_SECONDS / seconds, 2),
            "idle_seconds": round(seconds, 3)}


def cold_start(launch):
    def values(label):
        return [s.partition(":")[2].strip() for s in launch.splitlines() if s.startswith(label + ":")]

    elapsed = values("TotalTime")
    if (values("Status") != ["ok"] or len(elapsed) != 1 or not elapsed[0].isdecimal()
            or int(elapsed[0]) <= 0 or values("Activity") not in ([], [ACTIVITY])
            or values("LaunchState") not in ([], ["COLD"])):
        raise ValueError("Expected one successful cold start of BenchmarkActivity")
    return int(elapsed[0])


def counters(start, end):
    def read(row, key):
        value = row.get(key)
        if value in (None, "n/a", "-1"):
            return None
        n = int(value)
        if key == "batteryTenthsC":
            return n / 10
        return n if n >= 0 else None

    def delta(key):
        before, after = read(start, key), read(end, key)
        if before is None or after is None:
            return None
        if key == "chargeUAh":  # Device-wide, may increase while plugged in.
            return after - before if before and after else None
        return after - before if after >= before else None

    return {"received": delta("rxBytes"), "sent": delta("txBytes"),
            "temp_start": read(start, "batteryTenthsC"), "temp_end": read(end, "batteryTenthsC"),
            "charge_delta": delta("chargeUAh")}


def metrics(launch, log, abi, page, flavor="lite", *, persisted=True, device=False):
    elapsed = cold_start(launch)
    phases = ["start", "TDLib"]
    if flavor == "calls":
        phases.append("NTgCalls")
    phases += ["chats512", "messages96", "end", "DONE"]
    markers = set(phases) | {"NTgCalls", "JNI"}
    rows = [s for s in log.splitlines() if s.partition(" ")[0] in markers]
    if [s.partition(" ")[0] for s in rows] != phases or rows[-1] != "DONE":
        raise ValueError(f"Expected one complete {flavor} run in order: {', '.join(phases)}")
    data = {phase: dict(re.findall(r"(\w+)=(\S+)", row)) for phase, row in zip(phases, rows)}
    # BenchmarkActivity can still scroll and print DONE when native setup failed.
    required = {"waitPhone": "true", "isolated": "true", "reuse": "true", "closed": "true",
                "persisted": str(persisted).lower()}
    for key, value in required.items():
        if data["TDLib"].get(key) != value:
            raise ValueError(f"Expected TDLib {key}={value}")
    if flavor == "calls" and data["NTgCalls"].get("protocol") != "true":
        raise ValueError("NTgCalls protocol unavailable")
    start, end = data["start"], data["end"]
    is64 = str(abi in ("arm64-v8a", "x86_64")).lower()
    if (start.get("sdk") != end.get("sdk") or int(end.get("sdk", 0)) < 24
            or any(s.get("pageBytes") != str(page) or s.get("process64") != is64
                   or int(s.get("pssKiB", 0)) <= 0 for s in (start, end))):
        raise ValueError("Incompatible Android version, process, page size or memory reading")
    result = {"total_ms": elapsed, "pss_kib": int(end["pssKiB"]), "sdk": int(end["sdk"])}
    if device:
        result.update(counters(start, end))
    for screen in ("chats512", "messages96"):
        stats = data[screen]
        if (int(stats["frames"]) <= 0 or int(stats["p95Us"]) <= 0 or stats["start"] == stats["end"]
                or int(stats["missedSamples"]) < 0 or not 0 < float(stats["sampledFps"]) < 1000):
            raise ValueError(f"No measurable scrolling in {screen}")
        result[screen + "_fps"] = float(stats["sampledFps"])
        result[screen + "_p95_ms"] = int(stats["p95Us"]) / 1000
        result[screen + "_missed"] = int(stats["missedSamples"])
    return result


def sample(args):
    if (os.getenv("GITHUB_ACTIONS") != "true" or os.getenv("ANDROID_SERIAL") != "emulator-5554"
            or adb("shell", "getprop", "ro.kernel.qemu") != "1"):
        raise SystemExit("Measurements require the disposable CI emulator")
    samples = []
    for run in range(SAMPLES + 1):
        launch = adb("shell", "am", "start", "-S", "-W", "-n", ACTIVITY, timeout=60)
        process = pid()
        for _ in range(60):
            log = adb("logcat", "--pid=" + process, "-d", "-v", "raw", "-s", "RusticsBench:I")
            if "DONE" in log.splitlines():
                break
            time.sleep(1)
        else:
            raise RuntimeError("Incomplete offline scroll measurement: " + log[-1200:])
        current = metrics(launch, log, args.abi, args.page, args.flavor, persisted=run != 0)
        if run:  # The first start initializes TDLib and the profile on disk.
            current.update(background(process))
            samples.append(current)
        print(args.side, args.flavor, run, current, flush=True)
    record = {"samples": samples, "abi": args.abi, "page_bytes": args.page,
              "benchmark_bytes": args.apk.stat().st_size}
    path = args.directory / f"{args.side}-{args.flavor}.json"
    path.write_text(json.dumps(record, indent=2), encoding="utf-8")


# A warning needs both an absolute and a relative change. Higher FPS is better.
METRICS = (
    ("total_ms", "Старт процесса, мс", 100, 15),
    ("pss_kib", "PSS после прокрутки, КиБ", 2048, 10),
    ("chats512_fps", "Список чатов, FPS", 3, 10),
    ("chats512_p95_ms", "Список чатов, P95 кадра, мс", 2, 15),
    ("messages96_fps", "Переписка, FPS", 3, 10),
    ("messages96_p95_ms", "Переписка, P95 кадра, мс", 2, 15),
    ("idle_ticks", "CPU в фоне, тики за 10 с", 5, 20),
    ("benchmark_bytes", "APK для замеров, байт", 100 * 1024, 2),
    ("signed_bytes", "APK из релиза, байт", 100 * 1024, 2),
)


def number(value):
    return "нет данных" if value is None else f"{value:,.2f}".rstrip("0").rstrip(".").replace(",", " ")


def comparison(key, before, after, absolute, relative):
    if before is None or after is None:
        return "—", "—" if key == "signed_bytes" else "неполная выборка", False
    diff = after - before
    percent = 100 * diff / before if before else None
    delta = (f"{percent:+.1f}%" if percent is not None else f"{diff:+.2f}")
    loss = -diff if key.endswith("_fps") else diff
    warning = loss >= max(absolute, before * relative / 100)
    return delta, "⚠ проверить" if warning else "", warning


def aggregate(samples):
    # FrameMetrics can lose reports even for frames Android rendered. Reject
    # that screen's incomplete sample without discarding CPU, PSS or startup.
    result = {k: median(s[k] for s in samples) for k in ("total_ms", "pss_kib")}
    for screen in ("chats512", "messages96"):
        complete = [s for s in samples if s[screen + "_missed"] == 0]
        result[screen + "_count"] = len(complete)
        for suffix in ("_fps", "_p95_ms"):
            key = screen + suffix
            result[key] = median(s[key] for s in complete) if len(complete) >= 2 else None
    return result


def capture(args):
    """Parse only the saved am start and PID-filtered raw RusticsBench output."""
    samples = []
    for i in range(1, SAMPLES + 1):
        name = f"{args.flavor}-{i}.txt"
        text = (args.directory / name).read_text(encoding="utf-8-sig")
        try:
            samples.append(metrics(text, text, args.abi, args.page, args.flavor, device=True))
        except (KeyError, ValueError):
            raise ValueError(f"Invalid offline benchmark in {name}") from None
    if len({s["sdk"] for s in samples}) != 1:
        raise ValueError("Different Android versions")
    summary = aggregate(samples)
    print(f"## {args.flavor.title()} · API {samples[0]['sdk']} · {args.page} байт\n")
    print(f"ABI {args.abi} указан вручную. По журналу проверяется разрядность процесса.\n")
    print("| Метрика | 1 | 2 | 3 | Медиана |")
    print("| --- | ---: | ---: | ---: | ---: |")
    rows = [(key, label) for key, label, *_ in METRICS if key in summary]
    rows += [("chats512_missed", "Список чатов, пропуски"), ("messages96_missed", "Переписка, пропуски"),
             ("received", "Входящий трафик UID, байт"), ("sent", "Исходящий трафик UID, байт"),
             ("temp_start", "Температура в начале, °C"), ("temp_end", "Температура в конце, °C"),
             ("charge_delta", "Изменение заряда устройства, мкА·ч")]
    for key, label in rows:
        series = [s[key] for s in samples]
        if key not in summary:
            summary[key] = median(series) if None not in series else None
        values = " | ".join(number(v) for v in series)
        print(f"| {label} | {values} | {number(summary[key])} |")
    print("\nДля медиан FPS и P95 нужны хотя бы два замера экрана без пропусков. "
          "Для остальных медиан нужны все три показания. "
          "Счётчики байтов относятся к UID тестового пакета без сети. "
          "Температура и изменение заряда за время теста относятся ко всему устройству.")


def report(args):
    directory = args.directory
    sources = json.loads((directory / "releases.json").read_text())
    old, new = sources["baseline"]["name"], sources["candidate"]["name"]
    title = f"{old} → {new} · {args.abi}"
    lines = [f"## {title}", ""]
    same = (directory / "same-build.txt").is_file()
    if same:
        lines += ["В обоих прогонах использованы одни и те же тестовые APK. "
                  "Изменения времени и памяти показывают разброс замеров.", ""]
    sdks = set()
    warnings = []
    for flavor in VARIANTS:
        values = []
        for side in ("baseline", "candidate"):
            path = directory / f"{side}-{flavor}.json"
            record = json.loads(path.read_text())
            samples = record["samples"]
            if len(samples) != SAMPLES or record["abi"] != args.abi or record["page_bytes"] != args.page:
                raise ValueError(f"Incompatible measurements in {path}")
            sdks.update(s["sdk"] for s in samples)
            summary = aggregate(samples)
            summary["idle_ticks"] = median(s["idle_ticks"] for s in samples)
            summary["benchmark_bytes"] = record["benchmark_bytes"]
            asset = f"app-{flavor}-{args.abi}-release.apk"
            summary["signed_bytes"] = sources[side]["sizes"].get(asset)
            values.append(summary)
        lines += [f"### {flavor.title()}", "",
                  f"| Метрика | {old} | {new} | Изменение | Сигнал |",
                  "| --- | ---: | ---: | ---: | --- |"]
        for key, label, absolute, relative in METRICS:
            before, after = (v[key] for v in values)
            delta, flag, warning = comparison(key, before, after, absolute, relative)
            if same and key != "signed_bytes" and warning:
                flag, warning = "разброс", False
            lines.append(f"| {label} | {number(before)} | {number(after)} | {delta} | {flag} |")
            if warning:
                warnings.append(f"::warning::{args.abi} {flavor} {label} {number(before)} → {number(after)} ({delta})")
        for screen, title in (("chats512", "Список чатов"), ("messages96", "Переписка")):
            lines.append(f"| {title}, полных замеров | {values[0][screen + '_count']} "
                         f"| {values[1][screen + '_count']} | — | — |")
    if len(sdks) != 1:
        raise ValueError("Different Android versions")
    for warning in warnings:
        print(warning)
    lines += ["", f"API {sdks.pop()}, страница {args.page} байт. Медианы {SAMPLES} запусков после прогрева.",
              "Для каждой пары использован один эмулятор и профиль без сети. Фоновая нагрузка измерена после Home.",
              "⚠ означает повод повторить замер. Размеры релизных APK приведены по данным GitHub Releases.",
              "FPS и P95 учитываются при наличии хотя бы двух замеров без потерь отчётов об отрисовке. "
              "Исходные значения и число пропусков сохранены в артефакте.", ""]
    markdown = "\n".join(lines)
    print(markdown)
    (directory / "comparison.md").write_text(markdown, encoding="utf-8")
    if os.getenv("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as file:
            file.write(markdown)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    tasks = parser.add_subparsers(dest="action", required=True)
    tasks.add_parser("reference")
    measure = tasks.add_parser("sample")
    summary = tasks.add_parser("report")
    saved = tasks.add_parser("capture", help="read <flavor>-1.txt through <flavor>-3.txt without adb")
    for command in (measure, summary, saved):
        command.add_argument("abi", choices=ABI)
        command.add_argument("page", type=int, choices=(4096, 16384))
    measure.add_argument("side", choices=("baseline", "candidate"))
    measure.add_argument("flavor", choices=VARIANTS)
    measure.add_argument("apk", type=Path)
    saved.add_argument("flavor", choices=VARIANTS)
    args = parser.parse_args()
    if args.action == "reference":
        reference(args.directory)
    elif args.action == "sample":
        sample(args)
    elif args.action == "capture":
        capture(args)
    else:
        report(args)


if __name__ == "__main__":
    main()
