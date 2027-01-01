"""Official release gates and artifact bookkeeping (Python 3.11 standard library).

No build or signing key is loaded here. Signing happens in a separate, approved
job; all GitHub requests use the runner's short-lived token.
"""

from __future__ import annotations

import argparse
from datetime import datetime
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import stat
import subprocess
import tempfile
import tomllib
import urllib.error
import urllib.parse
import urllib.request
import zipfile


TAG = re.compile(r"v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(?:-(alpha|beta|rc)\.(0|[1-9][0-9]*))?\Z")
SHA = re.compile(r"[0-9a-f]{40}\Z")
NIGHTLY = re.compile(r"nightly-([0-9]{8})-([0-9a-f]{12})\Z")
TARGETS = {
    "windows-portable": ".zip",
    "windows-msi": ".msi",
    "android-mobile": ".apk",
    "android-tv": ".apk",
}


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def check_android_signers(channel: str, releases: list[dict]) -> None:
    """Only an unused channel may have no configured signing identity yet."""
    require(channel in ("nightly", "official"), "Unknown Android signing channel")
    official = os.environ.get("ANDROID_CERT_SHA256", "").lower()
    nightly = os.environ.get("NIGHTLY_ANDROID_CERT_SHA256", "").lower()
    if official or channel == "official" or any(TAG.fullmatch(r["tag_name"]) for r in releases):
        require(re.fullmatch(r"[0-9a-f]{64}", official), "Expected ANDROID_CERT_SHA256 for the official channel")
    if nightly or channel == "nightly" or any(nightly_commit(r["tag_name"]) is not None for r in releases):
        require(re.fullmatch(r"[0-9a-f]{64}", nightly), "Expected NIGHTLY_ANDROID_CERT_SHA256 for Nightly")
    require(official != nightly, "Nightly and official Android signers must be different")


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
            "channel": "preview" if match.group(4) is not None else "stable",
            "prerelease": match.group(4) is not None, "previousReleaseCount": len(previous)}


class TokenSafeRedirect(urllib.request.HTTPRedirectHandler):
    """Asset CDN redirects must never receive the runner's API credential."""

    def redirect_request(self, request, fp, code, msg, headers, newurl):
        require(urllib.parse.urlsplit(newurl).scheme == "https", "GitHub redirect must use HTTPS")
        redirected = super().redirect_request(request, fp, code, msg, headers, newurl)
        if redirected is not None:
            redirected.remove_header("Authorization")
        return redirected


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, msg, headers, newurl):
        raise ValueError("unexpected GitHub API redirect; token was not forwarded")


class GitHub:
    def __init__(self) -> None:
        self.base = os.environ.get("GITHUB_API_URL", "https://api.github.com").rstrip("/")
        self.repository = os.environ["GITHUB_REPOSITORY"]
        self.token = os.environ["GH_TOKEN"]
        require(urllib.parse.urlsplit(self.base).scheme == "https", "GitHub API must use HTTPS")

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
            with urllib.request.build_opener(NoRedirect()).open(request) as response:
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

    def require_draft_visibility(self, tag: str, source: str, *, previous_tag: str | None = None) -> str:
        # Actions installation tokens may lack the repository's user permissions.push
        # field even with contents:write (run 52997573586). Check the token itself.
        # GitHub requires Contents:write for this non-mutating call, including for apps:
        # https://docs.github.com/rest/releases/releases#generate-release-notes-content-for-a-release
        data = {"tag_name": tag, "target_commitish": source}
        if previous_tag is not None:
            data["previous_tag_name"] = previous_tag
        notes, _ = self.request(f"/repos/{self.repository}/releases/generate-notes", method="POST",
                                data=data)
        require(isinstance(notes, dict) and isinstance(notes.get("body"), str),
                "could not establish effective write permission for complete draft history")
        return notes["body"]

    def release_assets(self, release: dict) -> list[dict]:
        require(type(release.get("id")) is int and release["id"] > 0, "invalid historical release id")
        result = []
        page = 1
        while True:
            items, _ = self.request(f"/repos/{self.repository}/releases/{release['id']}/assets?per_page=100&page={page}")
            require(isinstance(items, list), "GitHub release assets response must be a list")
            result.extend(items)
            if not items:
                return result
            page += 1

    def tag_commit(self, tag: str) -> str:
        reference, _ = self.request(f"/repos/{self.repository}/git/ref/tags/{urllib.parse.quote(tag, safe='')}")
        value = reference.get("object", {})
        seen = set()
        while True:
            kind, sha = value.get("type"), value.get("sha")
            require(isinstance(sha, str) and SHA.fullmatch(sha) is not None, f"invalid GitHub tag object: {tag}")
            if kind == "commit":
                return sha
            require(kind == "tag" and sha not in seen, f"unresolvable GitHub annotated tag: {tag}")
            seen.add(sha)
            annotated, _ = self.request(f"/repos/{self.repository}/git/tags/{sha}")
            require(annotated.get("sha") == sha, f"GitHub annotated tag identity mismatch: {tag}")
            value = annotated.get("object", {})

    def download_asset(self, asset: dict, destination: Path) -> None:
        require(type(asset.get("id")) is int and asset["id"] > 0, "invalid historical asset id")
        # Ignore API-supplied download URLs. Only the configured API host gets
        # Authorization; the redirect handler strips it before any CDN request.
        request = urllib.request.Request(f"{self.base}/repos/{self.repository}/releases/assets/{asset['id']}", headers={
            "Authorization": "Bearer " + self.token, "Accept": "application/octet-stream",
            "X-GitHub-Api-Version": "2022-11-28",
        })
        try:
            with urllib.request.build_opener(TokenSafeRedirect()).open(request) as response, destination.open("wb") as stream:
                shutil.copyfileobj(response, stream)
        except urllib.error.HTTPError as error:
            raise RuntimeError(f"historical release asset download failed with HTTP {error.code}") from None
        require(destination.stat().st_size == asset.get("size"), "historical release asset size mismatch")


def git(*args: str) -> str:
    return subprocess.run(["git", *args], check=True, capture_output=True, text=True).stdout.strip()


def nightly_commit(tag: str) -> str | None:
    """Return the display prefix. Always verify the full source separately."""
    require(isinstance(tag, str), "release tag must be a string")
    if not tag.startswith("nightly-"):
        return None
    match = NIGHTLY.fullmatch(tag)
    require(match is not None, f"invalid Nightly tag: {tag!r}")
    try:
        datetime.strptime(match.group(1), "%Y%m%d")
    except ValueError:
        raise ValueError(f"invalid Nightly calendar date: {tag!r}") from None
    return match.group(2)


def source_commit(tag: str) -> str:
    try:
        source = git("rev-parse", f"refs/tags/{tag}^{{commit}}")
    except subprocess.CalledProcessError:
        raise ValueError(f"historical tag has no resolvable source commit: {tag}") from None
    require(SHA.fullmatch(source) is not None, f"invalid tag source SHA: {tag}")
    return source


def require_dev_source(source: str) -> None:
    try:
        subprocess.run(["git", "merge-base", "--is-ancestor", source, "refs/remotes/origin/dev"],
                       check=True, capture_output=True, text=True)
    except subprocess.CalledProcessError:
        raise ValueError(f"source commit is not verifiably in dev history: {source}") from None


def nightly_filename(tag: str, target: str) -> str:
    if target == "windows-portable":
        return f"Yanamix-{tag}-windows-x64-portable.zip"
    require(target in ("android-mobile", "android-tv"), "Unsupported Nightly target")
    return f"Yanamix-{tag}-{target}.apk"


def windows_sources_name(tag: str) -> str:
    return f"Yanamix-{tag}-windows-sources.zip"


def validate_nightly_windows_entry(manifest: dict, item: dict, size: int) -> None:
    """Only the Nightly portable launcher may lack a publisher signature."""
    inventory = manifest.get("windowsInventorySha256")
    require(manifest["channel"] == "nightly" and manifest["official"] is False and
            item["target"] == "windows-portable" and item["file"] == nightly_filename(manifest["tag"], item["target"])
            and isinstance(inventory, str) and re.fullmatch(r"[0-9a-f]{64}", inventory)
            and item.get("inventorySha256") == inventory, "Windows Nightly inventory mismatch")
    info = item["unsignedBuildInfo"]
    expected = {"target": "windows-portable", "schema_version": 1, "variant": "nightly", "channel": "nightly",
                "official": False, "version": manifest["version"], "application_id": "me.paxton.yanamix",
                "abis": ["windows-x64"], "git_sha": manifest["sourceSha"], "run_id": manifest["runId"],
                "run_attempt": manifest["runAttempt"], "artifact_name": f"package-windows-portable-{manifest['runAttempt']}",
                "signature": {"status": "unsigned", "scope": "application-launcher"}}
    for key, value in expected.items():
        require(type(info.get(key)) is type(value) and info[key] == value, f"Windows Nightly input mismatch: {key}")
    require(item["signature"] == expected["signature"] and info["payload"]["sha256"] == item["sha256"]
            and info["payload"]["size_bytes"] == size, "Windows Nightly payload or signature mismatch")


def validate_nightly_release(client: GitHub, release: dict) -> dict:
    """Verify the release assets, peeled tag, and successful exact dev run.

    The checkout must contain all tags and origin/dev. Signature receipts use
    the release_sign.ps1 shape (target, sha256, verification and certificate_sha256).
    Downloads are streamed into a private temporary directory, never executed.
    """
    tag = release.get("tag_name")
    prefix = nightly_commit(tag)
    require(prefix is not None, "historical release is not Nightly")
    require(release.get("prerelease") is True, f"Nightly release must be a prerelease: {tag}")
    source = source_commit(tag)
    require(client.tag_commit(tag) == source, f"Nightly tag changed or does not match fetched history: {tag}")
    require(source.startswith(prefix), f"Nightly tag does not match its commit: {tag}")
    require_dev_source(source)
    assets = client.release_assets(release)
    by_name = {}
    for asset in assets:
        name = asset.get("name")
        require(isinstance(name, str) and re.fullmatch(r"[^/\\\r\n]+", name) is not None and
                name not in (".", "..") and ":" not in name,
                f"unsafe Nightly asset name: {tag}")
        require(name not in by_name and asset.get("state") == "uploaded", f"duplicate or incomplete Nightly asset: {tag}")
        by_name[name] = asset
    require("build-info.json" in by_name and "SHA256SUMS.txt" in by_name,
            f"Nightly history is missing build-info.json or SHA256SUMS.txt: {tag}")
    with tempfile.TemporaryDirectory(prefix="yanamix-nightly-history-") as temporary:
        directory = Path(temporary)
        client.download_asset(by_name["build-info.json"], directory / "build-info.json")
        manifest = json.loads((directory / "build-info.json").read_text(encoding="utf-8"))
        require(isinstance(manifest, dict), f"Nightly build-info.json must be an object: {tag}")
        expected = {"schema_version": 1, "channel": "nightly", "official": False, "tag": tag,
                    "sourceTree": git("rev-parse", f"{source}^{{tree}}"), "prerelease": True,
                    "sourceSha": source, "repository": client.repository,
                    "workflowRef": f"{client.repository}/.github/workflows/nightly.yml@refs/heads/dev"}
        for key, value in expected.items():
            require(type(manifest.get(key)) is type(value) and manifest[key] == value,
                    f"Nightly history manifest mismatch: {tag} {key}")
        code = manifest.get("versionCode")
        require(type(code) is int and 1 <= code <= 2100000000, f"Invalid Android versionCode: {tag}")
        require(isinstance(manifest.get("version"), str) and manifest["version"].endswith("-nightly." + prefix),
                f"Nightly version does not match tag: {tag}")
        for key in ("runId", "runAttempt"):
            require(isinstance(manifest.get(key), str) and re.fullmatch(r"[1-9][0-9]*", manifest[key]) is not None,
                    f"invalid Nightly {key}: {tag}")
        run, _ = client.request(f"/repos/{client.repository}/actions/runs/{manifest['runId']}/attempts/{manifest['runAttempt']}")
        require(run.get("id") == int(manifest["runId"]) and run.get("run_attempt") == int(manifest["runAttempt"]) and
                run.get("head_sha") == source and run.get("head_branch") == "dev" and
                run.get("event") in ("schedule", "workflow_dispatch") and run.get("status") == "completed" and
                run.get("conclusion") == "success" and run.get("path") == ".github/workflows/nightly.yml" and
                run.get("repository", {}).get("full_name") == client.repository and
                run.get("head_repository", {}).get("full_name") == client.repository,
                f"Nightly history lacks a successful matching dev run: {tag}")
        packages = manifest.get("packages")
        require(isinstance(packages, list) and all(isinstance(item, dict) for item in packages),
                f"invalid Nightly package manifest: {tag}")
        targets = [item.get("target") for item in packages]
        require(all(isinstance(target, str) for target in targets) and len(targets) == len(set(targets)) and
                {"android-mobile", "android-tv"} <= set(targets) <= {"android-mobile", "android-tv", "windows-portable"},
                f"incomplete or unsupported Nightly target set: {tag}")
        require(("windows-portable" in targets) == bool(manifest.get("windowsInventorySha256")),
                "Nightly Windows configuration differs from historical target set")
        expected_names = {"build-info.json", "SHA256SUMS.txt"}
        for package in packages:
            target = package["target"]
            name = nightly_filename(tag, target)
            require(package.get("file") == name and name in by_name and
                    isinstance(package.get("sha256"), str) and re.fullmatch(r"[0-9a-f]{64}", package["sha256"]) is not None,
                    f"invalid or missing Nightly package asset: {tag} {target}")
            asset = by_name[name]
            if target == "windows-portable":
                validate_nightly_windows_entry(manifest, package, asset["size"])
            else:
                receipt = package.get("signature")
                cert = manifest.get("androidCertificateSha256")
                require(isinstance(receipt, dict) and receipt.get("target") == target and
                        receipt.get("sha256") == package["sha256"] and bool(receipt.get("verification")) and
                        isinstance(cert, str) and re.fullmatch(r"[0-9a-f]{64}", cert) and
                        receipt.get("certificate_sha256") == [cert],
                        f"Nightly package is missing matching signature evidence: {tag} {target}")
            # GitHub supplies a SHA-256 digest for current release assets. Do not
            # redownload every historical APK during each version check.
            if asset.get("digest") is not None:
                require(asset["digest"] == "sha256:" + package["sha256"],
                        f"Nightly package checksum mismatch: {tag} {target}")
            else:
                client.download_asset(asset, directory / name)
                require(digest(directory / name) == package["sha256"], f"Nightly package checksum mismatch: {tag} {target}")
                if target == "windows-portable":
                    extract_portable(directory / name, directory / "portable")
                    validate_portable_tree(directory / "portable", "nightly")
            expected_names.add(name)
        sums = {item["file"]: item["sha256"] for item in packages}
        require(("windowsSources" in manifest) == ("windows-portable" in targets), "Windows source set mismatch")
        if "windowsSources" in manifest:
            name = windows_sources_name(tag)
            sources = manifest["windowsSources"]
            require(name in by_name and sources["file"] == name and sources["size_bytes"] == by_name[name]["size"]
                    and re.fullmatch(r"[0-9a-f]{64}", sources["sha256"]), "Invalid Windows sources")
            if by_name[name].get("digest"):
                require(by_name[name]["digest"] == "sha256:" + sources["sha256"], "Windows source checksum mismatch")
            else:
                client.download_asset(by_name[name], directory / name)
                require(digest(directory / name) == sources["sha256"], "Windows source checksum mismatch")
            expected_names.add(name)
            sums[name] = sources["sha256"]
        require(set(by_name) == expected_names, f"Nightly assets do not match trusted manifest: {tag}")
        client.download_asset(by_name["SHA256SUMS.txt"], directory / "SHA256SUMS.txt")
        sums["build-info.json"] = digest(directory / "build-info.json")
        expected_sums = "".join(f"{sums[name]}  {name}\n" for name in sorted(sums))
        require((directory / "SHA256SUMS.txt").read_text(encoding="utf-8") == expected_sums,
                f"Nightly SHA256SUMS does not match assets: {tag}")
    return manifest


def official_history(client: GitHub, releases: list[dict]) -> list[tuple[str, bytes]]:
    previous = []
    seen = set()
    nightly_numbers = set()
    for release in releases:
        tag = release.get("tag_name")
        require(isinstance(tag, str), "historical release tag must be a string")
        require(tag not in seen, f"duplicate historical release tag: {tag}")
        seen.add(tag)
    for release in releases:
        tag = release["tag_name"]
        if nightly_commit(tag) is not None:
            number = validate_nightly_release(client, release)["versionCode"]
            require(number not in nightly_numbers, f"duplicate Nightly Android versionCode: {number}")
            nightly_numbers.add(number)
            continue
        require(TAG.fullmatch(tag) is not None,
                f"an existing release has an unsupported tag; migrate its version evidence first: {tag}")
        require(client.tag_commit(tag) == source_commit(tag), f"official historical tag changed since checkout: {tag}")
        try:
            catalog = git("show", f"refs/tags/{tag}:gradle/libs.versions.toml").encode("utf-8")
            version_values(catalog)
        except (subprocess.CalledProcessError, KeyError, ValueError) as error:
            raise ValueError(f"official release history is missing valid version evidence: {tag}: {error}") from None
        previous.append((tag, catalog))
    return previous


def last_published_stable(releases: list[dict]) -> str | None:
    stable = []
    for release in releases:
        match = TAG.fullmatch(release["tag_name"])
        if match and match.group(4) is None and not release["draft"] and not release["prerelease"]:
            stable.append((release["published_at"], release["tag_name"]))
    return max(stable)[1] if stable else None


def recheck_official_release(client: GitHub, manifest: dict) -> str | None:
    require(manifest.get("repository") == client.repository, "final repository does not match release token")
    require(isinstance(manifest.get("tag"), str) and TAG.fullmatch(manifest["tag"]) is not None, "invalid final tag")
    source = source_commit(manifest["tag"])
    require(source == manifest.get("sourceSha") == git("rev-parse", "HEAD"), "final source does not match tag and checkout")
    require(client.tag_commit(manifest["tag"]) == source, "final remote tag does not match source and checkout")
    require_dev_source(source)
    # The early gate uses a read token, so only this controlled writing stage
    # can establish complete draft visibility. Re-fetch every page now, after
    # proving the effective token's permission, and recompute official ordering.
    client.require_draft_visibility(manifest["tag"], source)
    releases = client.releases()
    check_android_signers("official", releases)
    previous = official_history(client, releases)
    catalog = git("show", f"{source}:gradle/libs.versions.toml").encode("utf-8")
    checked = validate_version(manifest["tag"], catalog, previous)
    for key in ("tag", "version", "versionCode", "prerelease", "channel"):
        require(type(manifest.get(key)) is type(checked[key]) and manifest[key] == checked[key],
                f"final release manifest does not match freshly checked source: {key}")
    return last_published_stable(releases)


def gate(output: Path) -> None:
    require(os.environ.get("GITHUB_EVENT_NAME") == "push", "release requires a tag push")
    require(os.environ.get("GITHUB_REF_TYPE") == "tag", "release requires a tag ref")
    require(os.environ.get("REF_PROTECTED") == "true", "release tag must be protected")
    require(os.environ.get("WINDOWS_DISTRIBUTION_APPROVED") == "true",
            "Windows distribution approval is required")
    tag = os.environ["GITHUB_REF_NAME"]
    require(TAG.fullmatch(tag) is not None, "invalid release tag")
    require(os.environ["GITHUB_WORKFLOW_REF"] ==
            f"{os.environ['GITHUB_REPOSITORY']}/.github/workflows/release.yml@refs/tags/{tag}",
            "unexpected official release workflow source")
    commit = git("rev-parse", "HEAD")
    require(SHA.fullmatch(commit) is not None, "invalid commit SHA")
    require(git("rev-parse", f"refs/tags/{tag}^{{commit}}") == commit,
            "checkout must match the pushed tag")
    require_dev_source(commit)
    client = GitHub()
    require(client.tag_commit(tag) == commit, "pushed tag changed before authorization")
    releases = client.releases()
    check_android_signers("official", releases)
    previous = official_history(client, releases)
    manifest = validate_version(tag, Path("gradle/libs.versions.toml").read_bytes(), previous)
    manifest.update({"schema_version": 1, "sourceSha": commit, "repository": os.environ["GITHUB_REPOSITORY"],
                     "sourceTree": git("rev-parse", "HEAD^{tree}"),
                     "runId": os.environ["GITHUB_RUN_ID"], "runAttempt": os.environ["GITHUB_RUN_ATTEMPT"],
                     "workflowRef": os.environ["GITHUB_WORKFLOW_REF"],
                     "historyVisibility": "preliminary-read-only",
                     "verificationWorkflow": ".github/workflows/_verify.yml",
                     "packagingWorkflow": ".github/workflows/_package.yml"})
    output.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as stream:
        stream.write(f"sha={commit}\nchannel={manifest['channel']}\n")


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
            require(all(part.casefold() != "data" for part in path.parts), "portable archive must not include user data/")
            name = entry.filename.rstrip("/").casefold()
            require(name not in names, "duplicate portable archive path")
            names.add(name)
        source.extractall(destination)


def official_channel(manifest: dict) -> str:
    if "tag" in manifest:
        match = TAG.fullmatch(manifest["tag"])
        require(match is not None, "invalid official tag")
        channel = "preview" if match.group(4) is not None else "stable"
        require(manifest.get("channel", channel) == channel, "official manifest channel does not match tag")
        return channel
    require(manifest.get("channel") in ("preview", "stable"), "missing official package channel")
    return manifest["channel"]


def validate_portable_tree(directory: Path, channel: str) -> None:
    require(channel in ("preview", "stable", "nightly"), "invalid portable channel")
    files = list(directory.rglob("*"))
    require(all(not item.is_symlink() for item in files), "portable must not contain symlinks")
    require(all(item.name.casefold() != "data" for item in files), "portable must not include user data/")
    launchers = [item for item in files if item.name.casefold() == "me.paxton.yanamix.exe" and item.is_file()]
    require(len(launchers) == 1, "portable must contain exactly one me.paxton.yanamix.exe launcher")
    markers = [item for item in files if item.name.casefold() == "portable.json"]
    marker = launchers[0].parent / "portable.json"
    require(markers == [marker] and marker.is_file(), "portable.json must be beside the portable EXE")
    value = json.loads(marker.read_text(encoding="utf-8"))
    require(isinstance(value, dict) and set(value) == {"schema_version", "channel"} and
            type(value.get("schema_version")) is int and value["schema_version"] == 1 and value.get("channel") == channel,
            "portable.json does not match trusted package channel")


def prepare(artifacts: Path, staging: Path, manifest_path: Path) -> None:
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    channel = official_channel(manifest)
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
            validate_portable_tree(destination / "portable", channel)
    shutil.copyfile(manifest_path, staging / "release-manifest.json")


def validate_input_info(metadata: dict, target: str, payload: Path, manifest: dict) -> None:
    expected = {"schema_version": 1, "target": target, "variant": "release", "official": True,
                "channel": official_channel(manifest),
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
    manifest_path = staging / "release-manifest.json"
    if manifest_path.exists():
        validate_portable_tree(source, official_channel(json.loads(manifest_path.read_text(encoding="utf-8"))))
    with zipfile.ZipFile(directory / "signed.zip", "w", compression=zipfile.ZIP_DEFLATED) as output:
        for path in sorted(source.rglob("*")):
            require(not path.is_symlink(), "portable signing output must not contain symlinks")
            output.write(path, path.relative_to(source).as_posix())


def finalize(staging: Path, output: Path) -> None:
    manifest = json.loads((staging / "release-manifest.json").read_text(encoding="utf-8"))
    manifest["channel"] = official_channel(manifest)
    collect_signed(staging, output, manifest, TARGETS)


def collect_signed(staging: Path, output: Path, manifest: dict, targets: dict[str, str]) -> None:
    packages = collect_signed_packages(staging, output, manifest, targets)
    write_final_manifest(output, manifest, packages)


def collect_signed_packages(staging: Path, output: Path, manifest: dict, targets: dict[str, str]) -> list[dict]:
    require(not output.exists(), "final output directory already exists")
    output.mkdir(parents=True)
    packages = []
    for target, extension in targets.items():
        directory = staging / target
        signed = directory / ("signed" + extension)
        receipt = json.loads((directory / "signature-verified.json").read_text(encoding="utf-8"))
        require(receipt.get("target") == target and receipt.get("sha256") == digest(signed),
                f"signature verification receipt does not match {target}")
        require(bool(receipt.get("verification")) and isinstance(receipt.get("certificate_sha256"), list) and
                bool(receipt["certificate_sha256"]) and all(re.fullmatch(r"[0-9a-f]{64}", fingerprint)
                                                           for fingerprint in receipt["certificate_sha256"]),
                "signature receipt must record verification and public certificate fingerprints")
        if manifest["channel"] == "nightly":
            require(receipt["certificate_sha256"] == [manifest["androidCertificateSha256"]],
                    "Nightly certificate fingerprint mismatch")
        if target == "windows-portable":
            with tempfile.TemporaryDirectory(prefix="yanamix-signed-portable-") as temporary:
                extract_portable(signed, Path(temporary))
                validate_portable_tree(Path(temporary), manifest["channel"])
        name = f"Yanamix-{manifest['tag']}-{target}{extension}"
        shutil.copyfile(signed, output / name)
        packages.append({"target": target, "file": name, "sha256": digest(output / name),
                         "signature": receipt,
                         "unsignedBuildInfo": json.loads((directory / "input-build-info.json").read_text(encoding="utf-8"))})
    return packages


def write_final_manifest(output: Path, manifest: dict, packages: list[dict]) -> None:
    manifest.update({"schema_version": 1, "official": manifest["channel"] != "nightly",
                     "releaseState": "draft", "packages": packages})
    (output / "build-info.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    # Sort filenames as strings on both Windows and Linux. WindowsPath's own
    # case-insensitive ordering otherwise disagrees with the draft verifier.
    files = sorted(output.iterdir(), key=lambda item: item.name)
    (output / "SHA256SUMS.txt").write_text("".join(f"{digest(item)}  {item.name}\n" for item in files), encoding="utf-8")


def draft(directory: Path) -> None:
    require(os.environ.get("GITHUB_EVENT_NAME") == "push" and os.environ.get("GITHUB_REF_TYPE") == "tag",
            "release draft requires a tag push")
    require(os.environ.get("REF_PROTECTED") == "true", "release tag must be protected")
    require(os.environ.get("WINDOWS_DISTRIBUTION_APPROVED") == "true", "Windows distribution approval is required")
    manifest = json.loads((directory / "build-info.json").read_text(encoding="utf-8"))
    require(manifest.get("official") is True and manifest.get("releaseState") == "draft", "invalid final build info")
    require(manifest["sourceSha"] == git("rev-parse", "HEAD"), "final artifact source does not match checkout")
    require(manifest.get("sourceTree") == git("rev-parse", "HEAD^{tree}"), "final source tree mismatch")
    require(manifest["runId"] == os.environ["GITHUB_RUN_ID"] and
            manifest["runAttempt"] == os.environ["GITHUB_RUN_ATTEMPT"], "artifact belongs to a different run")
    require(manifest.get("repository") == os.environ["GITHUB_REPOSITORY"] and
            manifest.get("workflowRef") == os.environ["GITHUB_WORKFLOW_REF"], "artifact belongs to a different release workflow")
    require(TAG.fullmatch(manifest["tag"]) is not None, "invalid final tag")
    require(manifest["tag"] == os.environ.get("GITHUB_REF_NAME"), "final tag does not match pushed ref")
    require(len(manifest["packages"]) == len(TARGETS) and
            {item["target"] for item in manifest["packages"]} == set(TARGETS), "incomplete signed target set")
    for item in manifest["packages"]:
        require(item["file"] == f"Yanamix-{manifest['tag']}-{item['target']}{TARGETS[item['target']]}",
                "unexpected final package filename")
    expected = {item["file"] for item in manifest["packages"]} | {"build-info.json", "SHA256SUMS.txt"}
    require({item.name for item in directory.iterdir()} == expected, "unexpected final files")
    require(all(item.is_file() and not item.is_symlink() for item in directory.iterdir()),
            "final release assets must be regular files")
    for item in manifest["packages"]:
        require(digest(directory / item["file"]) == item["sha256"], "final package checksum mismatch")
        receipt = item.get("signature", {})
        require(receipt.get("target") == item["target"] and receipt.get("sha256") == item["sha256"] and
                bool(receipt.get("verification")) and isinstance(receipt.get("certificate_sha256"), list) and
                bool(receipt["certificate_sha256"]) and all(isinstance(value, str) and re.fullmatch(r"[0-9a-f]{64}", value)
                                                          for value in receipt["certificate_sha256"]),
                "final package signature evidence mismatch")
        key = "ANDROID_CERT_SHA256" if item["target"].startswith("android-") else "WINDOWS_CERT_SHA256"
        require(receipt["certificate_sha256"] == [os.environ.get(key, "").lower()],
                f"final package does not match the expected {key}")
        if item["target"] == "windows-portable":
            with tempfile.TemporaryDirectory(prefix="yanamix-final-portable-") as temporary:
                extract_portable(directory / item["file"], Path(temporary))
                validate_portable_tree(Path(temporary), official_channel(manifest))
    expected_sums = "".join(f"{digest(directory / name)}  {name}\n" for name in sorted(expected - {"SHA256SUMS.txt"}))
    require((directory / "SHA256SUMS.txt").read_text(encoding="utf-8") == expected_sums,
            "final SHA256SUMS does not match release assets")
    client = GitHub()
    previous = recheck_official_release(client, manifest)
    body = ("Signed candidate for manual review. Verify checksums, certificate fingerprints, regression "
            "results, installation compatibility and redistribution materials before publishing.")
    if previous:
        notes, _ = client.request(f"/repos/{client.repository}/releases/generate-notes", method="POST", data={
            "tag_name": manifest["tag"], "target_commitish": manifest["sourceSha"], "previous_tag_name": previous,
        })
        require(isinstance(notes.get("body"), str), "Official release notes unavailable")
        body += "\n\n" + notes["body"]
    else:
        body += f"\n\nFirst official series · [source history](https://github.com/{client.repository}/commits/{manifest['sourceSha']})"
    release, _ = client.request(f"/repos/{client.repository}/releases", method="POST", data={
        "tag_name": manifest["tag"], "target_commitish": manifest["sourceSha"],
        "name": "Yanamix " + manifest["tag"], "draft": True,
        "prerelease": manifest["prerelease"], "make_latest": "false", "body": body,
    })
    require(release.get("draft") is True and release.get("tag_name") == manifest["tag"] and
            release.get("prerelease") is manifest["prerelease"], "Unexpected official draft identity")
    upload_assets(client, release, directory)
    print("Created draft release; manual review and publication are required.")


def upload_assets(client: GitHub, release: dict, directory: Path) -> None:
    """Only the final write job may upload signed assets. Never overwrite files."""
    require(release.get("draft") is True, "Asset upload requires a draft")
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
            with urllib.request.build_opener(NoRedirect()).open(request) as response:
                uploaded = json.load(response)
            require(uploaded.get("state") == "uploaded" and uploaded.get("size") == item.stat().st_size,
                    "release asset upload incomplete")
        except urllib.error.HTTPError as error:
            raise RuntimeError(f"draft asset upload failed with HTTP {error.code}; draft remains unpublished") from None
    verify_uploaded_assets(client, release, directory)


def verify_uploaded_assets(client: GitHub, release: dict, directory: Path) -> None:
    expected = {path.name: path for path in directory.iterdir()}
    assets = client.release_assets(release)
    require(len(assets) == len(expected) and {a.get("name") for a in assets} == set(expected),
            "Release contains missing, duplicate or unexpected assets")
    for asset in assets:
        path = expected[asset["name"]]
        require(asset.get("state") == "uploaded" and asset.get("size") == path.stat().st_size and
                asset.get("digest") == "sha256:" + digest(path), "Remote release asset digest mismatch")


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
