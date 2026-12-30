"""Collect fresh Gradle/JUnit evidence and compare downloaded CI summaries.

Collection assumes a clean checkout and one --rerun-tasks --no-build-cache Gradle
invocation, with its GRADLE_EXIT marker appended to root/gradle.log. Only reports
whose task actually executed in that invocation are counted. No Gradle, Git,
network, or downloaded artifact code is executed by this tool.
"""

import argparse
from collections import Counter, defaultdict
from datetime import datetime, timezone
import hashlib
import html
import json
import os
from pathlib import Path
import platform
import re
import sys
import xml.etree.ElementTree as ET


TARGETS = ("desktop", "android")
ATLAS = ":shared:danmaku:danmaku-ui:desktopAtlasDrawTypePreparationTest"
REQUIRED = {
    "desktop": (":app:desktop:test", ATLAS),
    "android": (
        ":shared:platform:android:testAndroidHostTest",
        ":shared:video-player:video-player-backend-mediamp:testAndroidHostTest",
        ":app:android-mobile:processDebugMainManifest",
        ":app:android-tv:processDebugMainManifest",
        ":app:android-mobile:compileDebugKotlin",
        ":app:android-tv:compileDebugKotlin",
    ),
}
TASK_LINE = re.compile(r"^> Task (:[\w:.-]+)(?: (NO-SOURCE|UP-TO-DATE|FROM-CACHE|SKIPPED|FAILED))?$")
EXIT_LINE = re.compile(r"^GRADLE_EXIT=(-?\d+)$")
OUTCOMES = ("passed", "skipped", "failure", "error")
IDENTITY = ("module", "task", "class", "method")


def is_test_task(task):
    name = task.rsplit(":", 1)[-1]
    # Resource preparation tasks also end in "Test" in a Compose KMP build.
    return name in {"test", "desktopTest", "testAndroidHostTest"} or task == ATLAS


def target_accepts(target, task):
    name = task.rsplit(":", 1)[-1]
    if target == "desktop":
        return name == "desktopTest" or task in REQUIRED["desktop"]
    return task in REQUIRED["android"][:2]


def read_log(path, diagnostics):
    tasks = {}
    try:
        raw = path.read_bytes()
        # pwsh 7 Tee-Object uses UTF-8; a BOM also permits Windows PowerShell logs.
        encoding = "utf-16" if raw.startswith((b"\xff\xfe", b"\xfe\xff")) else "utf-8-sig"
        lines = raw.decode(encoding).splitlines()
    except (OSError, UnicodeError) as exc:
        diagnostics.append(f"Cannot read gradle.log: {exc}")
        return tasks, None, None
    exits = []
    marker_seen = False
    for line in lines:
        line = line.strip()
        marker = EXIT_LINE.fullmatch(line)
        if marker:
            exits.append(int(marker[1]))
            marker_seen = True
        match = TASK_LINE.fullmatch(line)
        if match:
            task, state = match[1], match[2] or "EXECUTED"
            if marker_seen:
                diagnostics.append(f"Task after exit marker: {task}")
            # Gradle prints another plain task header when interleaved worker output
            # resumes. Count it once, but never discard conflicting outcomes.
            if task in tasks and tasks[task] != state:
                diagnostics.append(f"Conflicting task results for {task}: {tasks[task]} and {state}")
            tasks[task] = state
            if state == "FAILED":
                diagnostics.append(f"Gradle task failed: {task}")
    if len(exits) != 1 or exits[0] != 0:
        diagnostics.append(f"Expected exactly one GRADLE_EXIT=0, found {exits}")
    if not tasks:
        diagnostics.append("No actual Gradle task output in gradle.log")
    return tasks, exits[0] if len(exits) == 1 else None, hashlib.sha256(raw).hexdigest()


def parse_xml(path, module, task):
    raw = path.read_bytes()
    root = ET.fromstring(raw)
    if root.tag not in ("testsuite", "testsuites"):
        raise ValueError(f"unexpected JUnit root {root.tag!r}")
    cases = []
    for suite in root.iter("testsuite"):
        children = suite.findall("testcase")
        counts = Counter()
        for case in children:
            classname, method = case.get("classname"), case.get("name")
            if not classname or not method:
                raise ValueError("testcase must have classname and name")
            statuses = [state for state in OUTCOMES[1:] if case.find(state) is not None]
            if len(statuses) > 1:
                raise ValueError(f"conflicting testcase outcomes: {classname}.{method}")
            outcome = statuses[0] if statuses else "passed"
            counts[outcome] += 1
            cases.append((module, task, classname, method, outcome))
        # Gradle emits leaf testsuites. Check declared counters against their
        # direct testcase children instead of trusting potentially stale totals.
        if not suite.findall("testsuite"):
            expected = {"tests": len(children), "failures": counts["failure"],
                        "errors": counts["error"], "skipped": counts["skipped"]}
            for name, count in expected.items():
                if name in suite.attrib and int(suite.attrib[name]) != count:
                    raise ValueError(f"{name}={suite.attrib[name]} disagrees with testcase count {count}")
    if not cases:
        raise ValueError("JUnit report contains no testcase")
    return cases, hashlib.sha256(raw).hexdigest()


def records_from_counts(counts):
    return [dict(zip(IDENTITY, key), outcomes=dict(sorted(outcomes.items())))
            for key, outcomes in sorted(counts.items())]


def totals(records):
    counts = Counter({state: 0 for state in OUTCOMES})
    for record in records:
        counts.update(record["outcomes"])
    return {"tests": counts.total(), **counts}


def environment():
    names = ("RUNNER_OS", "RUNNER_ARCH", "RUNNER_ENVIRONMENT", "ImageOS", "ImageVersion",
             "GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT", "GITHUB_EVENT_NAME",
             "GITHUB_REF", "GITHUB_HEAD_REF", "GITHUB_BASE_REF", "JAVA_VERSION")
    return {"python": platform.python_version(), "platform": platform.platform(),
            "ci": {name: os.environ[name] for name in names if name in os.environ}}


def collect(target, root):
    diagnostics = []
    tasks, exit_code, log_hash = read_log(root / "gradle.log", diagnostics)
    for task in REQUIRED[target]:
        if tasks.get(task) != "EXECUTED":
            diagnostics.append(f"Required task did not execute: {task} ({tasks.get(task, 'MISSING')})")
    if target == "desktop" and not any(
            task.endswith(":desktopTest") and state == "EXECUTED" for task, state in tasks.items()):
        diagnostics.append("desktopTest selector produced no executed desktopTest task")

    counts = defaultdict(Counter)
    reports = []
    excluded = []
    covered = Counter()
    for area in ("app", "shared", "datasource"):
        for path in sorted(root.glob(f"{area}/**/build/test-results/*/TEST-*.xml")):
            relative = path.relative_to(root)
            module_path, tail = relative.as_posix().split("/build/test-results/", 1)
            if "build" in Path(module_path).parts:
                continue
            task_name = tail.split("/", 1)[0]
            task = ":" + module_path.replace("/", ":") + ":" + task_name
            report_name = relative.as_posix()
            if tasks.get(task) not in ("EXECUTED", "FAILED") or not target_accepts(target, task):
                excluded.append(report_name)
                diagnostics.append(f"Unmatched/stale or wrong-target XML: {report_name} ({tasks.get(task, 'MISSING')})")
                continue
            try:
                cases, digest = parse_xml(path, module_path, task_name)
            except (OSError, ET.ParseError, ValueError) as exc:
                diagnostics.append(f"Invalid XML {report_name}: {exc}")
                continue
            for *identity, outcome in cases:
                counts[tuple(identity)][outcome] += 1
            covered[task] += len(cases)
            reports.append({"path": report_name, "sha256": digest, "tests": len(cases)})
    for task, state in sorted(tasks.items()):
        if is_test_task(task) and state in ("EXECUTED", "FAILED"):
            if not target_accepts(target, task):
                diagnostics.append(f"Unexpected executed Test task for {target}: {task}")
            elif not covered[task]:
                diagnostics.append(f"Executed Test task has no valid XML/testcase: {task}")
        elif is_test_task(task) and target_accepts(target, task) and state not in ("NO-SOURCE",):
            diagnostics.append(f"Test task was not executed: {task} ({state})")
    records = records_from_counts(counts)
    result_totals = totals(records)
    if not records:
        diagnostics.append("No verified testcase evidence collected")
    if result_totals["failure"] or result_totals["error"]:
        diagnostics.append("JUnit reports contain failures/errors")
    return {"schema_version": 1, "kind": "test-collection", "target": target,
            "created_at": datetime.now(timezone.utc).isoformat(), "environment": environment(),
            "freshness_assumptions": ["clean checkout", "one --rerun-tasks --no-build-cache invocation"],
            "gradle": {"exit_code": exit_code, "log_sha256": log_hash, "tasks": tasks},
            "reports": reports, "excluded_reports": excluded, "records": records,
            "totals": result_totals, "diagnostics": diagnostics, "ok": not diagnostics}


def load_collections(directory, diagnostics):
    found = {}
    paths = sorted(directory.rglob("summary.json")) if directory.is_dir() else []
    for path in paths:
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            if data.get("schema_version") != 1 or data.get("kind") != "test-collection":
                raise ValueError("unsupported summary schema/kind")
            target = data["target"]
            if target not in TARGETS or target in found:
                raise ValueError(f"unknown/duplicate target {target!r}")
            seen = set()
            for record in data["records"]:
                key = tuple(record[name] for name in IDENTITY)
                if any(not isinstance(value, str) or not value for value in key) or key in seen:
                    raise ValueError("invalid/duplicate test identity")
                seen.add(key)
                outcomes = record["outcomes"]
                if not outcomes or any(name not in OUTCOMES or type(count) is not int or count <= 0
                                       for name, count in outcomes.items()):
                    raise ValueError("invalid outcome counts")
            if totals(data["records"]) != data["totals"]:
                raise ValueError("totals do not match records")
            if type(data["ok"]) is not bool or not isinstance(data["diagnostics"], list):
                raise ValueError("invalid collection status")
            if data["ok"] and (data["diagnostics"] or data["totals"]["failure"] or data["totals"]["error"]):
                raise ValueError("collection claims success despite diagnostics/failures")
            found[target] = data
        except (OSError, UnicodeError, ValueError, KeyError, TypeError, AttributeError) as exc:
            diagnostics.append(f"Invalid summary {path}: {exc}")
    return found


def index_records(summary):
    return {tuple(record[name] for name in IDENTITY): Counter(record["outcomes"])
            for record in summary["records"]}


def compare(current_dir, baseline_dir=None):
    diagnostics = []
    current = load_collections(current_dir, diagnostics)
    baseline = load_collections(baseline_dir, diagnostics) if baseline_dir is not None else {}
    targets = {}
    for target in TARGETS:
        now = current.get(target)
        before = baseline.get(target)
        if now is None:
            diagnostics.append(f"Missing current summary for {target}")
        elif not now["ok"]:
            diagnostics.append(f"Current {target} collection failed: {now['diagnostics']}")
        result = {"compared": now is not None and before is not None,
                  "baseline_status": "available" if before is not None else "missing; not compared",
                  "current_totals": now["totals"] if now else None,
                  "baseline_totals": before["totals"] if before else None,
                  "added": [], "removed": [], "changed": [], "newly_skipped": [], "failures": []}
        if before is not None and not before["ok"]:
            result["baseline_status"] = "failed collection; comparison uses available evidence only"
        if now is not None:
            new = index_records(now)
            result["failures"] = records_from_counts({key: values for key, values in new.items()
                                                      if values["failure"] or values["error"]})
            if before is not None:
                old = index_records(before)
                result["added"] = records_from_counts({key: new[key] for key in new.keys() - old.keys()})
                result["removed"] = records_from_counts({key: old[key] for key in old.keys() - new.keys()})
                result["changed"] = [dict(zip(IDENTITY, key), before=dict(old[key]), after=dict(new[key]))
                                     for key in sorted(new.keys() & old.keys()) if old[key] != new[key]]
                result["newly_skipped"] = records_from_counts({key: values for key, values in new.items()
                                                               if values["skipped"] > old.get(key, Counter())["skipped"]})
        targets[target] = result
    aggregate = totals([record for summary in current.values() for record in summary["records"]])
    baseline_aggregate = totals([record for summary in baseline.values() for record in summary["records"]])
    return {"schema_version": 1, "kind": "test-comparison", "targets": targets,
            "current_totals": aggregate, "baseline_totals": baseline_aggregate if baseline else None,
            "baseline_complete": all(target in baseline for target in TARGETS),
            "diagnostics": diagnostics, "ok": not diagnostics}


def markdown(report):
    # Treat artifact-derived names as inert text, including newlines, pipes,
    # Markdown and closing HTML tags. No artifact data becomes active markup.
    lines = []
    if report["kind"] == "test-collection":
        lines += [f"{report['target']}: {'PASS' if report['ok'] else 'FAIL'}",
                  json.dumps(report["totals"], ensure_ascii=False)]
        lines += [json.dumps(record, ensure_ascii=False) for record in report["records"]
                  if any(record["outcomes"].get(state) for state in ("failure", "error", "skipped"))]
        lines += [f"{task}: {state}" for task, state in sorted(report["gradle"]["tasks"].items())
                  if is_test_task(task)]
    else:
        lines += [f"Comparison: {'PASS' if report['ok'] else 'FAIL'}",
                  "Current aggregate: " + json.dumps(report["current_totals"], ensure_ascii=False),
                  "Baseline aggregate (available targets): " + json.dumps(report["baseline_totals"], ensure_ascii=False),
                  f"Baseline covers both targets: {report['baseline_complete']}"]
        for target, result in report["targets"].items():
            lines += [f"{target}: baseline {result['baseline_status']}",
                      "Current: " + json.dumps(result["current_totals"]),
                      "Baseline: " + json.dumps(result["baseline_totals"])]
            for name in ("added", "removed", "changed", "newly_skipped", "failures"):
                lines.append(f"{name}: {len(result[name])} identities")
                lines.extend(json.dumps(item, ensure_ascii=False) for item in result[name])
    lines += [f"ERROR: {diagnostic}" for diagnostic in report["diagnostics"]]
    return "<pre>" + html.escape("\n".join(lines), quote=True) + "</pre>\n"


def write_report(report, output):
    output.mkdir(parents=True, exist_ok=True)
    name = "summary.json" if report["kind"] == "test-collection" else "comparison.json"
    (output / name).write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    if "environment" in report:
        (output / "environment.json").write_text(json.dumps(report["environment"], indent=2) + "\n", encoding="utf-8")
    summary = markdown(report)
    (output / "summary.md").write_text(summary, encoding="utf-8")
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as stream:
            stream.write(summary)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    collector = commands.add_parser("collect")
    collector.add_argument("--target", choices=TARGETS, required=True)
    collector.add_argument("--root", type=Path, default=Path("."))
    collector.add_argument("--output", type=Path, required=True)
    comparison = commands.add_parser("compare")
    comparison.add_argument("--current", type=Path, required=True)
    comparison.add_argument("--baseline", type=Path)
    comparison.add_argument("--output", type=Path, required=True)
    args = parser.parse_args(argv)
    try:
        report = (collect(args.target, args.root) if args.command == "collect"
                  else compare(args.current, args.baseline))
        write_report(report, args.output)
    except (OSError, UnicodeError, ValueError) as exc:
        print(json.dumps(f"Report generation failed: {exc}"), file=sys.stderr)
        return 1
    for diagnostic in report["diagnostics"]:
        # Keep embedded newlines/workflow-command syntax in artifact data inert.
        print(json.dumps(diagnostic, ensure_ascii=True), file=sys.stderr)
    print(json.dumps({"ok": report["ok"], "output": str(args.output)}))
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
