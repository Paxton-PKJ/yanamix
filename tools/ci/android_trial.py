"""Capture comparable debug APK entry hashes without publishing APKs or signing keys."""

import hashlib
import json
import os
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET
import zipfile


def fingerprint(module):
    build = Path("app", module, "build")
    manifest, = (build / "intermediates").glob("*/debug/processDebugMainManifest/AndroidManifest.xml")
    apk, = (build / "outputs/apk/debug").glob("*.apk")
    normalized = ET.canonicalize(from_file=manifest, strip_text=True)
    hashes = {}
    with zipfile.ZipFile(apk) as archive:
        for entry in archive.infolist():
            if entry.is_dir():
                continue
            if entry.filename in hashes:
                raise ValueError(f"Duplicate APK entry: {entry.filename}")
            with archive.open(entry) as data:
                hashes[entry.filename] = hashlib.file_digest(data, "sha256").hexdigest()
    return {"merged_manifest": hashlib.sha256(normalized.encode()).hexdigest(), "entries": hashes}


def dex_classes(modules):
    # Use only the Android SDK's installed reader. No APK or disassembly is uploaded.
    lib = Path(os.environ["ANDROID_HOME"], "cmdline-tools/latest/lib")
    jars = sorted(path for path in lib.rglob("*.jar") if path.name.startswith(
        ("smali-", "guava-", "jsr305-", "failureaccess-")))
    if not any(p.name.startswith("smali-baksmali-") for p in jars):
        raise RuntimeError("Android SDK cmdline-tools has no baksmali reader")
    print("Android SDK comparison tools:", [p.name for p in jars])
    args = []
    for module in modules:
        apk, = Path("app", module, "build/outputs/apk/debug").glob("*.apk")
        args.extend((module, str(apk)))
    subprocess.run(["java", "-cp", os.pathsep.join(map(str, jars)),
                    "tools/ci/AndroidDexProbe.java", *args], check=True)


if __name__ == "__main__":
    results = {name: fingerprint(name) for name in ("android-mobile", "android-tv")}
    Path("build/reports/android-trial.json").write_text(json.dumps(results, sort_keys=True), encoding="utf-8")
    dex_classes(results)
