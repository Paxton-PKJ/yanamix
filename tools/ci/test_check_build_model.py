import unittest
import copy
import tempfile
from pathlib import Path

import check_build_model


class CheckBuildModelTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)

    def manifest(self, name, package, variant="nightly", **attributes):
        directory = self.root / "app" / name / "build/intermediates/merged_manifests" / variant / f"process{variant.title()}MainManifest"
        directory.mkdir(parents=True, exist_ok=True)
        manifest = check_build_model.ET.Element("manifest", {
            "package": package,
            check_build_model.ANDROID + "versionName": "1.0.0-nightly.aaaaaaaaaaaa",
            check_build_model.ANDROID + "versionCode": "42",
        })
        app = check_build_model.ET.SubElement(manifest, "application", {
            check_build_model.ANDROID + "name": "me.paxton.yanamix.YanamixApplication",
            check_build_model.ANDROID + "label": "@string/nightly_app_name",
            **{check_build_model.ANDROID + key: value for key, value in attributes.items()},
        })
        check_build_model.ET.SubElement(app, "activity", {
            check_build_model.ANDROID + "name": "me.paxton.yanamix.MainActivity",
        })
        path = directory / "AndroidManifest.xml"
        check_build_model.ET.ElementTree(manifest).write(path, encoding="utf-8")
        return path

    def model(self):
        model = {":app:desktop": {"packageVersion": "1.0.0", "dependencies": {}}}
        for name, package in check_build_model.APPLICATIONS:
            model[f":app:{name}"] = {
                "dependencies": {"implementation": [":shared:app-shell"]},
                "android": {
                    "namespace": "me.paxton.yanamix", "applicationId": package,
                    "versionName": "1.0.0", "versionCode": 2,
                    "buildTypes": {
                        "debug": {"debuggable": True, "minifyEnabled": False, "signingConfig": "debug"},
                        "release": {"debuggable": False, "minifyEnabled": False, "signingConfig": None},
                        "nightly": {"debuggable": False, "minifyEnabled": False, "signingConfig": None},
                    },
                    "variants": {"nightly": {
                        "applicationId": package + ".nightly",
                        "outputs": [{"versionName": "1.0.0-nightly.aaaaaaaaaaaa", "versionCode": 42}],
                    }},
                },
            }
            for variant in ("debug", "release"):
                model[f":app:{name}"]["android"]["variants"][variant] = {
                    "applicationId": package,
                    "outputs": [{"versionName": "1.0.0", "versionCode": 2}],
                }
            self.manifest(name, package + ".nightly")
        return model

    def check_nightly(self, model):
        check_build_model.check_model(model, {
            "yanamix-app": "1.0.0", "yanamix-android-versionCode": "2",
        }, root=self.root, nightly_version_code="42", nightly_source_sha="a" * 40)

    def test_nightly_requires_the_full_source_commit_matching_the_output(self):
        for sha in (None, "a" * 12, "a" * 39, "z" * 40, "b" * 40):
            with self.subTest(sha=sha), self.assertRaises(ValueError):
                check_build_model.check_model(self.model(), {
                    "yanamix-app": "1.0.0", "yanamix-android-versionCode": "2",
                }, root=self.root, nightly_version_code="42", nightly_source_sha=sha)

    def test_nightly_version_code_rejects_noncanonical_or_out_of_range_values(self):
        for value in ("", "0", "01", "-1", "+1", " 1", "1 ", "1.0", "１", "2100000001"):
            with self.subTest(value=value), self.assertRaises(ValueError):
                check_build_model.parse_nightly_version_code(value)
        self.assertEqual(1, check_build_model.parse_nightly_version_code("1"))
        self.assertEqual(2100000000, check_build_model.parse_nightly_version_code("2100000000"))

    def test_nightly_model_and_merged_manifest_fixtures_are_accepted(self):
        self.check_nightly(self.model())

    def test_nightly_model_rejects_official_identity_debugging_r8_and_signing(self):
        model = self.model()
        for section, key, value in (
            ("nightly", "debuggable", True),
            ("nightly", "minifyEnabled", True),
            ("nightly", "signingConfig", "debug"),
            ("release", "minifyEnabled", True),
        ):
            changed = copy.deepcopy(model)
            changed[":app:android-tv"]["android"]["buildTypes"][section][key] = value
            with self.subTest(section=section, key=key), self.assertRaises(ValueError):
                self.check_nightly(changed)
        model[":app:android-mobile"]["android"]["variants"]["nightly"]["applicationId"] = "me.paxton.yanamix"
        with self.assertRaises(ValueError):
            self.check_nightly(model)

    def test_nightly_model_rejects_wrong_version_and_missing_target(self):
        model = self.model()
        model[":app:android-tv"]["android"]["variants"]["nightly"]["outputs"][0]["versionCode"] = 2
        with self.assertRaises(ValueError):
            self.check_nightly(model)
        del model[":app:android-tv"]["android"]["variants"]["nightly"]
        with self.assertRaises(ValueError):
            self.check_nightly(model)

    def test_nightly_rejects_test_dependencies_in_nightly_configuration(self):
        model = self.model()
        model[":app:android-tv"]["dependencies"]["nightlyImplementation"] = [":shared:data-testing"]
        with self.assertRaisesRegex(ValueError, "depends on test code"):
            self.check_nightly(model)

    def test_nightly_does_not_change_ordinary_variant_versions(self):
        model = self.model()
        model[":app:android-mobile"]["android"]["variants"]["debug"]["outputs"][0]["versionName"] = "1.0.0-nightly.aaaaaaaaaaaa"
        with self.assertRaisesRegex(ValueError, "debug versionName"):
            self.check_nightly(model)

    def test_regular_model_preserves_existing_debug_manifest_validation(self):
        model = self.model()
        for name, package in check_build_model.APPLICATIONS:
            app = model[f":app:{name}"]["android"]
            del app["buildTypes"]["nightly"]
            del app["variants"]["nightly"]
            path = self.manifest(name, package, variant="debug")
            tree = check_build_model.ET.parse(path)
            tree.getroot().set(check_build_model.ANDROID + "versionName", "1.0.0")
            tree.getroot().set(check_build_model.ANDROID + "versionCode", "2")
            tree.write(path, encoding="utf-8")
        check_build_model.check_model(model, {"yanamix-app": "1.0.0", "yanamix-android-versionCode": "2"}, root=self.root)

    def test_nightly_variant_without_explicit_sequence_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "without explicit"):
            check_build_model.check_model(self.model(), {"yanamix-app": "1.0.0", "yanamix-android-versionCode": "2"}, root=self.root)

    def test_nightly_manifest_rejects_debuggable_or_unisolated_provider(self):
        model = self.model()
        self.manifest("android-mobile", "me.paxton.yanamix.nightly", debuggable="true")
        with self.assertRaisesRegex(ValueError, "debuggable"):
            self.check_nightly(model)
        path = self.manifest("android-mobile", "me.paxton.yanamix.nightly")
        tree = check_build_model.ET.parse(path)
        check_build_model.ET.SubElement(tree.getroot().find("application"), "provider", {
            check_build_model.ANDROID + "authorities": "me.paxton.yanamix.fileprovider",
        })
        tree.write(path, encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "authorit"):
            self.check_nightly(model)

    def test_missing_or_duplicate_nightly_manifest_is_rejected(self):
        with self.assertRaisesRegex(ValueError, "one merged manifest"):
            check_build_model.check_manifest("android-tv", "me.paxton.yanamix.tv.nightly", "1.0.0-nightly.aaaaaaaaaaaa", "42", root=self.root, variant="nightly")
        original = self.manifest("android-tv", "me.paxton.yanamix.tv.nightly")
        duplicate = self.root / "app/android-tv/build/intermediates/merged_manifest/nightly/processNightlyMainManifest/AndroidManifest.xml"
        duplicate.parent.mkdir(parents=True)
        duplicate.write_bytes(original.read_bytes())
        with self.assertRaisesRegex(ValueError, "one merged manifest"):
            check_build_model.check_manifest("android-tv", "me.paxton.yanamix.tv.nightly", "1.0.0-nightly.aaaaaaaaaaaa", "42", root=self.root, variant="nightly")

    def test_feature_module_depending_on_shared_data_is_rejected(self):
        model = {
            ":shared:feature:settings": {
                "dependencies": {
                    "commonMainImplementation": [":shared:data", ":shared:domain"],
                }
            }
        }
        with self.assertRaisesRegex(ValueError, r":shared:feature:settings.*:shared:data"):
            check_build_model.check_dependencies(model)

    def test_feature_module_depending_on_shared_data_api_is_allowed(self):
        model = {
            ":shared:feature:settings": {
                "dependencies": {
                    "commonMainImplementation": [":shared:data-api", ":shared:domain"],
                    "commonTestImplementation": [":shared:data-testing"],
                }
            }
        }
        check_build_model.check_dependencies(model)


if __name__ == "__main__":
    unittest.main()
