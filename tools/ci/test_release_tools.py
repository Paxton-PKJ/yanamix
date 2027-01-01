"""Release policy and untrusted package-input tests; no build or network access."""

import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import release_tools as release


def catalog(version="1.2.3", code="10"):
    return f'[versions]\nyanamix-app = "{version}"\nyanamix-android-versionCode = "{code}"\n'.encode()


class ReleaseVersionTest(unittest.TestCase):
    def test_first_release_requires_no_fabricated_predecessor(self):
        result = release.validate_version("v1.2.3", catalog(), [])
        self.assertEqual(result["previousReleaseCount"], 0)
        self.assertFalse(result["prerelease"])

    def test_prerelease_uses_numeric_msi_version(self):
        for channel in ("alpha", "beta", "rc"):
            with self.subTest(channel=channel):
                result = release.validate_version(f"v1.2.3-{channel}.1", catalog(), [])
                self.assertTrue(result["prerelease"])
                self.assertEqual(result["version"], "1.2.3")
        with self.assertRaisesRegex(ValueError, "does not match"):
            release.validate_version("v1.2.4-rc.1", catalog(), [])
        with self.assertRaisesRegex(ValueError, "does not match"):
            release.validate_version("v1.2.3-rc.1", catalog("1.2.3-rc.1"), [])

    def test_invalid_tags_and_android_codes(self):
        for tag in ("1.2.3", "v01.2.3", "v1.2.3-rc.00", "v1.2.3-alpha.01", "v1.2.3-dev.1", "v1.2.3\n", "v1.2.3+meta"):
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                release.validate_version(tag, catalog(), [])
        for code in ("0", "-1", "01", "1.0", "2100000001"):
            with self.subTest(code=code), self.assertRaises(ValueError):
                release.validate_version("v1.2.3", catalog(code=code), [])

    def test_version_code_exceeds_every_release_including_prereleases(self):
        previous = [("v1.2.2", catalog("1.2.2", "8")), ("v1.2.3-rc.1", catalog("1.2.3-rc.1", "10"))]
        with self.assertRaisesRegex(ValueError, "v1.2.3-rc.1"):
            release.validate_version("v1.2.3", catalog(), previous)
        self.assertEqual(release.validate_version("v1.2.3", catalog(code="11"), previous)["versionCode"], 11)

    def test_existing_tag_and_missing_history_fail(self):
        with self.assertRaisesRegex(ValueError, "already exists"):
            release.validate_version("v1.2.3", catalog(), [("v1.2.3", catalog(code="9"))])
        with self.assertRaises(KeyError):
            release.validate_version("v1.2.3", catalog(), [("v1.2.2", b"[versions]\n")])

    def test_zero_prerelease_number_is_valid_semver(self):
        self.assertTrue(release.validate_version("v1.2.3-alpha.0", catalog(), [])["prerelease"])

    def test_release_pagination_includes_all_pages_and_propagates_failures(self):
        client = object.__new__(release.GitHub)
        client.repository = "owner/project"
        with patch.object(client, "request", side_effect=[([{"tag_name": "v1.0.0"}], {}), ([{"tag_name": "v1.1.0-rc.1"}], {}), ([], {})]) as request:
            self.assertEqual(len(client.releases()), 2)
            self.assertEqual(request.call_count, 3)
        with patch.object(client, "request", side_effect=RuntimeError("API inaccessible")):
            with self.assertRaisesRegex(RuntimeError, "API inaccessible"):
                client.releases()

    def test_missing_authorization_fails_before_any_api_request(self):
        for environment in ({}, {"GITHUB_EVENT_NAME": "push", "GITHUB_REF_TYPE": "tag"},
                            {"GITHUB_EVENT_NAME": "push", "GITHUB_REF_TYPE": "tag", "REF_PROTECTED": "true"}):
            with self.subTest(environment=environment), patch.dict(release.os.environ, environment, clear=True), patch.object(release, "GitHub") as github:
                with self.assertRaises(ValueError):
                    release.gate(Path("must-not-be-written.json"))
                github.assert_not_called()


class PackageInputTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)

    def package(self):
        directory = self.root / "artifact"
        directory.mkdir()
        (directory / "app.apk").write_bytes(b"APK test input")
        (directory / "build-info.json").write_text('{"target": "android-mobile"}', encoding="utf-8")
        self.checksums(directory)
        return directory

    @staticmethod
    def checksums(directory):
        lines = []
        for name in ("app.apk", "build-info.json"):
            checksum = hashlib.sha256((directory / name).read_bytes()).hexdigest()
            lines.append(f"{checksum}  {name}\n")
        (directory / "SHA256SUMS.txt").write_text("".join(lines), encoding="utf-8")

    def test_package_requires_exact_payload_and_complete_checksums(self):
        directory = self.package()
        self.assertEqual(release.read_package(directory, "android-mobile")[0].name, "app.apk")
        (directory / "app.apk").write_bytes(b"tampered")
        with self.assertRaisesRegex(ValueError, "checksum mismatch"):
            release.read_package(directory, "android-mobile")

    def test_extra_payload_and_checksum_path_are_rejected(self):
        directory = self.package()
        (directory / "extra.apk").write_bytes(b"extra")
        with self.assertRaises(ValueError):
            release.read_package(directory, "android-mobile")
        (directory / "extra.apk").unlink()
        (directory / "SHA256SUMS.txt").write_text("0" * 64 + "  ../app.apk\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "invalid artifact checksum"):
            release.read_package(directory, "android-mobile")

    def test_missing_checksum_entry_is_not_success(self):
        directory = self.package()
        (directory / "SHA256SUMS.txt").write_text("0" * 64 + "  app.apk\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "cover payload and build info"):
            release.read_package(directory, "android-mobile")

    def test_build_info_is_bound_to_trusted_source_and_version(self):
        directory = self.package()
        payload = directory / "app.apk"
        manifest = {"version": "1.2.3", "channel": "stable", "sourceSha": "a" * 40, "runId": "5", "runAttempt": "1", "versionCode": 10}
        metadata = {"schema_version": 1, "target": "android-mobile", "variant": "release", "official": True,
                    "channel": "stable",
                    "version": "1.2.3", "git_sha": "a" * 40, "run_id": "5", "run_attempt": "1",
                    "artifact_name": "package-android-mobile-1", "signature": {"status": "unsigned"},
                    "application_id": "me.paxton.yanamix", "version_code": 10, "debuggable": False,
                    "payload": {"filename": payload.name, "sha256": release.digest(payload), "size_bytes": payload.stat().st_size}}
        release.validate_input_info(metadata, "android-mobile", payload, manifest)
        metadata["channel"] = "preview"
        with self.assertRaisesRegex(ValueError, "channel"):
            release.validate_input_info(metadata, "android-mobile", payload, manifest)
        metadata["channel"] = "stable"
        metadata["git_sha"] = "b" * 40
        with self.assertRaisesRegex(ValueError, "git_sha"):
            release.validate_input_info(metadata, "android-mobile", payload, manifest)

    def test_portable_rejects_path_traversal_collisions_and_windows_aliases(self):
        for entries in (("../escape.exe",), ("/escape.exe",), ("C:/escape.exe",),
                        ("app\\escape.exe",), ("app./escape.exe",), ("app//escape.exe",), ("NUL.txt",), ("App.exe", "app.exe")):
            with self.subTest(entries=entries):
                archive = self.root / "bad.zip"
                with zipfile.ZipFile(archive, "w") as output:
                    for name in entries:
                        entry = zipfile.ZipInfo(name)
                        # Preserve the literal test case even on Windows, where
                        # ZipInfo.__init__ normalizes native separators.
                        entry.filename = name
                        output.writestr(entry, b"input")
                with zipfile.ZipFile(archive) as source:
                    self.assertEqual(tuple(i.orig_filename for i in source.infolist()), entries)
                with self.assertRaises(ValueError):
                    release.extract_portable(archive, self.root / "extract")

    def test_portable_rejects_symlinks(self):
        archive = self.root / "link.zip"
        with zipfile.ZipFile(archive, "w") as output:
            entry = zipfile.ZipInfo("link")
            entry.external_attr = 0o120777 << 16
            output.writestr(entry, "../outside")
        with self.assertRaisesRegex(ValueError, "symlinks"):
            release.extract_portable(archive, self.root / "extract")

    def test_repack_retains_hidden_files(self):
        source = self.root / "windows-portable" / "portable"
        source.mkdir(parents=True)
        (source / ".hidden").write_bytes(b"included")
        release.repack(self.root)
        with zipfile.ZipFile(self.root / "windows-portable" / "signed.zip") as archive:
            self.assertEqual(archive.read(".hidden"), b"included")

    def test_finalize_binds_signature_receipts_to_all_payloads(self):
        staging = self.root / "staging"
        staging.mkdir()
        manifest = {"tag": "v1.2.3", "versionCode": 10}
        (staging / "release-manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
        for target, extension in release.TARGETS.items():
            directory = staging / target
            directory.mkdir()
            payload = directory / ("signed" + extension)
            if target == "windows-portable":
                with zipfile.ZipFile(payload, "w") as archive:
                    archive.writestr("app/me.paxton.yanamix.exe", b"test launcher")
                    archive.writestr("app/portable.json", '{"schema_version":1,"channel":"stable"}')
            else:
                payload.write_bytes(target.encode())
            (directory / "input-build-info.json").write_text("{}", encoding="utf-8")
            (directory / "signature-verified.json").write_text(json.dumps({"target": target, "sha256": release.digest(payload),
                                                                            "verification": "test-only verification receipt",
                                                                            "certificate_sha256": ["a" * 64]}), encoding="utf-8")
        output = self.root / "final"
        release.finalize(staging, output)
        final_info = json.loads((output / "build-info.json").read_text(encoding="utf-8"))
        self.assertEqual(len(final_info["packages"]), 4)
        self.assertTrue(final_info["official"])
        (staging / "android-tv" / "signed.apk").write_bytes(b"changed after verification")
        with self.assertRaisesRegex(ValueError, "receipt does not match"):
            release.finalize(staging, self.root / "must-fail")

    def test_portable_marker_is_exact_and_bound_to_channel(self):
        directory = self.root / "portable"
        directory.mkdir()
        (directory / "me.paxton.yanamix.exe").write_bytes(b"launcher")
        marker = directory / "portable.json"
        for value in ({"schema_version": 1, "channel": "preview"}, {"schema_version": True, "channel": "stable"},
                      {"schema_version": 1, "channel": "stable", "data": "elsewhere"}):
            marker.write_text(json.dumps(value), encoding="utf-8")
            with self.subTest(value=value), self.assertRaisesRegex(ValueError, "channel"):
                release.validate_portable_tree(directory, "stable")
        marker.write_text('{"schema_version":1,"channel":"stable"}', encoding="utf-8")
        release.validate_portable_tree(directory, "stable")
        (directory / "data").mkdir()
        with self.assertRaisesRegex(ValueError, "data/"):
            release.validate_portable_tree(directory, "stable")

    def test_portable_archive_cannot_ship_user_data(self):
        for name in ("app/data/profile.json", "app/DATA/", "data"):
            with self.subTest(name=name):
                archive = self.root / "with-data.zip"
                with zipfile.ZipFile(archive, "w") as output:
                    output.writestr(name, b"user data")
                with self.assertRaisesRegex(ValueError, "data/"):
                    release.extract_portable(archive, self.root / "extracted")

    def test_channel_is_required_and_cannot_override_official_tag(self):
        with self.assertRaisesRegex(ValueError, "channel"):
            release.official_channel({"tag": "v1.2.3-rc.1", "channel": "stable"})
        self.assertEqual(release.official_channel({"tag": "v1.2.3-rc.1"}), "preview")


if __name__ == "__main__":
    unittest.main()
