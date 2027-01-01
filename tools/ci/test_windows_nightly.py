"""Offline synthetic package tests; no native code is executed."""

import io
import hashlib
import json
from pathlib import Path
import stat
import struct
import tempfile
import unittest
import warnings
import zipfile

import package_artifacts as packages
import windows_nightly as nightly


VERSIONS = {"mediamp": "0.5.1"}


def pe(architecture):
    value = bytearray(0x46)
    value[:2] = b"MZ"
    struct.pack_into("<I", value, 0x3C, 0x40)
    value[0x40:0x44] = b"PE\0\0"
    struct.pack_into("<H", value, 0x44, nightly.MACHINES[architecture])
    return bytes(value)


def jar(entries):
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, value in entries.items():
            archive.writestr(name, value)
    return output.getvalue()


def image(architecture="x64"):
    native = pe(architecture)
    runtime = f"mediamp-mpv-runtime-windows-{architecture}-0.5.1.jar"
    skiko = f"skiko-awt-runtime-windows-{architecture}-0.150.1.jar"
    jars = {
        "desktop.jar": {nightly.MAIN_CLASS: b"class fixture"},
        runtime: {name: native for name in ("mediampv.dll", "libmpv-2.dll", "avcodec-62.dll")},
        skiko: {"META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\n"},
        "danmaku-ui-desktop.jar": {f"native/windows-{architecture}/yanamix-danmaku-atlas.dll": native},
        "jna-5.15.0.jar": {
            "com/sun/jna/win32-x86/jnidispatch.dll": pe("x86"),
            "com/sun/jna/win32-x86-64/jnidispatch.dll": pe("x64"),
            "com/sun/jna/win32-aarch64/jnidispatch.dll": b"unused ARM fixture",
            "com/sun/jna/linux-x86/libjnidispatch.so": b"unused ELF fixture",
        },
        "sqlite-jdbc-3.45.2.0.jar": {
            "org/sqlite/native/Windows/x86/sqlitejdbc.dll": pe("x86"),
            "org/sqlite/native/Windows/x86_64/sqlitejdbc.dll": pe("x64"),
            "org/sqlite/native/Windows/aarch64/sqlitejdbc.dll": b"unused ARM fixture",
            "org/sqlite/native/Linux/x86_64/libsqlitejdbc.so": b"unused ELF fixture",
        },
    }
    cfg = "[Application]\napp.mainclass=me.paxton.yanamix.MainKt\n" + "".join(
        f"app.classpath=$APPDIR\\{name}\n" for name in jars)
    entries = {
        nightly.LAUNCHER: native,
        nightly.MARKER: json.dumps({"schema_version": 1, "channel": "nightly"}).encode(),
        nightly.CONFIG: cfg.encode(),
        "Yanamix/runtime/bin/server/jvm.dll": native,
        "Yanamix/runtime/bin/java.dll": native,
        "Yanamix/runtime/bin/jli.dll": native,
        "Yanamix/runtime/lib/modules": b"JIMAGE fixture",
        "Yanamix/runtime/release": f'JAVA_VERSION="21.0.11"\nMODULES="{" ".join(sorted(packages.REQUIRED_WINDOWS_RUNTIME_MODULES))}"\n'.encode(),
        f"Yanamix/app/skiko-windows-{architecture}.dll": native,
        f"Yanamix/app/skiko-windows-{architecture}.dll.sha256": hashlib.sha256(native).hexdigest().encode(),
        "Yanamix/app/icudtl.dat": b"ICU",
    }
    entries.update({"Yanamix/app/" + name: jar(contents) for name, contents in jars.items()})
    return entries


class PortableInspectionTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="yanamix-offline-zip-test-")
        self.addCleanup(self.temporary.cleanup)
        self.path = Path(self.temporary.name) / "portable.zip"

    def write(self, entries):
        with zipfile.ZipFile(self.path, "w", zipfile.ZIP_DEFLATED) as archive:
            for name, value in entries.items():
                archive.writestr(name, value)

    def inspect(self, entries, architecture="x64", versions=None):
        self.write(entries)
        return nightly.inspect_portable(self.path, architecture, versions or VERSIONS)

    def reject(self, entries, message, architecture="x64"):
        with self.assertRaisesRegex(ValueError, message):
            self.inspect(entries, architecture)

    def change_jar(self, entries, name, mutate):
        key = "Yanamix/app/" + name
        with zipfile.ZipFile(io.BytesIO(entries[key])) as archive:
            contents = {item: archive.read(item) for item in archive.namelist()}
        mutate(contents)
        entries[key] = jar(contents)

    def test_both_architectures_and_generic_multiplatform_resources(self):
        for architecture in ("x64", "x86"):
            with self.subTest(architecture=architecture):
                result = self.inspect(image(architecture), architecture)
                self.assertEqual(result["architecture"], architecture)
                self.assertEqual(result["channel"], "nightly")
                self.assertEqual(result["launcher"], nightly.LAUNCHER)
                self.assertIn(f"windows-{architecture}", result["runtime_jar"])
                self.assertEqual(result["loose_pe_count"], 5)
                self.assertEqual(result["jar_native_count"], 6)
                self.assertEqual(len(result["runtime_jar_sha256"]), 64)
                json.dumps(result)

    def test_archive_name_is_not_architecture_evidence(self):
        self.reject(image("x64"), "PE machine mismatch for x86", "x86")

    def test_extracted_skiko_dll_hash_and_icu_are_required(self):
        files = image()
        files["Yanamix/app/skiko-windows-x64.dll.sha256"] = b"0" * 64
        self.reject(files, "Skiko DLL digest")
        files = image()
        del files["Yanamix/app/icudtl.dat"]
        self.reject(files, "ICU")

    def test_bundled_runtime_requires_jdk_jfr_and_jdk_management(self):
        files = image()
        files["Yanamix/runtime/release"] = (
            b'JAVA_VERSION="21.0.11"\n'
            b'MODULES="java.base java.desktop java.instrument java.logging java.management java.sql jdk.crypto.ec jdk.unsupported"\n'
        )
        self.reject(files, r"jdk\.jfr.*jdk\.management")
        files = image()
        files["Yanamix/runtime/release"] = b'JAVA_VERSION="21.0.11"\n'
        self.reject(files, "missing MODULES")

    def test_unsupported_architecture(self):
        with self.assertRaisesRegex(ValueError, "Unsupported Windows architecture"):
            nightly.inspect_portable(self.path, "arm64", VERSIONS)

    def test_noncanonical_and_unsafe_paths(self):
        for name in ("../escape", "/absolute", "C:/drive", "Yanamix/a/../escape",
                     "Yanamix//double", "Yanamix/./dot", "Yanamix/a:", "Yanamix/trailing.",
                     "Yanamix/trailing ", "Yanamix/CON.txt", "Yanamix/COM¹",
                     "Outside/file", "yanamix/lowercase"):
            with self.subTest(name=name):
                entries = image()
                entries[name] = b"fixture"
                self.reject(entries, "archive|Yanamix/")

    def test_raw_noncanonical_zip_names(self):
        # ZipInfo sanitizes these on Windows while writing. Mutate local and
        # central names after writing to model an archive supplied by any OS.
        for replacement in (b"Yanamix/a\\b", b"Yanamix/a\x00b"):
            with self.subTest(replacement=replacement):
                entries = image()
                entries["Yanamix/a_b"] = b"fixture"
                self.write(entries)
                raw = self.path.read_bytes()
                self.assertEqual(raw.count(b"Yanamix/a_b"), 2)
                self.path.write_bytes(raw.replace(b"Yanamix/a_b", replacement))
                with self.assertRaisesRegex(ValueError, "Noncanonical archive path"):
                    nightly.inspect_portable(self.path, "x64", VERSIONS)

    def test_case_duplicate_and_directory_file_alias(self):
        for name in ("Yanamix/PORTABLE.JSON", "Yanamix/portable.json/", "Yanamix/app"):
            with self.subTest(name=name):
                entries = image()
                entries[name] = b"fixture"
                self.reject(entries, "Duplicate|collision")

    def test_exact_duplicate(self):
        self.write(image())
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            with zipfile.ZipFile(self.path, "a") as archive:
                archive.writestr(nightly.MARKER, b"duplicate")
        with self.assertRaisesRegex(ValueError, "Duplicate archive entries"):
            nightly.inspect_portable(self.path, "x64", VERSIONS)

    def test_symlink_and_special_files(self):
        for mode in (stat.S_IFLNK, stat.S_IFIFO, stat.S_IFSOCK):
            with self.subTest(mode=mode):
                entries = image()
                info = zipfile.ZipInfo("Yanamix/link")
                info.create_system = 3
                info.external_attr = (mode | 0o777) << 16
                entries[info] = b"target"
                self.reject(entries, "Symlink or special")

    def test_explicit_directory_entries_are_accepted(self):
        entries = {"Yanamix/": b"", "Yanamix/app/": b"", **image()}
        self.assertEqual(self.inspect(entries)["channel"], "nightly")

    def test_user_data_and_signing_material(self):
        for name in ("Yanamix/data/", "Yanamix/DATA/private.db", "Yanamix/app/data/config",
                     "Yanamix/private.PFX", "Yanamix/app/signing.jks", "Yanamix/key.pem", "Yanamix/key.key"):
            with self.subTest(name=name):
                entries = image()
                entries[name] = b"private fixture"
                self.reject(entries, "[Uu]ser data|Signing material")

    def test_marker_missing_wrong_channel_or_schema(self):
        for marker in (None, {}, {"schema_version": True, "channel": "nightly"},
                       {"schema_version": 1, "channel": "stable"},
                       {"schema_version": 1, "channel": "nightly", "extra": 1}):
            with self.subTest(marker=marker):
                entries = image()
                if marker is None:
                    entries.pop(nightly.MARKER)
                else:
                    entries[nightly.MARKER] = json.dumps(marker).encode()
                self.reject(entries, "portable.json")

    def test_extra_or_misplaced_marker(self):
        for move in (True, False):
            entries = image()
            entries["Yanamix/app/portable.json"] = entries[nightly.MARKER]
            if move:
                entries.pop(nightly.MARKER)
            self.reject(entries, "portable.json")

    def test_duplicate_json_marker_fields(self):
        entries = image()
        entries[nightly.MARKER] = b'{"schema_version":1,"channel":"stable","channel":"nightly"}'
        self.reject(entries, "Duplicate portable.json field")

    def test_missing_launcher_or_jvm_component(self):
        for name in (nightly.LAUNCHER, nightly.CONFIG, "Yanamix/runtime/bin/server/jvm.dll",
                     "Yanamix/runtime/bin/java.dll", "Yanamix/runtime/bin/jli.dll",
                     "Yanamix/runtime/lib/modules", "Yanamix/runtime/release"):
            with self.subTest(name=name):
                entries = image()
                entries.pop(name)
                self.reject(entries, "launcher|JVM")

    def test_all_loose_pes_including_arbitrary_dll_are_checked(self):
        for name in (nightly.LAUNCHER, "Yanamix/runtime/bin/server/jvm.dll",
                     "Yanamix/app/skiko-windows-x64.dll", "Yanamix/app/other.dll", "Yanamix/helper.exe"):
            with self.subTest(name=name):
                entries = image()
                entries[name] = pe("x86")
                self.reject(entries, "PE machine mismatch")

    def test_invalid_pe_header_is_not_architecture_proof(self):
        for value in (b"", b"MZ", b"MZ" + bytes(64)):
            entries = image()
            entries[nightly.LAUNCHER] = value
            self.reject(entries, "PE")

    def test_launcher_classpath_and_mainclass(self):
        for value in (b"app.mainclass=wrong\n", b"app.mainclass=me.paxton.yanamix.MainKt\n",
                      image()[nightly.CONFIG].replace(b"$APPDIR\\desktop.jar", b"C:\\external.jar"),
                      image()[nightly.CONFIG].replace(b"$APPDIR\\desktop.jar", b"$APPDIR\\missing.jar"),
                      image()[nightly.CONFIG].replace(b"$APPDIR\\desktop.jar", b"$APPDIR\\..\\outside.jar")):
            with self.subTest(config=value):
                entries = image()
                entries[nightly.CONFIG] = value
                self.reject(entries, "class|Class|JAR")

    def test_application_main_class_is_required(self):
        entries = image()
        entries["Yanamix/app/desktop.jar"] = jar({"other.class": b"fixture"})
        self.reject(entries, "application main class")

    def test_mediamp_version_and_classifier_are_checked(self):
        for replacement in ("mediamp-mpv-runtime-windows-x86-0.5.1.jar",
                            "mediamp-mpv-runtime-windows-x64-0.5.10.jar",
                            "mediamp-mpv-runtime-linux-x64-0.5.1.jar"):
            entries = image()
            original = "mediamp-mpv-runtime-windows-x64-0.5.1.jar"
            entries["Yanamix/app/" + replacement] = entries.pop("Yanamix/app/" + original)
            entries[nightly.CONFIG] = entries[nightly.CONFIG].replace(original.encode(), replacement.encode())
            self.reject(entries, "MediaMP runtime architecture/version")

    def test_compose_decorated_runtime_jar_names(self):
        entries = image()
        original = "mediamp-mpv-runtime-windows-x64-0.5.1.jar"
        decorated = "mediamp-mpv-runtime-windows-x64-0.5.1-a012bc.jar"
        entries["Yanamix/app/" + decorated] = entries.pop("Yanamix/app/" + original)
        entries[nightly.CONFIG] = entries[nightly.CONFIG].replace(original.encode(), decorated.encode())
        self.assertIn(decorated, self.inspect(entries)["runtime_jar"])

    def test_extra_mediamp_or_skiko_runtime_is_rejected(self):
        for name in ("mediamp-mpv-runtime-windows-x86-0.5.1.jar", "skiko-awt-runtime-linux-x64-0.150.1.jar"):
            entries = image()
            entries["Yanamix/app/" + name] = jar({})
            self.reject(entries, "Expected one")

    def test_mediamp_dll_completeness_and_machine(self):
        runtime = "mediamp-mpv-runtime-windows-x64-0.5.1.jar"
        for dll in ("mediampv.dll", "libmpv-2.dll", "avcodec-62.dll"):
            with self.subTest(dll=dll):
                entries = image()
                self.change_jar(entries, runtime, lambda items: items.pop(dll))
                self.reject(entries, "MediaMP.*(?:runtime|missing)")
                entries = image()
                self.change_jar(entries, runtime, lambda items: items.update({dll: pe("x86")}))
                self.reject(entries, "PE machine mismatch")

    def test_selected_jna_and_sqlite_resources_required_and_checked(self):
        for architecture in ("x64", "x86"):
            for name, selected in (
                ("jna-5.15.0.jar", f"com/sun/jna/win32-{'x86-64' if architecture == 'x64' else 'x86'}/jnidispatch.dll"),
                ("sqlite-jdbc-3.45.2.0.jar", f"org/sqlite/native/Windows/{'x86_64' if architecture == 'x64' else 'x86'}/sqlitejdbc.dll"),
            ):
                with self.subTest(architecture=architecture, jar=name):
                    entries = image(architecture)
                    self.change_jar(entries, name, lambda items: items.pop(selected))
                    self.reject(entries, "Missing selected", architecture)
                    entries = image(architecture)
                    other = "x86" if architecture == "x64" else "x64"
                    self.change_jar(entries, name, lambda items: items.update({selected: pe(other)}))
                    self.reject(entries, "PE machine mismatch", architecture)

    def test_jna_and_sqlite_jars_are_required(self):
        for name in ("jna-5.15.0.jar", "sqlite-jdbc-3.45.2.0.jar"):
            entries = image()
            entries.pop("Yanamix/app/" + name)
            entries[nightly.CONFIG] = entries[nightly.CONFIG].replace(f"app.classpath=$APPDIR\\{name}\n".encode(), b"")
            self.reject(entries, "Expected one.*JAR")

    def test_skiko_and_own_jni_completeness(self):
        entries = image()
        entries.pop("Yanamix/app/skiko-windows-x64.dll")
        self.reject(entries, "Missing Skiko DLL")
        entries = image()
        self.change_jar(entries, "danmaku-ui-desktop.jar", lambda items: items.clear())
        self.reject(entries, "Yanamix danmaku JNI")

    def test_own_jni_machine_and_path(self):
        name = "native/windows-x64/yanamix-danmaku-atlas.dll"
        for wrong in (True, False):
            entries = image()
            def mutate(items):
                items.pop(name)
                items[name if wrong else "native/windows-x86/yanamix-danmaku-atlas.dll"] = pe("x86") if wrong else pe("x64")
            self.change_jar(entries, "danmaku-ui-desktop.jar", mutate)
            self.reject(entries, "PE machine mismatch|JNI resource architecture/path")

    def test_native_jar_must_be_on_launcher_classpath(self):
        for name in ("danmaku-ui-desktop.jar", "mediamp-mpv-runtime-windows-x64-0.5.1.jar",
                     "skiko-awt-runtime-windows-x64-0.150.1.jar"):
            entries = image()
            entries[nightly.CONFIG] = entries[nightly.CONFIG].replace(f"app.classpath=$APPDIR\\{name}\n".encode(), b"")
            self.reject(entries, "launcher classpath")

    def test_unknown_jar_dll_is_checked(self):
        entries = image()
        entries["Yanamix/app/extra.jar"] = jar({"extra.dll": pe("x86")})
        self.reject(entries, "PE machine mismatch")

    def test_generic_exemption_does_not_cover_arbitrary_native_files(self):
        for name, resource in (("jna-5.15.0.jar", "com/sun/jna/extra.dll"),
                               ("sqlite-jdbc-3.45.2.0.jar", "org/sqlite/native/extra.dll")):
            entries = image()
            self.change_jar(entries, name, lambda items: items.update({resource: pe("x86")}))
            self.reject(entries, "PE machine mismatch")

    def test_jar_classes_remain_case_sensitive(self):
        entries = image()
        self.change_jar(entries, "desktop.jar", lambda items: items.update({
            "sample/AddChartKt.class": b"class", "sample/AddchartKt.class": b"other class"}))
        self.assertEqual(self.inspect(entries)["channel"], "nightly")

    def test_jar_safety_is_not_skipped_for_generic_jars(self):
        for name in ("jna-5.15.0.jar", "sqlite-jdbc-3.45.2.0.jar", "desktop.jar"):
            entries = image()
            self.change_jar(entries, name, lambda items: items.update({"../outside": b"fixture"}))
            self.reject(entries, "archive entry|archive path")

    def test_loose_and_nongeneric_foreign_native_files_are_rejected(self):
        for name in ("Yanamix/app/libmpv-2.dll", "Yanamix/app/libfoo.so", "Yanamix/app/libfoo.dylib"):
            entries = image()
            entries[name] = pe("x64")
            self.reject(entries, "legacy|Non-Windows")
        entries = image()
        self.change_jar(entries, "desktop.jar", lambda items: items.update({"libfoo.so": b"ELF"}))
        self.reject(entries, "Non-Windows native JAR")


if __name__ == "__main__":
    unittest.main()
