"""Review staged blobs or every new revision in a PR/push. Python 3.10+ and Git."""
import argparse
from collections import defaultdict
import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
import sys

# docs/adr/7f86fd53-1a99-4e1c-87e4-e50a25272ad9-evidence-retention-and-commit-budget.md
MIB = 1024 * 1024
FILE_BUDGET = 5 * MIB
BATCH_BUDGET = 20 * MIB
EXCEPTIONS = "tools/ci/repository-exceptions.json"
ARTIFACT_SUFFIXES = (
    ".log", ".jsonl", ".ndjson", ".jfr", ".dmp", ".hprof", ".heapdump", ".etl",
    ".db", ".db-shm", ".db-wal", ".sqlite", ".sqlite3", ".sqlite-wal", ".sqlite-shm",
    ".apk", ".aab", ".msi", ".class", ".jar", ".exe", ".zip", ".7z", ".tar", ".tar.gz",
    ".pyc", ".bak", ".bundle",
)


def git(*args, data=None):
    return subprocess.run(["git", "--no-optional-locks", *args], input=data,
                          stdout=subprocess.PIPE, check=True).stdout


def changed_blobs(*scope):
    # Treat renames/copies as additions. A NUL-delimited raw diff preserves filenames,
    # full blob IDs and mode changes without reading an unstaged working-tree version.
    targets = scope or ("--cached",)
    raw = git("diff", *targets, "--no-renames", "--raw", "--no-abbrev",
              "--diff-filter=AMT", "-z", "--")
    items = raw.split(b"\0")
    for meta, path in zip(items[::2], items[1::2]):
        _, mode, _, oid, _ = meta.split()
        if mode != b"160000":  # Gitlinks refer to commits in a different object database.
            yield path.decode("utf-8"), oid.decode("ascii")


def revisions(base, head):
    if base is None:
        yield from changed_blobs()
        return
    if not all(re.fullmatch(r"[0-9a-f]{40}", ref) for ref in (base, head)):
        raise ValueError("The review range needs two full commit IDs")
    git("rev-parse", "--verify", base + "^{commit}")
    git("rev-parse", "--verify", head + "^{commit}")
    # A later removal, replacement or squash in the diff must not conceal earlier blobs.
    empty = git("hash-object", "-t", "tree", "--stdin", data=b"").strip().decode()
    for line in git("rev-list", "--parents", head, "^" + base).decode().splitlines():
        commit, *parents = line.split()
        yield from changed_blobs(parents[0] if parents else empty, commit)


def sizes(entries):
    ids = sorted({oid for _, oid in entries})
    output = git("cat-file", "--batch-check=%(objectname) %(objecttype) %(objectsize)",
                 data=b"".join(oid.encode() + b"\n" for oid in ids))
    result = {}
    for line in output.decode().splitlines():
        oid, kind, size = line.split()
        if kind != "blob":
            raise ValueError(f"Expected blob {oid}, found {kind}")
        result[oid] = int(size)
    if set(ids) != result.keys():
        raise ValueError("Incomplete object sizes")
    return result


def classify(path):
    parts = PurePosixPath(path.lower()).parts
    private = bool({".private-archives", ".trellis", ".git", ".ssh"} & set(parts)) or (
        parts[-1] in {"local.properties", ".env", "credentials.json"} or
        parts[-1].endswith((".keystore", ".jks", ".pfx", ".p12")))
    generated = any(name in {".gradle", ".kotlin", ".cxx", "__pycache__", "node_modules"}
                    or (name == "build" and "src" not in parts[:i])
                    for i, name in enumerate(parts[:-1]))
    artifact = generated or parts[-1].endswith(ARTIFACT_SUFFIXES)
    evidence = artifact or "evidence" in parts or parts[:2] in {("docs", "work"), ("docs", "history")}
    return private, artifact, evidence


def exceptions(head):
    # Review against the index/verified HEAD, never a local unstaged exemption.
    raw = git("show", f"{head or ''}:{EXCEPTIONS}")
    rows = json.loads(raw)
    if not isinstance(rows, list):
        raise ValueError("Expected a JSON list of reviewed exceptions")
    result = {}
    for row in rows:
        path, oid, reason = row["path"], row["blob"], row["reason"]
        if not path or not re.fullmatch(r"[0-9a-f]{40}", oid) or not reason.strip():
            raise ValueError("Each exception needs a path, exact blob ID and reason")
        if (path, oid) in result:
            raise ValueError(f"Duplicate exception for {path}")
        result[path, oid] = reason
    return result


def check(entries, lengths, approved):
    errors, evidence, uses = [], {}, defaultdict(list)
    for path, oid in sorted(entries):
        size = lengths[oid]
        private, artifact, is_evidence = classify(path)
        if private:
            errors.append(f"Private or retired path: {path!r}")
            continue
        if is_evidence:
            evidence[path, oid] = size
            uses[oid].append(path)
        if (path, oid) in approved:
            print(f"Review exception {path!r} {oid}: {approved[path, oid]!r}")
        elif artifact or size > FILE_BUDGET:
            reason = "possible generated artifact" if artifact else "over 5 MiB"
            errors.append(f"{reason}: {path!r} ({size} bytes, {oid})")
    for oid, paths in uses.items():
        if len(paths) > 1:
            print(f"Review duplicate evidence {oid}: {paths!r}")
    total = sum(evidence.values())
    unreviewed = {key: size for key, size in evidence.items() if key not in approved}
    print(f"Checked {len(entries)} path/blob pairs, evidence {total} bytes, "
          f"without exceptions {sum(unreviewed.values())} bytes")
    if sum(unreviewed.values()) > BATCH_BUDGET:
        errors.append("Combined evidence exceeds 20 MiB. Review the following path/blob pairs:")
        errors.extend(f"{path!r} ({size} bytes, {oid})" for (path, oid), size in unreviewed.items())
    return errors


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--staged", action="store_true")
    mode.add_argument("--range", nargs=2, metavar=("BASE", "HEAD"))
    mode.add_argument("--event", action="store_true")
    args = parser.parse_args()
    base, head = args.range or (None, None)
    if args.event:
        event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text(encoding="utf-8"))
        head = os.environ["GITHUB_SHA"]
        if git("rev-parse", "HEAD").decode().strip() != head:
            raise ValueError("Checkout does not match GITHUB_SHA")
        if os.environ["GITHUB_EVENT_NAME"] == "pull_request":
            base = event["pull_request"]["base"]["sha"]
        elif os.environ["GITHUB_EVENT_NAME"] == "push":
            base = event["before"]
        else:
            raise ValueError("Expected pull_request or push")
    entries = set(revisions(base, head))
    errors = check(entries, sizes(entries), exceptions(head))
    for error in errors:
        print(error, file=sys.stderr)
    if errors:
        print("Remove generated files or document the exact reviewed exception. See tools/README.md.",
              file=sys.stderr)
    return int(bool(errors))


if __name__ == "__main__":
    sys.exit(main())
