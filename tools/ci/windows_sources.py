"""Build and verify a separate, digest-pinned Windows source distribution."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import tempfile
import urllib.parse
import urllib.request
import zipfile

from package_artifacts import require


LEGAL = Path(__file__).resolve().parents[2] / "packaging/windows-nightly/licenses"
DOCUMENTS = ("sources.json", "SOURCES-AND-REPLACEMENT.txt")


def check_location(name, url):
    require(re.fullmatch(r"[a-zA-Z0-9_-][a-zA-Z0-9._-]*\.(?:tar\.gz|src\.tar\.zst)", name),
            "Unsafe source archive name")
    remote = urllib.parse.urlsplit(url)
    require(remote.scheme == "https" and remote.netloc in {"codeload.github.com", "repo.msys2.org"}
            and not remote.query and not remote.fragment, "Invalid source URL")


def entries():
    items = json.loads((LEGAL / "sources.json").read_text(encoding="utf-8"))
    require({"mediamp.tar.gz", "mpv.tar.gz", "ffmpeg.tar.gz", "dav1d.tar.gz",
             "corretto-21.tar.gz"} <= items.keys(), "Missing upstream source archives")
    for name, item in items.items():
        check_location(name, item["url"])
        require(type(item["size"]) is int and item["size"] > 0 and re.fullmatch(r"[a-f0-9]{64}", item["sha256"]),
                "Invalid source manifest")
    return items


def verify(archive):
    items = entries()
    with zipfile.ZipFile(archive) as z:
        names = z.namelist()
        require(set(names) == set(items) | set(DOCUMENTS) and len(names) == len(set(names)),
                "Unexpected Windows source archive members")
        for name in DOCUMENTS:
            require(z.read(name) == (LEGAL / name).read_bytes(), "Wrong Windows source documentation")
        for name, item in items.items():
            require(z.getinfo(name).file_size == item["size"], f"Incorrect source size: {name}")
            with z.open(name) as f:
                require(hashlib.file_digest(f, "sha256").hexdigest() == item["sha256"],
                        f"Incorrect source digest: {name}")


def assemble(output, cache=None):
    """Never extract or execute downloads. A supplied local cache is strictly offline."""
    if output.exists():
        raise FileExistsError(output)
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as temporary:
        stage = Path(temporary) / "candidate.zip"
        with zipfile.ZipFile(stage, "x", compression=zipfile.ZIP_STORED) as z:
            for name in DOCUMENTS:
                z.write(LEGAL / name, name)
            for name, item in entries().items():
                check_location(name, item["url"])
                stream = (cache / name).open("rb") if cache else urllib.request.urlopen(item["url"])
                with stream as source, z.open(name, "w") as dest:
                    if not cache:
                        require(source.geturl().startswith("https://"), "Insecure source redirect")
                    shutil.copyfileobj(source, dest)
        verify(stage)
        # Publish only a complete file and refuse a concurrent writer.
        os.link(stage, output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--cache", type=Path, help="Local folder of archives for an offline rehearsal")
    parser.add_argument("--inventory", type=Path, required=True)
    args = parser.parse_args()
    report = json.loads(args.inventory.read_text(encoding="utf-8"))
    require(report["runtime"]["release"]["metadata"]["JAVA_VERSION"] == "21.0.13.1",
            "Review the Corretto source archive for this Java version")
    require(report["portable"]["runtime_jar_sha256"] ==
            "80da20bd37307f3848bb94e67dee067156dc2f264401814ca7705b33617a8a55",
            "Review the MediaMP source archives for this runtime")
    assemble(args.output, args.cache)
    print(f"Verified {len(entries())} source archives.")
