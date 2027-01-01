import contextlib
import io
import json
import os
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile

import windows_inventory as inventory


def jar_bytes(entries, stamp=(2026, 1, 1, 0, 0, 0), compression=zipfile.ZIP_STORED):
    stream = io.BytesIO()
    with zipfile.ZipFile(stream, "w", compression=compression) as archive:
        for name, value in entries:
            info = zipfile.ZipInfo(name, date_time=stamp)
            info.compress_type = compression
            archive.writestr(info, value)
    return stream.getvalue()


def pe_fixture(machine=0x8664):
    data = bytearray(1024)
    data[:2] = b"MZ"
    struct.pack_into("<I", data, 0x3C, 0x80)
    data[0x80:0x84] = b"PE\0\0"
    struct.pack_into("<HH", data, 0x84, machine, 1)
    struct.pack_into("<H", data, 0x94, 240)
    struct.pack_into("<H", data, 0x98, 0x20B)
    struct.pack_into("<II", data, 0x98 + 112 + 16, 0x1000, 512)
    struct.pack_into("<IIII", data, 0x98 + 240 + 8, 512, 0x1000, 512, 512)
    for relative, identifier, target in ((0, 16, 0x80000020), (32, 1, 0x80000040), (64, 1033, 96)):
        struct.pack_into("<HH", data, 512 + relative + 12, 0, 1)
        struct.pack_into("<II", data, 512 + relative + 16, identifier, target)
    value = bytearray(92)
    key = "VS_VERSION_INFO\0".encode("utf-16le")
    value[6:6 + len(key)] = key
    struct.pack_into("<13I", value, 40, 0xFEEF04BD, 0x10000, 0x10002, 0x30004, 0x50006, 0x70008, 0, 0, 0, 0, 0, 0, 0)
    struct.pack_into("<II", data, 512 + 96, 0x1080, len(value))
    data[640:640 + len(value)] = value
    return bytes(data)


class WindowsInventoryTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.image = Path(self.temporary.name) / "image"
        (self.image / "app").mkdir(parents=True)
        (self.image / "launcher.exe").write_bytes(b"never executed")
        self.write("runtime/release", b'JAVA_VERSION="21.0.11"\nMODULES="java.base java.desktop"\n')
        self.write("runtime/legal/java.base/LICENSE", b"GPL with classpath exception")
        self.write("runtime/legal/java.desktop/LICENSE", b"runtime legal")
        self.write("runtime/lib/modules", b"runtime modules")

    def write(self, path, data):
        file = self.image / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_bytes(data)
        return file

    def inventory(self):
        return inventory.build_inventory(self.image)

    def test_fingerprint_ignores_jar_order_timestamps_compression_and_app_changes(self):
        dependency = [("org/example/Dependency.class", b"third party"), ("META-INF/LICENSE", b"license")]
        app = [("me/paxton/yanamix/Main.class", b"old app"), ("META-INF/MANIFEST.MF", b"old manifest")]
        self.write("app/dependency-1.0-aaaaaaaaaaaaaaaa.jar", jar_bytes(dependency))
        first_party = self.write("app/main-aaaaaaaaaaaaaaaa.jar", jar_bytes(app))
        before = self.inventory()
        first_party.unlink()
        self.write("app/main-bbbbbbbbbbbbbbbb.jar", jar_bytes([(app[0][0], b"new app"), (app[1][0], b"new manifest")]))
        self.write("app/dependency-1.0-aaaaaaaaaaaaaaaa.jar", jar_bytes(list(reversed(dependency)), (2027, 1, 1, 0, 0, 0), zipfile.ZIP_DEFLATED))
        os.utime(self.image / "runtime/lib/modules", (1000, 1000))
        self.write("app/random-log.txt", b"unrelated timestamp and data")
        after = self.inventory()
        self.assertEqual(before["inventory_sha256"], after["inventory_sha256"])
        self.assertNotEqual(before["jars"][0]["sha256"], after["jars"][0]["sha256"])

    def test_dependency_runtime_native_and_material_changes_invalidate_review(self):
        for path, original, changed in (
            ("app/lib.jar", jar_bytes([("third/Code.class", b"v1")]), jar_bytes([("third/Code.class", b"v2")])),
            ("runtime/lib/modules", b"runtime 1", b"runtime 2"),
            ("app/resources/libmpv-2.dll", b"native 1", b"native 2"),
            ("app/icudtl.dat", b"ICU 1", b"ICU 2"),
            ("licenses/lib/COPYING", b"terms 1", b"terms 2"),
        ):
            with self.subTest(path=path):
                self.write(path, original)
                before = self.inventory()["inventory_sha256"]
                self.write(path, changed)
                self.assertNotEqual(before, self.inventory()["inventory_sha256"])

    def test_mixed_first_party_jar_retains_embedded_native_licenses_fonts_and_shaders(self):
        entries = [("me/paxton/yanamix/Main.class", b"own"), ("vendor/Code.class", b"vendor"),
                   ("me/paxton/yanamix/native/bridge.dll", pe_fixture()),
                   ("META-INF/licenses/atlas/LICENSE", b"atlas"), ("fonts/font.ttf", b"font"),
                   ("shaders/upscale.glsl", b"shader")]
        path = self.write("app/own.jar", jar_bytes(entries))
        before = self.inventory()
        self.assertEqual("mixed", before["jars"][0]["classification"])
        self.assertEqual(5, before["jars"][0]["review_entry_count"])
        self.assertEqual("app/own.jar!/me/paxton/yanamix/native/bridge.dll", before["native_files"][0]["path"])
        self.assertEqual("1.2.3.4", before["native_files"][0]["version_sources"][0]["file_version"])
        self.assertEqual("x64", before["native_files"][0]["architecture"])
        for index in range(1, len(entries)):
            with self.subTest(entry=entries[index][0]):
                revised = list(entries)
                revised[index] = (entries[index][0], entries[index][1] + b"changed")
                path.write_bytes(jar_bytes(revised))
                self.assertNotEqual(before["inventory_sha256"], self.inventory()["inventory_sha256"])

    def test_nested_archives_and_versions_are_listed(self):
        nested = jar_bytes([("native/windows-x86/jni.dll", pe_fixture(0x14C)), ("COPYING", b"terms")])
        entries = [("me/paxton/yanamix/Main.class", b"own"), ("vendor/dependency.jar", nested),
                   ("META-INF/MANIFEST.MF", b"Implementation-Version: 1.2.3\nSecret: never-export-this\n"),
                   ("META-INF/maven/vendor/lib/pom.properties", b"groupId=vendor\nartifactId=lib\nversion=1.2.3\nsecret=never-export-this\n")]
        self.write("app/own.jar", jar_bytes(entries))
        result = self.inventory()
        self.assertEqual(2, result["summary"]["jar_count"])
        self.assertEqual("x86", result["native_files"][0]["architecture"])
        self.assertIn("!/vendor/dependency.jar!/native/", result["native_files"][0]["path"])
        self.assertNotIn("never-export-this", json.dumps(result))
        self.assertEqual(2, len(result["jars"][0]["version_sources"]))

    def test_nested_fingerprint_ignores_container_hash_suffix_and_nested_zip_timestamps(self):
        vendor = [("vendor/Code.class", b"vendor"), ("native/bridge.dll", b"native")]
        old = self.write("app/own-aaaaaaaaaaaaaaaa.jar", jar_bytes([
            ("me/paxton/yanamix/Main.class", b"old"),
            ("nested/vendor-bbbbbbbbbbbbbbbb.jar", jar_bytes(vendor)),
        ]))
        before = self.inventory()["inventory_sha256"]
        old.unlink()
        self.write("app/own-cccccccccccccccc.jar", jar_bytes([
            ("me/paxton/yanamix/Main.class", b"new"),
            ("nested/vendor-dddddddddddddddd.jar", jar_bytes(list(reversed(vendor)), (2027, 1, 1, 0, 0, 0))),
        ]))
        self.assertEqual(before, self.inventory()["inventory_sha256"])

    def test_missing_materials_and_runtime_are_explicit(self):
        self.write("app/no-material.jar", jar_bytes([("vendor/Code.class", b"code")]))
        (self.image / "runtime/legal/java.desktop/LICENSE").unlink()
        result = self.inventory()
        self.assertEqual(["java.desktop"], result["runtime"]["modules_missing_legal"])
        self.assertEqual(1, result["summary"]["jars_without_license_material_count"])
        self.assertIn({"kind": "jar_license_material_not_found", "path": "app/no-material.jar"}, result["material_gaps"])
        (self.image / "runtime/release").unlink()
        result = self.inventory()
        self.assertFalse(result["runtime"]["release"]["present"])
        self.assertFalse(result["runtime"]["declared_modules_available"])
        self.assertIn({"kind": "runtime_release_missing", "path": "runtime/release"}, result["material_gaps"])

    def test_user_data_and_host_paths_are_not_exported(self):
        self.write("data/private-user/license.txt", b"private")
        self.write("data/private-user/config.jar", b"not a jar")
        result = self.inventory()
        serialized = json.dumps(result)
        self.assertNotIn(self.temporary.name, serialized)
        self.assertNotIn("private-user", serialized)
        self.assertEqual(0, result["summary"]["jar_count"])

    def test_unsafe_or_corrupt_archive_fails_without_exporting_host_path(self):
        for payload in (jar_bytes([("C:/Users/private/LICENSE", b"terms")]), b"broken zip"):
            with self.subTest(payload=payload[:2]):
                self.write("app/bad.jar", payload)
                with self.assertRaises(inventory.InventoryError) as caught:
                    self.inventory()
                self.assertNotIn(self.temporary.name, str(caught.exception))

    def test_cli_never_overwrites_existing_output(self):
        output = Path(self.temporary.name) / "inventory.json"
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(0, inventory.main(["--image", str(self.image), "--output", str(output)]))
        original = output.read_bytes()
        self.assertEqual(1, json.loads(original)["schema_version"])
        with contextlib.redirect_stderr(io.StringIO()):
            self.assertEqual(1, inventory.main(["--image", str(self.image), "--output", str(output)]))
        self.assertEqual(original, output.read_bytes())


if __name__ == "__main__":
    unittest.main()
