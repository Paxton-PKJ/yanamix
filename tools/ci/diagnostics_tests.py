"""Exact, allowlisted test selection and fresh evidence for manual diagnostics.

No user input becomes shell text or a free-form Gradle argument. Display/GPU,
video playback, controlled-media and device fixtures intentionally have no route
on this hosted runner. The cold-start and coroutine routes use their dedicated
Gradle Test tasks, preserving independent worker/JFR initialization conditions.
"""

import argparse
from collections import Counter, defaultdict
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

import report_tests


API = ":shared:video-player:video-player-api"
PLAYER_UI = ":shared:video-player:video-player-ui"
MEDIAMP = ":shared:video-player:video-player-backend-mediamp"
DATA = ":shared:data"
UI = ":shared:ui:foundation"
DANMAKU = ":shared:danmaku:danmaku-ui"
APP = ":app:desktop"

# These are exact classes reviewed for this runner's non-hardware scope.
# Extending the allowlist requires reviewing the fixture and its real Test task.
ANDROID_TESTS = tuple("me.paxton.yanamix.videoplayer.backend.mediamp." + name for name in (
    "AndroidMediampBindingTest", "AndroidMediampCapabilitiesTest",
    "AndroidMediampMediaPlayerStateTest", "AndroidMediampTrackMappingTest",
))
CLASSES = {
    API: (
        "me.paxton.yanamix.videoplayer.api.PlayerEngineSettingsTest",
        "me.paxton.yanamix.videoplayer.api.mpv.DemuxerCacheStateParserTest",
        "me.paxton.yanamix.videoplayer.api.mpv.DiskCacheCutoffTest",
    ),
    PLAYER_UI: (
        "me.paxton.yanamix.videoplayer.ui.PlaybackSpeedFormatTest",
        "me.paxton.yanamix.videoplayer.ui.PlayerPlaybackActionTest",
        "me.paxton.yanamix.videoplayer.ui.TimelineTrackGeometryTest",
        "me.paxton.yanamix.videoplayer.ui.TimelineSubPixelMotionTest",
    ),
    MEDIAMP: (
        *ANDROID_TESTS,
        "me.paxton.yanamix.videoplayer.backend.mediamp.MediampPlayerBackendModuleTest",
        "me.paxton.yanamix.videoplayer.backend.mediamp.MediampActionFailureTest",
    ),
    DATA: (
        "me.paxton.yanamix.data.cache.CacheLifecycleTest",
        "me.paxton.yanamix.data.cache.DesktopCacheMigrationTest",
        "me.paxton.yanamix.data.cache.DesktopCacheWalTest",
        "me.paxton.yanamix.data.media.CacheInFlightCoordinatorTest",
        "me.paxton.yanamix.data.media.CacheObservationTest",
        "me.paxton.yanamix.data.media.CachingMediaRepositoryTest",
        "me.paxton.yanamix.data.media.SharedScopeMediaGcTest",
    ),
    UI: (
        "me.paxton.yanamix.ui.foundation.component.VisibleImageLoadOrderTest",
        "me.paxton.yanamix.ui.foundation.image.ImageRequestIdentityTest",
        "me.paxton.yanamix.ui.foundation.image.ImageTransitionPolicyTest",
        "me.paxton.yanamix.ui.foundation.theme.ResolveColorSchemeTest",
        "me.paxton.yanamix.ui.foundation.component.YanamixSideSheetDesktopTest",
    ),
    DANMAKU: (
        "me.paxton.yanamix.danmaku.ui.DanmakuHostStateTest",
        "me.paxton.yanamix.danmaku.ui.DanmakuCheckpointBufferTest",
        "me.paxton.yanamix.danmaku.ui.DanmakuTimelineIndexTest",
        "me.paxton.yanamix.danmaku.ui.DesktopAtlasInitializationTest",
        "me.paxton.yanamix.danmaku.ui.DesktopAtlasDrawTypePreparationTest",
    ),
    APP: (
        "me.paxton.yanamix.diagnostics.DesktopGcPolicyTest",
        "me.paxton.yanamix.diagnostics.DesktopPlaybackScenarioTest",
        "me.paxton.yanamix.diagnostics.AtlasCoroutineEnvironmentTest",
    ),
}
SPECIAL_TASKS = {
    **{name: "testAndroidHostTest" for name in ANDROID_TESTS},
    "me.paxton.yanamix.danmaku.ui.DesktopAtlasDrawTypePreparationTest": "desktopAtlasDrawTypePreparationTest",
    "me.paxton.yanamix.diagnostics.AtlasCoroutineEnvironmentTest": "atlasCoroutineEnvironmentTest",
}
METHOD = re.compile(r"[A-Za-z_][A-Za-z0-9_]*")
OUTPUT = Path("build/ci-diagnostics")


def selection(module, classname, method=""):
    if module not in CLASSES or classname not in CLASSES[module]:
        raise ValueError("Module/class pair is not in the diagnostics allowlist; see tools/ci/diagnostics_tests.py")
    if method and not METHOD.fullmatch(method):
        raise ValueError("Method must be one exact JVM identifier; patterns and Gradle options are not accepted")
    task_name = SPECIAL_TASKS.get(classname, "test" if module == APP else "desktopTest")
    task = module + ":" + task_name
    test_filter = classname + ("." + method if method else "")
    arguments = [task, "--tests", test_filter, "--rerun-tasks", "--no-build-cache",
                 "--continue", "--console=plain", "--stacktrace"]
    return {"module": module, "class": classname, "method": method, "task": task,
            "filter": test_filter, "gradle_arguments": arguments,
            "scope": "selected non-hardware fixture only; no GPU, physical display, playback or device validation"}


def report_directory(root, plan):
    module = plan["module"].lstrip(":").replace(":", "/")
    return root / module / "build/test-results" / plan["task"].rsplit(":", 1)[1]


def create_plan(root, module, classname, method=""):
    plan = selection(module, classname, method)
    module_path = root / module.lstrip(":").replace(":", "/")
    suffix = classname.replace(".", "/") + ".kt"
    areas = ("androidHostTest",) if classname in ANDROID_TESTS else ("commonTest", "desktopTest", "test")
    sources = [module_path / "src" / area / "kotlin" / suffix for area in areas]
    found = [path for path in sources if path.is_file()]
    if len(found) != 1:
        raise ValueError("Selected fixture source is missing or ambiguous on this ref")
    initial = list(report_directory(root, plan).glob("TEST-*.xml"))
    if initial:
        raise ValueError("Existing selected-task XML violates the clean-checkout freshness requirement; evidence was preserved")
    output = root / OUTPUT
    if output.exists():
        raise ValueError("Existing diagnostic evidence was preserved; use a fresh runner checkout")
    plan.update({"git_sha": os.environ.get("GITHUB_SHA"),
                 "source": found[0].relative_to(root).as_posix(),
                 "source_sha256": hashlib.sha256(found[0].read_bytes()).hexdigest(),
                 "initial_reports": []})
    output.mkdir(parents=True)
    (output / "plan.json").write_text(json.dumps(plan, indent=2) + "\n", encoding="utf-8")
    return plan


def collect(root, plan):
    expected = selection(plan["module"], plan["class"], plan["method"])
    if any(plan.get(key) != value for key, value in expected.items()):
        raise ValueError("Diagnostic plan no longer matches the exact allowlisted selection")
    if plan.get("initial_reports") != []:
        raise ValueError("Diagnostic plan does not establish an empty initial report directory")
    diagnostics = []
    source = root / plan["source"]
    if hashlib.sha256(source.read_bytes()).hexdigest() != plan["source_sha256"]:
        diagnostics.append("Selected fixture source changed after planning")
    if os.environ.get("GITHUB_SHA") != plan.get("git_sha"):
        diagnostics.append("Source commit changed after planning")
    tasks, exit_code, log_hash = report_tests.read_log(root / "gradle.log", diagnostics)
    if tasks.get(plan["task"]) != "EXECUTED":
        diagnostics.append(f"Selected Test task did not execute successfully: {tasks.get(plan['task'], 'MISSING')}")
    for task, state in tasks.items():
        if report_tests.is_test_task(task) and task != plan["task"] and state in ("EXECUTED", "FAILED"):
            diagnostics.append(f"Unexpected additional Test task: {task}")
    reports = []
    counts = defaultdict(Counter)
    module_path = plan["module"].lstrip(":").replace(":", "/")
    task_name = plan["task"].rsplit(":", 1)[1]
    for path in sorted(report_directory(root, plan).glob("TEST-*.xml")):
        try:
            cases, digest = report_tests.parse_xml(path, module_path, task_name)
        except (OSError, ValueError, ET.ParseError) as exc:
            diagnostics.append(f"Invalid selected-task XML {path.name}: {exc}")
            continue
        for *identity, outcome in cases:
            classname, method = identity[2:]
            if classname != plan["class"]:
                diagnostics.append(f"Unexpected test class in selected-task XML: {classname}")
            if plan["method"] and method.split("[", 1)[0] != plan["method"]:
                diagnostics.append(f"Unexpected test method in selected-task XML: {method}")
            counts[tuple(identity)][outcome] += 1
        reports.append({"path": path.relative_to(root).as_posix(), "sha256": digest, "tests": len(cases)})
    records = report_tests.records_from_counts(counts)
    totals = report_tests.totals(records)
    if not totals["tests"]:
        diagnostics.append("No actual JUnit testcase evidence for the selected fixture")
    if totals["failure"] or totals["error"]:
        diagnostics.append("Selected JUnit testcases contain failures/errors")
    if totals["skipped"]:
        diagnostics.append("Selected JUnit testcases were skipped; unavailable coverage is not a pass")
    environment = report_tests.environment()
    environment["virtual_display"] = os.environ.get("YANAMIX_TEST_VIRTUAL_DISPLAY", "not-marked; not proof of physical hardware")
    return {"schema_version": 1, "kind": "test-collection", "target": "diagnostics",
            "selection": plan, "environment": environment,
            "freshness_assumptions": ["selected-task XML absent before invocation", "--rerun-tasks --no-build-cache", "project build directories are not restored"],
            "gradle": {"exit_code": exit_code, "log_sha256": log_hash, "tasks": tasks},
            "reports": reports, "records": records, "totals": totals,
            "diagnostics": diagnostics, "ok": not diagnostics}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("plan", "collect"))
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    args = parser.parse_args(argv)
    try:
        if args.command == "plan":
            plan = create_plan(args.root, os.environ.get("DIAGNOSTICS_MODULE", ""),
                               os.environ.get("DIAGNOSTICS_CLASS", ""), os.environ.get("DIAGNOSTICS_METHOD", ""))
            print(json.dumps({key: plan[key] for key in ("task", "filter", "scope")}))
            return 0
        plan = json.loads((args.root / OUTPUT / "plan.json").read_text(encoding="utf-8"))
        report = collect(args.root, plan)
        report_tests.write_report(report, args.root / OUTPUT)
        for diagnostic in report["diagnostics"]:
            print(json.dumps(diagnostic), file=sys.stderr)
        return 0 if report["ok"] else 1
    except (OSError, ValueError, KeyError, TypeError) as exc:
        print(json.dumps(f"Diagnostic validation failed: {exc}"), file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
