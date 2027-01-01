"""Exercise the source companion without network access or native execution."""

from hashlib import sha256
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import windows_sources as sources


class WindowsSourcesTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.target = self.root / "sources.zip"
        self.data = b"local fixture"
        self.source = self.root / "example.tar.gz"
        self.source.write_bytes(self.data)
        items = {self.source.name: {"url": "https://codeload.github.com/test/example/tar.gz/main",
                                    "size": len(self.data), "sha256": sha256(self.data).hexdigest()}}
        mock = patch.object(sources, "entries", return_value=items)
        mock.start()
        self.addCleanup(mock.stop)

    def test_pack_and_verify_without_network_or_extraction(self):
        sources.assemble(self.target, self.root)
        sources.verify(self.target)
        with zipfile.ZipFile(self.target) as archive:
            self.assertEqual(archive.read("example.tar.gz"), self.data)
            self.assertIn("sources.json", archive.namelist())
            self.assertIn("SOURCES-AND-REPLACEMENT.txt", archive.namelist())
        with self.assertRaises(FileExistsError):
            sources.assemble(self.target, self.root)

    def test_wrong_cache_bytes_never_produce_a_candidate(self):
        self.source.write_bytes(b"x" * len(self.data))
        with self.assertRaisesRegex(ValueError, "digest"):
            sources.assemble(self.target, self.root)
        self.assertFalse(self.target.exists())

    def test_extra_or_changed_sources_fail_recheck(self):
        sources.assemble(self.target, self.root)
        with zipfile.ZipFile(self.target, "a") as archive:
            archive.writestr("extra", b"unexpected")
        with self.assertRaisesRegex(ValueError, "members"):
            sources.verify(self.target)

    def test_reject_non_source_urls_and_unsafe_names(self):
        for name, url in (("../source.tar.gz", "https://codeload.github.com/a"),
                          ("source.tar.gz", "https://example.org/other"),
                          ("source.tar.gz", "http://repo.msys2.org/mingw/sources/test")):
            with self.subTest(name=name, url=url), self.assertRaises(ValueError):
                sources.check_location(name, url)


if __name__ == "__main__":
    unittest.main()
