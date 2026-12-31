"""Offline release-history provenance and final permission checks."""

import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch
import urllib.request
import zipfile

import release_tools as release


SHA = "a" * 40
REPOSITORY = "owner/project"


def nightly_fixture():
    packages = []
    blobs = {}
    for target in ("android-mobile", "android-tv"):
        name = f"Yanamix-nightly-20261231-aaaaaaaaaaaa-{target}.apk"
        blobs[name] = target.encode()
        checksum = hashlib.sha256(blobs[name]).hexdigest()
        packages.append({"target": target, "file": name, "sha256": checksum,
                         "signature": {"target": target, "sha256": checksum,
                                       "verification": "apksigner verify", "certificate_sha256": ["b" * 64]}})
    manifest = {"schema_version": 1, "channel": "nightly", "official": False,
                "tag": "nightly-20261231-aaaaaaaaaaaa", "versionCode": 12, "sourceSha": SHA, "sourceTree": SHA,
                "version": "1.0.0-nightly.aaaaaaaaaaaa",
                "androidCertificateSha256": "b" * 64, "prerelease": True,
                "repository": REPOSITORY, "runId": "7", "runAttempt": "2",
                "workflowRef": REPOSITORY + "/.github/workflows/nightly.yml@refs/heads/dev",
                "packages": packages}
    blobs["build-info.json"] = json.dumps(manifest).encode()
    blobs["SHA256SUMS.txt"] = "".join(f"{hashlib.sha256(blob).hexdigest()}  {name}\n"
                                      for name, blob in sorted(blobs.items())).encode()
    assets = [{"id": i, "name": name, "size": len(blob), "state": "uploaded"}
              for i, (name, blob) in enumerate(blobs.items(), 1)]
    run = {"id": 7, "run_attempt": 2, "head_sha": SHA, "head_branch": "dev",
           "event": "workflow_dispatch", "status": "completed", "conclusion": "success",
           "path": ".github/workflows/nightly.yml", "repository": {"full_name": REPOSITORY},
           "head_repository": {"full_name": REPOSITORY}}
    client = Mock(spec=release.GitHub)
    client.repository = REPOSITORY
    client.tag_commit.return_value = SHA
    client.release_assets.return_value = assets
    client.request.return_value = (run, {})
    client.download_asset.side_effect = lambda asset, path: path.write_bytes(blobs[asset["name"]])
    return client, {"id": 3, "tag_name": manifest["tag"], "prerelease": True, "draft": False}, manifest, blobs


class NightlyHistoryTest(unittest.TestCase):
    def test_read_gate_accepts_proven_nightly_and_reports_preliminary_channel(self):
        client, item, _, _ = nightly_fixture()
        client.releases.return_value = [item]
        for tag, channel in (("v1.2.3", "stable"), ("v1.2.3-rc.1", "preview")):
            with self.subTest(tag=tag), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary)
                environment = {"GITHUB_EVENT_NAME": "push", "GITHUB_REF_TYPE": "tag", "REF_PROTECTED": "true",
                               "ANDROID_CERT_SHA256": "a" * 64, "NIGHTLY_ANDROID_CERT_SHA256": "b" * 64,
                               "WINDOWS_DISTRIBUTION_APPROVED": "true", "GITHUB_REF_NAME": tag,
                               "GITHUB_REPOSITORY": REPOSITORY, "GITHUB_RUN_ID": "8", "GITHUB_RUN_ATTEMPT": "1",
                               "GITHUB_WORKFLOW_REF": f"{REPOSITORY}/.github/workflows/release.yml@refs/tags/{tag}",
                               "GITHUB_OUTPUT": str(root / "output")}
                with patch.dict(release.os.environ, environment, clear=True), patch.object(release, "GitHub", return_value=client), patch.object(release, "git", return_value=SHA), patch.object(release.subprocess, "run"), patch.object(Path, "read_bytes", return_value=b'[versions]\nyanamix-app="1.2.3"\nyanamix-android-versionCode="10"'):
                    release.gate(root / "manifest.json")
                manifest = json.loads((root / "manifest.json").read_text())
                self.assertEqual(manifest["previousReleaseCount"], 0)
                self.assertEqual(manifest["sourceTree"], SHA)
                self.assertEqual(manifest["historyVisibility"], "preliminary-read-only")
                self.assertEqual((root / "output").read_text(), f"sha={SHA}\nchannel={channel}\n")
                client.require_draft_visibility.assert_not_called()

    def test_official_key_must_differ_from_the_nightly_key(self):
        nightly = [{"tag_name": "nightly-20261231-aaaaaaaaaaaa"}]
        with patch.dict(release.os.environ, ANDROID_CERT_SHA256="a"*64, NIGHTLY_ANDROID_CERT_SHA256=""):
            release.check_android_signers("official", [])
            with self.assertRaisesRegex(ValueError, "NIGHTLY_ANDROID_CERT_SHA256"):
                release.check_android_signers("official", nightly)
        with patch.dict(release.os.environ, ANDROID_CERT_SHA256="a"*64, NIGHTLY_ANDROID_CERT_SHA256="A"*64):
            for channel in ("official", "nightly"):
                with self.assertRaisesRegex(ValueError, "different"):
                    release.check_android_signers(channel, nightly)

    def test_nightly_requires_a_valid_date_and_canonical_commit_prefix(self):
        self.assertEqual(release.nightly_commit("nightly-20240229-0123456789ab"), "0123456789ab")
        self.assertIsNone(release.nightly_commit("v1.2.3"))
        self.assertIsNone(release.nightly_commit("unrecognized"))
        for tag in ("nightly-20230229-0123456789ab", "nightly-20261301-0123456789ab", "nightly-20261231.1",
                    "nightly-20261231-0123456789a", "nightly-20261231-123456789ABC", "nightly-anything",
                    "nightly-20261231-0123456789az", "nightly-20261231-aaaaaaaaaaaa\n"):
            with self.subTest(tag=tag), self.assertRaisesRegex(ValueError, "Nightly"):
                release.nightly_commit(tag)

    def test_release_notes_use_last_published_stable_not_nightly_or_draft(self):
        items = [{"tag_name": "v1.0.0", "draft": False, "prerelease": False, "published_at": "2026-10-01T00:00:00Z"},
                 {"tag_name": "v1.0.1", "draft": False, "prerelease": False, "published_at": "2026-10-05T00:00:00Z"},
                 {"tag_name": "v1.1.0", "draft": True}, {"tag_name": "nightly-20261231-aaaaaaaaaaaa", "draft": False},
                 {"tag_name": "v1.1.0-rc.1", "draft": False, "prerelease": True}]
        self.assertEqual(release.last_published_stable(items), "v1.0.1")
        self.assertIsNone(release.last_published_stable(items[2:]))

    def test_valid_nightly_is_excluded_only_after_provenance_validation(self):
        client, item, manifest, _ = nightly_fixture()
        with patch.object(release, "git", return_value=SHA), patch.object(release.subprocess, "run"):
            self.assertEqual(release.validate_nightly_release(client, item), manifest)
            self.assertEqual(release.official_history(client, [item]), [])

    def test_historical_asset_digest_avoids_downloading_previous_apks(self):
        client, item, manifest, blobs = nightly_fixture()
        for asset in client.release_assets.return_value:
            asset["digest"] = "sha256:" + hashlib.sha256(blobs[asset["name"]]).hexdigest()
        with patch.object(release, "git", return_value=SHA), patch.object(release.subprocess, "run"):
            self.assertEqual(release.validate_nightly_release(client, item), manifest)
            self.assertEqual([call.args[0]["name"] for call in client.download_asset.call_args_list],
                             ["build-info.json", "SHA256SUMS.txt"])
            client.release_assets.return_value[0]["digest"] = "sha256:" + "a" * 64
            with self.assertRaisesRegex(ValueError, "checksum"):
                release.validate_nightly_release(client, item)

    def test_nightly_requires_pre_release_source_run_and_asset_hashes(self):
        for failure in ("prerelease", "tag", "run", "asset", "manifest", "sourceTree", "androidCertificateSha256"):
            client, item, manifest, blobs = nightly_fixture()
            if failure == "prerelease":
                item["prerelease"] = False
            elif failure == "run":
                client.request.return_value[0]["head_branch"] = "other"
            elif failure == "asset":
                blobs[manifest["packages"][0]["file"]] = b"tampered"
            elif failure == "manifest":
                manifest["official"] = True
                blobs["build-info.json"] = json.dumps(manifest).encode()
            elif failure in ("sourceTree", "androidCertificateSha256"):
                manifest[failure] = "a" * 64
                blobs["build-info.json"] = json.dumps(manifest).encode()
                blobs["SHA256SUMS.txt"] = "".join(f"{hashlib.sha256(blob).hexdigest()}  {name}\n"
                                                 for name, blob in sorted(blobs.items()) if name != "SHA256SUMS.txt").encode()
            with self.subTest(failure=failure), patch.object(release, "git", return_value="c" * 40 if failure == "tag" else SHA), patch.object(release.subprocess, "run"):
                with self.assertRaises(ValueError):
                    release.validate_nightly_release(client, item)

    def test_mixed_history_keeps_preview_stable_and_drafts(self):
        client, item, _, _ = nightly_fixture()
        items = [item, {"tag_name": "v1.2.2", "draft": False},
                 {"tag_name": "v1.2.3-rc.1", "draft": True}]
        def git(*args):
            return b'[versions]\nyanamix-app="1.2.2"\nyanamix-android-versionCode="9"'.decode() if args[0] == "show" else SHA
        with patch.object(release, "git", side_effect=git), patch.object(release.subprocess, "run"):
            history = release.official_history(client, items)
        self.assertEqual([tag for tag, _ in history], ["v1.2.2", "v1.2.3-rc.1"])
        with self.assertRaisesRegex(ValueError, "unsupported tag"):
            release.official_history(client, [{"tag_name": "other"}])
        with self.assertRaisesRegex(ValueError, "duplicate"):
            release.official_history(client, [{"tag_name": "v1.2.2"}, {"tag_name": "v1.2.2"}])

    def test_duplicate_nightly_number_across_dates_cannot_be_hidden(self):
        client, item, _, _ = nightly_fixture()
        with patch.object(release, "validate_nightly_release", return_value={"versionCode": 12}), self.assertRaisesRegex(ValueError, "duplicate Nightly"):
            release.official_history(client, [item, {"tag_name": "nightly-20261230-bbbbbbbbbbbb"}])

    def test_complete_draft_history_requires_effective_write_permission(self):
        client = object.__new__(release.GitHub)
        client.repository = REPOSITORY
        with patch.object(client, "request", side_effect=RuntimeError("read-only token")):
            with self.assertRaisesRegex(RuntimeError, "read-only token"):
                client.require_draft_visibility("v1.2.3", SHA)
        for result in ({}, {"permissions": {"push": True}}, {"body": None}, []):
            with self.subTest(result=result), patch.object(client, "request", return_value=(result, {})):
                with self.assertRaisesRegex(ValueError, "draft"):
                    client.require_draft_visibility("v1.2.3", SHA)

    def test_actions_installation_can_prove_write_access_without_user_push_metadata(self):
        client = object.__new__(release.GitHub)
        client.repository = REPOSITORY
        with patch.object(client, "request", return_value=({"name": "notes", "body": "body"}, {})) as request:
            self.assertEqual(client.require_draft_visibility("v1.2.3", SHA), "body")
            request.assert_called_once_with(f"/repos/{REPOSITORY}/releases/generate-notes", method="POST",
                                            data={"tag_name": "v1.2.3", "target_commitish": SHA})

    def test_asset_pagination_does_not_assume_embedded_release_assets_are_complete(self):
        client = object.__new__(release.GitHub)
        client.repository = REPOSITORY
        with patch.object(client, "request", side_effect=[([{"id": 1}], {}), ([{"id": 2}], {}), ([], {})]) as request:
            self.assertEqual(client.release_assets({"id": 3}), [{"id": 1}, {"id": 2}])
            self.assertEqual(request.call_count, 3)

    def test_tag_commit_peels_annotated_tags_and_rejects_cycles(self):
        client = object.__new__(release.GitHub)
        client.repository = REPOSITORY
        tag_sha = "b" * 40
        with patch.object(client, "request", side_effect=[({"object": {"type": "tag", "sha": tag_sha}}, {}),
                                                        ({"sha": tag_sha, "object": {"type": "commit", "sha": SHA}}, {})]):
            self.assertEqual(client.tag_commit("nightly-20261231-aaaaaaaaaaaa"), SHA)
        with patch.object(client, "request", side_effect=[({"object": {"type": "tag", "sha": tag_sha}}, {}),
                                                        ({"sha": tag_sha, "object": {"type": "tag", "sha": tag_sha}}, {})]):
            with self.assertRaisesRegex(ValueError, "unresolvable"):
                client.tag_commit("nightly-20261231-aaaaaaaaaaaa")

    def test_nightly_missing_assets_and_source_fail_with_diagnostics(self):
        client, item, _, _ = nightly_fixture()
        client.release_assets.return_value = []
        with patch.object(release, "git", return_value=SHA), patch.object(release.subprocess, "run"):
            with self.assertRaisesRegex(ValueError, "missing build-info"):
                release.validate_nightly_release(client, item)
        client.tag_commit.return_value = "b" * 40
        with patch.object(release, "git", return_value=SHA), patch.object(release.subprocess, "run"):
            with self.assertRaisesRegex(ValueError, "tag changed"):
                release.validate_nightly_release(client, item)

    def test_final_remote_tag_change_stops_before_history_and_permission_probe(self):
        client = Mock(spec=release.GitHub)
        client.repository = REPOSITORY
        client.tag_commit.return_value = "b" * 40
        manifest = {"tag": "v1.2.3", "sourceSha": SHA, "repository": REPOSITORY}
        with patch.object(release, "git", return_value=SHA), self.assertRaisesRegex(ValueError, "remote tag"):
            release.recheck_official_release(client, manifest)
        client.require_draft_visibility.assert_not_called()
        client.releases.assert_not_called()

    @patch.dict(release.os.environ, ANDROID_CERT_SHA256="a" * 64, NIGHTLY_ANDROID_CERT_SHA256="b" * 64)
    def test_final_recheck_rejects_new_draft_and_higher_official_code(self):
        manifest = {"tag": "v1.2.3", "version": "1.2.3", "versionCode": 10,
                    "channel": "stable", "prerelease": False, "sourceSha": SHA,
                    "repository": REPOSITORY}
        client = Mock(spec=release.GitHub)
        client.repository = REPOSITORY
        client.tag_commit.return_value = SHA
        for old_tag, old_code in (("v1.2.3", "9"), ("v1.2.4-rc.1", "11")):
            client.releases.return_value = [{"tag_name": old_tag, "draft": True}]
            def git(*args):
                if args[0] == "show":
                    code = old_code if args[1].startswith("refs/tags/") else "10"
                    return f'[versions]\nyanamix-app="1.2.3"\nyanamix-android-versionCode="{code}"'
                return SHA
            with self.subTest(old_tag=old_tag), patch.object(release, "git", side_effect=git), patch.object(release.subprocess, "run"):
                with self.assertRaises(ValueError):
                    release.recheck_official_release(client, manifest)
            client.require_draft_visibility.assert_called_with("v1.2.3", SHA)

    @patch.dict(release.os.environ, ANDROID_CERT_SHA256="a" * 64, NIGHTLY_ANDROID_CERT_SHA256="b" * 64)
    def test_final_recheck_accepts_nightly_only_history_and_checks_current_code(self):
        client, item, _, _ = nightly_fixture()
        client.releases.return_value = [item]
        manifest = {"tag": "v1.2.3", "version": "1.2.3", "versionCode": 10, "channel": "stable",
                    "prerelease": False, "sourceSha": SHA, "repository": REPOSITORY}
        def git(*args):
            return '[versions]\nyanamix-app="1.2.3"\nyanamix-android-versionCode="10"' if args[0] == "show" else SHA
        with patch.object(release, "git", side_effect=git), patch.object(release.subprocess, "run"):
            release.recheck_official_release(client, manifest)
            manifest["versionCode"] = 11
            with self.assertRaisesRegex(ValueError, "versionCode"):
                release.recheck_official_release(client, manifest)

    def test_redirect_strips_token_and_api_writes_reject_redirects(self):
        request = urllib.request.Request("https://api.github.com/asset", headers={"Authorization": "Bearer secret"})
        redirected = release.TokenSafeRedirect().redirect_request(request, None, 302, "Found", {}, "https://cdn.example/file")
        self.assertIsNone(redirected.get_header("Authorization"))
        self.assertEqual(request.get_header("Authorization"), "Bearer secret")
        with self.assertRaisesRegex(ValueError, "HTTPS"):
            release.TokenSafeRedirect().redirect_request(request, None, 302, "Found", {}, "http://cdn.example/file")
        with self.assertRaisesRegex(ValueError, "not forwarded"):
            release.NoRedirect().redirect_request(request, None, 307, "Redirect", {}, "https://cdn.example/file")

    def test_draft_refuses_a_new_conflict_before_creating_any_release(self):
        with tempfile.TemporaryDirectory() as temporary:
            directory = Path(temporary)
            manifest = {"official": True, "releaseState": "draft", "tag": "v1.2.3", "version": "1.2.3",
                            "versionCode": 10, "prerelease": False, "channel": "stable", "sourceSha": SHA, "sourceTree": SHA,
                        "repository": REPOSITORY, "runId": "8", "runAttempt": "1",
                        "workflowRef": REPOSITORY + "/.github/workflows/release.yml@refs/tags/v1.2.3", "packages": []}
            for target, extension in release.TARGETS.items():
                name = f"Yanamix-v1.2.3-{target}{extension}"
                path = directory / name
                if target == "windows-portable":
                    with zipfile.ZipFile(path, "w") as archive:
                        archive.writestr("app/me.paxton.yanamix.exe", b"launcher")
                        archive.writestr("app/portable.json", '{"schema_version":1,"channel":"stable"}')
                else:
                    path.write_bytes(target.encode())
                checksum = release.digest(path)
                manifest["packages"].append({"target": target, "file": name, "sha256": checksum,
                                             "signature": {"target": target, "sha256": checksum,
                                                           "verification": "verified", "certificate_sha256": ["b" * 64]}})
            (directory / "build-info.json").write_text(json.dumps(manifest), encoding="utf-8")
            (directory / "SHA256SUMS.txt").write_text("".join(f"{release.digest(path)}  {path.name}\n"
                                                            for path in sorted(directory.iterdir(), key=lambda path: path.name)), encoding="utf-8")
            client = Mock(spec=release.GitHub)
            client.repository = REPOSITORY
            client.tag_commit.return_value = SHA
            client.releases.return_value = [{"tag_name": "v1.2.3", "draft": True}]
            environment = {"GITHUB_EVENT_NAME": "push", "GITHUB_REF_TYPE": "tag", "REF_PROTECTED": "true",
                           "WINDOWS_DISTRIBUTION_APPROVED": "true", "GITHUB_REF_NAME": "v1.2.3", "GITHUB_REPOSITORY": REPOSITORY,
                           "GITHUB_RUN_ID": "8", "GITHUB_RUN_ATTEMPT": "1", "GITHUB_WORKFLOW_REF": manifest["workflowRef"],
                           "ANDROID_CERT_SHA256": "b" * 64, "WINDOWS_CERT_SHA256": "b" * 64}
            def git(*args):
                return '[versions]\nyanamix-app="1.2.3"\nyanamix-android-versionCode="9"' if args[0] == "show" else SHA
            with patch.dict(release.os.environ, environment, clear=True), patch.object(release, "GitHub", return_value=client), patch.object(release, "git", side_effect=git), patch.object(release.subprocess, "run"):
                with self.assertRaisesRegex(ValueError, "already exists"):
                    release.draft(directory)
            client.require_draft_visibility.assert_called_once_with("v1.2.3", SHA)
            client.request.assert_not_called()


if __name__ == "__main__":
    unittest.main()
