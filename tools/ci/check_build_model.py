"""Check evaluated Gradle declarations and merged manifests without installing apps."""
import argparse
import json
from pathlib import Path
import re
import tomllib
import xml.etree.ElementTree as ET
from package_artifacts import artifact_version


ROOT = Path(__file__).resolve().parents[2]
ANDROID = "{http://schemas.android.com/apk/res/android}"
APPLICATIONS = (("android-mobile", "me.paxton.yanamix"), ("android-tv", "me.paxton.yanamix.tv"))
TEST_MODULES = {
    ":shared:data-testing",
    ":shared:playback:playback-testing",
    ":shared:danmaku:danmaku-testing",
    ":shared:video-player:video-player-backend-fake",
}


def require_equal(label, actual, expected):
    if actual != expected:
        raise ValueError(f"{label}: expected {expected!r}, found {actual!r}")


def parse_nightly_version_code(value):
    # Android's maximum install sequence and canonical decimal form are the
    # approved channel contract, not an arbitrary application limit.
    if not isinstance(value, str) or not re.fullmatch(r"[1-9][0-9]*", value):
        raise ValueError("nightly version code must be a canonical integer in 1..2100000000")
    if len(value) > 10 or int(value) > 2100000000:
        raise ValueError("nightly version code must be in 1..2100000000")
    return int(value)


def check_dependencies(model):
    for name, module in model.items():
        if name.startswith(":shared:feature:"):
            for configuration, dependencies in module["dependencies"].items():
                if ":shared:data" in dependencies:
                    raise ValueError(
                        f"{name} {configuration} must not depend on :shared:data; "
                        "depend on :shared:data-api, :shared:data-playback-api, or :shared:data-danmaku-api instead"
                    )
        if name in TEST_MODULES:
            continue
        for configuration, dependencies in module["dependencies"].items():
            if "test" in configuration.lower():
                continue
            unexpected = TEST_MODULES.intersection(dependencies)
            if unexpected:
                raise ValueError(f"{name} {configuration} depends on test code: {sorted(unexpected)}")


def check_manifest(name, package, version, code, *, root=ROOT, variant="debug"):
    # The merged manifest, unlike the source manifest, contains the applicationId
    # and the fully qualified components obtained from the source namespace.
    directory = root / "app" / name / "build" / "intermediates"
    manifests = list(directory.glob(f"*/{variant}/process{variant.title()}MainManifest/AndroidManifest.xml"))
    if len(manifests) != 1:
        raise ValueError(f"Expected one merged manifest for {name}, found {manifests}")
    manifest = ET.parse(manifests[0]).getroot()
    require_equal(name, manifest.get("package"), package)
    require_equal(name, manifest.get(ANDROID + "versionName"), version)
    require_equal(name, manifest.get(ANDROID + "versionCode"), code)
    application = manifest.find("application")
    if application is None:
        raise ValueError(f"{name} manifest has no application")
    require_equal(name, application.get(ANDROID + "name"), "me.paxton.yanamix.YanamixApplication")
    activities = [activity.get(ANDROID + "name") for activity in application.findall("activity")]
    if "me.paxton.yanamix.MainActivity" not in activities:
        raise ValueError(f"{name} has no Yanamix MainActivity: {activities}")
    if variant == "nightly":
        require_equal(f"{name} debuggable", application.get(ANDROID + "debuggable", "false"), "false")
        require_equal(f"{name} testOnly", application.get(ANDROID + "testOnly", "false"), "false")
        require_equal(f"{name} label", application.get(ANDROID + "label"), "@string/nightly_app_name")
        # Provider authorities and app-owned permission names share Android's
        # system-wide namespace; reject references to any other installation.
        for provider in application.findall("provider"):
            for authority in provider.get(ANDROID + "authorities", "").split(";"):
                if not authority.startswith(package + "."):
                    raise ValueError(f"{name} provider authority is not isolated: {authority!r}")
        for permission in list(manifest.findall("permission")) + list(manifest.findall("uses-permission")):
            value = permission.get(ANDROID + "name", "")
            if value.startswith("me.paxton.yanamix.") and not value.startswith(package + "."):
                raise ValueError(f"{name} permission is not isolated: {value!r}")
    print(f"{name}: {package} {version} ({code}), entry points verified")


def check_model(model, versions, *, root=ROOT, nightly_version_code=None, nightly_source_sha=None):
    check_dependencies(model)
    version = versions["yanamix-app"]
    code = versions["yanamix-android-versionCode"]
    require_equal("Desktop package", model[":app:desktop"]["packageVersion"], version)
    nightly_code = None if nightly_version_code is None else parse_nightly_version_code(nightly_version_code)
    if (nightly_code is None) != (nightly_source_sha is None):
        raise ValueError("Nightly checks require an install code and full source SHA together")
    for name, package in APPLICATIONS:
        if f":app:{name}" not in model:
            raise ValueError(f"Missing target :app:{name}")
        app = model[f":app:{name}"]["android"]
        require_equal(f"{name} namespace", app["namespace"], "me.paxton.yanamix")
        require_equal(name, app["applicationId"], package)
        require_equal(name, app["versionName"], version)
        require_equal(name, app["versionCode"], int(code))
        types = app["buildTypes"]
        for build_type, debuggable in (("debug", True), ("release", False)):
            require_equal(f"{name} {build_type} debuggable", types[build_type]["debuggable"], debuggable)
            require_equal(f"{name} {build_type} R8", types[build_type]["minifyEnabled"], False)
            if build_type not in app["variants"]:
                raise ValueError(f"{name} missing {build_type} variant")
            ordinary = app["variants"][build_type]
            require_equal(f"{name} {build_type} applicationId", ordinary["applicationId"], package)
            if not ordinary["outputs"]:
                raise ValueError(f"{name} {build_type} has no variant outputs")
            for output in ordinary["outputs"]:
                require_equal(f"{name} {build_type} versionName", output["versionName"], version)
                require_equal(f"{name} {build_type} versionCode", output["versionCode"], int(code))
        if nightly_code is None:
            if "nightly" in types or "nightly" in app["variants"]:
                raise ValueError(f"{name} unexpected Nightly without explicit version code")
            check_manifest(name, package, version, code, root=root)
            continue
        if "nightly" not in types or "nightly" not in app["variants"]:
            raise ValueError(f"{name} missing Nightly variant")
        nightly = types["nightly"]
        require_equal(f"{name} nightly debuggable", nightly["debuggable"], False)
        require_equal(f"{name} nightly R8", nightly["minifyEnabled"], False)
        require_equal(f"{name} nightly signing", nightly["signingConfig"], None)
        variant = app["variants"]["nightly"]
        expected_version = artifact_version(versions, "nightly", nightly_source_sha)
        require_equal(f"{name} nightly applicationId", variant["applicationId"], package + ".nightly")
        if not variant["outputs"]:
            raise ValueError(f"{name} Nightly has no variant outputs")
        for output in variant["outputs"]:
            require_equal(f"{name} nightly versionName", output["versionName"], expected_version)
            require_equal(f"{name} nightly versionCode", output["versionCode"], nightly_code)
        check_manifest(name, package + ".nightly", expected_version, str(nightly_code), root=root, variant="nightly")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=ROOT)
    parser.add_argument("--nightly-version-code", help="Check Nightly merged manifests for this reserved install sequence")
    parser.add_argument("--nightly-source-sha", help="Full source commit used for the Nightly version name")
    args = parser.parse_args()
    versions = tomllib.loads((args.root / "gradle/libs.versions.toml").read_text(encoding="utf-8"))["versions"]
    model = json.loads((args.root / "build/reports/build-model.json").read_text(encoding="utf-8"))
    check_model(model, versions, root=args.root, nightly_version_code=args.nightly_version_code,
                nightly_source_sha=args.nightly_source_sha)


if __name__ == "__main__":
    main()
