"""Paired Android measurements on disposable hosted runners. No shared cache writes."""

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time

import android_trial
import fetch_baseline
import report_tests


TASKS = [
    *report_tests.REQUIRED["android"],
    ":app:android-mobile:assembleDebug", ":app:android-tv:assembleDebug",
]


def inventory(home):
    # Record immutable download paths (including Gradle's content IDs), not lockfiles.
    def files(pattern):
        return {p.relative_to(home).as_posix(): p.stat().st_size
                for p in sorted(home.glob(pattern)) if p.is_file()}

    return {"dependencies": files("caches/modules-2/files-2.1/**/*"),
            "wrapper": files("wrapper/dists/**/gradle-launcher-*.jar")}


def check_inputs(phase, home, previous):
    if phase == "cold":
        home.mkdir(exist_ok=False)
    before = inventory(home)
    if phase == "warm":
        if not before["wrapper"] or not before["dependencies"] or before != previous:
            raise ValueError("Warm cache is empty or changed since the cold build")
    return before


def command(phase):
    # Fresh JVMs avoid attributing a surviving compiler process to the dependency cache.
    launcher = ["gradlew.bat"] if os.name == "nt" else ["sh", "gradlew"]
    return launcher + (["--offline"] if phase == "warm" else []) + [
        "--no-daemon", "-Pkotlin.compiler.execution.strategy=in-process",
        "--no-configuration-cache", "--init-script", "tools/ci/build-model.init.gradle",
        *TASKS, "--rerun-tasks", "--no-build-cache", "--continue", "--console=plain", "--stacktrace",
    ]


def check_apks():
    result = {}
    for app in ("android-mobile", "android-tv"):
        item = android_trial.fingerprint(app)
        libraries = item["entries"]
        if any(name.startswith("lib/") and Path(name).name in
               {"libyanamix_mpv.so", "libmpv.so", "libmediampv.so"} for name in libraries):
            raise ValueError(f"Legacy player library in {app}")
        for abi in ("armeabi-v7a", "arm64-v8a"):
            if f"lib/{abi}/libmediamp_wsola.so" not in libraries:
                raise ValueError(f"Missing MediaMP {abi} in {app}")
        result[app] = item
    return result


def measure(phase):
    workspace = Path(os.environ["GITHUB_WORKSPACE"]).resolve()
    temp = Path(os.environ["RUNNER_TEMP"]).resolve()
    home = temp / "ymx-gradle"
    tree = temp / ("ymx-" + phase)
    output = workspace / "cache-trial" / phase
    output.mkdir(parents=True, exist_ok=False)
    previous = None
    if phase == "warm":
        previous = json.loads((output.parent / "cold/after.json").read_text(encoding="utf-8"))
    before = check_inputs(phase, home, previous)
    fetch_baseline.write_json(output / "before.json", before)
    sha = fetch_baseline.full_sha(os.environ["GITHUB_SHA"])
    subprocess.run(["git", "-c", "core.longpaths=true", "worktree", "add", "--detach", str(tree), sha],
                   cwd=workspace, check=True)
    os.chdir(tree)
    identity = fetch_baseline.identity("android")
    fetch_baseline.write_json(output / "identity.json", identity)
    if (tree / ".gradle").exists() or (tree / "build").exists() or fetch_baseline.git("status", "--porcelain"):
        raise ValueError("Measurement needs a fresh checkout")
    os.environ["GRADLE_USER_HOME"] = str(home)
    if os.name == "nt":
        os.environ["PSModulePath"] = os.environ["YANAMIX_PS5_MODULE_PATH"]
    args = command(phase)
    if os.name == "nt":
        args[0] = str(tree / args[0])
    print(phase, sha, "cached dependency files:", len(before["dependencies"]), flush=True)
    print("Gradle arguments:", args, flush=True)
    with Path("gradle.log").open("xb") as log:
        start = time.perf_counter_ns()
        rc = subprocess.run(args, stdout=log, stderr=subprocess.STDOUT).returncode
        elapsed = time.perf_counter_ns() - start
        log.write(f"\nGRADLE_EXIT={rc}\n".encode())
    shutil.copy2("gradle.log", output)
    after = inventory(home)
    fetch_baseline.write_json(output / "after.json", after)
    metrics = {"phase": phase, "args": args, "elapsed_ns": elapsed, "exit": rc,
               "dependency_count": len(after["dependencies"]), "image": os.environ["ImageVersion"],
               "sdk": os.environ["YANAMIX_ANDROID_PLATFORM"], "runner": os.environ["RUNNER_OS"]}
    fetch_baseline.write_json(output / "metrics.json", metrics)
    print(json.dumps(metrics), flush=True)
    report = report_tests.collect("android", tree)
    report_tests.write_report(report, output)
    for entry in report["reports"]:
        dest = output / entry["path"]
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(entry["path"], dest)
    model = Path("build/reports/build-model.json")
    if model.is_file():
        shutil.copy2(model, output)
    if rc or not report["ok"]:
        raise RuntimeError(f"Android regression failed: {report['diagnostics']}")
    if not after["dependencies"] or not after["wrapper"] or (phase == "warm" and before != after):
        raise ValueError("Unexpected dependency or wrapper inventory")
    for task in TASKS:
        if report["gradle"]["tasks"].get(task) != "EXECUTED":
            raise ValueError(f"Required task did not execute: {task}")
    subprocess.run([sys.executable, "tools/ci/check_build_model.py"], check=True)
    fetch_baseline.write_json(output / "apk.json", check_apks())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phase", choices=("cold", "warm"))
    measure(parser.parse_args().phase)
