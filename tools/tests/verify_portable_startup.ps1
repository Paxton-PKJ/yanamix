#requires -Version 7
<#
Exercise a trusted local Windows x64 Nightly ZIP with a headless storage probe.
Supply the SHA-256 from the build you intend to run. Requires Python 3.11+
and javac 21+ to compile the fixture. Only the bundled JVM runs the probe.
The test replaces the main class in a private copy of the launcher config.
It never starts Compose, account services, playback or credential maintenance.
Each run retains its own ignored proof directory, including the extracted image.
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory)]
    [ValidatePattern('^[0-9A-Fa-f]{64}$')]
    [string]$ExpectedSha256
)

$ErrorActionPreference = 'Stop'
if (-not $IsWindows) { throw 'The portable launcher probe requires Windows.' }
$repo = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '../..'))
$javac = (Get-Command javac.exe -CommandType Application -ErrorAction Stop | Select-Object -First 1).Source

# Reuse the package validators and ZIP path checks before extracting any member.
@'
import hashlib
import json
import os
from pathlib import Path
import shutil
import stat
import subprocess
import sys
import uuid
import zipfile

repo = Path(sys.argv[1])
sys.path.insert(0, str(repo / "tools/ci"))
from package_artifacts import read_versions, require
from release_tools import read_package
from windows_nightly import CONFIG, LAUNCHER, inspect_portable


def local_path(path):
    require(path.is_relative_to(repo), f"Outside worktree: {path}")
    for parent in reversed([path, *path.parents]):
        if os.path.lexists(parent):
            require(not parent.lstat().st_file_attributes & stat.FILE_ATTRIBUTE_REPARSE_POINT,
                    f"Redirected path: {parent}")
    return path


source = local_path(repo / "build/ci-packages/windows-portable")
for item in source.iterdir():
    local_path(item)
    require(item.is_file() and item.stat().st_nlink == 1, f"Unexpected artifact input: {item}")
archive, metadata = read_package(source, "windows-portable")
expected = sys.argv[2].lower()
with archive.open("rb") as stream:
    require(metadata["channel"] == "nightly" and metadata["target"] == "windows-portable" and
            metadata["payload"]["filename"] == archive.name and metadata["payload"]["sha256"] == expected and
            hashlib.file_digest(stream, "sha256").hexdigest() == expected, "Wrong Nightly package")
inspect_portable(archive, "x64", read_versions(repo))
proof = local_path(repo / "build/release-automation/portable-startup-proof" / uuid.uuid4().hex)
proof.mkdir(parents=True, exist_ok=False)
print(f"Proof directory: {proof}", flush=True)
image = proof / "Yanamix"
with zipfile.ZipFile(archive) as package:
    package.extractall(proof)
require(not (image / "data").exists(), "First launch requires a clean image")
home = proof / "isolated-home"
home.mkdir()
system = Path(os.environ["SystemRoot"])
environment = {
    "SystemRoot": str(system), "WINDIR": str(system), "PATH": str(system / "System32"),
    "TEMP": str(home), "TMP": str(home), "USERPROFILE": str(home), "HOME": str(home),
    "APPDATA": str(home), "LOCALAPPDATA": str(home),
}

# Use the package's own path resolver and shutdown hook, without entering MainKt.
java = r"""
import java.nio.file.Files;
import java.nio.file.Path;
import me.paxton.yanamix.platform.desktop.DesktopAppPaths;

public final class PortableProbe {
    public static void main(String[] args) throws Exception {
        Path working = Path.of(System.getenv("PROBE_ROOT")).toRealPath();
        Path root = working.resolve(System.getenv("PROBE_IMAGE"));
        Path launcher = Path.of(System.getProperty("jpackage.app-path"));
        Path runtime = Path.of(System.getProperty("java.home"));
        if (!launcher.equals(root.resolve("me.paxton.yanamix.exe")) ||
                !Files.isSameFile(runtime, root.resolve("runtime")) ||
                !Files.isRegularFile(root.resolve("portable.json")) ||
                !Boolean.getBoolean("java.awt.headless")) {
            throw new IllegalStateException("Unexpected launcher, runtime or probe environment");
        }
        DesktopAppPaths paths = new DesktopAppPaths();
        Path data = root.resolve("data");
        if (!paths.getConfigDirectory().toPath().equals(data) ||
                !paths.getDatabaseDirectory().toPath().equals(data.resolve("database")) ||
                !paths.getCacheDirectory().toPath().equals(data.resolve("cache"))) {
            throw new IllegalStateException("Storage escaped the portable image");
        }
        Files.writeString(working.resolve(System.getenv("PROBE_RECEIPT")),
            launcher + "\n" + runtime + "\n" + paths.getCredentialPrefix() + "\n",
            java.nio.file.StandardOpenOption.CREATE_NEW);
    }
}
"""
(proof / "PortableProbe.java").write_text(java, encoding="utf-8")
hidden = subprocess.CREATE_NO_WINDOW
subprocess.run([sys.argv[3], "-proc:none", "--release", "21", "-classpath", "Yanamix/app/*",
                "PortableProbe.java"], cwd=proof, env=environment, check=True, creationflags=hidden)
with zipfile.ZipFile(proof / "probe.jar", "x") as jar:
    jar.write(proof / "PortableProbe.class", "PortableProbe.class")


def launch(package, image, phase):
    config = image / Path(CONFIG).relative_to("Yanamix")
    main = "app.mainclass=me.paxton.yanamix.MainKt"
    probe = "app.mainclass=PortableProbe\napp.classpath=$APPDIR\\..\\..\\probe.jar"
    text = config.read_text(encoding="utf-8")
    require(text.count(main) == 1, "Unexpected launcher configuration")
    receipt = proof / (phase + ".txt")
    launcher = image / Path(LAUNCHER).name
    try:
        config.write_text(text.replace(main, probe) + "\njava-options=-Djava.awt.headless=true\n"
                          "java-options=-Duser.home=$APPDIR\\..\\..\\isolated-home\n", encoding="utf-8")
        child = subprocess.run([launcher], cwd=proof, creationflags=hidden,
                               env=dict(environment, PROBE_ROOT=str(proof), PROBE_IMAGE=image.name,
                                        PROBE_RECEIPT=receipt.name))
    finally:
        config.write_bytes(package.read(CONFIG))
    require(child.returncode == 0, f"{phase}: launcher exit {child.returncode}")
    executable, runtime, prefix = receipt.read_text(encoding="utf-8").splitlines()
    profile = (image / "data/profile.json").read_bytes()
    identity = json.loads(profile)
    uid = str(uuid.UUID(identity["uuid"]))
    require(identity == {"schema_version": 1, "channel": "nightly", "uuid": uid} and
            prefix == f"Yanamix/portable/nightly/{uid}/", "Unexpected profile or credential prefix")
    print(f"{phase}: exit=0 launcher={executable} java.home={runtime} uuid={uid}", flush=True)
    return profile


def verify_installed_files(package, directory):
    # Confirm the launcher configuration was restored and that startup did
    # not alter a bundled file. Do this before moving or updating the copy.
    for entry in package.infolist():
        if entry.is_dir():
            continue
        target = local_path(directory / Path(entry.filename).relative_to("Yanamix"))
        require(target.is_file() and target.stat().st_nlink == 1, f"Unexpected installed file: {target}")
        with package.open(entry) as stored, target.open("rb") as actual:
            require(hashlib.file_digest(stored, "sha256").digest() == hashlib.file_digest(actual, "sha256").digest(),
                    f"Application modified a bundled file: {target}")


with zipfile.ZipFile(archive) as package:
    original = launch(package, image, "first")
    verify_installed_files(package, image)
    sentinel = Path("data/database/probe.bin")
    (image / sentinel).parent.mkdir()
    sample = uuid.uuid4().bytes
    (image / sentinel).write_bytes(sample)
    moved = proof / "Moved Yanamix"
    image.rename(moved)
    require(launch(package, moved, "moved") == original, "Profile changed after moving the directory")
    verify_installed_files(package, moved)

    # Reapply the same trusted ZIP over the moved copy, including its original launcher config.
    # The package inspector forbids data/ and the destination is owned by this run.
    for entry in package.infolist():
        target = local_path(moved / Path(entry.filename).relative_to("Yanamix"))
        if entry.is_dir():
            target.mkdir(exist_ok=True)
            continue
        require(target.is_file() and target.stat().st_nlink == 1, f"Invalid overlay target: {target}")
        with package.open(entry) as source_file, target.open("wb") as output:
            shutil.copyfileobj(source_file, output)
    require(launch(package, moved, "reinstalled") == original, "Profile changed after same-package overlay")
    verify_installed_files(package, moved)
    require((moved / sentinel).read_bytes() == sample, "Synthetic database fixture changed")
print(f"Verified headless storage probe: {archive.name} sha256={expected}")
'@ | & python.exe -I -B -X utf8 - $repo $ExpectedSha256 $javac
if ($LASTEXITCODE -ne 0) { throw "Portable storage probe failed with exit code $LASTEXITCODE" }
