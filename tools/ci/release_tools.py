"""Official release gates and artifact bookkeeping (Python 3.11 standard library).

No build or signing key is loaded here. Signing happens in a separate, approved
job; all GitHub requests use the runner's short-lived token.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import stat
import subprocess
import tomllib
import urllib.error
import urllib.parse
import urllib.request
import zipfile


TAG = re.compile(r"v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(?:-(alpha|beta|rc)\.(0|[1-9][0-9]*))?\Z")
SHA = re.compile(r"[0-9a-f]{40}\Z")
TARGETS = {
    "windows-portable": ".zip",
    "windows-msi": ".msi",
    "android-mobile": ".apk",
    "android-tv": ".apk",
}


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def version_values(catalog: bytes) -> tuple[str, int]:
    versions = tomllib.loads(catalog.decode("utf-8"))["versions"]
    version = versions["yanamix-app"]
    raw_code = versions["yanamix-android-versionCode"]
    require(isinstance(version, str), "yanamix-app must be a string")
    # Android's documented maximum versionCode is 2100000000.
    require(isinstance(raw_code, str) and re.fullmatch(r"[1-9][0-9]*", raw_code) is not None,
            "versionCode must be an explicitly maintained positive integer string")
    code = int(raw_code)
    require(code <= 2100000000, "versionCode exceeds Android's supported maximum")
    return version, code


def validate_version(tag: str, catalog: bytes, previous: list[tuple[str, bytes]]) -> dict:
    match = TAG.fullmatch(tag)
    require(match is not None, "tag must be vX.Y.Z[-alpha.N|-beta.N|-rc.N]")
    version, code = version_values(catalog)
    # Compose packages on Windows require a numeric MSI version. Prerelease
    # identifiers belong to the release tag and filenames, never packageVersion.
    require(version == ".".join(match.groups()[:3]), "tag does not match yanamix-app")
    for old_tag, old_catalog in previous:
        require(old_tag != tag, "a release for this tag already exists (including drafts)")
        _, old_code = version_values(old_catalog)
        require(code > old_code, f"versionCode must exceed release {old_tag}: {old_code}")
    return {"tag": tag, "version": version, "versionCode": code,
            "prerelease": match.group(4) is not None, "previousReleaseCount": len(previous)}


class GitHub:
    def __init__(self) -> None:
        self.base = os.environ.get("GITHUB_API_URL", "https://api.github.com").rstrip("/")
        self.repository = os.environ["GITHUB_REPOSITORY"]
        self.token = os.environ["GH_TOKEN"]

    def request(self, path: str, *, data=None, method="GET", content_type="application/json"):
        url = self.base + path
        if data is not None and not isinstance(data, bytes):
            data = json.dumps(data).encode("utf-8")
        request = urllib.request.Request(url, data=data, method=method, headers={
            "Authorization": "Bearer " + self.token,
            "Accept": "application/vnd.github+json", "X-GitHub-Api-Version": "2022-11-28",
            "Content-Type": content_type,
        })
        # Do not print response bodies or the request (which holds Authorization).
        try:
            with urllib.request.urlopen(request) as response:
                return json.load(response), response.headers
        except urllib.error.HTTPError as error:
            raise RuntimeError(f"GitHub API {method} failed with HTTP {error.code}") from None

    def releases(self) -> list[dict]:
        result = []
        page = 1
        while True:
            items, _ = self.request(f"/repos/{self.repository}/releases?per_page=100&page={page}")
            require(isinstance(items, list), "GitHub releases response must be a list")
            result.extend(items)
            # GitHub caps a page at 100; continue until a successful empty page.
            if not items:
                return result
            page += 1


def git(*args: str) -> str:
    return subprocess.run(["git", *args], check=True, capture_output=True, text=True).stdout.strip()


def gate(output: Path) -> None:
    require(os.environ.get("GITHUB_EVENT_NAME") == "push", "release requires a tag push")
    require(os.environ.get("GITHUB_REF_TYPE") == "tag", "release requires a tag ref")
    require(os.environ.get("REF_PROTECTED") == "true", "release tag must be protected")
    require(os.environ.get("WINDOWS_DISTRIBUTION_APPROVED") == "true",
            "Windows distribution approval is required")
    tag = os.environ["GITHUB_REF_NAME"]
    require(TAG.fullmatch(tag) is not None, "invalid release tag")
    commit = git("rev-parse", "HEAD")
    require(SHA.fullmatch(commit) is not None, "invalid commit SHA")
    require(git("rev-parse", f"refs/tags/{tag}^{{commit}}") == commit,
            "checkout must match the pushed tag")
    subprocess.run(["git", "merge-base", "--is-ancestor", commit, "refs/remotes/origin/dev"], check=True)
    previous = []
    for release in GitHub().releases():
        old_tag = release["tag_name"]
        # Historical releases must have a resolvable source catalog. Missing
        # history is an explicit failure, never interpreted as a first release.
        require(isinstance(old_tag, str) and TAG.fullmatch(old_tag) is not None,
                "an existing release has an unsupported tag; migrate its version evidence first")
        catalog = git("show", f"refs/tags/{old_tag}:gradle/libs.versions.toml").encode("utf-8")
        previous.append((old_tag, catalog))
    manifest = validate_version(tag, Path("gradle/libs.versions.toml").read_bytes(), previous)
    manifest.update({"sourceSha": commit, "repository": os.environ["GITHUB_REPOSITORY"],
                     "runId": os.environ["GITHUB_RUN_ID"], "runAttempt": os.environ["GITHUB_RUN_ATTEMPT"],
                     "workflowRef": os.environ["GITHUB_WORKFLOW_REF"],
                     "verificationWorkflow": ".github/workflows/_verify.yml",
                     "packagingWorkflow": ".github/workflows/_package.yml"})
    output.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as stream:
        stream.write(f"sha={commit}\n")


def digest(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def read_package(directory: Path, target: str) -> tuple[Path, dict]:
    require(directory.is_dir(), f"missing artifact for {target}")
    entries = list(directory.iterdir())
    require(all(item.is_file() and not item.is_symlink() for item in entries),
            f"artifact {target} must contain regular files only")
    payloads = [item for item in entries if item.suffix.lower() == TARGETS[target]]
    require(len(payloads) == 1 and len(entries) == 3,
            f"{target} must contain one payload, build-info.json and SHA256SUMS.txt")
    payload = payloads[0]
    require(set(item.name for item in entries) == {payload.name, "build-info.json", "SHA256SUMS.txt"},
            "unexpected artifact files")
    metadata = json.loads((directory / "build-info.json").read_text(encoding="utf-8"))
    require(isinstance(metadata, dict), "build-info.json must be an object")
    sums = {}
    for line in (directory / "SHA256SUMS.txt").read_text(encoding="utf-8").splitlines():
        match = re.fullmatch(r"([0-9a-fA-F]{64}) [ *]([^/\\\r\n]+)", line)
        require(match is not None, "invalid artifact checksum line")
        checksum, name = match.groups()
        require(name not in sums, "duplicate artifact checksum entry")
        sums[name] = checksum.lower()
    require(set(sums) == {payload.name, "build-info.json"}, "artifact checksums must cover payload and build info")
    for name, checksum in sums.items():
        require(digest(directory / name) == checksum, f"artifact checksum mismatch: {name}")
    return payload, metadata


def extract_portable(archive: Path, destination: Path) -> None:
    names = set()
    with zipfile.ZipFile(archive) as source:
        for entry in source.infolist():
            # ZipInfo.filename on Windows has already converted backslashes to
            # slashes. Check the central directory name before any normalization.
            require(entry.orig_filename == entry.filename, "noncanonical portable archive name")
            path = PurePosixPath(entry.filename)
            mode = entry.external_attr >> 16
            require(not path.is_absolute() and ".." not in path.parts and "\\" not in entry.filename,
                    "unsafe portable archive path")
            require(bool(path.parts) and entry.filename.rstrip("/") == path.as_posix(),
                    "noncanonical portable archive path")
            # Windows normalizes trailing dots/spaces and treats colon as ADS.
            require(all(part and part.rstrip(" .") == part and re.search(r'[\x00-\x1f<>:"|?*]', part) is None
                        for part in path.parts),
                    "ambiguous Windows archive path")
            require(all(part.split(".")[0].upper() not in {
                "CON", "PRN", "AUX", "NUL", *(f"COM{i}" for i in range(1, 10)),
                *(f"LPT{i}" for i in range(1, 10))} for part in path.parts),
                    "reserved Windows archive path")
            require(not stat.S_ISLNK(mode), "portable archive must not contain symlinks")
            name = entry.filename.rstrip("/").casefold()
            require(name not in names, "duplicate portable archive path")
            names.add(name)
        source.extractall(destination)


def prepare(artifacts: Path, staging: Path, manifest_path: Path) -> None:
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    require(not staging.exists(), "signing staging directory already exists")
    staging.mkdir(parents=True)
    for target in TARGETS:
        directory = artifacts / f"package-{target}-{manifest['runAttempt']}"
        payload, metadata = read_package(directory, target)
        validate_input_info(metadata, target, payload, manifest)
        destination = staging / target
        destination.mkdir()
        shutil.copyfile(payload, destination / ("unsigned" + TARGETS[target]))
        (destination / "input-build-info.json").write_text(json.dumps(metadata, indent=2) + "\n", encoding="utf-8")
        if target == "windows-portable":
            extract_portable(payload, destination / "portable")
            launchers = list((destination / "portable").rglob("me.paxton.yanamix.exe"))
            require(len(launchers) == 1, "portable must contain exactly one me.paxton.yanamix.exe launcher")
    shutil.copyfile(manifest_path, staging / "release-manifest.json")


def validate_input_info(metadata: dict, target: str, payload: Path, manifest: dict) -> None:
    expected = {"schema_version": 1, "target": target, "variant": "release", "official": True,
                "version": manifest["version"], "git_sha": manifest["sourceSha"],
                "run_id": manifest["runId"], "run_attempt": manifest["runAttempt"],
                "artifact_name": f"package-{target}-{manifest['runAttempt']}"}
    for key, value in expected.items():
        require(type(metadata.get(key)) is type(value) and metadata[key] == value,
                f"package build info does not match trusted release: {target} {key}")
    require(metadata.get("signature", {}).get("status") == "unsigned", "release signing input must be unsigned")
    payload_info = metadata["payload"]
    require(payload_info == {"filename": payload.name, "sha256": digest(payload), "size_bytes": payload.stat().st_size},
            "package build info payload does not match input file")
    if target.startswith("android-"):
        expected_id = "me.paxton.yanamix" + (".tv" if target == "android-tv" else "")
        require(metadata.get("application_id") == expected_id and
                metadata.get("version_code") == manifest["versionCode"] and metadata.get("debuggable") is False,
                "Android release identity does not match trusted manifest")


def repack(staging: Path) -> None:
    directory = staging / "windows-portable"
    source = directory / "portable"
    require(source.is_dir(), "portable extraction is missing")
    with zipfile.ZipFile(directory / "signed.zip", "w", compression=zipfile.ZIP_DEFLATED) as output:
        for path in sorted(source.rglob("*")):
            require(not path.is_symlink(), "portable signing output must not contain symlinks")
            output.write(path, path.relative_to(source).as_posix())


def finalize(staging: Path, output: Path) -> None:
    manifest = json.loads((staging / "release-manifest.json").read_text(encoding="utf-8"))
    require(not output.exists(), "final output directory already exists")
    output.mkdir(parents=True)
    packages = []
    for target, extension in TARGETS.items():
        directory = staging / target
        signed = directory / ("signed" + extension)
        receipt = json.loads((directory / "signature-verified.json").read_text(encoding="utf-8"))
        require(receipt.get("target") == target and receipt.get("sha256") == digest(signed),
                f"signature verification receipt does not match {target}")
        require(bool(receipt.get("verification")) and isinstance(receipt.get("certificate_sha256"), list) and
                bool(receipt["certificate_sha256"]) and all(re.fullmatch(r"[0-9a-f]{64}", fingerprint)
                                                           for fingerprint in receipt["certificate_sha256"]),
                "signature receipt must record verification and public certificate fingerprints")
        name = f"Yanamix-{manifest['tag']}-{target}{extension}"
        shutil.copyfile(signed, output / name)
        packages.append({"target": target, "file": name, "sha256": digest(output / name),
                         "signature": receipt,
                         "unsignedBuildInfo": json.loads((directory / "input-build-info.json").read_text(encoding="utf-8"))})
    manifest.update({"official": True, "releaseState": "draft", "packages": packages})
    (output / "build-info.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    files = sorted(output.iterdir())
    (output / "SHA256SUMS.txt").write_text("".join(f"{digest(item)}  {item.name}\n" for item in files), encoding="utf-8")


def draft(directory: Path) -> None:
    manifest = json.loads((directory / "build-info.json").read_text(encoding="utf-8"))
    require(manifest.get("official") is True and manifest.get("releaseState") == "draft", "invalid final build info")
    require(manifest["sourceSha"] == git("rev-parse", "HEAD"), "final artifact source does not match checkout")
    require(manifest["runId"] == os.environ["GITHUB_RUN_ID"] and
            manifest["runAttempt"] == os.environ["GITHUB_RUN_ATTEMPT"], "artifact belongs to a different run")
    require(TAG.fullmatch(manifest["tag"]) is not None, "invalid final tag")
    require(len(manifest["packages"]) == len(TARGETS) and
            {item["target"] for item in manifest["packages"]} == set(TARGETS), "incomplete signed target set")
    for item in manifest["packages"]:
        require(item["file"] == f"Yanamix-{manifest['tag']}-{item['target']}{TARGETS[item['target']]}",
                "unexpected final package filename")
    expected = {item["file"] for item in manifest["packages"]} | {"build-info.json", "SHA256SUMS.txt"}
    require({item.name for item in directory.iterdir()} == expected, "unexpected final files")
    for item in manifest["packages"]:
        require(digest(directory / item["file"]) == item["sha256"], "final package checksum mismatch")
    expected_sums = "".join(f"{digest(directory / name)}  {name}\n" for name in sorted(expected - {"SHA256SUMS.txt"}))
    require((directory / "SHA256SUMS.txt").read_text(encoding="utf-8") == expected_sums,
            "final SHA256SUMS does not match release assets")
    client = GitHub()
    require(all(item["tag_name"] != manifest["tag"] for item in client.releases()), "release tag already exists")
    release, _ = client.request(f"/repos/{client.repository}/releases", method="POST", data={
        "tag_name": manifest["tag"], "target_commitish": manifest["sourceSha"],
        "name": "Yanamix " + manifest["tag"], "draft": True,
        "prerelease": manifest["prerelease"], "generate_release_notes": True,
        "body": "Signed release candidate. Review package checksums, signature evidence and regression results before manually publishing.",
    })
    require(release.get("draft") is True, "GitHub did not create a draft release")
    # GitHub supplies a separate upload host; validate it before sending a token.
    upload_base = release["upload_url"].split("{", 1)[0]
    parsed = urllib.parse.urlsplit(upload_base)
    api_host = urllib.parse.urlsplit(client.base).hostname
    expected_host = "uploads.github.com" if api_host == "api.github.com" else api_host
    require(parsed.scheme == "https" and parsed.hostname == expected_host, "unexpected GitHub upload host")
    for item in sorted(directory.iterdir()):
        request = urllib.request.Request(upload_base + "?" + urllib.parse.urlencode({"name": item.name}),
                                         data=item.read_bytes(), method="POST", headers={
            "Authorization": "Bearer " + client.token, "Content-Type": "application/octet-stream",
            "Accept": "application/vnd.github+json", "X-GitHub-Api-Version": "2022-11-28",
        })
        try:
            with urllib.request.urlopen(request) as response:
                uploaded = json.load(response)
            require(uploaded.get("state") == "uploaded" and uploaded.get("size") == item.stat().st_size,
                    "release asset upload incomplete")
        except urllib.error.HTTPError as error:
            raise RuntimeError(f"draft asset upload failed with HTTP {error.code}; draft remains unpublished") from None
    print("Created draft release; manual review and publication are required.")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("gate").add_argument("--output", type=Path, required=True)
    prepare_parser = commands.add_parser("prepare")
    prepare_parser.add_argument("--artifacts", type=Path, required=True)
    prepare_parser.add_argument("--staging", type=Path, required=True)
    prepare_parser.add_argument("--manifest", type=Path, required=True)
    final_parser = commands.add_parser("finalize")
    final_parser.add_argument("--staging", type=Path, required=True)
    final_parser.add_argument("--output", type=Path, required=True)
    commands.add_parser("repack").add_argument("--staging", type=Path, required=True)
    commands.add_parser("draft").add_argument("--directory", type=Path, required=True)
    args = parser.parse_args()
    if args.command == "gate":
        gate(args.output)
    elif args.command == "prepare":
        prepare(args.artifacts, args.staging, args.manifest)
    elif args.command == "finalize":
        finalize(args.staging, args.output)
    elif args.command == "repack":
        repack(args.staging)
    else:
        draft(args.directory)


if __name__ == "__main__":
    main()
