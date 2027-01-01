"""Offline Nightly planning and exact dev regression fixtures."""

import copy
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import fetch_baseline as baseline
import nightly
import release_tools
import report_tests
from test_fetch_baseline import FakeGitHub, archive, manifest, summary, COMMIT, TREE, OTHER, REPOSITORY


CERT = "d" * 64
ENV = {"GITHUB_REPOSITORY": REPOSITORY, "GITHUB_SHA": COMMIT,
       "GITHUB_REF": "refs/heads/dev", "GITHUB_EVENT_NAME": "schedule",
       "GITHUB_WORKFLOW_REF": REPOSITORY + "/.github/workflows/nightly.yml@refs/heads/dev",
       "GITHUB_RUN_ID": "30", "GITHUB_RUN_ATTEMPT": "1", "NIGHTLY_ANDROID_CERT_SHA256": CERT,
       "NIGHTLY_WINDOWS_X64_APPROVED_SHA256": ""}


def clean_summary(target):
    value = summary(target)
    tasks = {task: "EXECUTED" for task in report_tests.REQUIRED[target]}
    if target == "desktop":
        tasks[":shared:fixture:desktopTest"] = "EXECUTED"
    records = [{"module": task.rsplit(":", 1)[0].lstrip(":").replace(":", "/"),
                "task": task.rsplit(":", 1)[1], "class": "Fixture", "method": "works",
                "outcomes": {"passed": 1}} for task in tasks if report_tests.is_test_task(task)]
    value.update(ok=True, diagnostics=[], excluded_reports=[], records=records,
                 totals=report_tests.totals(records),
                 reports=[{"path": "TEST-fixture.xml", "sha256": "e" * 64, "tests": len(records)}],
                 gradle={"exit_code": 0, "log_sha256": "e" * 64, "tasks": tasks})
    return value


class VerifyClient(FakeGitHub):
    def __init__(self):
        super().__init__()
        self.runs[0]["status"] = "completed"
        self.runs[0]["html_url"] = f"https://github.com/{REPOSITORY}/actions/runs/12"
        self.archives = {index: archive(target, result=clean_summary(target))
                         for index, target in enumerate(baseline.TARGETS, 1)}


class HistoryClient:
    repository = REPOSITORY

    def __init__(self):
        self.history = []
        self.tag_pages = None
        self.queries = []

    def releases(self):
        return self.history

    def request(self, path):
        self.queries.append(path)
        page = int(path.rsplit("page=", 1)[1])
        pages = self.tag_pages if self.tag_pages is not None else [[
            {"name": item["tag_name"], "commit": {"sha": item["info"]["sourceSha"]}}
            for item in self.history if "info" in item]]
        return pages[page - 1] if page <= len(pages) else [], {}


def published(sha=OTHER, number=1):
    tag = f"nightly-20261230-{sha[:12]}"
    return {"id": number, "tag_name": tag, "draft": False, "prerelease": True,
            "published_at": f"2026-12-30T20:17:{number:02d}Z", "html_url": f"https://github.com/{REPOSITORY}/releases/tag/{tag}",
            "info": {"channel": "nightly", "sourceSha": sha, "sourceTree": TREE,
                     "repository": REPOSITORY, "versionCode": number, "tag": tag,
                     "packages": [{"target": target, "signature": {"certificate_sha256": [CERT]}}
                                  for target in nightly.TARGETS]}}


class PlanningTests(unittest.TestCase):
    def setUp(self):
        self.verify = VerifyClient()
        self.history = HistoryClient()
        self.env = patch.dict(os.environ, ENV)
        self.env.start()
        self.addCleanup(self.env.stop)
        self.git = patch.object(nightly.baseline, "git", side_effect=lambda *args: TREE if args == ("rev-parse", "HEAD^{tree}") else COMMIT)
        self.git.start()
        self.addCleanup(self.git.stop)
        self.validate = patch.object(release_tools, "validate_nightly_release", side_effect=lambda client, item: item["info"], create=True)
        self.validate.start()
        self.addCleanup(self.validate.stop)

    def plan(self):
        return nightly.make_plan(self.history, self.verify, {"repository": {"full_name": REPOSITORY}},
                                 now=datetime(2026, 12, 31, 17, tzinfo=timezone.utc))

    def test_first_release_reuses_exact_dual_target_clean_success(self):
        plan = self.plan()
        self.assertEqual(plan["decision"], "build")
        self.assertEqual((plan["sha"], plan["tree"], plan["base_sha"]), (COMMIT, TREE, ""))
        self.assertEqual((plan["tag"], plan["code"]), ("nightly-20270101-aaaaaaaaaaaa", 1))
        self.assertEqual(plan["targets"], list(nightly.TARGETS))
        self.assertEqual(plan["verification"]["run_attempt"], "2")
        self.assertIn("/attempts/2", plan["verification"]["url"])
        self.assertTrue(any("head_sha=" + COMMIT in query for query in self.verify.queries))
        self.assertFalse(any("/branches/dev" in query for query in self.verify.queries))

    def test_same_source_and_signed_target_set_skip_without_verification_lookup(self):
        self.history.history = [published(COMMIT)]
        plan = self.plan()
        self.assertEqual(plan["decision"], "skip")
        self.assertEqual(plan["base_sha"], COMMIT)
        self.assertFalse(any("/actions/" in query for query in self.verify.queries))

    def test_windows_approval_changes_selection_and_deduplication(self):
        item = published(COMMIT)
        self.history.history = [item]
        with patch.dict(os.environ, WINDOWS_DISTRIBUTION_APPROVED="true"):
            self.assertEqual(self.plan()["targets"], list(nightly.TARGETS))
        with patch.dict(os.environ, NIGHTLY_WINDOWS_X64_APPROVED_SHA256="wrong"), self.assertRaises(ValueError):
            self.plan()
        with patch.dict(os.environ, NIGHTLY_WINDOWS_X64_APPROVED_SHA256="E" * 64):
            plan = self.plan()
            self.assertEqual(plan["targets"], [*nightly.TARGETS, "windows-portable"])
            self.assertEqual(plan["decision"], "build")
            self.assertEqual(plan["windowsInventorySha256"], "e" * 64)
            item["info"]["packages"].append({"target": "windows-portable", "signature": {"status": "unsigned"}})
            item["info"]["windowsInventorySha256"] = "e" * 64
            self.assertEqual(self.plan()["decision"], "skip")
            item["info"]["windowsInventorySha256"] = "d" * 64
            self.assertEqual(self.plan()["decision"], "build")
        self.assertEqual(self.plan()["decision"], "build")

    def test_allowlisted_docs_only_skip_and_code_unknown_empty_diff_verify(self):
        self.history.history = [published()]
        for paths, expected in [(b"docs/adr/change.md\0docs/index.md\0", "skip"),
                                (b"docs/work/change.md\0", "build"), (b"", "build"),
                                (b"docs/adr/a.md\0app/code.kt\0", "build")]:
            with self.subTest(paths=paths), patch.object(nightly.subprocess, "check_output", return_value=paths) as diff:
                self.assertEqual(self.plan()["decision"], expected)
                self.assertIn("--no-renames", diff.call_args.args[0])

    def test_signature_or_targets_changed_cannot_skip_even_same_sha(self):
        for mutate in (lambda info: info["packages"].pop(),
                       lambda info: info["packages"][0]["signature"].update(certificate_sha256=["f" * 64])):
            item = published(COMMIT)
            mutate(item["info"])
            self.history.history = [item]
            self.assertEqual(self.plan()["decision"], "build")
        self.history.history = [published(COMMIT)]
        with patch.dict(os.environ, {"NIGHTLY_ANDROID_CERT_SHA256": ""}):
            self.assertEqual(self.plan()["decision"], "build")

    def test_only_the_latest_published_nightly_may_skip(self):
        self.history.history = [published(COMMIT, 1), published(OTHER, 2)]
        with patch.object(nightly.subprocess, "check_output", return_value=b"app/code.kt\0"):
            self.assertEqual(self.plan()["decision"], "build")

    def test_history_identity_failure_and_wrong_tag_target_are_errors(self):
        item = published(COMMIT)
        self.history.history = [item]
        for key, value in (("repository", "other/repo"), ("sourceSha", "short"),
                           ("channel", "stable"), ("versionCode", 999)):
            with self.subTest(key=key):
                original = item["info"][key]
                item["info"][key] = value
                with self.assertRaises(ValueError):
                    self.plan()
                item["info"][key] = original
        with patch.object(release_tools, "validate_nightly_release", side_effect=ValueError("damaged history")):
            with self.assertRaisesRegex(ValueError, "damaged history"):
                self.plan()
        self.history.tag_pages = [[{"name": item["tag_name"], "commit": {"sha": OTHER}}], []]
        with self.assertRaisesRegex(ValueError, "commit"):
            self.plan()
        self.history.tag_pages = [[]]
        with self.assertRaisesRegex(ValueError, "missing"):
            self.plan()

    def test_published_history_is_highest_trusted_public_sequence_not_draft(self):
        first, draft = published(OTHER, 1), published(COMMIT, 2)
        draft.update(draft=True, published_at=None)
        self.history.history = [draft, first]
        with patch.object(nightly.subprocess, "check_output", return_value=b"app/code.kt\0"):
            plan = self.plan()
        self.assertEqual(plan["base_sha"], OTHER)
        self.assertEqual(plan["code"], 3)

    def test_all_retained_tag_pages_and_visible_drafts_reserve_global_numbers(self):
        item = published(number=2)
        self.history.tag_pages = [[{"name": f"v1.0.{i}"} for i in range(100)],
                                  [{"name": "nightly-20260101-bbbbbbbbbbbb", "commit": {"sha": TREE}},
                                   {"name": item["tag_name"], "commit": {"sha": OTHER}}], []]
        item.update(draft=True, published_at=None)
        self.history.history = [item]
        self.assertEqual(self.plan()["code"], 3)
        self.assertEqual(len(self.history.queries), 3)

    def test_invalid_and_unknown_history_or_exhausted_numbers_fail_closed(self):
        for tag in ("nightly-20260230.5", "nightly-20261231.0", "nightly-20261231.01",
                    "nightly-20261231.2100000001", "mystery"):
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                self.history.history = [{"tag_name": tag}]
                self.plan()
        self.history.history = []
        with patch.object(nightly, "history", return_value=(2100000000, None)), self.assertRaisesRegex(ValueError, "exhausted"):
            self.plan()

    def test_source_event_checkout_repository_default_tree_are_verified(self):
        for values in ({"GITHUB_EVENT_NAME": "push"}, {"GITHUB_REF": "refs/heads/feature"},
                       {"GITHUB_SHA": OTHER}, {"GITHUB_WORKFLOW_REF": "other/repo/.github/workflows/nightly.yml@refs/heads/dev"}):
            with self.subTest(values=values), patch.dict(os.environ, values), self.assertRaises(ValueError):
                self.plan()
        with self.assertRaises(ValueError):
            nightly.make_plan(self.history, self.verify, {"repository": {"full_name": "other/repo"}})
        self.verify.default = "main"
        with self.assertRaises(ValueError):
            self.plan()
        self.verify.default, self.verify.tree = "dev", OTHER
        with self.assertRaisesRegex(ValueError, "tree"):
            self.plan()

    def test_exact_run_missing_or_all_reports_expired_requests_verification(self):
        self.verify.runs = []
        self.assertEqual(self.plan()["decision"], "verify")
        self.verify = VerifyClient()
        for item in self.verify.artifacts:
            item["expired"] = True
        self.assertEqual(self.plan()["decision"], "verify")

    def test_in_progress_wait_failure_cancel_and_unknown_block(self):
        for state in ("queued", "in_progress", "waiting", "pending", "requested"):
            self.verify.runs[0].update(status=state, conclusion=None)
            self.assertEqual(self.plan()["decision"], "wait")
        for conclusion in ("failure", "cancelled", "timed_out", "skipped", "neutral", "action_required", "stale"):
            self.verify.runs[0].update(status="completed", conclusion=conclusion)
            self.assertEqual(self.plan()["decision"], "blocked")
        self.verify.runs[0].update(status="invented", conclusion=None)
        with self.assertRaises(ValueError):
            self.plan()

    def test_latest_failed_attempt_never_falls_back_to_old_success(self):
        previous = copy.deepcopy(self.verify.runs[0])
        self.verify.runs[0].update(run_attempt=3, conclusion="failure")
        self.verify.runs.append(previous)
        self.assertEqual(self.plan()["decision"], "blocked")

    def test_unrelated_runs_never_supply_evidence(self):
        for changes in ({"head_sha": OTHER}, {"head_branch": "feature"}, {"event": "workflow_dispatch"},
                        {"repository": {"full_name": "other/repo"}}, {"path": ".github/workflows/build.yml"}):
            with self.subTest(changes=changes):
                self.verify = VerifyClient()
                self.verify.runs[0].update(changes)
                self.assertEqual(self.plan()["decision"], "verify")

    def test_partial_missing_expired_duplicate_or_wrong_attempt_reports_block(self):
        for change in (lambda c: c.artifacts.pop(), lambda c: c.artifacts[0].update(expired=True),
                       lambda c: c.artifacts[0].update(name="verify-report-desktop-1"),
                       lambda c: c.artifacts.append(copy.deepcopy(c.artifacts[0]))):
            self.verify = VerifyClient()
            change(self.verify)
            self.assertEqual(self.plan()["decision"], "blocked")

    def test_malformed_mismatched_or_unclean_reports_block(self):
        for modify in (lambda s: s.update(ok=False), lambda s: s.update(diagnostics=["failure"]),
                       lambda s: s["gradle"].update(exit_code=1), lambda s: s.update(records=[]),
                       lambda s: s["gradle"]["tasks"].clear(), lambda s: s.update(reports=[]),
                       lambda s: s["totals"].update(tests=999), lambda s: s["reports"][0].update(tests=999),
                       lambda s: s["records"][0].update(task="unexecutedTest"),
                       lambda s: s["records"][0]["outcomes"].update(passed=True)):
            value = clean_summary("desktop")
            modify(value)
            self.verify.archives[1] = archive("desktop", result=value)
            self.assertEqual(self.plan()["decision"], "blocked")
        self.verify.archives[1] = b"bad zip"
        self.assertEqual(self.plan()["decision"], "blocked")
        source = manifest()
        source["tree"] = OTHER
        self.verify.archives[1] = archive(source=source, result=clean_summary("desktop"))
        self.assertEqual(self.plan()["decision"], "blocked")

    def test_source_dispatch_and_empty_certificate_are_allowed_for_dry_run(self):
        with patch.dict(os.environ, NIGHTLY_ANDROID_CERT_SHA256=CERT.upper()):
            self.assertEqual(self.plan()["androidCertificateSha256"], CERT)
        with patch.dict(os.environ, {"GITHUB_EVENT_NAME": "workflow_dispatch", "NIGHTLY_ANDROID_CERT_SHA256": ""}):
            plan = self.plan()
        self.assertEqual(plan["event"], "workflow_dispatch")
        self.assertEqual(plan["androidCertificateSha256"], "")
        self.assertEqual(plan["versionReservation"], "proposed-read-only-requires-publisher-recheck")
        with patch.dict(os.environ, {"NIGHTLY_ANDROID_CERT_SHA256": "invalid"}), self.assertRaises(ValueError):
            self.plan()

    def test_api_errors_propagate_and_cli_returns_nonzero_without_fake_plan(self):
        with patch.object(self.verify, "pages", side_effect=RuntimeError("API forbidden")):
            with self.assertRaises(RuntimeError):
                self.plan()
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "plan.json"
            event = Path(directory) / "event.json"
            event.write_text(json.dumps({"repository": {"full_name": REPOSITORY}}))
            with patch.object(nightly, "make_plan", side_effect=RuntimeError("API forbidden")), \
                    patch.object(nightly.release_tools, "GitHub"), patch.object(nightly.baseline, "GitHub"), \
                    patch.dict(os.environ, {"GITHUB_EVENT_PATH": str(event), "GH_TOKEN": "read"}):
                self.assertEqual(nightly.main(["plan", "--output", str(output)]), 1)
            self.assertFalse(output.exists())

    def test_cli_writes_machine_outputs_with_fixed_source_and_blocked_is_nonzero(self):
        with tempfile.TemporaryDirectory() as directory:
            output, gh_output = Path(directory) / "plan.json", Path(directory) / "outputs"
            summary = Path(directory) / "summary"
            with patch.dict(os.environ, {"GITHUB_OUTPUT": str(gh_output), "GITHUB_STEP_SUMMARY": str(summary),
                                         "GITHUB_EVENT_PATH": str(Path(directory) / "event.json"), "GH_TOKEN": "read"}):
                Path(os.environ["GITHUB_EVENT_PATH"]).write_text(json.dumps({"repository": {"full_name": REPOSITORY}}))
                with patch.object(nightly.release_tools, "GitHub", return_value=self.history), \
                        patch.object(nightly.baseline, "GitHub", return_value=self.verify):
                    self.assertEqual(nightly.main(["plan", "--output", str(output)]), 0)
                    self.verify.runs[0]["conclusion"] = "cancelled"
                    self.assertEqual(nightly.main(["plan", "--output", str(output)]), 1)
            plan = json.loads(output.read_text())
            self.assertEqual(plan["decision"], "blocked")
            self.assertIn("sha=" + COMMIT, gh_output.read_text())
            self.assertIn("base_sha=", gh_output.read_text())
            self.assertIn("android_certificate_sha256=" + CERT, gh_output.read_text())
            for value in (plan["reason"], COMMIT, plan["verification"]["url"], "-android-tv.apk", "-android-mobile.apk"):
                self.assertIn(value, summary.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
