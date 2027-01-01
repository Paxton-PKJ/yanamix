#!/usr/bin/env python3
"""Read-only Windows app-image redistribution inventory (Python 3.11+).

Usage: python tools/ci/windows_inventory.py --image EXE_DIRECTORY --output NEW.json
The output is evidence for human review, never a redistribution approval. No
package code is executed. Paths are relative to the image; portable data/ is
excluded by the portable storage contract. No arbitrary config/log text is read.

inventory_sha256 hashes canonical, uncompressed dependency entries, embedded
native files/materials, external materials and every runtime file. ZIP order,
timestamps, compression and Compose's generated JAR hash suffix are ignored.
First-party classes/generated string tables/module metadata are excluded from
the fingerprint, but ALL other resources (including fonts, shaders and JNI) are
retained conservatively, even inside first-party JARs. This is a namespace
heuristic, not proof of ownership; relocated third-party classes in the project's
own namespace require human source review. Full JAR hashes remain in the report.
"""

from __future__ import annotations

import argparse
import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import re
import struct
import sys
from typing import BinaryIO
import zipfile


class InventoryError(ValueError):
    """An image could not be inventoried completely; messages contain no host paths."""


_MATERIAL = re.compile(r"^(?:licen[cs]e|copying|notice|copyright|authors|third[-_ ]party)(?:$|[._ -])", re.I)
_TOKEN = re.compile(r"[A-Za-z0-9][A-Za-z0-9._+()-]*\Z")
_JAR_SUFFIX = re.compile(r"-[a-fA-F0-9]{16,64}(?=\.jar(?:!|$))")
_OWN_CLASSES = ("me/paxton/yanamix/", "yanamix/")
_ARCHITECTURES = {0x14C: "x86", 0x8664: "x64", 0xAA64: "arm64"}


def _digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _stream_digest(stream: BinaryIO) -> str:
    digest = hashlib.sha256()
    while chunk := stream.read(1024 * 1024):
        digest.update(chunk)
    return digest.hexdigest()


def _canonical(value: object) -> bytes:
    return json.dumps(value, sort_keys=True, ensure_ascii=True, separators=(",", ":")).encode("utf-8")


def _safe_path(name: str) -> str:
    # Archive member names must not smuggle machine paths into the report.
    name = name.replace("\\", "/")
    path = PurePosixPath(name)
    if path.is_absolute() or ".." in path.parts or ":" in name or any(ord(c) < 32 for c in name):
        raise InventoryError("unsafe package-relative path")
    return path.as_posix()


def _logical_path(path: str) -> str:
    return "/".join(_JAR_SUFFIX.sub("", part) for part in path.split("/"))


def _is_material(path: str) -> bool:
    parts = PurePosixPath(path).parts
    return bool(parts and (_MATERIAL.match(parts[-1]) or any(
        part.lower() in {"legal", "license", "licenses", "licence", "licences", "notices"}
        for part in parts[:-1]
    )))


def _native(path: str) -> bool:
    name = PurePosixPath(path).name.lower()
    return name.endswith((".dll", ".dylib", ".jnilib", ".so")) or ".so." in name


def _own_class(path: str) -> bool:
    # Multi-release JARs use the same namespace below META-INF/versions/N/.
    path = re.sub(r"^META-INF/versions/[0-9]+/", "", path)
    return path.endswith(".class") and path.startswith(_OWN_CLASSES)


def _excluded_first_party_entry(path: str) -> bool:
    if _native(path) or _is_material(path):
        return False
    return (_own_class(path) or path.upper() == "META-INF/MANIFEST.MF"
            or (path.startswith("META-INF/") and path.endswith(".kotlin_module"))
            or (path.startswith("composeResources/yanamix.") and path.endswith(".cvr")))


def _pe_metadata(data: bytes) -> dict:
    """Read PE machine and fixed VERSIONINFO values; never load the DLL."""
    result: dict = {"architecture": "unknown", "version_sources": []}
    if data[:2] != b"MZ":
        return result
    try:
        pe = struct.unpack_from("<I", data, 0x3C)[0]
        if data[pe:pe + 4] != b"PE\0\0":
            return result
        machine, section_count = struct.unpack_from("<HH", data, pe + 4)
        result["architecture"] = _ARCHITECTURES.get(machine, f"pe-machine-{machine:04x}")
        optional_size = struct.unpack_from("<H", data, pe + 20)[0]
        optional = pe + 24
        magic = struct.unpack_from("<H", data, optional)[0]
        if magic not in (0x10B, 0x20B):
            return result
        directories = optional + (96 if magic == 0x10B else 112)
        resource_rva, resource_size = struct.unpack_from("<II", data, directories + 16)
        sections = optional + optional_size

        def offset(rva: int) -> int:
            for number in range(section_count):
                header = sections + number * 40
                virtual_size, address, raw_size, raw_offset = struct.unpack_from("<IIII", data, header + 8)
                if address <= rva < address + max(virtual_size, raw_size):
                    return raw_offset + rva - address
            raise ValueError("unmapped RVA")

        if not resource_rva or not resource_size:
            return result
        resource = offset(resource_rva)

        def entries(relative: int) -> list[tuple[int, int]]:
            named, ids = struct.unpack_from("<HH", data, resource + relative + 12)
            return [struct.unpack_from("<II", data, resource + relative + 16 + index * 8)
                    for index in range(named + ids)]

        # PE resources have type/name/language directory levels. Select RT_VERSION.
        for kind, target in entries(0):
            if kind != 16 or not target & 0x80000000:
                continue
            for _, name_target in entries(target & 0x7FFFFFFF):
                if not name_target & 0x80000000:
                    continue
                for _, language_target in entries(name_target & 0x7FFFFFFF):
                    if language_target & 0x80000000:
                        continue
                    value_rva, size = struct.unpack_from("<II", data, resource + language_target)
                    value_offset = offset(value_rva)
                    value = data[value_offset:value_offset + size]
                    key = "VS_VERSION_INFO\0".encode("utf-16le")
                    if value[6:6 + len(key)] != key:
                        continue
                    fixed = (6 + len(key) + 3) & ~3
                    fields = struct.unpack_from("<13I", value, fixed)
                    if fields[0] != 0xFEEF04BD:
                        continue

                    def version(ms: int, ls: int) -> str:
                        return ".".join(str(part) for part in (ms >> 16, ms & 0xFFFF, ls >> 16, ls & 0xFFFF))

                    source = {"kind": "pe_version_resource", "file_version": version(fields[2], fields[3]),
                              "product_version": version(fields[4], fields[5])}
                    if source not in result["version_sources"]:
                        result["version_sources"].append(source)
    except (struct.error, ValueError, IndexError):
        # A DLL is still fully hashed; unavailable PE metadata is explicit.
        result["pe_metadata_status"] = "unreadable_or_unsupported"
    return result


def _version_sources(archive: zipfile.ZipFile, infos: list[zipfile.ZipInfo]) -> list[dict]:
    sources = []
    for info in infos:
        path = _safe_path(info.filename)
        if path.upper() == "META-INF/MANIFEST.MF":
            text = archive.read(info).decode("utf-8", errors="replace")
            # Manifest continuation lines, but only expose version tokens.
            text = re.sub(r"\r?\n ", "", text)
            versions = {}
            for line in text.splitlines():
                key, sep, value = line.partition(": ")
                if sep and key in {"Implementation-Version", "Bundle-Version", "Specification-Version"} and _TOKEN.fullmatch(value):
                    versions[key] = value
            if versions:
                sources.append({"kind": "jar_manifest", "path": path, "values": versions})
        elif path.startswith("META-INF/maven/") and path.endswith("/pom.properties"):
            properties = {}
            for line in archive.read(info).decode("utf-8", errors="replace").splitlines():
                key, sep, value = line.partition("=")
                if sep and key.strip() in {"groupId", "artifactId", "version"} and _TOKEN.fullmatch(value.strip()):
                    properties[key.strip()] = value.strip()
            if properties:
                sources.append({"kind": "maven_pom_properties", "path": path, "values": properties})
    return sources


def _files(image: Path) -> list[tuple[str, Path]]:
    found = []

    def walk_error(error: OSError) -> None:
        raise error

    for directory, dirs, names in os.walk(image, followlinks=False, onerror=walk_error):
        base = Path(directory)
        # ADR 429a9415: EXE/data is user data, never part of a release inventory.
        if base == image:
            dirs[:] = [name for name in dirs if name.casefold() != "data"]
        for name in dirs + names:
            path = base / name
            if path.is_symlink() or not path.resolve().is_relative_to(image):
                raise InventoryError("linked paths are not supported in app images")
        for name in names:
            path = base / name
            found.append((_safe_path(path.relative_to(image).as_posix()), path))
    return sorted(found)


def build_inventory(image: Path) -> dict:
    """Inventory an EXE-directory app image; raise InventoryError if incomplete."""
    image = image.resolve()
    if not image.is_dir():
        raise InventoryError("app image directory does not exist")
    if not (image / "app").is_dir() or not any(p.is_file() for p in image.glob("*.exe")):
        raise InventoryError("expected an app-image directory containing app/ and a launcher EXE")
    jars: list[dict] = []
    natives: list[dict] = []
    materials: list[dict] = []
    runtime_files: list[dict] = []
    fingerprint_entries: list[dict] = []
    issues: list[dict] = []

    def include(path: str, digest: str, kind: str) -> None:
        fingerprint_entries.append({"path": _logical_path(path), "sha256": digest, "kind": kind})

    def scan_jar(source: Path | io.BytesIO, path: str, raw_digest: str) -> None:
        try:
            with zipfile.ZipFile(source) as archive:
                infos = sorted((info for info in archive.infolist() if not info.is_dir()), key=lambda info: info.filename)
                paths = [_safe_path(info.filename) for info in infos]
                if len(set(paths)) != len(paths):
                    raise InventoryError(f"duplicate archive entry: {path}")
                own_count = sum(_own_class(name) for name in paths)
                other_count = sum(name.endswith(".class") and not _own_class(name) and name != "module-info.class" for name in paths)
                classification = ("mixed" if other_count else "first_party") if own_count else "third_party_or_unknown"
                versions = _version_sources(archive, infos)
                jar = {"path": path, "sha256": raw_digest, "classification": classification,
                       "first_party_class_count": own_count, "other_class_count": other_count,
                       "version_sources": versions, "license_materials": [], "review_entry_count": 0}
                review_entries = []
                for info, name in zip(infos, paths):
                    location = f"{path}!/{name}"
                    embedded_archive = name.lower().endswith((".jar", ".zip"))
                    native = _native(name)
                    material = _is_material(name)
                    retain = not own_count or not _excluded_first_party_entry(name)
                    if not (retain or native or material or embedded_archive):
                        continue
                    if native or embedded_archive:
                        data = archive.read(info)
                        digest = _digest(data)
                    else:
                        with archive.open(info) as stream:
                            digest = _stream_digest(stream)
                    if material:
                        jar["license_materials"].append({"path": name, "sha256": digest})
                    if native:
                        metadata = _pe_metadata(data)
                        metadata["version_sources"].extend({"kind": "containing_jar", "jar_path": path, "evidence": item} for item in versions)
                        natives.append({"path": location, "sha256": digest, "embedded": True, **metadata})
                    if embedded_archive:
                        # Recurse instead of hashing ZIP bytes: nested timestamps are irrelevant.
                        scan_jar(io.BytesIO(data), location, digest)
                    elif retain:
                        review_entries.append({"path": name, "sha256": digest})
                jar["review_entry_count"] = len(review_entries)
                jar["review_content_sha256"] = _digest(_canonical(review_entries))
                # No empty first-party JAR record in the fingerprint: adding or
                # changing an app-only module must not invalidate dependency review.
                if review_entries or not own_count:
                    include(path, jar["review_content_sha256"], "jar_content")
                if not jar["license_materials"]:
                    issues.append({"kind": "jar_license_material_not_found", "path": path})
                jars.append(jar)
        except (zipfile.BadZipFile, RuntimeError, NotImplementedError, OSError):
            raise InventoryError(f"unable to read archive completely: {path}") from None

    try:
        files = _files(image)
        for path, file in files:
            in_runtime = path.startswith("runtime/")
            material = _is_material(path)
            # Compose unpacks Skiko's ICU data and DLL checksum into app/.
            # Launcher config and jpackage metadata vary with application JAR names.
            external_resource = (path == "app/icudtl.dat" or
                                 (path.startswith("app/skiko-windows-") and path.endswith(".dll.sha256")))
            if not (in_runtime or material or _native(path) or external_resource or path.lower().endswith(".jar")):
                continue
            with file.open("rb") as stream:
                digest = _stream_digest(stream)
            record = {"path": path, "sha256": digest}
            if in_runtime:
                runtime_files.append(record)
                include(path, digest, "runtime_file")
            elif material:
                materials.append(record)
                include(path, digest, "external_license_material")
            elif external_resource and not _native(path):
                include(path, digest, "external_resource")
            if _native(path):
                natives.append({**record, "embedded": False, **_pe_metadata(file.read_bytes())})
                if not in_runtime and not material:
                    include(path, digest, "native_file")
            if path.lower().endswith(".jar"):
                scan_jar(file, path, digest)
        release = image / "runtime" / "release"
        release_info: dict = {"path": "runtime/release", "present": release.is_file(), "metadata": {}}
        if release.is_file():
            for line in release.read_text(encoding="utf-8").splitlines():
                key, sep, value = line.partition("=")
                value = value.strip().strip('"')
                if sep and key in {"JAVA_VERSION", "JAVA_RUNTIME_VERSION", "OS_ARCH", "OS_NAME"} and _TOKEN.fullmatch(value):
                    release_info["metadata"][key] = value
                elif sep and key == "MODULES" and all(_TOKEN.fullmatch(token) for token in value.split()):
                    release_info["metadata"][key] = sorted(value.split())
            release_info["sha256"] = next(item["sha256"] for item in runtime_files if item["path"] == "runtime/release")
        else:
            issues.append({"kind": "runtime_release_missing", "path": "runtime/release"})
        legal = [item for item in runtime_files if item["path"].startswith("runtime/legal/")]
        legal_modules = sorted({item["path"].split("/")[2] for item in legal if len(item["path"].split("/")) > 3})
        declared = release_info["metadata"].get("MODULES")
        if declared is None:
            issues.append({"kind": "runtime_declared_modules_unavailable", "path": "runtime/release"})
        missing_modules = sorted(set(declared or []) - set(legal_modules))
        for module in missing_modules:
            issues.append({"kind": "runtime_module_legal_missing", "path": f"runtime/legal/{module}"})
        if not legal:
            issues.append({"kind": "runtime_legal_missing", "path": "runtime/legal"})
    except OSError:
        raise InventoryError("unable to read app image completely") from None
    jars.sort(key=lambda item: item["path"])
    natives.sort(key=lambda item: item["path"])
    issues.sort(key=lambda item: (item["path"], item["kind"]))
    fingerprint_entries.sort(key=lambda item: (item["path"], item["kind"], item["sha256"]))
    summary = {"jar_count": len(jars), "first_party_jar_count": sum(j["classification"] == "first_party" for j in jars),
               "mixed_jar_count": sum(j["classification"] == "mixed" for j in jars),
               "third_party_or_unknown_jar_count": sum(j["classification"] == "third_party_or_unknown" for j in jars),
               "native_file_count": len(natives), "dll_count": sum(n["path"].lower().endswith(".dll") for n in natives),
               "embedded_native_file_count": sum(n["embedded"] for n in natives),
               "jar_license_material_count": sum(len(j["license_materials"]) for j in jars),
               "jars_without_license_material_count": sum(not j["license_materials"] for j in jars),
               "external_license_file_count": len(materials), "runtime_file_count": len(runtime_files),
               "runtime_legal_file_count": len(legal), "runtime_modules_missing_legal_count": len(missing_modules)}
    return {"schema_version": 1, "inventory_sha256": _digest(_canonical(fingerprint_entries)),
            "fingerprint_basis": "canonical dependency entries, retained first-party-JAR resources, native/runtime files and license materials; no ZIP timestamps or first-party class bytes",
            "review_status": "inventory_only_not_legal_approval", "excluded_user_data": ["data/"],
            "summary": summary, "jars": jars, "native_files": natives, "external_license_files": materials,
            "runtime": {"release": release_info, "files": runtime_files, "legal_files": legal,
                        "legal_modules": legal_modules, "declared_modules_available": declared is not None,
                        "modules_missing_legal": missing_modules}, "material_gaps": issues,
            "fingerprint_entries": fingerprint_entries}


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--image", type=Path, required=True, help="app-image directory containing the launcher EXE")
    parser.add_argument("--output", type=Path, required=True, help="new JSON file; existing files are never overwritten")
    args = parser.parse_args(argv)
    try:
        if args.output.exists():
            raise InventoryError("output already exists; choose a new output file")
        result = build_inventory(args.image)
        content = json.dumps(result, ensure_ascii=True, indent=2) + "\n"
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with args.output.open("x", encoding="utf-8", newline="\n") as stream:
            stream.write(content)
    except (InventoryError, OSError) as error:
        message = str(error) if isinstance(error, InventoryError) else "unable to create inventory output"
        print(f"Inventory error: {message}", file=sys.stderr)
        return 1
    print(json.dumps({"inventory_sha256": result["inventory_sha256"], "summary": result["summary"]}, sort_keys=True))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
