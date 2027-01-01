"""Offline distribution gate tests. No credentials, network or package execution."""
import contextlib
import io
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import package_artifacts as packages
from test_windows_nightly import image, VERSIONS
import windows_distribution as distribution


class WindowsDistributionTests(unittest.TestCase):
    def setUp(self):
        area = tempfile.TemporaryDirectory()
        self.addCleanup(area.cleanup)
        self.root = Path(area.name)
        self.directory = self.root / "package"
        self.directory.mkdir()
        self.zip = self.directory / "fixture.zip"
        self.result = self.root / "output"
        self.files = image()
        modules = sorted(packages.REQUIRED_WINDOWS_RUNTIME_MODULES)
        self.files["Yanamix/runtime/release"] = f'JAVA_VERSION="21"\nMODULES="{" ".join(modules)}"\n'.encode()
        for module in modules:
            self.files[f"Yanamix/runtime/legal/{module}/LICENSE"] = b"fixture"

    def write(self, *, materials=True):
        with zipfile.ZipFile(self.zip, "w") as archive:
            for path, data in self.files.items():
                archive.writestr(path, data)
            if materials:
                distribution.add_materials(archive)
        packages.write_sidecars(self.directory, self.zip, {
            "target": "windows-portable", "variant": "nightly", "channel": "nightly",
            "official": False, "signature": distribution.UNSIGNED})

    def test_licenses_and_runtime_materials_are_mandatory(self):
        included = {name for name, _ in distribution.materials()}
        for name in ("graphics/ICU-LICENSE.txt", "player/DLLs.tsv", "player/MSYS2.tsv", "SOURCES-AND-REPLACEMENT.txt",
                     "sources.json", "graphics/Skia-LICENSE.txt"):
            self.assertIn("Yanamix/licenses/" + name, included)
        self.write(materials=False)
        with self.assertRaisesRegex(ValueError, "distributor material"):
            distribution.review(self.zip, VERSIONS)
        del self.files["Yanamix/runtime/legal/java.base/LICENSE"]
        self.write()
        with self.assertRaisesRegex(ValueError, "Java legal"):
            distribution.review(self.zip, VERSIONS)

    def gate(self, *, approval="", enabled="true", upload=True, differences=None):
        report = self.root / "review.json"
        args = ["windows_distribution.py", "--directory", str(self.directory), "--output", str(report)]
        if upload:
            args.append("--upload")
        env = {distribution.APPROVAL: approval, "NIGHTLY_RELEASE_ENABLED": enabled,
               "WINDOWS_DISTRIBUTION_APPROVED": "true", "GITHUB_STEP_SUMMARY": str(self.root / "summary"),
               "GITHUB_OUTPUT": str(self.result)}
        with patch.dict(os.environ, env), patch.object(sys, "argv", args), contextlib.redirect_stdout(io.StringIO()), \
                patch.object(distribution, "unmapped_components", return_value=differences or []):
            distribution.main()
        return json.loads(report.read_text(encoding="utf-8"))

    def test_dry_run_produces_only_an_inventory_and_no_approval(self):
        self.write()
        report = self.gate(upload=False)
        self.assertEqual(report["review_status"], "inventory_only_not_legal_approval")
        self.assertFalse(self.result.exists())
        self.assertIn(report["inventory_sha256"], (self.root / "summary").read_text(encoding="utf-8"))

    def test_general_windows_approval_cannot_authorize_nightly(self):
        self.write()
        with self.assertRaisesRegex(ValueError, "disabled or inventory changed"):
            self.gate()
        self.assertFalse(self.result.exists())

    def test_disabled_release_cannot_upload_reviewed_bytes(self):
        self.write()
        fingerprint = distribution.review(self.zip, VERSIONS)["inventory_sha256"]
        with self.assertRaisesRegex(ValueError, "disabled or inventory changed"):
            self.gate(approval=fingerprint, enabled="false")
        self.assertFalse(self.result.exists())

    def test_inventory_change_blocks_upload(self):
        self.write()
        fingerprint = distribution.review(self.zip, VERSIONS)["inventory_sha256"]
        self.files["Yanamix/app/icudtl.dat"] = b"other ICU"
        self.write()
        with self.assertRaisesRegex(ValueError, "inventory changed"):
            self.gate(approval=fingerprint)
        self.assertFalse(self.result.exists())

    def test_unmapped_maven_dependencies_block_upload(self):
        self.write()
        report = distribution.review(self.zip, VERSIONS)
        self.assertTrue(report["unmapped_components"])
        with self.assertRaisesRegex(ValueError, "Maven component inventory"):
            self.gate(approval=report["inventory_sha256"], differences=report["unmapped_components"])
        self.assertFalse(self.result.exists())

    def test_only_matching_approval_emits_the_upload_output(self):
        self.write()
        fingerprint = distribution.review(self.zip, VERSIONS)["inventory_sha256"]
        self.gate(approval=fingerprint.upper())
        self.assertEqual(self.result.read_text(encoding="utf-8"), "approved=true\n")


if __name__ == "__main__":
    unittest.main()
