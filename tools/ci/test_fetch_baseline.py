"""In-memory API/archive fixtures; no network or Gradle execution."""

import copy
from io import BytesIO
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError
import zipfile

import fetch_baseline as baseline


COMMIT = "a" * 40
TREE = "b" * 40
OTHER = "c" * 40
REPOSITORY = "example/yanamix"


def manifest(target="desktop"):
    return {"schema_version": 1, "target": target, "sha": COMMIT, "tree": TREE,
            "repository": REPOSITORY, "ref": "refs/heads/dev", "event": "push",
            "workflow": REPOSITORY + "/.github/workflows/verify.yml@refs/heads/dev",
            "run_id": "12", "run_attempt": "2"}


def summary(target="desktop"):
    return {"schema_version": 1, "kind": "test-collection", "target": target,
            "environment": {"ci": {"GITHUB_SHA": COMMIT, "GITHUB_RUN_ID": "12",
                                    "GITHUB_RUN_ATTEMPT": "2"}}}


def archive(target="desktop", source=None, result=None, extra=()):
    buffer = BytesIO()
    with zipfile.ZipFile(buffer, "w") as stream:
        stream.writestr("identity.json", json.dumps(source if source is not None else manifest(target)))
        stream.writestr("summary.json", json.dumps(result if result is not None else summary(target)))
        for name, value in extra:
            stream.writestr(name, value)
    return buffer.getvalue()


class FakeGitHub:
    repository = REPOSITORY

    def __init__(self):
        self.default = "dev"
        self.head = COMMIT
        self.tree = TREE
        self.runs = [{"id": 12, "run_attempt": 2, "head_sha": COMMIT, "head_branch": "dev",
                      "event": "push", "conclusion": "success", "repository": {"full_name": REPOSITORY},
                      "path": ".github/workflows/verify.yml"}]
        self.artifacts = [{"id": index, "name": f"verify-report-{target}-2", "expired": False}
                          for index, target in enumerate(baseline.TARGETS, 1)]
        self.archives = {index: archive(target) for index, target in enumerate(baseline.TARGETS, 1)}
        self.queries = []

    def json(self, endpoint):
        self.queries.append(endpoint)
        if endpoint == "":
            return {"default_branch": self.default}
        if endpoint == "/branches/dev":
            return {"commit": {"sha": self.head}}
        if endpoint.startswith("/git/commits/"):
            return {"sha": COMMIT, "tree": {"sha": self.tree}}
        raise AssertionError(endpoint)

    def pages(self, endpoint, key):
        self.queries.append(endpoint)
        return iter(self.runs if key == "workflow_runs" else self.artifacts)

    def archive(self, artifact_id):
        return self.archives[artifact_id]


class BaselineTests(unittest.TestCase):
    def setUp(self):
        self.client = FakeGitHub()
        self.event = {"pull_request": {"base": {"sha": COMMIT, "ref": "dev",
                                                 "repo": {"full_name": REPOSITORY}}}}

    def test_exact_successful_dev_run_and_both_targets(self):
        status, bundles = baseline.fetch(self.client, "pull_request", self.event)
        self.assertEqual(status["status"], "available")
        self.assertEqual(status["sha"], COMMIT)
        self.assertEqual(status["tree"], TREE)
        self.assertEqual(set(bundles), {"desktop", "android"})
        self.assertEqual(status["run_attempt"], "2")
        self.assertEqual(len(status["artifacts"][0]["sha256"]), 64)
        self.assertTrue(any("head_sha=" + COMMIT in query for query in self.client.queries))

    def test_old_sha_other_repo_event_branch_and_workflow_never_supply_baseline(self):
        for changes in ({"head_sha": OTHER}, {"head_branch": "feature"}, {"event": "pull_request"},
                        {"conclusion": "failure"}, {"repository": {"full_name": "other/repo"}},
                        {"path": ".github/workflows/windows.yml"}):
            with self.subTest(changes=changes):
                client = FakeGitHub()
                client.runs[0].update(changes)
                status, bundles = baseline.fetch(client, "pull_request", self.event)
                self.assertEqual(status["status"], "missing")
                self.assertEqual(bundles, {})
                self.assertIn("not compared", status["reason"])

    def test_missing_expired_or_prior_attempt_reports_are_explicit(self):
        for changes in ({"expired": True}, {"name": "verify-report-android-1"}):
            with self.subTest(changes=changes):
                client = FakeGitHub()
                client.artifacts[1].update(changes)
                status, bundles = baseline.fetch(client, "pull_request", self.event)
                self.assertEqual(status["status"], "missing")
                self.assertEqual(bundles, {})

    def test_duplicate_artifact_is_an_error(self):
        self.client.artifacts.append(copy.deepcopy(self.client.artifacts[0]))
        with self.assertRaisesRegex(ValueError, "Duplicate trusted artifact"):
            baseline.fetch(self.client, "pull_request", self.event)

    def test_sha_tree_and_manifest_source_mismatches_fail(self):
        for key, value in (("sha", OTHER), ("tree", OTHER), ("run_attempt", "1"),
                           ("repository", "other/repo"), ("event", "pull_request"),
                           ("workflow", REPOSITORY + "/.github/workflows/windows.yml@refs/heads/dev")):
            with self.subTest(key=key):
                source = manifest()
                source[key] = value
                with self.assertRaisesRegex(ValueError, "identity mismatch"):
                    baseline.read_archive(archive(source=source), manifest())

    def test_summary_source_must_agree_with_manifest(self):
        for key in ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT"):
            with self.subTest(key=key):
                result = summary()
                result["environment"]["ci"][key] = "wrong"
                with self.assertRaisesRegex(ValueError, "Summary source mismatch"):
                    baseline.read_archive(archive(result=result), manifest())

    def test_archive_is_read_by_fixed_names_without_extraction(self):
        raw = archive(extra=(("../../outside.py", "raise RuntimeError('must not execute')"),))
        with patch.object(zipfile.ZipFile, "extractall", side_effect=AssertionError("No extraction")), \
                patch.object(zipfile.ZipFile, "extract", side_effect=AssertionError("No extraction")):
            result, source = baseline.read_archive(raw, manifest())
        self.assertEqual(source, manifest())
        self.assertEqual(result, summary())

    def test_duplicate_or_missing_json_member_and_bad_zip_fail(self):
        with self.assertWarns(UserWarning):
            raw = archive(extra=(("summary.json", "{}"),))
        with self.assertRaisesRegex(ValueError, "exactly one summary.json"):
            baseline.read_archive(raw, manifest())
        buffer = BytesIO()
        with zipfile.ZipFile(buffer, "w") as stream:
            stream.writestr("wrong/summary.json", "{}")
        with self.assertRaises(ValueError):
            baseline.read_archive(buffer.getvalue(), manifest())
        with self.assertRaises(zipfile.BadZipFile):
            baseline.read_archive(b"not a zip", manifest())

    def test_default_branch_is_required_and_other_pr_base_has_no_baseline(self):
        self.client.default = "main"
        with self.assertRaisesRegex(ValueError, "default branch"):
            baseline.fetch(self.client, "pull_request", self.event)
        self.client.default = "dev"
        self.event["pull_request"]["base"]["ref"] = "release"
        status, bundles = baseline.fetch(self.client, "pull_request", self.event)
        self.assertEqual(status["status"], "missing")
        self.assertIsNone(status["sha"])
        self.assertEqual(bundles, {})

    def test_push_uses_previous_exact_commit_and_dispatch_uses_dev_head(self):
        self.assertEqual(baseline.requested_sha(self.client, "push", {"ref": "refs/heads/dev", "before": COMMIT}), (COMMIT, None))
        self.assertEqual(baseline.requested_sha(self.client, "workflow_dispatch", {}), (COMMIT, None))
        sha, reason = baseline.requested_sha(self.client, "push", {"ref": "refs/heads/dev", "before": "0" * 40})
        self.assertIsNone(sha)
        self.assertIn("Initial", reason)

    def test_only_full_object_ids_are_accepted(self):
        for value in ("abc123", "A" * 40, "a" * 39, "a" * 41, "HEAD", None):
            with self.subTest(value=value), self.assertRaises(ValueError):
                baseline.full_sha(value)

    def test_docs_classifier_does_not_exempt_arbitrary_docs_or_renames(self):
        self.assertTrue(baseline.docs_only(["docs/index.md", "docs/adr/decision.md"]))
        for paths in ([], ["docs/work/input.kt"], ["docs/work/record.md"], ["docs/private.so"],
                      ["docs/adr/decision.md", "shared/foo.kt"], ["AGENTS.md"],
                      ["docs/architecture/input.json"], [".github/workflows/verify.yml"]):
            with self.subTest(paths=paths):
                self.assertFalse(baseline.docs_only(paths))

    def test_docs_scope_applies_only_to_allowed_pr_and_diff_uses_no_renames(self):
        with patch.dict(os.environ, {"GITHUB_EVENT_NAME": "push"}):
            self.assertFalse(baseline.classify(True, {}))
        with patch.dict(os.environ, {"GITHUB_EVENT_NAME": "pull_request", "GITHUB_SHA": COMMIT}), \
                patch.object(baseline, "git", return_value=COMMIT), \
                patch.object(baseline.subprocess, "check_output", return_value=b"docs/adr/a.md\0") as command:
            self.assertFalse(baseline.classify(False, {}))
            self.assertTrue(baseline.classify(True, self.event))
            self.assertIn("--no-renames", command.call_args.args[0])

    def test_identity_requires_checkout_sha_and_records_tree(self):
        source = manifest()
        env = {"GITHUB_SHA": COMMIT, "GITHUB_REPOSITORY": REPOSITORY, "GITHUB_REF": source["ref"],
               "GITHUB_EVENT_NAME": source["event"], "GITHUB_WORKFLOW_REF": source["workflow"],
               "GITHUB_RUN_ID": "12", "GITHUB_RUN_ATTEMPT": "2"}
        with patch.dict(os.environ, env), patch.object(baseline, "git", side_effect=[COMMIT, TREE]):
            self.assertEqual(baseline.identity("desktop"), source)
        with patch.dict(os.environ, env), patch.object(baseline, "git", return_value=OTHER):
            with self.assertRaisesRegex(ValueError, "Checkout HEAD"):
                baseline.identity("desktop")

    def test_pagination_does_not_truncate_after_first_page(self):
        client = baseline.GitHub(REPOSITORY, "token")
        with patch.object(client, "json", side_effect=[{"items": list(range(100))}, {"items": [100]}]) as query:
            self.assertEqual(list(client.pages("/endpoint", "items")), list(range(101)))
        self.assertIn("page=2", query.call_args.args[0])

    def test_artifact_redirect_does_not_forward_token(self):
        client = baseline.GitHub(REPOSITORY, "private-token")
        redirect = HTTPError("https://api.github.com", 302, "Found",
                             {"Location": "https://blob.example.test/signed"}, None)
        with patch.object(baseline, "build_opener") as opener, patch.object(baseline, "urlopen") as download:
            opener.return_value.open.side_effect = redirect
            download.return_value.__enter__.return_value.read.return_value = b"archive"
            self.assertEqual(client.archive(1), b"archive")
            request = download.call_args.args[0]
            self.assertIsNone(request.get_header("Authorization"))

    def test_current_requires_both_targets_and_matching_identity(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            with patch.object(baseline, "identity", side_effect=lambda target: manifest(target)):
                with self.assertRaisesRegex(ValueError, "exactly one"):
                    baseline.validate_current(root)
                for target in baseline.TARGETS:
                    baseline.write_json(root / target / "identity.json", manifest(target))
                    baseline.write_json(root / target / "summary.json", summary(target))
                baseline.validate_current(root)
                changed = manifest("android")
                changed["tree"] = OTHER
                baseline.write_json(root / "android/identity.json", changed)
                with self.assertRaisesRegex(ValueError, "tree"):
                    baseline.validate_current(root)

    def test_fetch_cli_missing_baseline_writes_explicit_status_without_summaries(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            event_path = root / "event.json"
            event_path.write_text(json.dumps(self.event), encoding="utf-8")
            self.client.runs = []
            env = {"GITHUB_EVENT_PATH": str(event_path), "GITHUB_EVENT_NAME": "pull_request",
                   "GITHUB_REPOSITORY": REPOSITORY, "GH_TOKEN": "read-token", "GITHUB_STEP_SUMMARY": ""}
            with patch.dict(os.environ, env), patch.object(baseline, "GitHub", return_value=self.client):
                self.assertEqual(baseline.main(["fetch", "--output", str(root / "baseline")]), 0)
            status = json.loads((root / "baseline/baseline.json").read_text(encoding="utf-8"))
            self.assertEqual(status["status"], "missing")
            self.assertEqual(list((root / "baseline").rglob("summary.json")), [])

    def test_fetch_cli_success_and_existing_summary_refusal(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            event_path = root / "event.json"
            event_path.write_text(json.dumps(self.event), encoding="utf-8")
            env = {"GITHUB_EVENT_PATH": str(event_path), "GITHUB_EVENT_NAME": "pull_request",
                   "GITHUB_REPOSITORY": REPOSITORY, "GH_TOKEN": "read-token", "GITHUB_STEP_SUMMARY": ""}
            with patch.dict(os.environ, env), patch.object(baseline, "GitHub", return_value=self.client):
                self.assertEqual(baseline.main(["fetch", "--output", str(root / "baseline")]), 0)
                self.assertEqual(baseline.main(["fetch", "--output", str(root / "baseline")]), 1)
            self.assertEqual(json.loads((root / "baseline/android/summary.json").read_text(encoding="utf-8")), summary("android"))


if __name__ == "__main__":
    unittest.main()
