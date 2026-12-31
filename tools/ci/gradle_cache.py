"""Identify the checked-in Gradle inputs, independently of the application revision."""

import hashlib
import os
from pathlib import Path
import subprocess


def build_input(path):
    return (path.startswith((b"gradle/", b"build-logic/", b"buildSrc/", b".github/actions/setup-build/"))
            or path in (b"gradlew", b"gradlew.bat", b".github/workflows/_verify.yml", b"tools/ci/gradle_cache.py")
            or path.rsplit(b"/", 1)[-1] == b"gradle.properties"
            or path.endswith((b".gradle", b".gradle.kts", b".versions.toml", b".lockfile")))


def execution_key(tree):
    # Hash the unambiguous Git records (mode, object ID and path). This captures
    # renames without depending on working-tree line endings or generated files.
    digest = hashlib.sha256()
    found = False
    for entry in tree.split(b"\0"):
        if entry and build_input(entry.split(b"\t", 1)[1]):
            digest.update(entry + b"\0")
            found = True
    if not found:
        raise ValueError("No Gradle inputs found in the checked-out tree")
    return "inputs-" + digest.hexdigest()


if __name__ == "__main__":
    key = execution_key(subprocess.check_output(["git", "ls-tree", "-r", "-z", "--full-tree", "HEAD"]))
    # Both the main and post actions must see the same value. The action still
    # scopes the key to the runner, job, workflow and matrix target.
    with Path(os.environ["GITHUB_ENV"]).open("a", encoding="utf-8") as env:
        env.write(f"GRADLE_BUILD_ACTION_CACHE_KEY_JOB_EXECUTION={key}\n")
    print(f"Gradle input key: {key}")
