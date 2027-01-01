"""Nightly signing inputs, immutable tag reservation and draft-first publication."""

import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

import nightly
import package_artifacts as packages
import release_tools as release
import windows_distribution as portable
import windows_sources
from release_tools import require


def authorize(plan):
    mode = os.environ["NIGHTLY_MODE"]
    require(mode in ("draft", "publish") and os.environ.get("NIGHTLY_RELEASE_ENABLED") == "true",
            "Nightly distribution is disabled")
    require(mode != "publish" or os.environ.get("NIGHTLY_AUTO_PUBLISH") == "true",
            "Automatic Nightly publication is disabled")
    require(mode != "publish" or plan.get("previousRelease"), "Review the first Nightly draft manually")
    if os.environ["GITHUB_EVENT_NAME"] == "schedule":
        require(mode == "publish" and os.environ.get("NIGHTLY_SCHEDULE_ENABLED") == "true",
                "Scheduled Nightly publication is disabled")
    repository = os.environ["GITHUB_REPOSITORY"]
    source = release.git("rev-parse", "HEAD")
    require(os.environ["GITHUB_REF"] == "refs/heads/dev" and os.environ["GITHUB_SHA"] == source and
            os.environ["GITHUB_EVENT_NAME"] in ("schedule", "workflow_dispatch") and
            os.environ["GITHUB_WORKFLOW_REF"] == repository + "/.github/workflows/nightly.yml@refs/heads/dev",
            "Nightly requires a trusted dev workflow and checkout")
    certificate = os.environ.get("NIGHTLY_ANDROID_CERT_SHA256", "").lower()
    release.check_android_signers("nightly", [])
    approved = portable.approval()
    require(plan.get("windowsInventorySha256", "") == approved, "Windows distribution approval changed")
    expected = {"schema_version": 1, "channel": "nightly", "sha": source,
                "tree": release.git("rev-parse", "HEAD^{tree}"), "repository": repository,
                "runId": os.environ["GITHUB_RUN_ID"], "runAttempt": os.environ["GITHUB_RUN_ATTEMPT"],
                "ref": os.environ["GITHUB_REF"], "workflowRef": os.environ["GITHUB_WORKFLOW_REF"],
                "event": os.environ["GITHUB_EVENT_NAME"], "targets": nightly.selected_targets(approved),
                "androidCertificateSha256": certificate}
    for key, value in expected.items():
        require(type(plan.get(key)) is type(value) and plan[key] == value, f"Nightly plan mismatch: {key}")
    require(type(plan["code"]) is int and 1 <= plan["code"] <= nightly.MAX_CODE and
            release.nightly_commit(plan["tag"]) == source[:12], "Nightly tag or install code mismatch")
    evidence = plan["verification"]
    require(evidence["sha"] == source and evidence["tree"] == plan["tree"], "Wrong regression source")
    if plan["decision"] == "verify":
        require(evidence["status"] == "missing" and os.environ.get("NIGHTLY_VERIFY_RESULT") == "success",
                "Fresh regression did not succeed")
    else:
        require(plan["decision"] == "build" and evidence["status"] == "available",
                "No successful verification for this Nightly")


def version(plan):
    return packages.artifact_version(packages.read_versions(Path.cwd()), "nightly", plan["sha"])


def prepare(plan, artifacts, staging):
    authorize(plan)
    require(not staging.exists(), "Signing area already exists")
    require({f.name for f in artifacts.iterdir()} ==
            {f"package-{target}-{plan['runAttempt']}" for target in nightly.TARGETS},
            "Unexpected Nightly signing input set")
    catalog = packages.read_versions(Path.cwd())
    for target in nightly.TARGETS:
        name = f"package-{target}-{plan['runAttempt']}"
        folder = artifacts / name
        require(not folder.is_symlink(), "Linked Nightly input")
        apk, metadata = release.read_package(folder, target)
        expected = {"target": target, "schema_version": 1, "variant": "nightly", "channel": "nightly",
                    "official": False, "version": version(plan), "version_code": plan["code"],
                    "application_id": packages.APPLICATION_IDS[target] + ".nightly", "debuggable": False,
                    "git_sha": plan["sha"], "run_id": plan["runId"], "run_attempt": plan["runAttempt"],
                    "artifact_name": name, "payload": {"filename": apk.name, "size_bytes": apk.stat().st_size,
                                                       "sha256": release.digest(apk)}}
        for key, value in expected.items():
            require(type(metadata.get(key)) is type(value) and metadata[key] == value,
                    f"Nightly input mismatch: {target} {key}")
        require(metadata["signature"]["status"] == "unsigned", "Expected unsigned Nightly APK")
        packages.inspect_android(apk, target, "nightly", catalog, str(plan["code"]), commit=plan["sha"])
        destination = staging / target
        destination.mkdir(parents=True)
        shutil.copyfile(apk, destination / "unsigned.apk")
        shutil.copyfile(folder / "build-info.json", destination / "input-build-info.json")


def manifest_for(plan):
    evidence = plan["verification"]
    if plan["decision"] == "verify":
        evidence = dict(evidence, status="verified-in-workflow", run_id=plan["runId"], run_attempt=plan["runAttempt"])
    return {"schema_version": 1, "channel": "nightly", "official": False, "prerelease": True,
            "windowsInventorySha256": plan.get("windowsInventorySha256", ""),
            "sourceSha": plan["sha"], "sourceTree": plan["tree"], "version": version(plan),
            "versionCode": plan["code"], "verification": evidence,
            **{k: plan[k] for k in ("tag", "runId", "runAttempt", "repository", "workflowRef",
                                   "androidCertificateSha256", "base_sha")}}


def finalize(plan, staging, output, *, windows=None, sources=None):
    authorize(plan)
    manifest = manifest_for(plan)
    require((windows is not None) == (portable.TARGET in plan["targets"]), "Missing or unexpected Windows artifact")
    require((sources is not None) == (windows is not None), "Missing or unexpected Windows sources")
    if windows is not None:
        require(not windows.is_symlink(), "Linked Windows artifact directory")
        archive, info = release.read_package(windows, portable.TARGET)
        name = release.nightly_filename(plan["tag"], portable.TARGET)
        entry = {"target": portable.TARGET, "file": name, "sha256": release.digest(archive),
                 "signature": portable.UNSIGNED, "unsignedBuildInfo": info,
                 "inventorySha256": manifest["windowsInventorySha256"]}
        require(info["payload"]["filename"] == archive.name, "Windows ZIP filename mismatch")
        release.validate_nightly_windows_entry(manifest, entry, archive.stat().st_size)
        portable.review(archive, packages.read_versions(Path.cwd()), approved=entry["inventorySha256"])
        require(sources.is_file() and not sources.is_symlink(), "Missing Windows sources")
        windows_sources.verify(sources)
        manifest["windowsSources"] = {"file": release.windows_sources_name(plan["tag"]),
                                      "sha256": release.digest(sources), "size_bytes": sources.stat().st_size}
    entries = release.collect_signed_packages(staging, output, manifest, {k: ".apk" for k in nightly.TARGETS})
    if windows is not None:
        shutil.copyfile(archive, output / name)
        shutil.copyfile(sources, output / manifest["windowsSources"]["file"])
        entries.append(entry)
    release.write_final_manifest(output, manifest, entries)


def validate_final(plan, directory):
    authorize(plan)
    info = json.loads((directory / "build-info.json").read_text(encoding="utf-8"))
    for key, value in manifest_for(plan).items():
        require(type(info.get(key)) is type(value) and info[key] == value, f"Nightly manifest mismatch: {key}")
    require(info["releaseState"] == "draft" and len(info["packages"]) == len(plan["targets"]) and
            {p["target"] for p in info["packages"]} == set(plan["targets"]), "Incomplete Nightly target set")
    names = {"build-info.json"}
    require(("windowsSources" in info) == (portable.TARGET in plan["targets"]), "Windows sources target mismatch")
    if "windowsSources" in info:
        source_name = release.windows_sources_name(plan["tag"])
        source_file = directory / source_name
        require(source_file.is_file() and not source_file.is_symlink() and info["windowsSources"] == {
            "file": source_name, "sha256": release.digest(source_file), "size_bytes": source_file.stat().st_size,
        }, "Windows sources digest mismatch")
        windows_sources.verify(source_file)
        names.add(source_name)
    for package in info["packages"]:
        target = package["target"]
        name = release.nightly_filename(info["tag"], target)
        if target == portable.TARGET:
            path = directory / name
            require(path.is_file() and not path.is_symlink() and package["sha256"] == release.digest(path),
                    "Windows Nightly ZIP digest mismatch")
            release.validate_nightly_windows_entry(info, package, path.stat().st_size)
            portable.review(path, packages.read_versions(Path.cwd()), approved=info["windowsInventorySha256"])
            names.add(name)
            continue
        receipt = package["signature"]
        require(package["file"] == name and receipt["target"] == target and receipt["verification"]
                and receipt["certificate_sha256"] == [info["androidCertificateSha256"]]
                and receipt["sha256"] == package["sha256"] == release.digest(directory / name),
                f"Nightly signed payload mismatch: {target}")
        names.add(name)
    require(all(f.is_file() and not f.is_symlink() for f in directory.iterdir()) and
            {f.name for f in directory.iterdir()} == names | {"SHA256SUMS.txt"}, "Unexpected Nightly assets")
    sums = "".join(f"{release.digest(directory / name)}  {name}\n" for name in sorted(names))
    require((directory / "SHA256SUMS.txt").read_text(encoding="utf-8") == sums, "Nightly checksum mismatch")
    return info


def check_tip(client, source):
    repo, _ = client.request(f"/repos/{client.repository}")
    dev, _ = client.request(f"/repos/{client.repository}/branches/dev")
    require(repo["default_branch"] == "dev" and dev["commit"]["sha"] == source,
            "dev moved since planning; do not publish the old snapshot")


def check_reservation(client, plan, draft_id=None):
    releases = client.releases()
    release.check_android_signers("nightly", releases)
    highest, previous = nightly.history(client, releases)
    require(highest == plan["code"] - (1 if draft_id is None else 0),
            "Nightly sequence already reserved or stale")
    require((previous[2]["sourceSha"] if previous else "") == plan["base_sha"] and
            (previous[1]["tag_name"] if previous else None) == plan.get("previousRelease", {}).get("tag"),
            "Nightly comparison base changed since planning")
    drafts = [r for r in releases if r["draft"] and release.nightly_commit(r["tag_name"]) is not None]
    if draft_id is None:
        require(not drafts, "Review the existing Nightly draft before continuing")
    else:
        require(len(drafts) == 1 and drafts[0]["id"] == draft_id and drafts[0]["tag_name"] == plan["tag"]
                and drafts[0]["prerelease"] is True, "Nightly draft changed during upload")


def publish(plan, directory, client):
    info = validate_final(plan, directory)
    tag, sha = info["tag"], info["sourceSha"]
    require(client.repository == info["repository"], "Repository mismatch")
    check_tip(client, sha)
    notes = client.require_draft_visibility(tag, sha, previous_tag=plan.get("previousRelease", {}).get("tag"))
    check_reservation(client, plan)
    prefix = f"/repos/{client.repository}"
    summary = f"Android Nightly · {sha}"
    if portable.TARGET in plan["targets"]:
        summary = (f"Android + Windows x64 Nightly · {sha}\n\n"
                   "Windows x64 开发测试便携 ZIP 的启动器未签名，SmartScreen 可能发出提示。"
                   "请核对 SHA256SUMS.txt 并解压到独立可写目录，同渠道升级时保留 data/。"
                   "配套源码见 windows-sources.zip，运行应用无需下载源码。Android 手机和 TV 安装包均已签名。")
    # Create-only reservation. A failed upload retains this number and draft for review.
    client.request(prefix + "/git/refs", method="POST", data={"ref": "refs/tags/" + tag, "sha": sha})
    require(client.tag_commit(tag) == sha, "Reserved tag does not point to the verified source")
    draft, _ = client.request(prefix + "/releases", method="POST", data={
        "tag_name": tag, "target_commitish": sha, "name": "Yanamix " + tag,
        "draft": True, "prerelease": True, "make_latest": "false",
        "body": summary + "\n\n" + notes})
    require(draft.get("draft") is True and draft.get("prerelease") is True and draft.get("tag_name") == tag,
            "Unexpected Nightly draft identity")
    release.upload_assets(client, draft, directory)
    if os.environ["NIGHTLY_MODE"] == "publish":
        check_reservation(client, plan, draft["id"])
        check_tip(client, sha)
        require(client.tag_commit(tag) == sha, "Nightly tag moved after upload")
        published, _ = client.request(prefix + f"/releases/{draft['id']}", method="PATCH",
                                      data={"draft": False, "prerelease": True, "make_latest": "false"})
        require(published.get("draft") is False and published.get("prerelease") is True
                and published.get("tag_name") == tag, "Nightly publication identity mismatch")
        release.verify_uploaded_assets(client, published, directory)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("prepare", "finalize", "publish"))
    parser.add_argument("--plan", type=Path, required=True)
    parser.add_argument("--staging", type=Path, default=Path("nightly-staging"))
    parser.add_argument("--artifacts", type=Path, default=Path("nightly-input/packages"))
    parser.add_argument("--output", type=Path, default=Path("nightly-final"))
    parser.add_argument("--windows", type=Path, help="Separate Windows ZIP input, only after Android signing")
    parser.add_argument("--windows-sources", type=Path)
    args = parser.parse_args()
    plan = json.loads(args.plan.read_text(encoding="utf-8"))
    if args.command == "prepare":
        prepare(plan, args.artifacts, args.staging)
    elif args.command == "finalize":
        finalize(plan, args.staging, args.output, windows=args.windows, sources=args.windows_sources)
    else:
        publish(plan, args.output, release.GitHub())


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, KeyError, TypeError, RuntimeError, subprocess.CalledProcessError) as exc:
        print(f"Nightly release failed: {exc}", file=sys.stderr)
        sys.exit(1)
