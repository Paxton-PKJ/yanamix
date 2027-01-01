"""Offline Windows Nightly portable ZIP inspection (Python 3.11 stdlib).

No files are extracted and no bundled executable or library is loaded. This
checks package structure and native machine identities, not runtime behaviour,
Authenticode trust, or distribution/legal approval.
"""

from __future__ import annotations

import hashlib
import io
import json
from pathlib import Path, PurePosixPath
import re
import stat
import zipfile

from package_artifacts import LEGACY_NATIVE, pe_machine, require, safe_members, validate_runtime_release


MACHINES = {"x64": 0x8664, "x86": 0x014C}
ROOT = "Yanamix/"
LAUNCHER = ROOT + "me.paxton.yanamix.exe"
MARKER = ROOT + "portable.json"
CONFIG = ROOT + "app/me.paxton.yanamix.cfg"
MAIN_CLASS = "me/paxton/yanamix/MainKt.class"
SIGNING_SUFFIXES = {".pfx", ".p12", ".jks", ".keystore", ".pkcs12", ".key", ".pem"}
RESERVED_NAMES = {"CON", "PRN", "AUX", "NUL",
                  *(f"{prefix}{number}" for prefix in ("COM", "LPT") for number in "123456789¹²³")}


def _members(archive: zipfile.ZipFile, *, portable: bool) -> dict[str, zipfile.ZipInfo]:
    """Apply shared signing/path checks, then Windows extraction semantics.

    Kept consistent with release_tools.extract_portable without extracting an
    untrusted ZIP to disk. JAR class/resource lookup is case sensitive, so a
    JAR's distinct AddChartKt/AddchartKt classes are not Windows path aliases.
    """
    safe_members(archive)
    entries = {}
    folded = {}
    for entry in archive.infolist():
        name = entry.filename
        path = PurePosixPath(name)
        require(entry.orig_filename == name and "\\" not in name, f"Noncanonical archive path: {name}")
        require(bool(path.parts) and not path.is_absolute() and ".." not in path.parts and
                name.rstrip("/") == path.as_posix(), f"Unsafe archive path: {name}")
        if portable:
            require(all(part.rstrip(" .") == part and re.search(r'[\x00-\x1f<>:"|?*]', part) is None
                        for part in path.parts), f"Ambiguous Windows archive path: {name}")
            require(all(part.split(".")[0].upper() not in RESERVED_NAMES for part in path.parts),
                    f"Reserved Windows archive path: {name}")
        mode = entry.external_attr >> 16
        require(stat.S_IFMT(mode) in (0, stat.S_IFREG, stat.S_IFDIR), f"Symlink or special archive entry: {name}")
        require(not entry.flag_bits & 1, f"Encrypted archive entry: {name}")
        require(path.suffix.lower() not in SIGNING_SUFFIXES, f"Signing material in archive: {name}")
        if portable:
            require(path.parts[0] == "Yanamix" and (len(path.parts) > 1 or entry.is_dir()),
                    f"Entry outside Yanamix/: {name}")
            require(all(part.casefold() != "data" for part in path.parts), f"User data in portable ZIP: {name}")
        key = name.rstrip("/").casefold() if portable else name.rstrip("/")
        require(key not in folded, f"Duplicate Windows archive path: {name}")
        folded[key] = entry
        entries[name] = entry
    for key, entry in folded.items():
        for parent in PurePosixPath(key).parents:
            if parent.as_posix() in folded:
                require(folded[parent.as_posix()].is_dir(), f"File/directory archive collision: {entry.filename}")
    return entries


def _one(paths: list[str], description: str) -> str:
    require(len(paths) == 1, f"Expected one {description}, found {len(paths)}: {paths}")
    return paths[0]


def _pe(archive: zipfile.ZipFile, name: str, architecture: str) -> None:
    # BytesIO avoids ZipExtFile.seek defects in CPython 3.12.0 and works on both
    # runner OSes. PE parsing is shared with the existing package inspector.
    machine = pe_machine(io.BytesIO(archive.read(name)))
    require(machine == MACHINES[architecture],
            f"PE machine mismatch for {architecture}: {name} (0x{machine:04x})")


def _catalog_jar(name: str, artifact: str, version: str) -> bool:
    return re.fullmatch(re.escape(artifact + "-" + version) + r"(?:-[0-9a-f]+)?\.jar",
                        PurePosixPath(name).name) is not None


def _classpath(config: str, files: set[str]) -> set[str]:
    lines = [line.strip() for line in config.splitlines()]
    require([line for line in lines if line.startswith("app.mainclass=")] ==
            ["app.mainclass=me.paxton.yanamix.MainKt"], "Launcher main class mismatch")
    result = set()
    for line in lines:
        if not line.startswith("app.classpath="):
            continue
        value = line.removeprefix("app.classpath=").replace("\\", "/")
        require(value.startswith("$APPDIR/"), f"Non-bundled launcher classpath: {value}")
        relative = value.removeprefix("$APPDIR/")
        path = PurePosixPath(relative)
        require(bool(path.parts) and ".." not in path.parts and relative == path.as_posix(),
                f"Unsafe launcher classpath: {value}")
        name = ROOT + "app/" + relative
        require(name in files and name.endswith(".jar"), f"Missing launcher classpath JAR: {name}")
        require(name not in result, f"Duplicate launcher classpath JAR: {name}")
        result.add(name)
    require(bool(result), "Empty launcher classpath")
    return result


def _marker_fields(pairs: list[tuple[str, object]]) -> dict:
    value = {}
    for key, item in pairs:
        require(key not in value, f"Duplicate portable.json field: {key}")
        value[key] = item
    return value


def _generic_resource(kind: str, name: str) -> bool:
    if kind == "jna":
        pattern = r"com/sun/jna/(?:win32-[^/]+/jnidispatch\.dll|[^/]+/libjnidispatch\.(?:so|dylib|jnilib))"
    else:
        pattern = r"org/sqlite/native/[^/]+/[^/]+/(?:sqlitejdbc\.dll|libsqlitejdbc\.(?:so|dylib|jnilib))"
    return re.fullmatch(pattern, name) is not None


def inspect_portable(archive: Path, architecture: str, versions: dict) -> dict:
    """Return JSON facts or raise ValueError/ZIP/IO errors for an invalid ZIP.

    ``versions`` is the version catalog's ``versions`` mapping (``mediamp`` is
    required). x86 means IMAGE_FILE_MACHINE_I386 throughout; renaming an x64
    package cannot pass. Generic JNA/SQLite JARs retain their upstream resources,
    but the resource selected on the target Windows JVM must exist and match.
    """
    require(architecture in MACHINES, f"Unsupported Windows architecture: {architecture}")
    version = versions.get("mediamp")
    require(isinstance(version, str) and bool(version), "Missing MediaMP catalog version")
    with zipfile.ZipFile(archive) as source:
        entries = _members(source, portable=True)
        files = {name for name, entry in entries.items() if not entry.is_dir()}
        require(source.testzip() is None, "Corrupt portable ZIP member")
        marker = _one([name for name in entries if PurePosixPath(name).name.casefold() == "portable.json"],
                      "portable.json marker")
        require(marker == MARKER and marker in files, "portable.json must be Yanamix/portable.json")
        value = json.loads(source.read(marker).decode("utf-8"), object_pairs_hook=_marker_fields)
        require(isinstance(value, dict) and set(value) == {"schema_version", "channel"} and
                type(value.get("schema_version")) is int and value["schema_version"] == 1 and
                value.get("channel") == "nightly", "portable.json must declare schema 1 channel nightly")
        launcher = _one([name for name in files if PurePosixPath(name).name.casefold() == "me.paxton.yanamix.exe"],
                        "application launcher")
        require(launcher == LAUNCHER, "Launcher must be beside portable.json")
        required = {CONFIG, ROOT + "runtime/bin/server/jvm.dll", ROOT + "runtime/bin/java.dll",
                    ROOT + "runtime/bin/jli.dll", ROOT + "runtime/lib/modules", ROOT + "runtime/release"}
        require(required <= files, f"Missing bundled JVM/launcher files: {sorted(required - files)}")
        require(all(entries[name].file_size > 0 for name in required), "Empty bundled JVM/launcher file")
        validate_runtime_release(source.read(ROOT + "runtime/release").decode("utf-8"))
        classpath = _classpath(source.read(CONFIG).decode("utf-8"), files)
        loose_pes = []
        for name in sorted(files):
            basename = PurePosixPath(name).name
            require(not LEGACY_NATIVE.fullmatch(basename), f"Standalone legacy player runtime: {name}")
            require(not name.lower().endswith((".so", ".dylib", ".jnilib")), f"Non-Windows native file: {name}")
            require("video-player-backend-mpv" not in basename.lower(), f"Classic backend included: {name}")
            if name.lower().endswith((".dll", ".exe")):
                _pe(source, name, architecture)
                loose_pes.append(name)
        jars = sorted(name for name in files if name.lower().endswith(".jar"))
        runtime = _one([name for name in jars if "mediamp-mpv-runtime-" in PurePosixPath(name).name],
                       "MediaMP runtime JAR")
        require(_catalog_jar(runtime, f"mediamp-mpv-runtime-windows-{architecture}", version),
                "MediaMP runtime architecture/version differs from target/catalog")
        skiko = _one([name for name in jars if PurePosixPath(name).name.startswith("skiko-awt-runtime-")],
                     "Skiko runtime JAR")
        require(PurePosixPath(skiko).name.startswith(f"skiko-awt-runtime-windows-{architecture}-"),
                "Skiko runtime architecture differs from target")
        require({runtime, skiko} <= classpath, "Native runtime JAR missing from launcher classpath")
        skiko_dll = ROOT + f"app/skiko-windows-{architecture}.dll"
        require(skiko_dll in files, f"Missing Skiko DLL: {skiko_dll}")
        require(skiko_dll + ".sha256" in files and
                source.read(skiko_dll + ".sha256").strip() == hashlib.sha256(source.read(skiko_dll)).hexdigest().encode(),
                "Skiko DLL digest mismatch")
        require(ROOT + "app/icudtl.dat" in files and entries[ROOT + "app/icudtl.dat"].file_size > 0,
                "Missing Skiko ICU data")
        generic = {"jna": [], "sqlite": []}
        natives = []
        main_classes = []
        own_jni = []
        runtime_dlls = []
        for name in jars:
            basename = PurePosixPath(name).name
            kind = ("jna" if re.match(r"jna-[0-9]", basename) else
                    "sqlite" if basename.startswith("sqlite-jdbc-") else None)
            data = source.read(name)
            with zipfile.ZipFile(io.BytesIO(data)) as jar:
                members = _members(jar, portable=False)
                require(jar.testzip() is None, f"Corrupt JAR member: {name}")
                native_names = [item for item, info in members.items() if not info.is_dir() and
                                item.lower().endswith((".dll", ".exe", ".so", ".dylib", ".jnilib"))]
                if MAIN_CLASS in members and name in classpath:
                    main_classes.append(name)
                if kind is not None:
                    generic[kind].append(name)
                    selected = (f"com/sun/jna/win32-{'x86-64' if architecture == 'x64' else 'x86'}/jnidispatch.dll"
                                if kind == "jna" else
                                f"org/sqlite/native/Windows/{'x86_64' if architecture == 'x64' else 'x86'}/sqlitejdbc.dll")
                    require(selected in native_names, f"Missing selected {kind} Windows resource: {name}!/{selected}")
                    require(name in classpath, f"{kind} JAR missing from launcher classpath")
                    # Only upstream's known multi-platform resource trees receive
                    # this exemption. Other embedded DLLs still require target PE.
                    native_names = [item for item in native_names if not _generic_resource(kind, item) or item == selected]
                for item in native_names:
                    require(item.lower().endswith((".dll", ".exe")), f"Non-Windows native JAR resource: {name}!/{item}")
                    _pe(jar, item, architecture)
                    require(name in classpath, f"Native JAR missing from launcher classpath: {name}")
                    natives.append(f"{name}!/{item}")
                    if name == runtime:
                        runtime_dlls.append(PurePosixPath(item).name.lower())
                    if PurePosixPath(item).name == "yanamix-danmaku-atlas.dll":
                        require(item == f"native/windows-{architecture}/yanamix-danmaku-atlas.dll",
                                "Yanamix JNI resource architecture/path mismatch")
                        own_jni.append(f"{name}!/{item}")
        _one(main_classes, "bundled application main class")
        _one(generic["jna"], "JNA JAR")
        _one(generic["sqlite"], "SQLite JDBC JAR")
        _one(own_jni, "Yanamix danmaku JNI resource")
        require({"mediampv.dll", "libmpv-2.dll"} <= set(runtime_dlls), "Incomplete MediaMP native runtime")
        require(any(name.startswith("avcodec-") for name in runtime_dlls), "MediaMP FFmpeg runtime missing")
        return {"architecture": architecture, "channel": "nightly", "application_id": "me.paxton.yanamix",
                "abis": [f"windows-{architecture}"], "launcher": launcher,
                "runtime_jar": runtime.removeprefix(ROOT), "runtime_jar_sha256": hashlib.sha256(source.read(runtime)).hexdigest(),
                "runtime_dlls": sorted(runtime_dlls), "mediamp_version": version,
                "player_backend": "mediamp-mpv", "skiko_jar": skiko.removeprefix(ROOT),
                "loose_pe_count": len(loose_pes), "jar_native_count": len(natives),
                "jni_resources": own_jni,
                "validation": "offline ZIP structure and PE machine; not execution, signatures or legal approval"}
