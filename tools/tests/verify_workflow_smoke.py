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
        env = dict(os.environ, CASES=str(path), GITHUB_STEP_SUMMARY=str(Path(tmp) / "summary"),
                   GITHUB_OUTPUT=str(Path(tmp) / "outputs"))
        result = subprocess.run(["pwsh", "-NoProfile", "-NonInteractive", "-Command", script],
                                env=env, check=True, text=True, stdout=subprocess.PIPE)
        return result.stdout.splitlines()


class WorkflowSelectionTest(unittest.TestCase):
    """Run the actual reusable workflow selector with synthetic GitHub context."""

    def select(self, **overrides):
        script = workflow("_package.yml")["jobs"]["select"]["steps"][0]["run"]
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            file = root / "select.ps1"
            output = root / "output.txt"
            file.write_text(script, encoding="utf-8")
            env = dict(os.environ, TARGET="android-all", VARIANT="nightly", OFFICIAL="false", CHANNEL="nightly",
                       NIGHTLY_CODE="42", EVENT_NAME="workflow_dispatch", SOURCE_REF="refs/heads/dev",
                       WINDOWS_DISTRIBUTION_APPROVED="false", NIGHTLY_WINDOWS_X64_APPROVED_SHA256="",
                       UPLOAD_PACKAGES="true", GITHUB_OUTPUT=str(output))
            env.update(overrides)
            result = subprocess.run(["pwsh", "-NoProfile", "-NonInteractive", "-File", str(file)], env=env,
                                    capture_output=True)
            fields = dict(line.split("=", 1) for line in output.read_text(encoding="utf-8-sig").splitlines()) if output.exists() else {}
            return result, fields

    def test_nightly_android_selection_and_legacy_official_channel(self):
        for target, expected in (("android-all", ["android-mobile", "android-tv"]), ("android-mobile", ["android-mobile"]),
                                 ("android-tv", ["android-tv"])):
            with self.subTest(target=target):
                result, fields = self.select(TARGET=target)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(json.loads(fields["targets"]), expected)
                self.assertEqual(fields["channel"], "nightly")
        for tag, channel in (("v1.0.0", "stable"), ("v1.0.0-rc.1", "preview"), ("v1.0.0-alpha.0", "preview")):
            result, fields = self.select(TARGET="all", VARIANT="release", OFFICIAL="true", CHANNEL="development",
                                         NIGHTLY_CODE="", EVENT_NAME="push", SOURCE_REF="refs/tags/" + tag)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(fields["channel"], channel)

    def test_rejects_untrusted_sources_channels_and_unapproved_windows_nightly(self):
        cases = [dict(SOURCE_REF="refs/heads/feature"), dict(SOURCE_REF="refs/heads/Dev"),
                 dict(EVENT_NAME="schedule", SOURCE_REF="refs/heads/main"),
                 dict(EVENT_NAME="pull_request"), dict(EVENT_NAME="push"), dict(OFFICIAL="true"),
                 dict(TARGET="all"), dict(TARGET="windows-msi"), dict(TARGET="windows-portable"),
                 dict(VARIANT="release"), dict(NIGHTLY_CODE=""), dict(NIGHTLY_CODE="2100000001"),
                 dict(CHANNEL="stable", VARIANT="release", NIGHTLY_CODE=""),
                 dict(CHANNEL="development", VARIANT="release", NIGHTLY_CODE="42"),
                 dict(CHANNEL="preview", VARIANT="release", NIGHTLY_CODE="", OFFICIAL="true"),
                 dict(CHANNEL="stable", VARIANT="release", NIGHTLY_CODE="", OFFICIAL="true", EVENT_NAME="push", SOURCE_REF="refs/tags/v1.0.0-rc.1")]
        for overrides in cases:
            with self.subTest(overrides=overrides):
                result, fields = self.select(**overrides)
                self.assertNotEqual(result.returncode, 0, result.stdout)
                self.assertNotIn("targets", fields)

    def test_approved_nightly_portable_and_development_pr_inspection(self):
        result, fields = self.select(TARGET="android-mobile", VARIANT="release", CHANNEL="development",
                                     NIGHTLY_CODE="", SOURCE_REF="refs/heads/feature")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(fields["targets"]), ["android-mobile"])
        result, fields = self.select(TARGET="windows-portable", WINDOWS_DISTRIBUTION_APPROVED="true")
        self.assertNotEqual(result.returncode, 0)
        result, fields = self.select(TARGET="windows-portable", UPLOAD_PACKAGES="false", NIGHTLY_CODE="")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(fields["targets"]), ["windows-portable"])
        result, fields = self.select(TARGET="nightly-all", NIGHTLY_WINDOWS_X64_APPROVED_SHA256="f"*64)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(fields["targets"]), ["android-mobile", "android-tv", "windows-portable"])
        for opts in (dict(TARGET="nightly-all"), dict(TARGET="nightly-all", NIGHTLY_WINDOWS_X64_APPROVED_SHA256="bad"),
                     dict(TARGET="nightly-all", VARIANT="release", CHANNEL="development", NIGHTLY_CODE=""),
                     dict(TARGET="windows-msi", NIGHTLY_WINDOWS_X64_APPROVED_SHA256="f"*64)):
            self.assertNotEqual(self.select(**opts)[0].returncode, 0)
        result, fields = self.select(TARGET="all", VARIANT="debug", CHANNEL="development", NIGHTLY_CODE="",
                                     EVENT_NAME="pull_request", SOURCE_REF="refs/pull/123/merge")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(len(json.loads(fields["targets"])), 4)

class ReleaseSmokeTest(unittest.TestCase):
    @unittest.skipUnless(os.name == "nt", "Both signing jobs use Windows PowerShell runners")
    def test_offline_signing_fixture_propagates_its_own_result_to_actions(self):
        commands = set()
        for name in ("nightly.yml", "release.yml"):
            steps = workflow(name)["jobs"]["sign"]["steps"]
            fixture, = [s for s in steps if "test_release_sign.ps1" in s.get("run", "")]
            self.assertEqual(fixture["shell"], "pwsh")
            commands.add(fixture["run"])
        # Actions dot-sources each step and forwards the last native exit code.
        # The signing fixture intentionally exercises a program that exits 9.
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            script = root / "step.ps1"
            failure = root / "tools/tests/test_release_sign.ps1"
            failure.parent.mkdir(parents=True)
            failure.write_text("throw 'fixture failure control'\n", encoding="utf-8")
            for command in commands:
                script.write_text("$ErrorActionPreference = 'Stop'\n" + command +
                                  "\nif (Test-Path -LiteralPath variable:\\LASTEXITCODE) { exit $LASTEXITCODE }\n",
                                  encoding="utf-8")
                for cwd, success in ((WORKFLOWS.parents[1], True), (root, False)):
                    with self.subTest(command=command, success=success):
                        result = subprocess.run(["pwsh", "-NoProfile", "-NonInteractive", "-Command",
                                                 ". $env:STEP_SCRIPT"], env=dict(os.environ, STEP_SCRIPT=str(script)),
                                                cwd=cwd, capture_output=True)
                        self.assertEqual(result.returncode == 0, success, result)
                        self.assertIn(b"PASS: release signing offline fixtures" if success else b"fixture failure control",
                                      result.stdout + result.stderr)

    def test_nightly_requires_explicit_distribution_and_a_trusted_source(self):
        config = workflow("nightly.yml")
        self.assertEqual(config["on"]["workflow_dispatch"]["inputs"]["mode"]["default"], "plan")
        self.assertEqual(config["on"]["schedule"], [{"cron": "17 20 * * *"}])
        jobs = config["jobs"]
        self.assertIn("NIGHTLY_SCHEDULE_ENABLED", jobs["plan"]["if"])
        self.assertIn("needs.plan.outputs.mode != 'plan'", jobs["package"]["if"])
        self.assertIn("needs.plan.outputs.windows", jobs["package"]["with"]["target"])
        self.assertIn("'nightly-all' || 'android-all'", jobs["package"]["with"]["target"])
        self.assertIn("windows-check", config["on"]["workflow_dispatch"]["inputs"]["mode"]["options"])
        dry = jobs["windows-check"]
        self.assertEqual(dry["with"]["target"], "windows-portable")
        self.assertEqual(dry["with"]["upload_packages"], "false")
        self.assertNotIn("environment", dry)
        self.assertIn("inputs.mode != 'windows-check'", jobs["plan"]["if"])
        steps = jobs["sign"]["steps"]
        keys = next(i for i,s in enumerate(steps) if "secrets.NIGHTLY_ANDROID" in str(s))
        win = next(i for i,s in enumerate(steps) if "package-windows-portable-" in str(s))
        self.assertGreater(win, keys)
        self.assertIn("needs.plan.outputs.windows", steps[win]["if"])
        self.assertEqual(jobs["package"]["with"]["upload_packages"],
                         "${{ needs.plan.outputs.mode == 'draft' || needs.plan.outputs.mode == 'publish' }}")
        base = dict(MODE="plan", GITHUB_REF="refs/heads/dev", ENABLED="", AUTO_PUBLISH="",
                    NIGHTLY_CERT="a" * 64, OFFICIAL_CERT="b" * 64)
        cases = [base, dict(base, MODE="build"), dict(base, GITHUB_REF="refs/heads/main"),
                 dict(base, MODE="draft"), dict(base, MODE="draft", ENABLED="true"),
                 dict(base, MODE="publish", ENABLED="true"), dict(base, MODE="publish", ENABLED="true", AUTO_PUBLISH="true"),
                 dict(base, MODE="draft", ENABLED="true", OFFICIAL_CERT="A" * 64),
                 dict(base, MODE="draft", ENABLED="true", OFFICIAL_CERT=""),
                 dict(base, MODE="draft", ENABLED="true", OFFICIAL_CERT="invalid")]
        self.assertEqual(outcomes({"steps": jobs["plan"]["steps"][:1]}, cases),
                         ["pass", "pass", "fail", "fail", "pass", "fail", "pass", "fail", "pass", "fail"])

    def test_signers_have_isolated_environments_and_only_final_jobs_write(self):
        for name, environment, writer in (("nightly.yml", "nightly", "publish"), ("release.yml", "release", "draft")):
            config = workflow(name)
            self.assertEqual(config["permissions"]["contents"], "read")
            for key, job in config["jobs"].items():
                self.assertEqual(job.get("permissions", {}).get("contents") == "write", key == writer)
                if key in {"sign", writer}:
                    self.assertEqual(job["environment"], environment)
                secrets = [value for step in job.get("steps", []) for value in step.get("env", {}).values()
                           if "secrets." in value]
                self.assertEqual(bool(secrets), key == "sign")
                for value in secrets:
                    self.assertEqual("secrets.NIGHTLY_ANDROID_" in value, environment == "nightly")
        steps = workflow("_package.yml")["jobs"]["package"]["steps"]
        upload = next(s for s in steps if s.get("name") == "Upload validated unsigned package")
        self.assertIn("inputs.upload_packages", upload["if"])
        self.assertIn("steps.windows_review.outputs.approved", upload["if"])

    def test_windows_probe_and_sources_are_isolated_from_android_and_msi(self):
        steps = workflow("_package.yml")["jobs"]["package"]["steps"]
        probe, = [s for s in steps if "verify_portable_startup.ps1" in s.get("run", "")]
        self.assertIn("verify_windows_mediamp_loader.py", probe["run"])
        self.assertIn("inputs.channel == 'nightly'", probe["if"])
        self.assertIn("matrix.target == 'windows-portable'", probe["if"])
        source, = [s for s in steps if "tools/ci/windows_sources.py" in s.get("run", "")]
        upload, = [s for s in steps if s.get("with", {}).get("name", "").startswith("windows-sources-")]
        self.assertLess(steps.index(probe), steps.index(source))
        self.assertLess(steps.index(source), steps.index(upload))
        self.assertEqual(source["if"], "steps.windows_review.outputs.approved == 'true'")
        self.assertEqual(upload["if"], source["if"])
        sign_steps = workflow("nightly.yml")["jobs"]["sign"]["steps"]
        download, = [s for s in sign_steps if s.get("with", {}).get("name") == upload["with"]["name"]]
        self.assertEqual(download["if"], "needs.plan.outputs.windows == 'true'")
        self.assertTrue(any("--windows-sources" in s.get("run", "") for s in sign_steps))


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
