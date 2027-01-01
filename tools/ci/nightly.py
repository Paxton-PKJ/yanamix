"""Read-only Nightly planning; never reserve tags, sign, build or publish.

The proposed global Android sequence includes every retained Nightly tag and
visible Release (including drafts). A controlled publishing identity must repeat
history/version checks with write visibility before it reserves a number.
"""

import argparse
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import zipfile

import fetch_baseline as baseline
import release_tools
import windows_distribution as windows


TARGETS = ("android-mobile", "android-tv")
MAX_CODE = 2100000000  # Android's supported versionCode maximum.


def require(condition, message):
    if not condition:
        raise ValueError(message)


def fixed_source(client, event):
    repository = os.environ["GITHUB_REPOSITORY"]
    require(repository == client.repository, "Repository client does not match workflow repository")
    require(event["repository"]["full_name"] == repository, "Event repository mismatch")
    require(os.environ["GITHUB_EVENT_NAME"] in {"schedule", "workflow_dispatch"},
            "Nightly planning requires schedule or workflow_dispatch")
    require(os.environ["GITHUB_REF"] == "refs/heads/dev", "Nightly planning requires refs/heads/dev")
    require(client.json("")["default_branch"] == "dev", "Nightly requires default branch dev")
    workflow = repository + "/.github/workflows/nightly.yml@refs/heads/dev"
    require(os.environ["GITHUB_WORKFLOW_REF"] == workflow, "Nightly workflow source mismatch")
    sha = baseline.full_sha(os.environ["GITHUB_SHA"])
    require(baseline.full_sha(baseline.git("rev-parse", "HEAD")) == sha, "Checkout HEAD does not match GITHUB_SHA")
    tree = baseline.full_sha(baseline.git("rev-parse", "HEAD^{tree}"))
    commit = client.json("/git/commits/" + sha)
    require(baseline.full_sha(commit["sha"]) == sha and baseline.full_sha(commit["tree"]["sha"]) == tree,
            "Source commit/tree does not match checkout tree")
    for name in ("GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT"):
        require(re.fullmatch(r"[1-9][0-9]*", os.environ[name]) is not None, "Invalid workflow run/attempt")
    cert = os.environ.get("NIGHTLY_ANDROID_CERT_SHA256", "").lower()
    require(cert == "" or re.fullmatch(r"[0-9a-f]{64}", cert) is not None,
            "NIGHTLY_ANDROID_CERT_SHA256 must be a SHA-256 fingerprint without separators")
    approved = windows.approval()
    return {"schema_version": 1, "repository": repository, "sha": sha, "tree": tree,
            "runId": os.environ["GITHUB_RUN_ID"], "runAttempt": os.environ["GITHUB_RUN_ATTEMPT"],
            "workflowRef": workflow, "event": os.environ["GITHUB_EVENT_NAME"], "ref": "refs/heads/dev",
            "channel": "nightly", "targets": selected_targets(approved), "androidCertificateSha256": cert,
            "windowsInventorySha256": approved,
            "base_sha": "", "verification": None,
            "versionReservation": "proposed-read-only-requires-publisher-recheck"}


def selected_targets(approved):
    # The Android signing set stays fixed. Only an explicitly reviewed ZIP can join it.
    return [*TARGETS, windows.TARGET] if approved else list(TARGETS)


def retained_tags(client):
    page = 1
    while True:
        items, _ = client.request(f"/repos/{client.repository}/tags?per_page=100&page={page}")
        require(isinstance(items, list), "GitHub tags response must be a list")
        yield from items
        # Continue to an empty page, without an arbitrary retained-history cap.
        if not items:
            return
        page += 1


def history(client, releases=None):
    # Every immutable Nightly tag reserves exactly one Android install code,
    # including orphaned tags and drafts. The first public release uses this format.
    reserved = {}
    published = []
    for item in retained_tags(client):
        tag = item["name"]
        prefix = release_tools.nightly_commit(tag)
        if prefix is None:
            continue
        sha = baseline.full_sha(item["commit"]["sha"])
        require(sha.startswith(prefix), "Nightly tag does not match its commit")
        require(tag not in reserved, "Duplicate tag in paginated Nightly history")
        reserved[tag] = sha
    seen = set()
    for release in client.releases() if releases is None else releases:
        tag = release["tag_name"]
        if release_tools.nightly_commit(tag) is None:
            require(release_tools.TAG.fullmatch(tag) is not None, "Unknown release channel in history")
            continue
        require(tag in reserved, "Nightly release is missing its protected tag")
        require(tag not in seen, "Duplicate Nightly release")
        seen.add(tag)
        require(type(release["draft"]) is bool, "Invalid historical draft status")
        if release["draft"]:
            continue
        require(release.get("published_at") and release.get("prerelease") is True,
                "Historical Nightly is not an actual published prerelease")
        published.append(release)
    highest = len(reserved)
    if not published:
        return highest, None
    # Scan all reservations but only fetch the assets for the comparison base.
    release = max(published, key=lambda item: (item["published_at"], item["id"]))
    info = release_tools.validate_nightly_release(client, release)
    require(info["channel"] == "nightly" and info["repository"] == client.repository,
            "Historical Nightly repository/channel mismatch")
    number = info["versionCode"]
    require(type(number) is int and 1 <= number <= highest and info["tag"] == release["tag_name"],
            "Historical Nightly version mismatch")
    require(baseline.full_sha(info["sourceSha"]) == reserved[release["tag_name"]], "Historical source mismatch")
    return highest, (number, release, info)


def same_configuration(plan, info):
    # Missing expected signing identity is valid in a dry run but cannot prove
    # equivalence to a previously signed public release.
    certificate = plan["androidCertificateSha256"]
    packages = info["packages"]
    approved = plan.get("windowsInventorySha256", "")
    expected = selected_targets(approved)
    return (bool(certificate) and len(packages) == len(expected)
            and {item["target"] for item in packages} == set(expected)
            and info.get("windowsInventorySha256", "") == approved
            and all(item["signature"]["certificate_sha256"] == [certificate]
                    for item in packages if item["target"] in TARGETS))


def changed_paths(base, sha):
    raw = subprocess.check_output(["git", "diff", "--no-renames", "--name-only", "-z", base, sha])
    return tuple(part.decode("utf-8") for part in raw.split(b"\0") if part)


def make_plan(history_client, verification_client, event, now=None):
    plan = fixed_source(verification_client, event)
    require(history_client.repository == plan["repository"], "History repository mismatch")
    highest, previous = history(history_client)
    require(highest < MAX_CODE, "Nightly versionCode sequence exhausted")
    now = now if now is not None else datetime.now(timezone.utc)
    require(now.tzinfo is not None, "Nightly date requires an aware timestamp")
    code = highest + 1
    date = now.astimezone(timezone(timedelta(hours=8))).strftime("%Y%m%d")
    plan.update(tag=f"nightly-{date}-{plan['sha'][:12]}", code=code)
    if previous is not None:
        _, release, info = previous
        plan.update(base_sha=info["sourceSha"], previousRelease={
            "id": release["id"], "tag": release["tag_name"], "url": release["html_url"],
            "sourceSha": info["sourceSha"], "versionCode": info["versionCode"]})
        if same_configuration(plan, info):
            if plan["sha"] == info["sourceSha"]:
                plan.update(decision="skip", reason="already-published-exact-source-and-configuration")
                return plan
            if baseline.docs_only(changed_paths(info["sourceSha"], plan["sha"])):
                plan.update(decision="skip", reason="only-allowlisted-prose-changed")
                return plan
    verification, _ = baseline.fetch_exact(verification_client, plan["sha"], plan["tree"])
    decision = {"missing": "verify", "pending": "wait", "available": "build", "blocked": "blocked"}
    plan.update(decision=decision[verification["status"]], reason=verification["reason"], verification=verification)
    return plan


def write_plan(path, plan):
    baseline.write_json(path, plan)
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as stream:
        for name in ("decision", "reason", "sha", "tree", "tag", "code", "base_sha"):
            stream.write(f"{name}={plan[name]}\n")
        stream.write(f"android_certificate_sha256={plan['androidCertificateSha256']}\n")
        stream.write(f"windows={str(windows.TARGET in plan['targets']).lower()}\n")
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as stream:
            stream.write(f"### Yanamix Nightly · {plan['decision']}\n\n"
                         f"- Reason `{plan['reason']}`\n- dev `{plan['sha']}` · tree `{plan['tree']}`\n")
            evidence = plan["verification"]
            if evidence and evidence.get("url"):
                stream.write(f"- [Exact dev verification]({evidence['url']})\n")
            if plan.get("previousRelease"):
                previous = plan["previousRelease"]["tag"]
                stream.write(f"- [Previous {previous}](https://github.com/{plan['repository']}/releases/tag/{previous})\n")
            stream.write(f"\nProposed only, no tag reserved · `{plan['tag']}`\n\n")
            for target in plan["targets"]:
                stream.write(f"- `{release_tools.nightly_filename(plan['tag'], target)}`\n")
            if windows.TARGET in plan["targets"]:
                stream.write(f"- `{release_tools.windows_sources_name(plan['tag'])}`\n")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("plan").add_argument("--output", type=Path, required=True)
    args = parser.parse_args(argv)
    try:
        event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text(encoding="utf-8"))
        client = release_tools.GitHub()
        verifier = baseline.GitHub(os.environ["GITHUB_REPOSITORY"], os.environ["GH_TOKEN"],
                                   os.environ.get("GITHUB_API_URL", "https://api.github.com"))
        plan = make_plan(client, verifier, event)
        if os.environ.get("NIGHTLY_REQUESTED_MODE") == "publish" and not plan.get("previousRelease"):
            plan.update(decision="blocked", reason="first-nightly-requires-manually-reviewed-draft")
        write_plan(args.output, plan)
        return 1 if plan["decision"] == "blocked" else 0
    except (OSError, ValueError, KeyError, TypeError, AttributeError, RuntimeError,
            subprocess.CalledProcessError, zipfile.BadZipFile) as exc:
        print(f"Nightly planning failed: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
