"""Inspect the final Windows Nightly ZIP before any downloadable upload."""

import argparse
import csv
import hashlib
import json
import os
from pathlib import Path
import re
import tempfile
import zipfile

from package_artifacts import read_versions, require
from windows_inventory import build_inventory
from windows_nightly import inspect_portable


TARGET = "windows-portable"
APPROVAL = "NIGHTLY_WINDOWS_X64_APPROVED_SHA256"
MATERIALS = Path(__file__).resolve().parents[2] / "packaging/windows-nightly"
UNSIGNED = {"status": "unsigned", "scope": "application-launcher"}


def approval():
    value = os.environ.get(APPROVAL, "").lower()
    require(not value or re.fullmatch(r"[0-9a-f]{64}", value), f"Invalid {APPROVAL}")
    return value


def materials():
    # Explicit content list. A local addition in the packaging tree must not leak into a public ZIP.
    checksums = MATERIALS / "licenses/materials.sha256"
    yield "Yanamix/licenses/materials.sha256", checksums
    names = set()
    for line in checksums.read_text(encoding="utf-8").splitlines():
        digest, name = line.split("  ", 1)
        require(re.fullmatch(r"(?:THIRD-PARTY\.txt|licenses/(?:player/|graphics/)?[A-Za-z0-9_-][A-Za-z0-9_.-]*\.(?:txt|tsv|json|pdf))", name)
                and name not in names, "Invalid distributor material path")
        names.add(name)
        path = MATERIALS / name
        require(path.is_file() and not path.is_symlink() and path.stat().st_size, f"Missing distributor material: {name}")
        require(hashlib.sha256(path.read_bytes()).hexdigest() == digest, f"Modified distributor material: {name}")
        yield "Yanamix/" + name, path
    require({"THIRD-PARTY.txt", "licenses/JVM-components.tsv", "licenses/graphics/SOURCES.txt",
             "licenses/player/DLLs.tsv", "licenses/player/MSYS2.tsv", "licenses/sources.json",
             "licenses/SOURCES-AND-REPLACEMENT.txt", "licenses/MiSans-agreement.pdf",
             "licenses/Apache-2.0.txt", "licenses/LGPL-2.1.txt"} <= names, "Incomplete distributor material list")


def add_materials(archive):
    for name, path in materials():
        archive.write(path, name)


def unmapped_components(inventory):
    """Surface drift against the reviewed Maven artifacts, including repacked Skiko."""
    with (MATERIALS / "licenses/JVM-components.tsv").open(encoding="utf-8", newline="") as stream:
        rows = list(csv.DictReader(stream, delimiter="\t"))
    jars = {j["sha256"]: j["path"] for j in inventory["jars"]
            if j["classification"] != "first_party" and j["path"].startswith("app/")}
    missing = []
    for row in rows:
        if row["Packaging"] == "exact":
            if jars.pop(row["Original JAR SHA-256"], None) is None:
                missing.append(row["Maven coordinate"])
        else:
            # Compose extracts the native files and rewrites the residual JAR.
            _, artifact, version = row["Maven coordinate"].split(":")
            require(artifact == "skiko-awt-runtime-windows-x64" and row["Packaging"] == "split-native",
                    "Unknown Maven packaging transformation")
            name = inventory["portable"]["skiko_jar"]
            if not Path(name).name.startswith(f"{artifact}-{version}-"):
                missing.append(row["Maven coordinate"])
            else:
                jars = {digest: path for digest, path in jars.items() if path != name}
    return sorted([*missing, *jars.values()])


def review(archive, versions, *, approved=None):
    """An inventory is evidence for the maintainer, never automatic legal approval."""
    facts = inspect_portable(archive, "x64", versions)
    with zipfile.ZipFile(archive) as source, tempfile.TemporaryDirectory(prefix="ymx-review-") as tmp:
        for name, path in materials():
            require(name in source.namelist() and source.read(name) == path.read_bytes(),
                    f"Missing or altered distributor material: {name}")
        # inspect_portable rejects aliases, traversal, symlinks and non-regular files.
        source.extractall(tmp)
        inventory = build_inventory(Path(tmp) / "Yanamix")
    runtime = inventory["runtime"]
    require(runtime["declared_modules_available"] and runtime["legal_files"] and not runtime["modules_missing_legal"],
            "Missing bundled Java legal materials")
    if approved is not None:
        require(bool(approved) and approved == inventory["inventory_sha256"],
                "Windows Nightly inventory does not match distribution approval")
    inventory["portable"] = facts
    inventory["unmapped_components"] = unmapped_components(inventory)
    return inventory


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--directory", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--upload", action="store_true")
    args = parser.parse_args()
    from release_tools import read_package
    archive, info = read_package(args.directory, TARGET)
    require(info["target"] == TARGET and info["channel"] == info["variant"] == "nightly"
            and info["official"] is False and info["signature"] == UNSIGNED, "Wrong Windows Nightly input")
    report = review(archive, read_versions(Path.cwd()))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("x", encoding="utf-8", newline="\n") as stream:
        json.dump(report, stream, indent=2, sort_keys=True)
        stream.write("\n")
    fingerprint = report["inventory_sha256"]
    print(f"Windows x64 inventory SHA-256: {fingerprint}")
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
            summary.write(f"### Unsigned Windows x64 Nightly · inventory only\n\n`{fingerprint}`\n\n")
            summary.write(f"JARs without detected license material: {report['summary']['jars_without_license_material_count']}. "
                          "Review notices, corresponding source and replacement materials before approval.\n")
            summary.write(f"Maven inventory differences: {len(report['unmapped_components'])}.\n")
    if args.upload:
        require(not report["unmapped_components"], "Update the Maven component inventory before distribution")
        require(os.environ.get("NIGHTLY_RELEASE_ENABLED") == "true" and approval() == fingerprint,
                "Windows Nightly distribution disabled or inventory changed")
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
            output.write("approved=true\n")


if __name__ == "__main__":
    main()
