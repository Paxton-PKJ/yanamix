"""Regression tests for the Gradle User Home cache identity (no network or Gradle)."""

import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

import gradle_cache

TOOL = Path(__file__).with_name("gradle_cache.py").resolve()


class GradleCacheTests(unittest.TestCase):
    def test_build_conventions_wrapper_and_version_inputs_change_key(self):
        def entry(path, revision=b"a"):
            return b"100644 blob " + revision * 40 + b"\t" + path + b"\0"

        base = entry(b"settings.gradle.kts")
        original = gradle_cache.execution_key(base)
        for path in (b"app/build.gradle", b"build-logic/convention/src/Plugin.kt", b"buildSrc/src/Plugin.kt",
                     b"gradlew.bat", b"gradle/wrapper/gradle-wrapper.jar", b"module/gradle.properties",
                     b"gradle/libs.versions.toml", b"module/gradle.lockfile", b"tools/ci/build-model.init.gradle",
                     b".github/actions/setup-build/action.yml", b".github/workflows/_verify.yml"):
            with self.subTest(path=path):
                changed = gradle_cache.execution_key(base + entry(path))
                self.assertNotEqual(original, changed)
                self.assertNotEqual(changed, gradle_cache.execution_key(base + entry(path, b"b")))
        with self.assertRaisesRegex(ValueError, "No Gradle inputs"):
            gradle_cache.execution_key(entry(b"app/src/main/Test.kt"))

    def test_checkout_key_tracks_build_inputs_and_not_business_commits(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            repo = root / "repo"
            repo.mkdir()
            env_file = root / "env"
            env = dict(os.environ, GITHUB_ENV=str(env_file))

            def git(*args):
                return subprocess.check_output(["git", "-C", str(repo), *args], text=True).strip()

            def commit_key():
                git("add", "--all")
                git("-c", "user.name=Test", "-c", "user.email=test@example.org", "-c", "commit.gpgsign=false",
                    "commit", "-q", "-m", "fixture")
                env_file.write_text("", encoding="utf-8")
                subprocess.run([sys.executable, str(TOOL)], cwd=repo, env=env,
                               stdout=subprocess.PIPE, check=True)
                lines = env_file.read_text(encoding="utf-8").splitlines()
                self.assertEqual(len(lines), 1)
                self.assertRegex(lines[0], r"^GRADLE_BUILD_ACTION_CACHE_KEY_JOB_EXECUTION=inputs-[0-9a-f]{64}$")
                return lines[0]

            git("init", "-q")
            build = repo / "build.gradle.kts"
            build.write_text("plugins {}", encoding="utf-8")
            original = commit_key()
            (repo / "Code.kt").write_text("class Code", encoding="utf-8")
            (repo / "README.md").write_text("Instructions", encoding="utf-8")
            self.assertEqual(commit_key(), original)
            build.write_text("plugins { }", encoding="utf-8")
            updated = commit_key()
            self.assertNotEqual(original, updated)
            (repo / "module").mkdir()
            build.rename(repo / "module/build.gradle.kts")
            self.assertNotEqual(updated, commit_key())


if __name__ == "__main__":
    unittest.main()
