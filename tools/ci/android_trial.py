"""Capture comparable debug APK entry hashes without publishing APKs or signing keys."""

import hashlib
import json
from pathlib import Path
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


if __name__ == "__main__":
    results = {name: fingerprint(name) for name in ("android-mobile", "android-tv")}
    Path("build/reports/android-trial.json").write_text(json.dumps(results, sort_keys=True), encoding="utf-8")
