"""Offline checks for the actual verification job scripts. Needs PyYAML and pwsh."""

import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

import yaml


WORKFLOWS = Path(__file__).resolve().parents[2] / ".github/workflows"


def workflow(name):
    # BaseLoader keeps YAML keys like 'on' and Actions expressions as strings.
    return yaml.load((WORKFLOWS / name).read_text(encoding="utf-8"), Loader=yaml.BaseLoader)


def outcomes(job, cases):
    """Run the inline step body against each set of simulated runner variables."""
    step = job["steps"][-1]
    script = """
    $ErrorActionPreference = 'Stop'
    $check = {
    """ + step["run"] + """
    }
    foreach ($case in (Get-Content -Raw -LiteralPath $env:CASES | ConvertFrom-Json -AsHashtable)) {
        foreach ($key in $case.Keys) { Set-Item "env:$key" $case[$key] }
        try { & $check | Out-Null; 'pass' } catch { 'fail' }
    }
    """
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp) / "cases.json"
        path.write_text(json.dumps(cases), encoding="utf-8")
        env = dict(os.environ, CASES=str(path), GITHUB_STEP_SUMMARY=str(Path(tmp) / "summary"))
        result = subprocess.run(["pwsh", "-NoProfile", "-NonInteractive", "-Command", script],
                                env=env, check=True, text=True, stdout=subprocess.PIPE)
        return result.stdout.splitlines()


class VerificationSmokeTest(unittest.TestCase):
    def test_event_and_runner_wiring(self):
        caller = workflow("verify.yml")
        shared = workflow("_verify.yml")
        self.assertEqual(set(caller["on"]["pull_request"]["types"]),
                         {"opened", "reopened", "synchronize", "ready_for_review", "converted_to_draft", "labeled"})
        selected = "github.event.action != 'labeled' || github.event.label.name == 'ci:full'"
        self.assertIn(selected, caller["concurrency"]["group"])
        self.assertEqual(caller["jobs"]["checks"]["if"], selected)
        self.assertEqual(caller["jobs"]["verify"]["if"], f"always() && ({selected})")
        name = caller["jobs"]["verify"]["name"]
        self.assertIn("github.event_name == 'workflow_dispatch' && 'verify-manual'", name)
        self.assertIn("github.event.pull_request.draft && 'draft-preview'", name)
        self.assertIn("github.event.action == 'labeled' && github.event.label.name == 'ci:full'", name)
        self.assertIn("needs.checks.outputs.mode == 'docs'", name)
        self.assertTrue(name.endswith("&& 'verify' || 'pr-preview' }}"))
        self.assertEqual(caller["jobs"]["checks"]["with"]["allow_pr_shortcuts"], "true")
        self.assertEqual(shared["on"]["workflow_call"]["inputs"]["allow_pr_shortcuts"]["default"], "false")
        jobs = shared["jobs"]
        self.assertEqual(jobs["regression"]["runs-on"], "windows-2025")
        self.assertEqual(jobs["regression"]["strategy"]["matrix"]["target"], ["desktop", "android"])
        self.assertEqual(jobs["regression"]["if"], "needs.plan.outputs.mode == 'full'")
        self.assertEqual(jobs["comparison"]["if"],
                         "!cancelled() && needs.plan.result == 'success' && needs.plan.outputs.mode == 'full'")
        self.assertNotIn("ubuntu_helpers", shared["on"]["workflow_call"]["inputs"])
        self.assertNotIn("ubuntu_helpers", caller["jobs"]["checks"]["with"])
        for job in [*(j for j in jobs.values() if "uses" not in j), caller["jobs"]["verify"]]:
            self.assertEqual(job["runs-on"], "windows-2025")

    def test_only_requested_full_pr_can_run_package_matrix(self):
        self.assertEqual(set(workflow("build.yml")["on"]), {"workflow_dispatch"})
        jobs = workflow("_verify.yml")["jobs"]
        package = jobs["package"]
        self.assertEqual(package["uses"], "./.github/workflows/_package.yml")
        self.assertEqual(package["with"], {"target": "all", "variant": "release", "official": "false"})
        self.assertIn("needs.plan.outputs.package_required == 'true'", package["if"])
        self.assertIn("needs.plan.outputs.mode == 'full'", package["if"])
        self.assertIn("package", jobs["complete"]["needs"])

    def test_gradle_cache_uses_build_inputs_and_only_dev_can_write(self):
        steps = workflow("../actions/setup-build/action.yml")["runs"]["steps"]
        idx = next(i for i, step in enumerate(steps)
                   if step.get("uses", "").startswith("gradle/actions/setup-gradle@"))
        self.assertIn("python tools/ci/gradle_cache.py", steps[idx - 1]["run"])
        self.assertRegex(steps[idx]["uses"], r"@[a-f0-9]{40}$")
        settings = steps[idx]["with"]
        self.assertEqual(settings["cache-read-only"],
                         "${{ github.event_name != 'push' || github.ref != 'refs/heads/dev' }}")
        self.assertIn("caches/build-cache-1", settings["gradle-home-cache-excludes"])
        self.assertFalse(any("actions/cache@" in step.get("uses", "") for step in steps))

    def test_result_gate(self):
        job = workflow("_verify.yml")["jobs"]["complete"]
        cases = [
            ("full", "success", "success", "success", "pass"),
            ("preview", "success", "skipped", "skipped", "pass"),
            ("preview", "success", "success", "success", "fail"),
            ("draft", "success", "skipped", "skipped", "pass"),
            ("docs", "success", "skipped", "skipped", "pass"),
            ("", "success", "success", "success", "fail"),
            ("unknown", "success", "success", "success", "fail"),
            ("draft", "failure", "skipped", "skipped", "fail"),
            ("docs", "success", "success", "skipped", "fail"),
            ("full", "success", "skipped", "skipped", "fail"),
            ("full", "success", "failure", "success", "fail"),
            ("full", "success", "cancelled", "success", "fail"),
            ("full", "success", "success", "failure", "fail"),
        ]
        inputs = [dict(MODE=m, PLAN_RESULT=p, REGRESSION_RESULT=r, COMPARISON_RESULT=c, PR_SHORTCUTS="true",
                       PACKAGE_REQUIRED="false", PACKAGE_RESULT="skipped")
                  for m, p, r, c, _ in cases]
        for mode in ("draft", "docs", "preview"):
            inputs.append(dict(MODE=mode, PLAN_RESULT="success", REGRESSION_RESULT="skipped",
                               COMPARISON_RESULT="skipped", PR_SHORTCUTS="false",
                               PACKAGE_REQUIRED="false", PACKAGE_RESULT="skipped"))
        expected = [case[-1] for case in cases] + ["fail"] * 3
        for required, result, outcome in [("true", "success", "pass"), ("true", "failure", "fail"),
                                          ("true", "skipped", "fail"), ("false", "success", "fail"),
                                          ("", "skipped", "fail"), ("true", "cancelled", "fail")]:
            inputs.append(dict(inputs[0], PACKAGE_REQUIRED=required, PACKAGE_RESULT=result))
            expected.append(outcome)
        self.assertEqual(outcomes(job, inputs), expected)

    def test_caller_rejects_wrong_mode_for_event(self):
        job = workflow("verify.yml")["jobs"]["verify"]
        cases = [
            ("pull_request", "true", "draft", "success", "pass"),
            ("pull_request", "false", "docs", "success", "pass"),
            ("pull_request", "false", "preview", "success", "pass"),
            ("pull_request", "false", "full", "success", "fail"),
            ("pull_request", "false", "draft", "success", "fail"),
            ("pull_request", "true", "full", "success", "fail"),
            ("pull_request", "false", "", "success", "fail"),
            ("pull_request", "false", "full", "cancelled", "fail"),
            ("push", "", "docs", "success", "fail"),
            ("workflow_dispatch", "", "draft", "success", "fail"),
            ("push", "", "full", "success", "pass"),
        ]
        inputs = [dict(GITHUB_EVENT_NAME=e, PR_DRAFT=d, MODE=m, RESULT=r, REQUESTED="false")
                  for e, d, m, r, _ in cases]
        expected = [case[-1] for case in cases]
        for mode, result, outcome in [("full", "success", "pass"), ("docs", "success", "pass"),
                                      ("preview", "success", "fail"), ("full", "failure", "fail"),
                                      ("full", "cancelled", "fail"), ("", "success", "fail")]:
            inputs.append(dict(GITHUB_EVENT_NAME="pull_request", PR_DRAFT="false", MODE=mode,
                               RESULT=result, REQUESTED="true"))
            expected.append(outcome)
        self.assertEqual(outcomes(job, inputs), expected)


if __name__ == "__main__":
    unittest.main()
