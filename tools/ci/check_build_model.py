"""Check evaluated Gradle declarations and Android debug manifests without installing apps."""
import json
from pathlib import Path
import tomllib
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
ANDROID = "{http://schemas.android.com/apk/res/android}"
TEST_MODULES = {
    ":shared:data-testing",
    ":shared:playback:playback-testing",
    ":shared:danmaku:danmaku-testing",
    ":shared:video-player:video-player-backend-fake",
}


def require_equal(label, actual, expected):
    if actual != expected:
        raise ValueError(f"{label}: expected {expected!r}, found {actual!r}")


def check_dependencies(model):
    for name, module in model.items():
        if name.startswith(":shared:feature:"):
            for configuration, dependencies in module["dependencies"].items():
                if ":shared:data" in dependencies:
                    raise ValueError(
                        f"{name} {configuration} must not depend on :shared:data; depend on :shared:data-api instead"
                    )
        if name in TEST_MODULES:
            continue
        for configuration, dependencies in module["dependencies"].items():
            if "test" in configuration.lower():
                continue
            unexpected = TEST_MODULES.intersection(dependencies)
            if unexpected:
                raise ValueError(f"{name} {configuration} depends on test code: {sorted(unexpected)}")


def check_manifest(name, package, version, code):
    # The merged manifest, unlike the source manifest, contains the applicationId
    # and the fully qualified components obtained from the source namespace.
    directory = ROOT / "app" / name / "build" / "intermediates"
    manifests = list(directory.glob("*/debug/processDebugMainManifest/AndroidManifest.xml"))
    if len(manifests) != 1:
        raise ValueError(f"Expected one merged manifest for {name}, found {manifests}")
    manifest = ET.parse(manifests[0]).getroot()
    require_equal(name, manifest.get("package"), package)
    require_equal(name, manifest.get(ANDROID + "versionName"), version)
    require_equal(name, manifest.get(ANDROID + "versionCode"), code)
    application = manifest.find("application")
    require_equal(name, application.get(ANDROID + "name"), "me.paxton.yanamix.YanamixApplication")
    activities = [activity.get(ANDROID + "name") for activity in application.findall("activity")]
    if "me.paxton.yanamix.MainActivity" not in activities:
        raise ValueError(f"{name} has no Yanamix MainActivity: {activities}")
    print(f"{name}: {package} {version} ({code}), entry points verified")


def main():
    versions = tomllib.loads((ROOT / "gradle/libs.versions.toml").read_text(encoding="utf-8"))["versions"]
    model = json.loads((ROOT / "build/reports/build-model.json").read_text(encoding="utf-8"))
    check_dependencies(model)
    version = versions["yanamix-app"]
    code = versions["yanamix-android-versionCode"]
    require_equal("Desktop package", model[":app:desktop"]["packageVersion"], version)
    for name, package in (("android-mobile", "me.paxton.yanamix"), ("android-tv", "me.paxton.yanamix.tv")):
        app = model[f":app:{name}"]["android"]
        require_equal(name, app["applicationId"], package)
        require_equal(name, app["versionName"], version)
        require_equal(name, app["versionCode"], int(code))
        check_manifest(name, package, version, code)


if __name__ == "__main__":
    main()
