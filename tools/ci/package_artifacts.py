"""Validate generated packages and stage one flat artifact per target.

Python 3.11 standard library only. Android identity/signature verification uses
the installed Android SDK; Windows identity uses PowerShell's platform APIs.
This never downloads native inputs, installs the app or signs a package.

Artifact contract: package-<target>-<run_attempt> contains exactly one payload,
build-info.json (schema_version=1), and SHA256SUMS.txt. Checksums cover the
payload and build-info, never the checksum file itself. Release inputs are
unsigned; a signing workflow must inspect, sign and regenerate both sidecars.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tomllib
from typing import BinaryIO
import zipfile


TARGETS = ("windows-portable", "windows-msi", "android-mobile", "android-tv")
APPLICATION_IDS = {"android-mobile": "me.paxton.yanamix", "android-tv": "me.paxton.yanamix.tv"}
ELF_ABIS = {"armeabi-v7a": (1, 40), "arm64-v8a": (2, 183), "x86": (1, 3), "x86_64": (2, 62)}
LEGACY_NATIVE = re.compile(
    r"(?:lib)?(?:mpv[^/]*|yanamix_mpv|mediampv|placebo[^/]*|avcodec[^/]*|avformat[^/]*|"
    r"avutil[^/]*|avfilter[^/]*|avdevice[^/]*|postproc[^/]*|swresample[^/]*|swscale[^/]*)\.(?:dll|so)$", re.I)


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def exactly_one(paths: list[Path], description: str) -> Path:
    require(len(paths) == 1, f"Expected one {description}, found {len(paths)}: {paths}")
    return paths[0]


def read_versions(root: Path) -> dict:
    with (root / "gradle/libs.versions.toml").open("rb") as source:
        versions = tomllib.load(source)["versions"]
    require(bool(re.fullmatch(r"[0-9A-Za-z][0-9A-Za-z.+-]*", versions["yanamix-app"])), "Unsafe app version")
    require(int(versions["yanamix-android-versionCode"]) > 0, "Invalid Android versionCode")
    return versions


def pe_machine(source: BinaryIO) -> int:
    require(source.read(2) == b"MZ", "Missing PE DOS header")
    source.seek(0x3C)
    pointer = source.read(4)
    require(len(pointer) == 4, "Truncated PE header pointer")
    source.seek(struct.unpack("<I", pointer)[0])
    header = source.read(6)
    require(len(header) == 6 and header[:4] == b"PE\0\0", "Missing PE header")
    return struct.unpack("<H", header[4:])[0]


def validate_elf(header: bytes, abi: str) -> None:
    require(abi in ELF_ABIS, f"Unsupported Android ABI: {abi}")
    require(len(header) >= 20 and header[:4] == b"\x7fELF", f"Invalid ELF for {abi}")
    require(header[5] == 1, f"Expected little-endian ELF for {abi}")
    require((header[4], struct.unpack_from("<H", header, 18)[0]) == ELF_ABIS[abi], f"ELF machine does not match {abi}")


def safe_members(archive: zipfile.ZipFile) -> list[str]:
    names = archive.namelist()
    require(len(names) == len(set(names)), "Duplicate archive entries")
    for name in names:
        parts = name.replace("\\", "/").split("/")
        require(not name.startswith(("/", "\\")) and ".." not in parts and ":" not in name, f"Unsafe archive entry: {name}")
    return names


def inspect_windows_payload(image: Path, versions: dict) -> dict:
    exe = image / "me.paxton.yanamix.exe"
    require(exe.is_file(), f"Missing application launcher: {exe}")
    with exe.open("rb") as source:
        require(pe_machine(source) == 0x8664, "Launcher is not Windows x64")
    jvm = image / "runtime/bin/server/jvm.dll"
    require(jvm.is_file(), "Missing bundled Java runtime")
    with jvm.open("rb") as source:
        require(pe_machine(source) == 0x8664, "Java runtime is not Windows x64")
    cfg = image / "app/me.paxton.yanamix.cfg"
    require(cfg.is_file() and "app.mainclass=me.paxton.yanamix.MainKt" in cfg.read_text(encoding="utf-8"), "Launcher main class mismatch")
    files = [path for path in image.rglob("*") if path.is_file()]
    for path in files:
        require(not path.is_symlink(), f"Unexpected package symlink: {path}")
        require(not LEGACY_NATIVE.fullmatch(path.name), f"Standalone legacy player runtime: {path}")
        require(not path.name.lower().endswith((".so", ".dylib")), f"Unexpected non-Windows native file: {path}")
        require("video-player-backend-mpv" not in path.name.lower(), f"Classic backend is still packaged: {path}")
    runtime = exactly_one([p for p in files if "mediamp-mpv-runtime-windows-x64" in p.name and p.suffix == ".jar"], "MediaMP Windows x64 runtime JAR")
    require(runtime.name in cfg.read_text(encoding="utf-8"), "MediaMP runtime is not on the launcher classpath")
    # Compose may decorate jar names; bind the Maven version to a filename token.
    require(bool(re.search(r"(?:^|-)" + re.escape(versions["mediamp"]) + r"(?:-|\.jar$)", runtime.name)), "MediaMP runtime version differs from version catalog")
    with zipfile.ZipFile(runtime) as archive:
        names = safe_members(archive)
        dlls = [name for name in names if name.lower().endswith(".dll")]
        basenames = {name.rsplit("/", 1)[-1].lower() for name in dlls}
        require({"mediampv.dll", "libmpv-2.dll"} <= basenames, "Incomplete MediaMP native runtime")
        require(any(name.startswith("avcodec") for name in basenames), "MediaMP FFmpeg runtime is missing")
        require(not any(name.endswith((".so", ".dylib")) for name in names), "Non-Windows MediaMP runtime included")
        for name in dlls:
            with archive.open(name) as source:
                require(pe_machine(source) == 0x8664, f"MediaMP DLL is not x64: {name}")
    return {"application_id": "me.paxton.yanamix", "abis": ["windows-x64"],
            "player_backend": "mediamp-mpv", "mediamp_version": versions["mediamp"],
            "runtime_jar": runtime.relative_to(image).as_posix(), "runtime_jar_sha256": sha256(runtime),
            "runtime_dlls": sorted(basenames)}


def inspect_windows_identity(exe: Path, version: str) -> dict:
    env = dict(os.environ, PACKAGE_EXE=str(exe.resolve()))
    script = "$p=Get-Item -LiteralPath $env:PACKAGE_EXE; @{version=$p.VersionInfo.ProductVersion; signature=(Get-AuthenticodeSignature -LiteralPath $p.FullName).Status.ToString()} | ConvertTo-Json -Compress"
    result = subprocess.run(["pwsh", "-NoProfile", "-NonInteractive", "-Command", script], env=env, check=True, capture_output=True, text=True)
    identity = json.loads(result.stdout)
    require(identity["version"] == version, f"Launcher version mismatch: {identity}")
    require(identity["signature"] == "NotSigned", f"Expected unsigned application launcher: {identity}")
    return {"status": "unsigned", "scope": "application-launcher"}


def apk_has_signing_block(path: Path) -> bool:
    # ZIP's EOCD comment length is a 16-bit field. APK v2/v3 signing blocks end
    # immediately before the central directory; no guessed scan window is used.
    with path.open("rb") as source:
        source.seek(0, 2)
        size = source.tell()
        source.seek(max(0, size - 22 - 65535))
        tail = source.read()
        end = tail.rfind(b"PK\x05\x06")
        require(end >= 0 and len(tail) >= end + 22, "Missing APK ZIP end record")
        comment_length = struct.unpack_from("<H", tail, end + 20)[0]
        require(end + 22 + comment_length == len(tail), "Malformed APK ZIP end record")
        central = struct.unpack_from("<I", tail, end + 16)[0]
        require(central <= size, "APK central directory is outside file")
        if central < 24:
            return False
        source.seek(central - 16)
        return source.read(16) == b"APK Sig Block 42"


def inspect_apk_contents(path: Path, variant: str) -> dict:
    with zipfile.ZipFile(path) as archive:
        names = safe_members(archive)
        require("AndroidManifest.xml" in names and "classes.dex" in names, "Incomplete APK")
        native = [name for name in names if name.startswith("lib/") and name.endswith(".so")]
        require(bool(native), "APK has no MediaMP native libraries")
        abis = set()
        wsola = set()
        for name in native:
            parts = name.split("/")
            require(len(parts) == 3, f"Unexpected native library path: {name}")
            _, abi, library = parts
            require(not LEGACY_NATIVE.fullmatch(library), f"Classic mpv/FFmpeg library in ExoPlayer APK: {name}")
            with archive.open(name) as source:
                validate_elf(source.read(20), abi)
            abis.add(abi)
            if library == "libmediamp_wsola.so":
                wsola.add(abi)
        require(abis == wsola, f"MediaMP WSOLA missing for ABIs: {sorted(abis - wsola)}")
        v1 = any(re.fullmatch(r"META-INF/[^/]+\.(RSA|DSA|EC|SF)", name, re.I) for name in names)
        signed = v1 or apk_has_signing_block(path)
        require(signed if variant == "debug" else not signed, f"Expected {'debug-signed' if variant == 'debug' else 'unsigned release'} APK")
    return {"abis": sorted(abis), "player_backend": "mediamp-exoplayer",
            "signature": {"status": "debug-signed" if signed else "unsigned", "scope": "apk"}}


def parse_badging(text: str) -> dict:
    package = next((line for line in text.splitlines() if line.startswith("package: ")), None)
    require(package is not None, "aapt2 did not report an APK package identity")
    fields = dict(re.findall(r"(\w+)='([^']*)'", package))
    require(all(name in fields for name in ("name", "versionCode", "versionName")), "Incomplete aapt2 identity")
    return {"application_id": fields["name"], "version_code": int(fields["versionCode"]),
            "version": fields["versionName"], "debuggable": "application-debuggable" in text.splitlines()}


def sdk_build_tools() -> Path:
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    require(bool(sdk), "Android SDK environment is missing")
    candidates = [p for p in (Path(sdk) / "build-tools").iterdir() if re.fullmatch(r"\d+\.\d+\.\d+", p.name)]
    require(bool(candidates), "No stable Android SDK build-tools installation")
    return max(candidates, key=lambda p: tuple(map(int, p.name.split("."))))


def inspect_android(path: Path, target: str, variant: str, versions: dict) -> dict:
    facts = inspect_apk_contents(path, variant)
    tools = sdk_build_tools()
    result = subprocess.run([str(tools / "aapt2.exe"), "dump", "badging", str(path)], check=True, capture_output=True, text=True, encoding="utf-8")
    identity = parse_badging(result.stdout)
    require(identity["application_id"] == APPLICATION_IDS[target], f"APK application ID mismatch: {identity}")
    require(identity["version"] == versions["yanamix-app"], "APK versionName mismatch")
    require(identity["version_code"] == int(versions["yanamix-android-versionCode"]), "APK versionCode mismatch")
    require(identity["debuggable"] == (variant == "debug"), "APK debuggable flag mismatch")
    if variant == "debug":
        # A signature marker alone is not proof that the debug APK is valid.
        verified = subprocess.run([str(tools / "apksigner.bat"), "verify", "--verbose", "--print-certs", str(path)], check=True, capture_output=True, text=True, encoding="utf-8")
        fingerprints = re.findall(r"Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)", verified.stdout)
        require(bool(fingerprints), "apksigner did not report a debug signing certificate")
        facts["signature"]["certificate_sha256"] = fingerprints
    facts.update(identity)
    facts["mediamp_version"] = versions["mediamp"]
    return facts


def sha256(path: Path) -> str:
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def write_sidecars(output: Path, payload: Path, metadata: dict) -> None:
    metadata["payload"] = {"filename": payload.name, "sha256": sha256(payload), "size_bytes": payload.stat().st_size}
    info = output / "build-info.json"
    info.write_text(json.dumps(metadata, ensure_ascii=False, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    (output / "SHA256SUMS.txt").write_text("".join(f"{sha256(path)}  {path.name}\n" for path in (payload, info)), encoding="utf-8")


def package(root: Path, target: str, variant: str, commit: str, official: bool, run_id: str, run_attempt: str) -> Path:
    require(target in TARGETS and variant in ("debug", "release"), "Unsupported target or variant")
    require(not official or variant == "release", "Official packaging requires release")
    require(bool(re.fullmatch(r"(?:[0-9a-f]{40}|[0-9a-f]{64})", commit)), "Expected full Git commit SHA")
    versions = read_versions(root)
    version = versions["yanamix-app"]
    if target.startswith("android-"):
        apk_dir = root / f"app/{target}/build/outputs/apk/{variant}"
        source = exactly_one(sorted(apk_dir.glob("*.apk")), f"{target} {variant} APK")
        facts = inspect_android(source, target, variant, versions)
        image = None
        extension = ".apk"
        task = f":app:{target}:assemble{variant.title()}"
    else:
        if target == "windows-msi":
            source = exactly_one(sorted((root / "app/desktop/build/compose/binaries/main/msi").glob("*.msi")), "generated MSI")
            properties = json.loads((root / "build/ci-msi/properties.json").read_text(encoding="utf-8-sig"))
            require(Path(properties["source"]).resolve() == source.resolve(), "MSI extraction source mismatch")
            require(properties["ProductName"] == "me.paxton.yanamix" and properties["ProductVersion"] == version, "MSI product identity/version mismatch")
            require(properties["platform"].split(";", 1)[0] == "x64", "MSI platform is not x64")
            require(properties["signatureStatus"] == "unsigned", "MSI is not unsigned")
            exe = exactly_one(list((root / "build/ci-msi/image").rglob("me.paxton.yanamix.exe")), "MSI administrative-image launcher")
            image = exe.parent
            extension = ".msi"
            task = ":app:desktop:packageMsi"
        else:
            image = root / "app/desktop/build/compose/binaries/main/app/me.paxton.yanamix"
            source = image
            extension = ".zip"
            task = ":app:desktop:createDistributable"
        facts = inspect_windows_payload(image, versions)
        facts["signature"] = inspect_windows_identity(image / "me.paxton.yanamix.exe", version)
        if target == "windows-msi":
            facts["signature"]["scope"] = "msi-and-application-launcher"
            facts["msi_product_code"] = properties["ProductCode"]
    signature = facts["signature"]["status"]
    name = f"Yanamix-{version}-{target}-{variant}-{commit[:12]}-{signature}{extension}"
    output = root / "build/ci-packages" / target
    require(not output.exists(), f"Preserve previous staged package: {output}")
    output.mkdir(parents=True)
    payload = output / name
    if target == "windows-portable":
        with zipfile.ZipFile(payload, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            for path in sorted(image.rglob("*")):
                if path.is_file():
                    archive.write(path, (Path("Yanamix") / path.relative_to(image)).as_posix())
    else:
        shutil.copyfile(source, payload)
    metadata = {"schema_version": 1, "target": target, "variant": variant, "official": official,
                "version": version, "git_sha": commit, "run_id": run_id, "run_attempt": run_attempt,
                "artifact_name": f"package-{target}-{run_attempt}", "gradle_task": task,
                "version_source": "gradle/libs.versions.toml", "validation": "package-content-and-identity; not playback or device testing",
                **facts}
    if target.startswith("windows-"):
        metadata["desktop_build_type"] = "standard-compose-distribution"
        metadata["distribution_approval"] = "repository-variable-gated-upload; not a license determination"
    write_sidecars(output, payload, metadata)
    return output


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--target", choices=TARGETS, required=True)
    parser.add_argument("--variant", choices=("debug", "release"), required=True)
    parser.add_argument("--sha", required=True)
    parser.add_argument("--official", action="store_true")
    parser.add_argument("--run-id", required=True)
    parser.add_argument("--run-attempt", required=True)
    arguments = parser.parse_args()
    output = package(arguments.root.resolve(), arguments.target, arguments.variant, arguments.sha, arguments.official, arguments.run_id, arguments.run_attempt)
    print(f"Validated package staged in {output}")


if __name__ == "__main__":
    main()
