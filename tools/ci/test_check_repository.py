"""Real Git fixtures, no user hooks, network access or project history required."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

import check_repository as review

SCRIPT = Path(review.__file__).resolve()


class ReviewTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
        self.env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1",
                        PYTHONUTF8="1")
        self.git("init", "-q")
        self.git("config", "user.name", "Test")
        self.git("config", "user.email", "test@example.invalid")
        self.git("config", "core.autocrlf", "false")
        self.add(review.EXCEPTIONS, b"[]")
        self.base = self.commit()

    def git(self, *args):
        return subprocess.check_output(["git", *args], cwd=self.root, env=self.env).decode().strip()

    def add(self, name, data):
        p = self.root / name
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_bytes(data)
        self.git("add", "-f", "--", name)
        return p

    def commit(self):
        self.git("commit", "-qm", "fixture")
        return self.git("rev-parse", "HEAD")

    def run_check(self, *args, code=0):
        result = subprocess.run([sys.executable, str(SCRIPT), *args], cwd=self.root,
                                env=self.env, capture_output=True, encoding="utf-8")
        output = result.stdout + result.stderr
        self.assertEqual(result.returncode, code, output)
        return output

    def test_index_bytes_boundary_and_unstaged_changes(self):
        p = self.add("素材 x.bin", b"x" * review.FILE_BUDGET)
        p.write_bytes(b"y" * (review.FILE_BUDGET + 1))
        self.run_check("--staged")
        self.git("add", ".")
        p.write_bytes(b"small")
        self.assertIn("over 5 MiB", self.run_check("--staged", code=1))

    def test_reviewed_exact_blob_only_and_private_files_cannot_be_exempted(self):
        path = "fixtures/sample.db"
        self.add(path, b"data")
        oid = self.git("rev-parse", ":" + path)
        self.assertIn(oid, self.run_check("--staged", code=1))
        manifest = self.add(review.EXCEPTIONS, json.dumps([
            dict(path=path, blob=oid, reason="Synthetic test fixture")
        ]).encode())
        manifest.write_text("[]", encoding="utf8")
        self.run_check("--staged")
        self.add(path, b"changed")
        self.run_check("--staged", code=1)
        private = "docs/.private-archives/a.md"
        self.add(private, b"data")
        self.add(review.EXCEPTIONS, json.dumps([
            dict(path=private, blob=oid, reason="Not permitted")
        ]).encode())
        self.assertIn("Private or retired", self.run_check("--staged", code=1))

    def test_hidden_intermediate_artifact_for_pr_and_push(self):
        self.add("run.jsonl", b"{}")
        self.commit()
        self.git("rm", "run.jsonl")
        self.add("readme.md", b"ok")
        head = self.commit()
        self.assertIn("run.jsonl", self.run_check("--range", self.base, head, code=1))
        self.run_check("--staged")
        event = self.root / "event.json"
        for name, payload in [("push", {"before": self.base}),
                              ("pull_request", {"pull_request": {"base": {"sha": self.base}}})]:
            event.write_text(json.dumps(payload), encoding="utf8")
            self.env.update(GITHUB_EVENT_NAME=name, GITHUB_SHA=head, GITHUB_EVENT_PATH=str(event))
            self.assertIn("run.jsonl", self.run_check("--event", code=1))

    def test_budget_across_commits_including_rename_and_duplicate(self):
        for i in range(4):
            self.add(f"docs/work/sample/evidence/{i}.bin", b"x" * review.FILE_BUDGET)
        self.assertIn("duplicate evidence", self.run_check("--staged"))
        self.commit()
        self.git("mv", "docs/work/sample/evidence/0.bin", "docs/work/sample/evidence/moved.bin")
        self.run_check("--staged")
        head = self.commit()
        self.assertIn("exceeds 20 MiB", self.run_check("--range", self.base, head, code=1))

    def test_private_and_generated_paths(self):
        for path in ["build/output.txt", "app/build/test.xml", "a.JFR", "x.sqlite", "run.log",
                     "snapshot.zip", "cache.db-wal", ".gradle/state", "a.apk", "b.msi"]:
            self.assertTrue(review.classify(path)[1], path)
        for path in ["app/signing.jks", "local.properties", ".env", ".private-archives/note.md"]:
            self.assertTrue(review.classify(path)[0], path)
        for path in ["src/main/kotlin/build/Convention.kt", "app/build.gradle.kts", "test.xml"]:
            self.assertEqual(review.classify(path), (False, False, False))

    def test_missing_base_fails_instead_of_empty_success(self):
        self.assertIn("rev-parse", self.run_check("--range", "1" * 40, self.base, code=1))


if __name__ == "__main__":
    unittest.main()
