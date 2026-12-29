"""Standard-library fixtures; run with python -m unittest discover -s tools/ci."""

import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import report_tests as reports


class ReportTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)

    def xml(self, task, body='<testcase classname="example.Tests" name="passes"/>', attributes=''):
        module, name = task[1:].rsplit(":", 1)
        path = self.root / module.replace(":", "/") / "build/test-results" / name / "TEST-example.xml"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(f'<testsuite {attributes}>{body}</testsuite>', encoding="utf-8")
        return path

    def fixture(self, target="desktop", overrides=None, extra=()):
        tasks = list(reports.REQUIRED[target])
        if target == "desktop":
            tasks.append(":shared:feature:home:desktopTest")
        states = {task: "EXECUTED" for task in tasks}
        states.update(overrides or {})
        states.update(extra)
        for task, state in states.items():
            if reports.is_test_task(task) and state in ("EXECUTED", "FAILED"):
                self.xml(task)
        self.log(states)
        return states

    def log(self, tasks, marker="GRADLE_EXIT=0"):
        text = "\n".join(f"> Task {task}" + (f" {state}" if state != "EXECUTED" else "")
                         for task, state in tasks.items()) + "\n" + marker + "\n"
        (self.root / "gradle.log").write_text(text, encoding="utf-8")

    def save(self, directory, summary):
        path = directory / summary["target"] / "summary.json"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(summary), encoding="utf-8")

    def collection(self, target, records=()):
        return {"schema_version": 1, "kind": "test-collection", "target": target,
                "ok": True, "diagnostics": [], "records": list(records),
                "totals": reports.totals(records)}

    def record(self, method="same", **outcomes):
        return {"module": "shared/example", "task": "desktopTest", "class": "example.Tests",
                "method": method, "outcomes": outcomes or {"passed": 1}}

    def test_collect_success_and_no_source_modules(self):
        self.fixture(extra=((":shared:empty:desktopTest", "NO-SOURCE"),))
        result = reports.collect("desktop", self.root)
        self.assertTrue(result["ok"], result["diagnostics"])
        self.assertEqual(result["totals"]["tests"], 3)
        self.assertEqual(len(result["reports"]), 3)
        self.assertEqual(len(result["gradle"]["log_sha256"]), 64)

    def test_android_requires_host_tests_manifests_and_kotlin(self):
        self.fixture("android")
        result = reports.collect("android", self.root)
        self.assertTrue(result["ok"], result["diagnostics"])
        self.assertEqual(result["totals"]["tests"], 2)
        states = reports.REQUIRED["android"]
        self.fixture("android", {states[-1]: "UP-TO-DATE"})
        self.assertFalse(reports.collect("android", self.root)["ok"])

    def test_cached_skipped_and_no_source_main_tasks_are_not_passes(self):
        for state in ("NO-SOURCE", "UP-TO-DATE", "FROM-CACHE", "SKIPPED"):
            with self.subTest(state=state):
                self.fixture(overrides={reports.ATLAS: state})
                result = reports.collect("desktop", self.root)
                self.assertFalse(result["ok"])
                self.assertTrue(any("Required task did not execute" in item for item in result["diagnostics"]))

    def test_selector_must_execute_a_desktop_task(self):
        self.fixture(overrides={":shared:feature:home:desktopTest": "NO-SOURCE"})
        result = reports.collect("desktop", self.root)
        self.assertFalse(result["ok"])
        self.assertTrue(any("selector" in item for item in result["diagnostics"]))

    def test_missing_xml_and_empty_suite_fail(self):
        self.fixture()
        path = self.xml(reports.ATLAS, body="")
        result = reports.collect("desktop", self.root)
        self.assertTrue(any("no testcase" in item for item in result["diagnostics"]))
        path.unlink()
        result = reports.collect("desktop", self.root)
        self.assertTrue(any("no valid XML" in item for item in result["diagnostics"]))

    def test_stale_and_wrong_target_xml_are_excluded(self):
        self.fixture()
        path = self.xml(":shared:old:desktopTest")
        self.xml(reports.REQUIRED["android"][0])
        result = reports.collect("desktop", self.root)
        self.assertFalse(result["ok"])
        self.assertEqual(result["totals"]["tests"], 3)
        self.assertIn(path.relative_to(self.root).as_posix(), result["excluded_reports"])
        self.assertEqual(len(result["excluded_reports"]), 2)

    def test_missing_failed_duplicate_and_misordered_exit_markers(self):
        states = self.fixture()
        for marker in ("", "GRADLE_EXIT=1", "GRADLE_EXIT=0\nGRADLE_EXIT=0"):
            with self.subTest(marker=marker):
                self.log(states, marker)
                self.assertFalse(reports.collect("desktop", self.root)["ok"])
        self.log(states)
        with (self.root / "gradle.log").open("a", encoding="utf-8") as stream:
            stream.write("> Task :shared:extra:desktopTest\n")
        self.assertFalse(reports.collect("desktop", self.root)["ok"])

    def test_exit_alone_does_not_prove_gradle_started(self):
        self.log({})
        result = reports.collect("desktop", self.root)
        self.assertFalse(result["ok"])
        self.assertTrue(any("No actual Gradle task" in item for item in result["diagnostics"]))

    def test_utf16_log_and_interleaved_gradle_output(self):
        self.fixture()
        path = self.root / "gradle.log"
        text = path.read_text(encoding="utf-8")
        path.write_text(text, encoding="utf-16")
        self.assertTrue(reports.collect("desktop", self.root)["ok"])
        path.write_text(text.replace("GRADLE_EXIT=0", f"> Task {reports.ATLAS}\nGRADLE_EXIT=0"), encoding="utf-8")
        result = reports.collect("desktop", self.root)
        self.assertTrue(result["ok"], result["diagnostics"])
        self.assertEqual(result["totals"]["tests"], 3)
        path.write_text(text.replace("GRADLE_EXIT=0", f"> Task {reports.ATLAS} SKIPPED\nGRADLE_EXIT=0"), encoding="utf-8")
        self.assertFalse(reports.collect("desktop", self.root)["ok"])

    def test_resource_generation_is_not_a_test_task(self):
        self.fixture(extra=((":shared:ui:prepareComposeResourcesTaskForDesktopTest", "EXECUTED"),))
        self.assertFalse(reports.is_test_task(":shared:ui:prepareComposeResourcesTaskForDesktopTest"))
        self.assertTrue(reports.collect("desktop", self.root)["ok"])

    def test_self_closing_pass_not_misattributed_and_duplicates_preserved(self):
        self.fixture()
        self.xml(reports.ATLAS, '<testcase classname="C" name="same"/>'
                 '<testcase classname="C" name="same"/>'
                 '<testcase classname="C" name="fails"><failure message="bad"/></testcase>'
                 '<testcase classname="C" name="skip"><skipped/></testcase>')
        result = reports.collect("desktop", self.root)
        indexed = {record["method"]: record["outcomes"] for record in result["records"]
                   if record["task"] == reports.ATLAS.rsplit(":", 1)[-1]}
        self.assertEqual(indexed["same"], {"passed": 2})
        self.assertEqual(indexed["fails"], {"failure": 1})
        self.assertEqual(indexed["skip"], {"skipped": 1})
        self.assertFalse(result["ok"])

    def test_invalid_xml_declared_counts_and_missing_identity_fail(self):
        self.fixture()
        for body, attributes in (("<testcase", ""),
                                 ('<testcase classname="C" name="ok"/>', 'tests="2"'),
                                 ('<testcase name="no-class"/>', ""),
                                 ('<testcase classname="C" name="x"><failure/><error/></testcase>', "")):
            with self.subTest(body=body):
                self.xml(reports.ATLAS, body, attributes)
                self.assertFalse(reports.collect("desktop", self.root)["ok"])

    def test_executed_extra_test_without_report_fails(self):
        states = self.fixture()
        states[":datasource:example:desktopTest"] = "EXECUTED"
        self.log(states)
        result = reports.collect("desktop", self.root)
        self.assertTrue(any(":datasource:example:desktopTest" in item for item in result["diagnostics"]))

    def test_failed_task_is_not_hidden_by_zero_marker(self):
        self.fixture(overrides={":shared:feature:home:desktopTest": "FAILED"})
        self.assertFalse(reports.collect("desktop", self.root)["ok"])

    def test_invalid_log_encoding_and_missing_log_fail(self):
        self.assertFalse(reports.collect("desktop", self.root)["ok"])
        (self.root / "gradle.log").write_bytes(b"\xffinvalid")
        self.assertFalse(reports.collect("desktop", self.root)["ok"])

    def test_compare_duplicates_changes_removals_and_new_skips(self):
        current, baseline = self.root / "current", self.root / "baseline"
        for target in reports.TARGETS:
            self.save(current, self.collection(target, [self.record(passed=1, skipped=1), self.record("added")]))
            self.save(baseline, self.collection(target, [self.record(passed=2), self.record("removed")]))
        result = reports.compare(current, baseline)
        self.assertTrue(result["ok"], result["diagnostics"])
        self.assertEqual(result["current_totals"]["tests"], 6)
        self.assertEqual(result["baseline_totals"]["tests"], 6)
        self.assertTrue(result["baseline_complete"])
        for target in reports.TARGETS:
            delta = result["targets"][target]
            self.assertTrue(delta["compared"])
            self.assertEqual(delta["added"][0]["method"], "added")
            self.assertEqual(delta["removed"][0]["method"], "removed")
            self.assertEqual(delta["changed"][0]["before"], {"passed": 2})
            self.assertEqual(delta["newly_skipped"][0]["method"], "same")

    def test_missing_baseline_is_explicit_and_not_a_comparison(self):
        current = self.root / "current"
        for target in reports.TARGETS:
            self.save(current, self.collection(target, [self.record()]))
        result = reports.compare(current, self.root / "missing")
        self.assertTrue(result["ok"])
        self.assertIsNone(result["baseline_totals"])
        self.assertFalse(result["baseline_complete"])
        for delta in result["targets"].values():
            self.assertFalse(delta["compared"])
            self.assertEqual(delta["baseline_status"], "missing; not compared")
            self.assertEqual(delta["added"], [])

    def test_missing_current_duplicate_target_and_corrupt_summary_fail(self):
        current = self.root / "current"
        self.assertFalse(reports.compare(current)["ok"])
        self.save(current, self.collection("desktop"))
        self.assertFalse(reports.compare(current)["ok"])
        self.save(current, self.collection("android"))
        duplicate = current / "duplicate"
        duplicate.mkdir()
        (duplicate / "summary.json").write_text(json.dumps(self.collection("desktop")), encoding="utf-8")
        self.assertFalse(reports.compare(current)["ok"])
        (duplicate / "summary.json").write_text("{broken", encoding="utf-8")
        self.assertFalse(reports.compare(current)["ok"])

    def test_compare_failure_identity_survives_equal_failure_totals(self):
        current, baseline = self.root / "current", self.root / "baseline"
        for target in reports.TARGETS:
            for directory, method in ((current, "newFailure"), (baseline, "oldFailure")):
                summary = self.collection(target, [self.record(method, failure=1)])
                summary.update(ok=False, diagnostics=["JUnit reports contain failures/errors"])
                self.save(directory, summary)
        result = reports.compare(current, baseline)
        self.assertFalse(result["ok"])
        self.assertEqual(result["targets"]["desktop"]["failures"][0]["method"], "newFailure")
        self.assertEqual(result["targets"]["desktop"]["removed"][0]["method"], "oldFailure")

    def test_invalid_summary_counters_and_false_success_fail(self):
        for change in ({"totals": {}}, {"records": [self.record(passed=-1)]},
                       {"records": [self.record(), self.record()]}, {"ok": "true"},
                       {"diagnostics": ["failed"]}):
            with self.subTest(change=change):
                summary = self.collection("desktop", [self.record()])
                summary.update(change)
                self.save(self.root, summary)
                diagnostics = []
                self.assertEqual(reports.load_collections(self.root, diagnostics), {})
                self.assertTrue(diagnostics)

    def test_summary_markup_is_escaped_and_environment_allowlisted(self):
        self.fixture()
        report = reports.collect("desktop", self.root)
        report["diagnostics"].append('</pre><script>alert(1)</script> | [click](https://example.test)')
        destination = self.root / "out"
        step_summary = self.root / "github-summary.md"
        with patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": str(step_summary), "SECRET_TOKEN": "hidden"}):
            reports.write_report(report, destination)
        text = step_summary.read_text(encoding="utf-8")
        self.assertNotIn("<script>", text)
        self.assertIn("&lt;/pre&gt;", text)
        self.assertEqual(text, (destination / "summary.md").read_text(encoding="utf-8"))
        self.assertNotIn("SECRET_TOKEN", (destination / "environment.json").read_text(encoding="utf-8"))
        self.assertEqual(json.loads((destination / "summary.json").read_text(encoding="utf-8"))["target"], "desktop")

    def test_cli_writes_diagnostics_and_returns_nonzero(self):
        with patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": ""}):
            self.assertEqual(reports.main(["collect", "--target", "desktop", "--root", str(self.root),
                                           "--output", str(self.root / "out")]), 1)
        result = json.loads((self.root / "out/summary.json").read_text(encoding="utf-8"))
        self.assertFalse(result["ok"])
        self.assertTrue(result["diagnostics"])

    def test_cli_success_collect_and_compare(self):
        self.fixture()
        current = self.root / "current"
        with patch.dict(os.environ, {"GITHUB_STEP_SUMMARY": ""}):
            self.assertEqual(reports.main(["collect", "--target", "desktop", "--root", str(self.root),
                                           "--output", str(current / "desktop")]), 0)
            self.save(current, self.collection("android", [self.record()]))
            self.assertEqual(reports.main(["compare", "--current", str(current),
                                           "--output", str(self.root / "comparison")]), 0)
        result = json.loads((self.root / "comparison/comparison.json").read_text(encoding="utf-8"))
        self.assertFalse(result["targets"]["desktop"]["compared"])


if __name__ == "__main__":
    unittest.main()
