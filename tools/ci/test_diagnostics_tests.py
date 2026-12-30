import copy
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import diagnostics_tests as diagnostics


CLASS = "me.paxton.yanamix.videoplayer.api.PlayerEngineSettingsTest"


class DiagnosticSelectionTest(unittest.TestCase):
    def test_only_exact_allowlisted_module_and_class_pairs_are_accepted(self):
        for module, classname in ((diagnostics.API, CLASS + "*"),
                                  (diagnostics.DATA, CLASS),
                                  ("--init-script=evil.gradle", CLASS),
                                  (diagnostics.DANMAKU, "me.paxton.yanamix.danmaku.ui.DesktopAtlasGpuTest")):
            with self.subTest(module=module, classname=classname), self.assertRaisesRegex(ValueError, "allowlist"):
                diagnostics.selection(module, classname)

    def test_method_cannot_inject_patterns_options_or_shell_commands(self):
        for method in ("*", "one two", "--init-script=evil", "method;whoami", "$(whoami)", "foo.bar", "method\nnext"):
            with self.subTest(method=method), self.assertRaisesRegex(ValueError, "exact JVM identifier"):
                diagnostics.selection(diagnostics.API, CLASS, method)
        plan = diagnostics.selection(diagnostics.API, CLASS, "validMethod_2")
        self.assertEqual(plan["gradle_arguments"][:3], [diagnostics.API + ":desktopTest", "--tests", CLASS + ".validMethod_2"])

    def test_special_fixtures_use_real_dedicated_tasks(self):
        cases = ((diagnostics.MEDIAMP, "me.paxton.yanamix.videoplayer.backend.mediamp.AndroidMediampBindingTest", "testAndroidHostTest"),
                 (diagnostics.DANMAKU, "me.paxton.yanamix.danmaku.ui.DesktopAtlasDrawTypePreparationTest", "desktopAtlasDrawTypePreparationTest"),
                 (diagnostics.APP, "me.paxton.yanamix.diagnostics.AtlasCoroutineEnvironmentTest", "atlasCoroutineEnvironmentTest"))
        for module, classname, task in cases:
            with self.subTest(classname=classname):
                self.assertEqual(diagnostics.selection(module, classname)["task"], module + ":" + task)


class DiagnosticEvidenceTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.environment = patch.dict(os.environ, {"GITHUB_SHA": "a" * 40})
        self.environment.start()
        self.addCleanup(self.environment.stop)
        self.source = self.root / "shared/video-player/video-player-api/src/commonTest/kotlin" / (CLASS.replace(".", "/") + ".kt")
        self.source.parent.mkdir(parents=True)
        self.source.write_text("// fixture source identity", encoding="utf-8")

    def plan(self, method=""):
        return diagnostics.create_plan(self.root, diagnostics.API, CLASS, method)

    def evidence(self, plan, state="", method="validMethod", outcome="", classname=CLASS, exit_code=0):
        (self.root / "gradle.log").write_text(
            f"> Task {plan['task']}{' ' + state if state else ''}\nGRADLE_EXIT={exit_code}\n", encoding="utf-8")
        folder = diagnostics.report_directory(self.root, plan)
        folder.mkdir(parents=True, exist_ok=True)
        (folder / "TEST-fixture.xml").write_text(
            f'<testsuite><testcase classname="{classname}" name="{method}">{outcome}</testcase></testsuite>', encoding="utf-8")

    def test_exact_executed_test_is_verified(self):
        plan = self.plan("validMethod")
        self.evidence(plan)
        report = diagnostics.collect(self.root, plan)
        self.assertTrue(report["ok"], report["diagnostics"])
        self.assertEqual(report["totals"]["passed"], 1)
        self.assertEqual(len(report["reports"]), 1)

    def test_cached_or_missing_execution_cannot_be_a_pass(self):
        plan = self.plan()
        for state in ("UP-TO-DATE", "FROM-CACHE", "NO-SOURCE", "SKIPPED"):
            with self.subTest(state=state):
                self.evidence(plan, state=state)
                self.assertFalse(diagnostics.collect(self.root, plan)["ok"])

    def test_missing_xml_cannot_be_a_pass(self):
        plan = self.plan()
        (self.root / "gradle.log").write_text(f"> Task {plan['task']}\nGRADLE_EXIT=0\n", encoding="utf-8")
        self.assertFalse(diagnostics.collect(self.root, plan)["ok"])

    def test_missing_exit_marker_cannot_be_a_pass(self):
        plan = self.plan()
        self.evidence(plan)
        (self.root / "gradle.log").write_text(f"> Task {plan['task']}\n", encoding="utf-8")
        self.assertFalse(diagnostics.collect(self.root, plan)["ok"])

    def test_failures_and_skips_remain_distinct_and_fail_evidence_check(self):
        plan = self.plan()
        for outcome, key in (("<failure message='assertion'/>", "failure"), ("<skipped/>", "skipped")):
            with self.subTest(outcome=key):
                self.evidence(plan, outcome=outcome)
                report = diagnostics.collect(self.root, plan)
                self.assertFalse(report["ok"])
                self.assertEqual(report["totals"][key], 1)

    def test_wrong_test_identity_cannot_be_a_pass(self):
        plan = self.plan("validMethod")
        self.evidence(plan, method="otherMethod")
        self.assertFalse(diagnostics.collect(self.root, plan)["ok"])
        self.evidence(plan, classname="other.Test")
        self.assertFalse(diagnostics.collect(self.root, plan)["ok"])

    def test_existing_xml_is_preserved_and_rejected_before_gradle(self):
        selection = diagnostics.selection(diagnostics.API, CLASS)
        folder = diagnostics.report_directory(self.root, selection)
        folder.mkdir(parents=True)
        old = folder / "TEST-old.xml"
        old.write_text("existing evidence", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "freshness"):
            self.plan()
        self.assertEqual(old.read_text(encoding="utf-8"), "existing evidence")

    def test_changed_plan_or_source_is_rejected(self):
        plan = self.plan()
        modified = copy.deepcopy(plan)
        modified["gradle_arguments"].append("--init-script=evil")
        with self.assertRaisesRegex(ValueError, "exact allowlisted"):
            diagnostics.collect(self.root, modified)
        self.evidence(plan)
        self.source.write_text("changed source", encoding="utf-8")
        self.assertFalse(diagnostics.collect(self.root, plan)["ok"])


if __name__ == "__main__":
    unittest.main()
