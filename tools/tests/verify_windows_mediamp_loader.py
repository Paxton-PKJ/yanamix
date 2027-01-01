"""Windows x64, JDK 21. Run from a checkout with an existing Compose image.

    python tools/tests/verify_windows_mediamp_loader.py

Only the pinned JARs are copied. The replacement changes the ZIP container,
preserving the exact native binaries. This probes loading, not ABI compatibility
with a different build or media playback. See open-ani/mediamp v0.5.1
(aef79a3d1a736cf40ecad68250a2e2f8ed92918b), LibraryLoader.desktop.kt and
NativeRuntimeLoader.kt. No application entry point or network is involved.
"""

import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "app/desktop/build/compose/binaries/main/app/me.paxton.yanamix/app"
PROOF = ROOT / "build/release-automation/windows-loader-proof"
RUNTIME = "mediamp-mpv-runtime-windows-x64-0.5.1"
PINS = {
    RUNTIME: "80da20bd37307f3848bb94e67dee067156dc2f264401814ca7705b33617a8a55",
    "mediamp-mpv-desktop-0.5.1": "7fac3c63cb5d130700c3acf7d6b6ad8ff80bab4945bb60c15f1883de35f8a045",
    "mediamp-native-loader-desktop-0.5.1": "a1e39a5805c3147e600e1b8e2b377d130c1eac32cd93fd50edd473571a9634af",
    "mediamp-api-desktop-0.5.1": "8d92d9904e7d087ac95fc517f40f76365879bec55f8351935f634097afcea571",
    "mediamp-internal-utils-desktop-0.5.1": "f2df8b471f95086414109763b663366987541ae64667caee7808358c3cfed2ba",
    "jna-5.15.0": "a564158d28ab5127fc6a958028ed54279fe0999662c46425b6a3b09a2a52094d",
    "kotlin-stdlib-2.4.0": "ccb14ff83fabcb11458b798dbc9824748ccdffeec79c9aba789e6ed1cda86b1c",
}
MODULES = [
    "mediampv.dll", "libmpv-2.dll", "avcodec-62.dll", "avdevice-62.dll",
    "avfilter-11.dll", "avformat-62.dll", "avutil-60.dll", "swresample-6.dll", "swscale-9.dll",
]


def digest(path: Path) -> str:
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def main() -> None:
    java = shutil.which("java.exe")
    if os.name != "nt" or not java:
        raise SystemExit("Requires Windows x64 and a Windows JDK 21 on PATH")
    PROOF.mkdir(parents=True, exist_ok=True)
    system = Path(os.environ["SystemRoot"])
    with tempfile.TemporaryDirectory(dir=PROOF) as directory:
        work = Path(directory)
        home = work / "home"
        temp = work / "tmp"
        home.mkdir()
        temp.mkdir()
        env = {
            "SystemRoot": str(system), "PATH": str(system / "System32"),
            "USERPROFILE": str(home), "HOME": str(home), "APPDATA": str(home),
            "LOCALAPPDATA": str(home), "TMP": str(temp), "TEMP": str(temp),
        }
        cfg = (APP / "me.paxton.yanamix.cfg").read_text(encoding="utf-8").splitlines()
        jars = {}
        for artifact, expected in PINS.items():
            original, = APP.glob(f"{artifact}-*.jar")
            if rf"app.classpath=$APPDIR\{original.name}" not in cfg:
                raise ValueError(f"Absent from launcher classpath: {original.name}")
            target = work / original.name
            shutil.copyfile(original, target)
            if digest(target) != expected:
                raise ValueError(f"Unverified JAR: {target.name}")
            jars[artifact] = target

        runtime = jars[RUNTIME]
        with zipfile.ZipFile(runtime) as jar:
            files = jar.read("mpv-natives-windows-x64.txt").decode().splitlines()
            hashes = {name: hashlib.sha256(jar.read(name)).hexdigest() for name in files}
        print(runtime.name, digest(runtime), flush=True)
        seen = set()

        def probe(label: str, custom: Path | None = None) -> None:
            command = [
                java, "-Djava.awt.headless=true", "-Djna.nosys=true", "-Dstdout.encoding=UTF-8",
                f"-Djava.io.tmpdir={temp}", f"-Duser.home={home}",
                "-cp", os.pathsep.join(p.name for p in jars.values()),
                str(Path(__file__).with_suffix(".java").resolve()), *MODULES,
            ]
            run = subprocess.run(command, env=env, cwd=work, stdout=subprocess.PIPE, check=True)
            output = run.stdout.decode("utf-8").replace("\r\n", "\n")
            print(label, digest(runtime), output, end="", flush=True)
            paths = dict(line.split("=", 1) for line in output.splitlines() if "=" in line)
            if Path(paths["runtime"]).resolve() != runtime:
                raise AssertionError(f"Wrong classpath resource: {paths['runtime']}")
            loaded = Path(paths["mediampv.dll"]).resolve().parent
            if custom is None:
                if loaded.parent != temp or not loaded.name.startswith("mediamp-mpv") or loaded in seen:
                    raise AssertionError(f"Expected fresh extraction, got {loaded}")
            elif loaded != custom:
                raise AssertionError(f"Expected {custom}, got {loaded}")
            seen.add(loaded)
            for dll in MODULES:
                if Path(paths[dll]).resolve() != loaded / dll:
                    raise AssertionError(f"Unexpected DLL source: {paths[dll]}")
            for name, expected in hashes.items():
                if digest(loaded / name) != expected:
                    raise AssertionError(f"Wrong bytes for {name}")
            print(f"PASS {label}: {len(MODULES)} modules, {len(files)} file hashes", flush=True)

        probe("original")
        backup = work / "original.jar"
        runtime.rename(backup)
        with zipfile.ZipFile(backup) as source, zipfile.ZipFile(runtime, "x") as replacement:
            for name in source.namelist():
                replacement.writestr(name, source.read(name))
        if digest(runtime) == digest(backup):
            raise AssertionError("Expected a different JAR container")
        probe("repacked")
        backup.replace(runtime)
        probe("restored")
        custom = work / "custom"
        custom.mkdir()
        with zipfile.ZipFile(runtime) as jar:
            for name in files:
                (custom / name).write_bytes(jar.read(name))
        probe("explicit-directory", custom)


if __name__ == "__main__":
    main()
