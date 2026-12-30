"""Synthetic package fixtures; no Gradle, applications or native code run."""

import hashlib
import io
import json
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


if __name__ == "__main__":
    unittest.main()
