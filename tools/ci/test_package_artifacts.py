"""Synthetic package fixtures; no Gradle, applications or native code run."""

import hashlib
import io
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import package_artifacts as packages


VERSIONS = {"yanamix-app": "1.0.0", "yanamix-android-versionCode": "2", "mediamp": "0.5.1"}
COMMIT = "a" * 40


def pe(machine=0x8664):
    data = bytearray(0x46)
    data[:2] = b"MZ"
    struct.pack_into("<I", data, 0x3C, 0x40)
    data[0x40:0x44] = b"PE\0\0"
    struct.pack_into("<H", data, 0x44, machine)
    return bytes(data)


def elf(abi):
    data = bytearray(20)
    data[:4] = b"\x7fELF"
    data[4], machine = packages.ELF_ABIS[abi]
    data[5] = 1
    struct.pack_into("<H", data, 18, machine)
    return bytes(data)


def apk(path, entries=None):
    contents = {"AndroidManifest.xml": b"fixture", "classes.dex": b"fixture",
                "lib/arm64-v8a/libmediamp_wsola.so": elf("arm64-v8a")}
    contents.update(entries or {})
    with zipfile.ZipFile(path, "w") as archive:
        for name, data in contents.items():
            archive.writestr(name, data)


def add_signing_block(path):
    data = path.read_bytes()
    end = data.rfind(b"PK\x05\x06")
    central = struct.unpack_from("<I", data, end + 16)[0]
    # This is a presence-only fixture, not a valid cryptographic signature.
    block = struct.pack("<Q", 24) + struct.pack("<Q", 24) + b"APK Sig Block 42"
    modified = bytearray(data[:central] + block + data[central:])
    struct.pack_into("<I", modified, end + len(block) + 16, central + len(block))
    path.write_bytes(modified)


def windows_image(root, machine=0x8664):
    (root / "runtime/bin/server").mkdir(parents=True)
    (root / "app").mkdir()
    (root / "me.paxton.yanamix.exe").write_bytes(pe())
    (root / "runtime/bin/server/jvm.dll").write_bytes(pe())
    modules = " ".join(sorted(packages.REQUIRED_WINDOWS_RUNTIME_MODULES))
    (root / "runtime/release").write_text(f'JAVA_VERSION="21.0.11"\nMODULES="{modules}"\n', encoding="utf-8")
    runtime = "mediamp-mpv-runtime-windows-x64-0.5.1.jar"
    (root / "app/me.paxton.yanamix.cfg").write_text(
        f"[Application]\napp.mainclass=me.paxton.yanamix.MainKt\napp.classpath=$APPDIR\\{runtime}\n", encoding="utf-8")
    with zipfile.ZipFile(root / "app" / runtime, "w") as archive:
        for name in ("mediampv.dll", "libmpv-2.dll", "avcodec-61.dll"):
            archive.writestr(f"native/windows-x64/{name}", pe(machine))


class PackageInspectionTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)

    def test_valid_windows_runtime_is_checked_inside_jar(self):
        windows_image(self.root)
        result = packages.inspect_windows_payload(self.root, VERSIONS)
        self.assertEqual(result["abis"], ["windows-x64"])
        self.assertIn("libmpv-2.dll", result["runtime_dlls"])

    def test_windows_rejects_standalone_legacy_runtime(self):
        windows_image(self.root)
        (self.root / "app/libmpv-2.dll").write_bytes(pe())
        with self.assertRaisesRegex(ValueError, "Standalone legacy"):
            packages.inspect_windows_payload(self.root, VERSIONS)

    def test_windows_rejects_wrong_runtime_abi(self):
        windows_image(self.root, machine=0x14C)
        with self.assertRaisesRegex(ValueError, "DLL is not x64"):
            packages.inspect_windows_payload(self.root, VERSIONS)

    def test_windows_rejects_wrong_runtime_version(self):
        windows_image(self.root)
        with self.assertRaisesRegex(ValueError, "runtime version"):
            packages.inspect_windows_payload(self.root, dict(VERSIONS, mediamp="0.6.0"))

    def test_windows_rejects_unreferenced_runtime(self):
        windows_image(self.root)
        (self.root / "app/me.paxton.yanamix.cfg").write_text("app.mainclass=me.paxton.yanamix.MainKt\n", encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "launcher classpath"):
            packages.inspect_windows_payload(self.root, VERSIONS)

    def test_windows_rejects_missing_required_runtime_modules(self):
        windows_image(self.root)
        (self.root / "runtime/release").write_text(
            'JAVA_VERSION="21.0.11"\nMODULES="java.base java.desktop java.instrument java.logging java.management java.sql jdk.crypto.ec jdk.unsupported"\n',
            encoding="utf-8",
        )
        with self.assertRaisesRegex(ValueError, r"jdk\.jfr.*jdk\.management"):
            packages.inspect_windows_payload(self.root, VERSIONS)
        (self.root / "runtime/release").write_text('JAVA_VERSION="21.0.11"\n', encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "missing MODULES"):
            packages.inspect_windows_payload(self.root, VERSIONS)

    def test_android_requires_matching_elf_machine(self):
        path = self.root / "input.apk"
        apk(path, {"lib/arm64-v8a/libmediamp_wsola.so": elf("x86_64")})
        with self.assertRaisesRegex(ValueError, "ELF machine"):
            packages.inspect_apk_contents(path, "release")

    def test_android_requires_wsola_for_every_packaged_abi(self):
        path = self.root / "input.apk"
        apk(path, {"lib/x86_64/libother.so": elf("x86_64")})
        with self.assertRaisesRegex(ValueError, "WSOLA missing"):
            packages.inspect_apk_contents(path, "release")

    def test_android_rejects_old_jni_and_player_libraries(self):
        for name in ("libyanamix_mpv.so", "libmpv.so", "libavcodec.so", "libplacebo.so"):
            with self.subTest(name=name):
                path = self.root / "input.apk"
                apk(path, {f"lib/arm64-v8a/{name}": elf("arm64-v8a")})
                with self.assertRaisesRegex(ValueError, "Classic mpv/FFmpeg"):
                    packages.inspect_apk_contents(path, "release")

    def test_android_release_rejects_v1_signature(self):
        path = self.root / "input.apk"
        apk(path, {"META-INF/CERT.RSA": b"presence fixture"})
        with self.assertRaisesRegex(ValueError, "unsigned release"):
            packages.inspect_apk_contents(path, "release")

    def test_android_release_rejects_v2_or_v3_signing_block(self):
        path = self.root / "input.apk"
        apk(path)
        add_signing_block(path)
        self.assertTrue(packages.apk_has_signing_block(path))
        with self.assertRaisesRegex(ValueError, "unsigned release"):
            packages.inspect_apk_contents(path, "release")

    def test_android_debug_requires_signature(self):
        path = self.root / "input.apk"
        apk(path)
        with self.assertRaisesRegex(ValueError, "debug-signed"):
            packages.inspect_apk_contents(path, "debug")

    def test_archive_rejects_duplicate_and_traversal_entries(self):
        for names in (("../outside",), ("/absolute",), ("C:/absolute",)):
            buffer = io.BytesIO()
            with zipfile.ZipFile(buffer, "w") as archive:
                for name in names:
                    archive.writestr(name, b"x")
            with zipfile.ZipFile(buffer) as archive, self.assertRaisesRegex(ValueError, "Unsafe archive"):
                packages.safe_members(archive)
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, "w") as archive:
            archive.writestr("same", b"one")
            with self.assertWarns(UserWarning):
                archive.writestr("same", b"two")
        with zipfile.ZipFile(buffer) as archive, self.assertRaisesRegex(ValueError, "Duplicate archive"):
            packages.safe_members(archive)

    def test_badging_identity_includes_debuggable_state(self):
        facts = packages.parse_badging("package: name='me.paxton.yanamix.tv' versionCode='2' versionName='1.0.0'\napplication-debuggable\n")
        self.assertEqual(facts, {"application_id": "me.paxton.yanamix.tv", "version_code": 2, "version": "1.0.0", "debuggable": True})
        with self.assertRaisesRegex(ValueError, "package identity"):
            packages.parse_badging("error: invalid manifest")

    def test_release_package_contract_and_checksums(self):
        (self.root / "gradle").mkdir()
        (self.root / "gradle/libs.versions.toml").write_text(
            '[versions]\nyanamix-app="1.0.0"\nyanamix-android-versionCode="2"\nmediamp="0.5.1"\n', encoding="utf-8")
        apk_dir = self.root / "app/android-tv/build/outputs/apk/release"
        apk_dir.mkdir(parents=True)
        source = apk_dir / "android-tv-release-unsigned.apk"
        apk(source)
        badging = "package: name='me.paxton.yanamix.tv' versionCode='2' versionName='1.0.0'\n"
        with patch.object(packages, "sdk_build_tools", return_value=self.root), patch.object(
            packages.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, stdout=badging)):
            output = packages.package(self.root, "android-tv", "release", COMMIT, True, "42", "3")
        metadata = json.loads((output / "build-info.json").read_text(encoding="utf-8"))
        self.assertEqual(metadata["artifact_name"], "package-android-tv-3")
        self.assertEqual(metadata["git_sha"], COMMIT)
        self.assertEqual(metadata["abis"], ["arm64-v8a"])
        self.assertEqual(metadata["signature"], {"status": "unsigned", "scope": "apk"})
        filename = metadata["payload"]["filename"]
        self.assertTrue(filename.endswith("-unsigned.apk"))
        self.assertEqual((output / filename).read_bytes(), source.read_bytes())
        self.assertEqual({p.name for p in output.iterdir()}, {filename, "build-info.json", "SHA256SUMS.txt"})
        for line in (output / "SHA256SUMS.txt").read_text(encoding="utf-8").splitlines():
            expected, name = line.split("  ", 1)
            self.assertEqual(hashlib.sha256((output / name).read_bytes()).hexdigest(), expected)

    def test_android_identity_mismatch_is_fatal(self):
        path = self.root / "input.apk"
        apk(path)
        badging = "package: name='wrong.package' versionCode='2' versionName='1.0.0'\n"
        with patch.object(packages, "sdk_build_tools", return_value=self.root), patch.object(
            packages.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, stdout=badging)):
            with self.assertRaisesRegex(ValueError, "application ID mismatch"):
                packages.inspect_android(path, "android-tv", "release", VERSIONS)

    def test_official_debug_is_rejected_before_reading_packages(self):
        with self.assertRaisesRegex(ValueError, "requires release"):
            packages.package(self.root, "android-mobile", "debug", COMMIT, True, "42", "1")

    def catalog(self, version="1.0.0"):
        (self.root / "gradle").mkdir()
        (self.root / "gradle/libs.versions.toml").write_text(
            f'[versions]\nyanamix-app="{version}"\nyanamix-android-versionCode="2"\nmediamp="0.5.1"\n', encoding="utf-8")

    def test_nightly_android_identity_version_and_artifact_contract(self):
        for target in ("android-mobile", "android-tv"):
            with self.subTest(target=target):
                if not (self.root / "gradle").exists():
                    self.catalog()
                apk_dir = self.root / f"app/{target}/build/outputs/apk/nightly"
                apk_dir.mkdir(parents=True)
                apk(apk_dir / "nightly-unsigned.apk")
                badging = f"package: name='{packages.APPLICATION_IDS[target]}.nightly' versionCode='42' versionName='1.0.0-nightly.aaaaaaaaaaaa'\n"
                with patch.object(packages, "sdk_build_tools", return_value=self.root), patch.object(
                    packages.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, stdout=badging)):
                    output = packages.package(self.root, target, "nightly", COMMIT, False, "11", "2",
                                              channel="nightly", nightly_code="42")
                info = json.loads((output / "build-info.json").read_text(encoding="utf-8"))
                self.assertEqual(info["version"], "1.0.0-nightly.aaaaaaaaaaaa")
                self.assertEqual(info["version_code"], 42)
                self.assertEqual(info["channel"], "nightly")
                self.assertFalse(info["debuggable"])
                self.assertEqual(info["signature"]["status"], "unsigned")
                self.assertEqual(info["gradle_task"], f":app:{target}:assembleNightly")
                self.assertEqual(info["artifact_name"], f"package-{target}-2")

    def test_nightly_rejects_official_identity_wrong_version_code_and_debuggable(self):
        path = self.root / "nightly.apk"
        apk(path)
        valid = "package: name='me.paxton.yanamix.tv.nightly' versionCode='42' versionName='1.0.0-nightly.aaaaaaaaaaaa'\n"
        for badging, message in ((valid.replace(".tv.nightly", ".tv"), "application ID"),
                                 (valid.replace("versionCode='42'", "versionCode='2'"), "versionCode"),
                                 (valid.replace("1.0.0-nightly.aaaaaaaaaaaa", "1.0.0"), "versionName"),
                                 (valid + "application-debuggable\n", "debuggable")):
            with self.subTest(message=message), patch.object(packages, "sdk_build_tools", return_value=self.root), patch.object(
                packages.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, stdout=badging)):
                with self.assertRaisesRegex(ValueError, message):
                    packages.inspect_android(path, "android-tv", "nightly", VERSIONS, nightly_code="42", commit=COMMIT)

    def test_nightly_version_uses_source_not_install_order(self):
        for invalid in ("", "a" * 12, "z" * 40):
            with self.assertRaises(ValueError):
                packages.artifact_version(VERSIONS, "nightly", invalid)
        self.assertEqual(packages.artifact_version(VERSIONS, "nightly", "0123456789abcdef" + "0"*24),
                         "1.0.0-nightly.0123456789ab")

    def test_nightly_rejects_signed_apk(self):
        path = self.root / "nightly.apk"
        apk(path, {"META-INF/CERT.RSA": b"presence fixture"})
        with self.assertRaisesRegex(ValueError, "unsigned"):
            packages.inspect_apk_contents(path, "nightly")

    def test_android_rejects_accidentally_embedded_signing_material(self):
        path = self.root / "nightly.apk"
        apk(path, {"assets/nightly.keystore": b"must not distribute"})
        with self.assertRaisesRegex(ValueError, "Signing material"):
            packages.inspect_apk_contents(path, "nightly")

    def test_nightly_code_android_maximum_is_accepted(self):
        self.assertEqual(packages.nightly_version_code("2100000000"), 2100000000)

    def test_channel_and_variant_boundaries_fail_before_package_reads(self):
        cases = [
            ("android-tv", "nightly", False, "development", "42"),
            ("android-tv", "release", False, "nightly", "42"),
            ("android-tv", "nightly", True, "nightly", "42"),
            ("android-tv", "release", False, "stable", ""),
            ("android-tv", "release", False, "preview", ""),
            ("windows-msi", "nightly", False, "nightly", "42"),
            ("android-tv", "release", False, "development", "42"),
        ]
        cases += [("android-tv", "nightly", False, "nightly", value)
                  for value in ("", "0", "01", "-1", "1.2", "2100000001")]
        for target, variant, official, channel, code in cases:
            with self.subTest(target=target, variant=variant, official=official, channel=channel, code=code):
                with self.assertRaises(ValueError):
                    packages.package(self.root, target, variant, COMMIT, official, "1", "1",
                                     channel=channel, nightly_code=code)

    def test_portable_zip_marker_uses_channel_and_preserves_identity_checks(self):
        for channel, official, marker in (("development", False, "stable"), ("stable", True, "stable"),
                                          ("preview", True, "preview"), ("nightly", False, "nightly")):
            with self.subTest(channel=channel), tempfile.TemporaryDirectory() as directory:
                self.root = Path(directory)
                self.catalog()
                image = self.root / "app/desktop/build/compose/binaries/main/app/me.paxton.yanamix"
                windows_image(image)
                variant = "nightly" if channel == "nightly" else "release"
                with patch.object(packages, "inspect_windows_identity", return_value={"status": "unsigned", "scope": "application-launcher"}) as identity:
                    output = packages.package(self.root, "windows-portable", variant, COMMIT, official, "1", "1",
                                              channel=channel, nightly_code="42" if channel == "nightly" else "")
                identity.assert_called_once_with(image / "me.paxton.yanamix.exe", "1.0.0")
                info = json.loads((output / "build-info.json").read_text(encoding="utf-8"))
                self.assertEqual(info["channel"], channel)
                self.assertEqual(info["version"], "1.0.0-nightly.aaaaaaaaaaaa" if channel == "nightly" else "1.0.0")
                if channel == "nightly":
                    self.assertIn("windows-x64-portable-unsigned.zip", info["payload"]["filename"])
                with zipfile.ZipFile(output / info["payload"]["filename"]) as archive:
                    data = archive.read("Yanamix/portable.json")
                    self.assertEqual(json.loads(data.decode("utf-8")), {"schema_version": 1, "channel": marker})
                    self.assertIn("Yanamix/me.paxton.yanamix.exe", archive.namelist())
                    self.assertEqual("Yanamix/THIRD-PARTY.txt" in archive.namelist(), channel == "nightly")
                    self.assertFalse(any(name.startswith("Yanamix/data/") for name in archive.namelist()))
                self.assertFalse((image / "portable.json").exists())

    def test_windows_rejects_user_data_portable_marker_and_signing_secrets_in_source_image(self):
        for relative in ("data/profile.json", "portable.json", "app/release.pfx", "app/android.keystore"):
            with self.subTest(relative=relative), tempfile.TemporaryDirectory() as directory:
                image = Path(directory)
                windows_image(image)
                file = image / relative
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_text("must not distribute", encoding="utf-8")
                with self.assertRaises(ValueError):
                    packages.inspect_windows_payload(image, VERSIONS)

    def test_msi_keeps_the_installation_image_free_of_portable_marker(self):
        self.catalog()
        msi_dir = self.root / "app/desktop/build/compose/binaries/main/msi"
        msi_dir.mkdir(parents=True)
        source = msi_dir / "Yanamix.msi"
        source.write_bytes(b"synthetic MSI payload; extraction is checked separately")
        image = self.root / "build/ci-msi/image/application"
        windows_image(image)
        (self.root / "build/ci-msi/properties.json").write_text(json.dumps({
            "source": str(source), "ProductName": "me.paxton.yanamix", "ProductVersion": "1.0.0", "platform": "x64",
            "signatureStatus": "unsigned", "ProductCode": "synthetic-product-code"}), encoding="utf-8")
        with patch.object(packages, "inspect_windows_identity", return_value={"status": "unsigned", "scope": "application-launcher"}):
            output = packages.package(self.root, "windows-msi", "release", COMMIT, True, "1", "1", channel="preview")
        info = json.loads((output / "build-info.json").read_text(encoding="utf-8"))
        self.assertEqual((output / info["payload"]["filename"]).read_bytes(), source.read_bytes())
        self.assertFalse((image / "portable.json").exists())

    @patch.dict(os.environ, GITHUB_REF="")
    def test_legacy_official_channel_is_inferred_from_catalog(self):
        self.catalog()
        apk_dir = self.root / "app/android-tv/build/outputs/apk/release"
        apk_dir.mkdir(parents=True)
        apk(apk_dir / "release.apk")
        badging = "package: name='me.paxton.yanamix.tv' versionCode='2' versionName='1.0.0'\n"
        with patch.object(packages, "sdk_build_tools", return_value=self.root), patch.object(
            packages.subprocess, "run", return_value=subprocess.CompletedProcess([], 0, stdout=badging)):
            output = packages.package(self.root, "android-tv", "release", COMMIT, True, "42", "3")
        self.assertEqual(json.loads((output / "build-info.json").read_text(encoding="utf-8"))["channel"], "stable")



if __name__ == "__main__":
    unittest.main()
