"""Offline tests of the Nightly artifact and permission boundaries."""

import json
import os
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import Mock, patch

import nightly
import nightly_release as publish
import package_artifacts as packages
import release_tools as release
from test_nightly import CERT, COMMIT, ENV, TREE, REPOSITORY


class NightlyReleaseTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        self.work = root / "signing"
        self.artifacts = root / "packages"
        self.output = root / "signed"
        self.env = patch.dict(os.environ, {**ENV, "NIGHTLY_RELEASE_ENABLED": "true", "GITHUB_EVENT_NAME": "workflow_dispatch",
                                           "ANDROID_CERT_SHA256": "f" * 64,
                                           "NIGHTLY_AUTO_PUBLISH": "true", "NIGHTLY_MODE": "draft"})
        self.env.start()
        self.addCleanup(self.env.stop)
        self.plan = {
            "schema_version": 1, "repository": REPOSITORY, "channel": "nightly",
            "event": "workflow_dispatch", "ref": ENV["GITHUB_REF"], "workflowRef": ENV["GITHUB_WORKFLOW_REF"],
            "runId": "30", "runAttempt": "1", "sha": COMMIT, "tree": TREE,
            "tag": "nightly-20261231-aaaaaaaaaaaa", "code": 5, "androidCertificateSha256": CERT,
            "decision": "build", "base_sha": "", "targets": list(nightly.TARGETS),
            "verification": {"status": "available", "sha": COMMIT, "tree": TREE,
                             "run_id": "11", "run_attempt": "1"},
        }
        for target in nightly.TARGETS:
            folder = self.artifacts / f"package-{target}-1"
            folder.mkdir(parents=True)
            payload = folder / (target + ".apk")
            payload.write_bytes(b"fixture")
            packages.write_sidecars(folder, payload, {
                "schema_version": 1, "target": target, "channel": "nightly", "variant": "nightly",
                "official": False, "version": "1.0.0-nightly.aaaaaaaaaaaa", "git_sha": COMMIT, "run_id": "30",
                "run_attempt": "1", "artifact_name": folder.name, "signature": {"status": "unsigned"},
                "application_id": packages.APPLICATION_IDS[target] + ".nightly", "version_code": 5,
                "debuggable": False,
            })
        for mock in (patch.object(release, "git", side_effect=lambda *a: TREE if a[-1] == "HEAD^{tree}" else COMMIT),
                     patch.object(packages, "read_versions", return_value={"yanamix-app": "1.0.0"}),
                     patch.object(packages, "inspect_android", return_value={})):
            mock.start()
            self.addCleanup(mock.stop)

    def prepare(self):
        publish.prepare(self.plan, self.artifacts, self.work)

    def signed(self, cert=CERT):
        self.prepare()
        for target in nightly.TARGETS:
            folder = self.work / target
            payload = folder / "signed.apk"
            payload.write_bytes(target.encode())
            (folder / "signature-verified.json").write_text(json.dumps({
                "target": target, "sha256": release.digest(payload), "verification": "fixture verified",
                "certificate_sha256": [cert]}), encoding="utf-8")
        publish.finalize(self.plan, self.work, self.output)

    def test_source_integrity_is_required_before_signing(self):
        for key, value in [("sha", "b" * 40), ("tree", "c" * 40), ("runId", "31"), ("runAttempt", "2"),
                           ("targets", ["android-tv"]), ("decision", "wait"), ("code", 0),
                           ("tag", "nightly-20261231-bbbbbbbbbbbb"),
                           ("tag", "v1.0.0"), ("repository", "other/project")]:
            with self.subTest(key=key), patch.dict(self.plan, {key: value}), self.assertRaises(ValueError):
                self.prepare()
        self.assertFalse(self.work.exists())

    def test_tampered_input_is_rejected(self):
        next(self.artifacts.rglob("*.apk")).write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "checksum"):
            self.prepare()

    def test_real_mode_needs_explicit_approval_and_distinct_certificate(self):
        for overrides in ({"NIGHTLY_RELEASE_ENABLED": "false"}, {"NIGHTLY_MODE": "build"},
                          {"NIGHTLY_ANDROID_CERT_SHA256": ""}, {"ANDROID_CERT_SHA256": CERT}, {"ANDROID_CERT_SHA256": "bad"},
                          {"NIGHTLY_MODE": "publish", "NIGHTLY_AUTO_PUBLISH": "false"}):
            with self.subTest(overrides=overrides), patch.dict(os.environ, overrides), self.assertRaises(ValueError):
                self.prepare()
        self.assertFalse(self.work.exists())

    def test_unassigned_official_key_only_before_official_release_history(self):
        with patch.dict(os.environ, ANDROID_CERT_SHA256=""):
            self.signed()
            client, changes = self.publisher()
            client.releases.return_value = [{"draft": True, "tag_name": "v1.0.0-rc.1"}]
            with self.assertRaisesRegex(ValueError, "ANDROID_CERT_SHA256"):
                publish.publish(self.plan, self.output, client)
            self.assertEqual(changes, [])
            client.releases.return_value = []
            with patch.object(release, "upload_assets"):
                publish.publish(self.plan, self.output, client)
            self.assertTrue(changes[-1][2]["draft"])

    def test_wrong_signer_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "certificate"):
            self.signed("c" * 64)

    def test_first_public_nightly_requires_a_manually_reviewed_draft(self):
        with patch.dict(os.environ, NIGHTLY_MODE="publish"), self.assertRaisesRegex(ValueError, "first Nightly"):
            self.prepare()
        with patch.dict(self.plan, event="schedule"), patch.dict(os.environ, GITHUB_EVENT_NAME="schedule"), \
                self.assertRaisesRegex(ValueError, "Scheduled"):
            self.prepare()

    def test_missing_baseline_requires_a_fresh_same_workflow_success(self):
        self.plan.update(decision="verify")
        self.plan["verification"]["status"] = "missing"
        for outcome in ("failure", "cancelled", "skipped", ""):
            with patch.dict(os.environ, NIGHTLY_VERIFY_RESULT=outcome), self.assertRaises(ValueError):
                self.prepare()
        with patch.dict(os.environ, NIGHTLY_VERIFY_RESULT="success"):
            self.signed()
            info = publish.validate_final(self.plan, self.output)
            self.assertEqual(info["verification"]["run_id"], self.plan["runId"])

    def publisher(self):
        client = Mock(spec=release.GitHub)
        client.repository = REPOSITORY
        client.releases.return_value = []
        client.require_draft_visibility.return_value = "notes"
        client.tag_commit.return_value = COMMIT
        changes = []
        def request(path, *, method="GET", data=None):
            if method == "GET":
                if path.endswith("/branches/dev"):
                    return {"commit": {"sha": COMMIT}}, {}
                if "/tags?" in path:
                    return ([{"name": "nightly-20261230-" + c*12, "commit": {"sha": c*40}}
                             for c in "bcde"] if path.endswith("&page=1") else []), {}
                return {"default_branch": "dev"}, {}
            if path.endswith("/generate-notes"):
                self.fail("Nightly should reuse notes from the permission check")
            changes.append((method, path, data))
            if path.endswith("/git/refs"):
                return {}, {}
            return dict(data, id=99, tag_name=self.plan["tag"]), {}
        client.request.side_effect = request
        return client, changes

    def test_denied_write_probe_stops_before_draft_history_or_reservation(self):
        self.signed()
        client, changes = self.publisher()
        client.require_draft_visibility.side_effect = RuntimeError("read-only token")
        with self.assertRaisesRegex(RuntimeError, "read-only token"):
            publish.publish(self.plan, self.output, client)
        client.releases.assert_not_called()
        self.assertEqual(changes, [])

    def test_stale_number_or_existing_draft_never_writes(self):
        self.signed()
        for tag in ("nightly-20261231-aaaaaaaaaaaa", "nightly-20261230-bbbbbbbbbbbb"):
            client, changes = self.publisher()
            client.releases.return_value = [{"draft": True, "tag_name": tag}]
            with self.assertRaises(ValueError):
                publish.publish(self.plan, self.output, client)
            self.assertEqual(changes, [])

    def test_upload_interruption_cannot_publish_and_new_release_is_never_latest(self):
        self.plan.update(base_sha="b" * 40, previousRelease={"tag": "nightly-20261230-bbbbbbbbbbbb"})
        self.signed()
        for mode, broken in (("draft", False), ("publish", False), ("publish", True)):
            client, changes = self.publisher()
            previous = (4, {"tag_name": "nightly-20261230-bbbbbbbbbbbb"}, {"sourceSha": self.plan["base_sha"]})
            with patch.object(nightly, "history", side_effect=[(4, previous), (5, previous)]), \
                    patch.dict(os.environ, NIGHTLY_MODE=mode), patch.object(release, "upload_assets") as send, \
                    patch.object(release, "verify_uploaded_assets") as verify:
                client.releases.side_effect = [[], [{"id": 99, "tag_name": self.plan["tag"], "draft": True, "prerelease": True}]]
                if broken:
                    send.side_effect = ValueError("incomplete")
                    with self.assertRaisesRegex(ValueError, "incomplete"):
                        publish.publish(self.plan, self.output, client)
                else:
                    publish.publish(self.plan, self.output, client)
                self.assertEqual(changes[0][2]["ref"], "refs/tags/" + self.plan["tag"])
                self.assertTrue(changes[1][2]["draft"])
                self.assertTrue(changes[1][2]["body"].endswith("notes"))
                client.require_draft_visibility.assert_called_once_with(
                    self.plan["tag"], self.plan["sha"], previous_tag="nightly-20261230-bbbbbbbbbbbb")
                public = mode == "publish" and not broken
                self.assertEqual(len(changes), 3 if public else 2)
                self.assertEqual(verify.called, public)
                for _, _, body in changes[1:]:
                    self.assertIs(body["prerelease"], True)
                    self.assertEqual(body["make_latest"], "false")

    def test_new_reservation_during_upload_stops_publication(self):
        self.plan.update(base_sha="b" * 40, previousRelease={"tag": "nightly-20261230-bbbbbbbbbbbb"})
        self.signed()
        client, changes = self.publisher()
        previous = (4, {"tag_name": "nightly-20261230-bbbbbbbbbbbb"}, {"sourceSha": self.plan["base_sha"]})
        with patch.dict(os.environ, NIGHTLY_MODE="publish"), patch.object(release, "upload_assets"), \
                patch.object(nightly, "history", side_effect=[(4, previous), (6, previous)]), self.assertRaises(ValueError):
            publish.publish(self.plan, self.output, client)
        self.assertEqual([method for method, *_ in changes], ["POST", "POST"])

    def test_release_assets_are_complete_and_bound_to_the_proposed_tag(self):
        self.signed()
        info = publish.validate_final(self.plan, self.output)
        self.assertEqual(info["sourceSha"], COMMIT)
        self.assertEqual(info["sourceTree"], TREE)
        self.assertEqual(info["versionCode"], 5)
        self.assertEqual(info["version"], "1.0.0-nightly.aaaaaaaaaaaa")
        self.assertEqual(info["channel"], "nightly")
        self.assertIs(info["official"], False)
        self.assertEqual({p["target"] for p in info["packages"]}, set(nightly.TARGETS))
        (self.output / "unexpected").touch()
        with self.assertRaises(ValueError):
            publish.validate_final(self.plan, self.output)

    def test_final_manifest_can_be_verified_as_the_next_public_history(self):
        self.signed()
        client = Mock(spec=release.GitHub)
        client.repository = REPOSITORY
        client.tag_commit.return_value = COMMIT
        client.release_assets.return_value = [
            {"name": path.name, "state": "uploaded", "digest": "sha256:" + release.digest(path),
             "size": path.stat().st_size} for path in self.output.iterdir()]
        client.download_asset.side_effect = lambda asset, path: shutil.copyfile(self.output / asset["name"], path)
        client.request.return_value = ({"id": 30, "run_attempt": 1, "status": "completed", "conclusion": "success",
                                        "event": "workflow_dispatch", "path": ".github/workflows/nightly.yml",
                                        "head_branch": "dev", "head_sha": COMMIT,
                                        "repository": {"full_name": REPOSITORY},
                                        "head_repository": {"full_name": REPOSITORY}}, {})
        item = {"tag_name": self.plan["tag"], "draft": False, "prerelease": True, "id": 99}
        with patch.object(release, "require_dev_source"), patch.object(release, "git",
                side_effect=lambda *args: TREE if args[-1].endswith("^{tree}") else COMMIT):
            info = release.validate_nightly_release(client, item)
            self.assertTrue(nightly.same_configuration(self.plan, info))
            self.assertEqual(release.official_history(client, [item]), [])
            release.verify_uploaded_assets(client, item, self.output)
            client.release_assets.return_value[0]["digest"] = "sha256:" + "0" * 64
            with self.assertRaisesRegex(ValueError, "digest"):
                release.verify_uploaded_assets(client, item, self.output)


if __name__ == "__main__":
    unittest.main()
