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
    def test_control_upload_path_matches_the_collector_target(self):
        job = workflow("_verify.yml")["jobs"]["regression"]
        self.assertEqual(job["env"]["VERIFY_TARGET"],
                         "${{ matrix.target == 'android-windows' && 'android' || matrix.target }}")
        upload = next(step for step in job["steps"] if step.get("name") == "Preserve target summary")
        self.assertEqual(upload["with"]["path"], "ci-reports/${{ env.VERIFY_TARGET }}/*")
        self.assertIn("matrix.target == 'android-windows' && 'control'", upload["with"]["name"])

    def test_event_and_runner_wiring(self):
        caller = workflow("verify.yml")
        shared = workflow("_verify.yml")
        self.assertEqual(set(caller["on"]["pull_request"]["types"]),
                         {"opened", "reopened", "synchronize", "ready_for_review", "converted_to_draft"})
        self.assertEqual(caller["jobs"]["verify"]["name"],
                         "${{ github.event_name == 'pull_request' && github.event.pull_request.draft && 'draft-preview' || 'verify' }}")
        self.assertEqual(caller["jobs"]["verify"]["if"], "always()")
        self.assertEqual(caller["jobs"]["checks"]["with"]["allow_pr_shortcuts"], "true")
        self.assertEqual(shared["on"]["workflow_call"]["inputs"]["allow_pr_shortcuts"]["default"], "false")
        jobs = shared["jobs"]
        self.assertEqual(caller["jobs"]["checks"]["with"]["android_trial"],
                         "${{ github.event_name == 'workflow_dispatch' && github.ref == 'refs/heads/ci/verify-ab-20261231' }}")
        self.assertEqual(shared["on"]["workflow_call"]["inputs"]["android_trial"]["default"], "false")
        self.assertEqual(jobs["regression"]["runs-on"],
                         "${{ inputs.android_trial && matrix.target == 'android' && 'ubuntu-latest' || 'windows-2025' }}")
        self.assertEqual(jobs["regression"]["strategy"]["matrix"]["target"],
                         """${{ fromJSON(inputs.android_trial && '["desktop","android","android-windows"]' || '["desktop","android"]') }}""")
        self.assertEqual(jobs["regression"]["if"], "needs.plan.outputs.mode == 'full'")
        self.assertEqual(jobs["comparison"]["if"],
                         "always() && needs.plan.result == 'success' && needs.plan.outputs.mode == 'full'")
        self.assertEqual(shared["on"]["workflow_call"]["inputs"]["ubuntu_helpers"]["default"], "false")
        self.assertEqual(caller["jobs"]["checks"]["with"]["ubuntu_helpers"],
                         "${{ github.event_name == 'workflow_dispatch' }}")
        for name in ("plan", "comparison", "complete"):
            self.assertEqual(jobs[name]["runs-on"], "${{ inputs.ubuntu_helpers && 'ubuntu-latest' || 'windows-2025' }}")

    def test_result_gate(self):
        job = workflow("_verify.yml")["jobs"]["complete"]
        cases = [
            ("full", "success", "success", "success", "pass"),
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
        inputs = [dict(MODE=m, PLAN_RESULT=p, REGRESSION_RESULT=r, COMPARISON_RESULT=c, PR_SHORTCUTS="true")
                  for m, p, r, c, _ in cases]
        for mode in ("draft", "docs"):
            inputs.append(dict(MODE=mode, PLAN_RESULT="success", REGRESSION_RESULT="skipped",
                               COMPARISON_RESULT="skipped", PR_SHORTCUTS="false"))
        self.assertEqual(outcomes(job, inputs), [case[-1] for case in cases] + ["fail", "fail"])

    def test_caller_rejects_wrong_mode_for_event(self):
        job = workflow("verify.yml")["jobs"]["verify"]
        cases = [
            ("pull_request", "true", "draft", "success", "pass"),
            ("pull_request", "false", "docs", "success", "pass"),
            ("pull_request", "false", "full", "success", "pass"),
            ("pull_request", "false", "draft", "success", "fail"),
            ("pull_request", "true", "full", "success", "fail"),
            ("pull_request", "false", "", "success", "fail"),
            ("pull_request", "false", "full", "cancelled", "fail"),
            ("push", "", "docs", "success", "fail"),
            ("workflow_dispatch", "", "draft", "success", "fail"),
            ("push", "", "full", "success", "pass"),
        ]
        inputs = [dict(GITHUB_EVENT_NAME=e, PR_DRAFT=d, MODE=m, RESULT=r) for e, d, m, r, _ in cases]
        self.assertEqual(outcomes(job, inputs), [case[-1] for case in cases])


if __name__ == "__main__":
    unittest.main()
