"""Read-only GitHub baseline lookup, source identities and PR verification scope.

Only successful verify.yml push runs on the default dev branch can supply a
baseline. Commit and tree IDs must both match exactly. ZIP members are read by
fixed names into memory; archives are never extracted or executed.
"""

import argparse
from dataclasses import dataclass
import hashlib
import html
import io
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from urllib.error import HTTPError
from urllib.parse import quote, urlencode, urlparse
from urllib.request import HTTPRedirectHandler, Request, build_opener, urlopen
import zipfile


TARGETS = ("desktop", "android")
SHA = re.compile(r"[0-9a-f]{40}")
# These are prose-only owner documents. In particular, docs/work, history,
# diagrams, fixtures and arbitrary docs files are not a docs-only exemption.
DOC_FILES = {"docs/index.md", "docs/development/agents.md", "docs/development/commits.md",
             "docs/development/quality.md", "docs/development/build.md"}
DOC_DIRS = ("docs/architecture/", "docs/protocols/", "docs/adr/")


def full_sha(value):
    if not isinstance(value, str) or SHA.fullmatch(value) is None:
        raise ValueError("Expected a full lowercase 40-character Git object ID")
    return value


def git(*args):
    return subprocess.check_output(["git", *args], text=True).strip()


def identity(target):
    sha = full_sha(git("rev-parse", "HEAD"))
    if sha != full_sha(os.environ["GITHUB_SHA"]):
        raise ValueError("Checkout HEAD does not match GITHUB_SHA")
    return {"schema_version": 1, "target": target, "sha": sha,
            "tree": full_sha(git("rev-parse", "HEAD^{tree}")),
            "repository": os.environ["GITHUB_REPOSITORY"], "ref": os.environ["GITHUB_REF"],
            "event": os.environ["GITHUB_EVENT_NAME"], "workflow": os.environ["GITHUB_WORKFLOW_REF"],
            "run_id": os.environ["GITHUB_RUN_ID"], "run_attempt": os.environ["GITHUB_RUN_ATTEMPT"]}


def docs_only(paths):
    return bool(paths) and all(path in DOC_FILES or
                               (path.endswith(".md") and path.startswith(DOC_DIRS)) for path in paths)


# Observation only. Never use this prediction to prune the regression matrix.
KMP_SOURCE = r"(?:shared/[^/]+(?:/[^/]+)?|datasource/[^/]+)/src/"
PLATFORM_SOURCES = {
    "desktop": re.compile(rf"(?:app/desktop/src/(?:main|test)|{KMP_SOURCE}desktop(?:Main|Test))/kotlin/.+\.kt"),
    "android": re.compile(rf"(?:app/android-(?:mobile|tv)/src/main|{KMP_SOURCE}android(?:Main|HostTest))/kotlin/.+\.kt"),
}


@dataclass(frozen=True)
class Scope:
    mode: str
    reason: str
    paths: tuple[str, ...] = ()

    @property
    def package_required(self):
        # Preserve the former build.yml PR path filter, including deleted files.
        return self.mode == "full" and any(
            path in (".github/workflows/build.yml", ".github/workflows/_package.yml")
            or re.fullmatch(r"tools/ci/package_[^/]*", path)
            for path in self.paths
        )

    @property
    def prediction(self):
        if docs_only(self.paths):
            return "none"
        for target, pattern in PLATFORM_SOURCES.items():
            if self.paths and all(pattern.fullmatch(path) for path in self.paths):
                return target
        return "both"


def classify(allow, event):
    if not allow or os.environ.get("GITHUB_EVENT_NAME") != "pull_request":
        return Scope("full", "Full verification requested")
    pr = event["pull_request"]
    draft = pr.get("draft")
    action = event["action"]
    if type(draft) is not bool or (action == "ready_for_review" and draft) or (
            action == "converted_to_draft" and not draft):
        raise ValueError("Missing or inconsistent pull request draft status")
    base = full_sha(pr["base"]["sha"])
    head = full_sha(os.environ["GITHUB_SHA"])
    if git("rev-parse", "HEAD") != head:
        raise ValueError("Checkout HEAD does not match GITHUB_SHA")
    # --no-renames includes both the deletion and addition when code is moved
    # into a prose directory; a rename must not hide a changed build input.
    raw = subprocess.check_output(["git", "diff", "--no-renames", "--name-only", "-z", base, head])
    paths = tuple(part.decode("utf-8") for part in raw.split(b"\0") if part)
    if draft:
        return Scope("draft", "Draft PR, preview only", paths)
    if docs_only(paths):
        return Scope("docs", "Only allowlisted prose files changed", paths)
    # A label is a one-shot request. Existing labels on a synchronize event
    # must never authorize the next commit or start another full regression.
    if action == "labeled" and event["label"]["name"].casefold() == "ci:full":
        return Scope("full", "ci:full requested for this PR revision", paths)
    return Scope("preview", "Preflight only. Add ci:full to a ready PR for full verification", paths)


def publish_scope(scope):
    # Keep untrusted filenames out of workflow outputs, commands and Markdown.
    for path in scope.paths:
        print("Changed path:", quote(path))
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as stream:
        stream.write(f"mode={scope.mode}\nreason={scope.reason}\n")
        stream.write(f"package_required={str(scope.package_required).lower()}\n")
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as stream:
            stream.write(f"Verification: **{scope.mode}** — {scope.reason}.\n\n")
            if scope.mode in ("draft", "preview"):
                stream.write("Mark the PR ready before adding `ci:full`. If already present, remove and add it "
                             "again. Wait for `verify` on the latest revision before merging.\n\n")
            if scope.paths:
                stream.write(f"Prediction only: {scope.prediction} ({len(scope.paths)} paths). "
                             "This does not change the regression matrix. See the scope log for paths.\n")


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, message, headers, newurl):
        return None


class GitHub:
    def __init__(self, repository, token, api="https://api.github.com"):
        if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", repository):
            raise ValueError("Invalid repository")
        parsed = urlparse(api)
        if parsed.scheme != "https" or parsed.username or parsed.password or parsed.query or parsed.fragment:
            raise ValueError("Invalid GitHub API URL")
        self.root = api.rstrip("/") + "/repos/" + repository
        self.token = token
        self.repository = repository

    def request(self, endpoint):
        return Request(self.root + endpoint, headers={"Authorization": "Bearer " + self.token,
                       "Accept": "application/vnd.github+json", "X-GitHub-Api-Version": "2022-11-28"})

    def json(self, endpoint):
        with urlopen(self.request(endpoint)) as response:
            return json.load(response)

    def pages(self, endpoint, key):
        page = 1
        while True:
            separator = "&" if "?" in endpoint else "?"
            values = self.json(f"{endpoint}{separator}per_page=100&page={page}")[key]
            yield from values
            # 100 is GitHub's documented maximum API page size, not a result cap.
            if len(values) < 100:
                return
            page += 1

    def archive(self, artifact_id):
        request = self.request(f"/actions/artifacts/{int(artifact_id)}/zip")
        try:
            with build_opener(NoRedirect).open(request) as response:
                return response.read()
        except HTTPError as exc:
            if exc.code != 302:
                raise
            location = exc.headers["Location"]
            parsed = urlparse(location)
            if parsed.scheme != "https" or not parsed.netloc or parsed.username or parsed.password:
                raise ValueError("Invalid artifact redirect") from exc
            # Never forward the GitHub bearer token to the signed blob URL.
            with urlopen(Request(location)) as response:
                return response.read()


def requested_sha(client, event_name, event):
    if client.json("")["default_branch"] != "dev":
        raise ValueError("Trusted baseline requires dev to be the repository default branch")
    if event_name == "pull_request":
        base = event["pull_request"]["base"]
        if base["ref"] != "dev" or base["repo"]["full_name"] != client.repository:
            return None, "PR base is not this repository's default dev branch"
        return full_sha(base["sha"]), None
    if event_name == "push" and event.get("ref") == "refs/heads/dev":
        before = full_sha(event["before"])
        if before == "0" * 40:
            return None, "Initial dev push has no preceding commit"
        return before, None
    return full_sha(client.json("/branches/dev")["commit"]["sha"]), None


def check_bundle(summary, manifest, expected):
    for name, value in expected.items():
        if manifest.get(name) != value:
            raise ValueError(f"Artifact identity mismatch: {name}")
    if summary.get("schema_version") != 1 or summary.get("kind") != "test-collection":
        raise ValueError("Unsupported test summary schema")
    if summary.get("target") != expected["target"]:
        raise ValueError("Summary target mismatch")
    ci = summary["environment"]["ci"]
    for key, name in (("GITHUB_SHA", "sha"), ("GITHUB_RUN_ID", "run_id"), ("GITHUB_RUN_ATTEMPT", "run_attempt")):
        if ci.get(key) != expected[name]:
            raise ValueError(f"Summary source mismatch: {key}")


def read_archive(raw, expected):
    with zipfile.ZipFile(io.BytesIO(raw)) as archive:
        names = archive.namelist()
        for name in ("summary.json", "identity.json"):
            if names.count(name) != 1:
                raise ValueError(f"Expected exactly one {name} in trusted artifact")
        summary = json.loads(archive.read("summary.json"))
        manifest = json.loads(archive.read("identity.json"))
    check_bundle(summary, manifest, expected)
    return summary, manifest


def fetch(client, event_name, event):
    sha, reason = requested_sha(client, event_name, event)
    status = {"schema_version": 1, "status": "missing", "sha": sha, "tree": None, "reason": reason}
    if sha is None:
        return status, {}
    commit = client.json("/git/commits/" + sha)
    if full_sha(commit["sha"]) != sha:
        raise ValueError("GitHub commit response does not match requested SHA")
    tree = full_sha(commit["tree"]["sha"])
    status["tree"] = tree
    query = urlencode({"branch": "dev", "event": "push", "status": "success", "head_sha": sha})
    # The workflow itself may be new. The repository-wide listing also returns
    # an empty set before verify.yml has ever run on the default branch.
    runs = [run for run in client.pages("/actions/runs?" + query, "workflow_runs")
            if run["head_sha"] == sha and run["head_branch"] == "dev" and run["event"] == "push"
            and run["conclusion"] == "success" and run["repository"]["full_name"] == client.repository
            and run["path"] == ".github/workflows/verify.yml"]
    if not runs:
        status["reason"] = "No successful dev push verification for the exact commit and tree; not compared"
        return status, {}
    run = max(runs, key=lambda item: int(item["id"]))
    run_id, attempt = str(run["id"]), str(run["run_attempt"])
    artifacts = list(client.pages(f"/actions/runs/{run_id}/artifacts", "artifacts"))
    bundles = {}
    artifact_sources = []
    for target in TARGETS:
        name = f"verify-report-{target}-{attempt}"
        matches = [artifact for artifact in artifacts if artifact["name"] == name and not artifact["expired"]]
        if not matches:
            status["reason"] = f"Exact dev run {run_id}/{attempt} has no available {name}; not compared"
            return status, {}
        if len(matches) != 1:
            raise ValueError(f"Duplicate trusted artifact {name}")
        expected = {"schema_version": 1, "target": target, "sha": sha, "tree": tree,
                    "repository": client.repository, "ref": "refs/heads/dev", "event": "push",
                    "workflow": client.repository + "/.github/workflows/verify.yml@refs/heads/dev",
                    "run_id": run_id, "run_attempt": attempt}
        raw = client.archive(matches[0]["id"])
        summary, manifest = read_archive(raw, expected)
        bundles[target] = (summary, manifest)
        artifact_sources.append({"id": matches[0]["id"], "name": name, "sha256": hashlib.sha256(raw).hexdigest()})
    status.update(status="available", reason=None, run_id=run_id, run_attempt=attempt, artifacts=artifact_sources)
    return status, bundles


def write_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")


def validate_current(root):
    for target in TARGETS:
        candidates = []
        for path in root.rglob("identity.json"):
            manifest = json.loads(path.read_text(encoding="utf-8"))
            if manifest.get("target") == target:
                candidates.append((path, manifest))
        if len(candidates) != 1:
            raise ValueError(f"Expected exactly one current identity for {target}")
        path, manifest = candidates[0]
        summary = json.loads(path.with_name("summary.json").read_text(encoding="utf-8"))
        check_bundle(summary, manifest, identity(target))


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    downloader = commands.add_parser("fetch")
    downloader.add_argument("--output", type=Path, required=True)
    selector = commands.add_parser("classify")
    selector.add_argument("--allow-pr-shortcuts", action="store_true")
    manifest = commands.add_parser("identity")
    manifest.add_argument("--target", choices=TARGETS, required=True)
    manifest.add_argument("--output", type=Path, required=True)
    validator = commands.add_parser("validate-current")
    validator.add_argument("--root", type=Path, required=True)
    args = parser.parse_args(argv)
    try:
        if args.command == "identity":
            write_json(args.output, identity(args.target))
        elif args.command == "validate-current":
            validate_current(args.root)
        else:
            event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text(encoding="utf-8"))
            if args.command == "classify":
                publish_scope(classify(args.allow_pr_shortcuts, event))
            else:
                if list(args.output.rglob("summary.json")):
                    raise ValueError("Baseline output already contains summaries; refusing to mix runs")
                client = GitHub(os.environ["GITHUB_REPOSITORY"], os.environ["GH_TOKEN"],
                                os.environ.get("GITHUB_API_URL", "https://api.github.com"))
                status, bundles = fetch(client, os.environ["GITHUB_EVENT_NAME"], event)
                for target, (summary, source) in bundles.items():
                    write_json(args.output / target / "summary.json", summary)
                    write_json(args.output / target / "identity.json", source)
                write_json(args.output / "baseline.json", status)
                if os.environ.get("GITHUB_STEP_SUMMARY"):
                    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as stream:
                        stream.write("<pre>Baseline lookup: " + html.escape(json.dumps(status), quote=True) + "</pre>\n")
    except (OSError, ValueError, KeyError, TypeError, AttributeError, zipfile.BadZipFile,
            subprocess.CalledProcessError) as exc:
        print(json.dumps(f"Verification metadata failed: {exc}"), file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
