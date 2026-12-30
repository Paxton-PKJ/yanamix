"""Read-only documentation and shared-session inspection; Python 3.10+ and Git."""
from __future__ import annotations

import argparse
from collections import defaultdict
from datetime import datetime
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import sys
from urllib.parse import unquote

UUID_PATTERN = re.compile(r"[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\Z", re.IGNORECASE)
METADATA_PATTERN = re.compile(r"^\s*<!-- agent-docs\s+(\{.*?\})\s*-->", re.MULTILINE | re.DOTALL)
LINK_PATTERN = re.compile(r'\[[^\]\r\n]*\]\(\s*(?:<([^>\r\n]+)>|([^\s)]+))(?:\s+"[^"]*")?\s*\)')
KINDS = {"guide", "index", "decision", "work", "historical"}
DOCUMENT_STATUSES = {"draft", "accepted", "superseded", "historical"}
WORK_STATUSES = {"planned", "active", "blocked", "done", "abandoned"}
EXCLUDED_DIRECTORIES = {"docs/external", "docs/history/vendor/emby-sdk", "docs/.private-archives"}


def new_result(command: str) -> dict:
    return dict(schema_version=1, command=command, ok=False, repository=None,
                sessions=[], documents=[], diagnostics=[], coverage=dict(
                    metadata="agent-docs JSON", links="inline local file targets", anchors="not validated",
                    remote_urls="not fetched", legacy_business_status="not adjudicated"))


def diagnostic(result: dict, severity: str, code: str, path: str | Path, message: str) -> None:
    result["diagnostics"].append(dict(severity=severity, code=code, path=str(path), message=message))


def read_git(root: Path, *arguments: str) -> str:
    # Prevent Git's optional index refresh: all commands inspect existing repository state.
    process = subprocess.run(["git", "--no-optional-locks", "-C", str(root), *arguments],
                             capture_output=True, encoding="utf-8", check=False)
    if process.returncode:
        raise RuntimeError(process.stderr.rstrip("\r\n") or process.stdout.rstrip("\r\n"))
    return process.stdout.rstrip("\r\n")


def relative_path(path: Path, root: Path) -> str:
    try:
        return Path(os.path.relpath(path, root)).as_posix()
    except ValueError:
        # Different Windows drives have no relative path; report the actual absolute target.
        return path.as_posix()


def referenced_path(base: Path, reference: str) -> Path:
    # Repository references may originate in Windows documents; separators are portable.
    return Path(os.path.abspath(base / reference.replace("\\", "/")))


def path_key(value: str) -> str:
    return os.path.normcase(value.replace("\\", "/").rstrip("/")).replace("\\", "/")


def linked_path(path: Path) -> bool:
    attributes = path.lstat()
    # Python 3.10 on Windows exposes junctions through reparse attributes, not is_symlink().
    return stat.S_ISLNK(attributes.st_mode) or bool(
        getattr(attributes, "st_file_attributes", 0) & getattr(stat, "FILE_ATTRIBUTE_REPARSE_POINT", 0))


def markdown_files(directory: Path, root: Path, result: dict):
    pending = [directory]
    while pending:
        current = pending.pop()
        if linked_path(current):
            diagnostic(result, "warning", "linked-document-path", current,
                       "Linked paths are not traversed; inspect their source explicitly.")
            continue
        if relative_path(current, root) in EXCLUDED_DIRECTORIES:
            continue
        for item in sorted(current.iterdir(), key=lambda p: p.name):
            if linked_path(item):
                diagnostic(result, "warning", "linked-document-path", item,
                           "Linked paths are not traversed; inspect their source explicitly.")
            elif item.is_dir():
                pending.append(item)
            elif item.suffix.lower() == ".md":
                yield item


def remove_fenced_code(text: str) -> str:
    lines = []
    fence = None
    for line in text.splitlines():
        match = re.match(r"\s*(`{3,}|~{3,})", line)
        if match:
            marker = match[1]
            if fence is None:
                fence = marker
            elif marker[0] == fence[0] and len(marker) >= len(fence):
                fence = None
            lines.append("")
        else:
            lines.append(line if fence is None else "")
    return "\n".join(lines)


def read_json(text: str):
    def invalid_constant(value):
        raise ValueError(f"Not a JSON number: {value}")
    return json.loads(text, parse_constant=invalid_constant)


def string_list(value, *, nonblank=False) -> bool:
    return isinstance(value, list) and all(
        isinstance(item, str) and (not nonblank or bool(item.strip())) for item in value)


def valid_timestamp(value: str) -> bool:
    match = re.fullmatch(r"([0-9]{4}-[0-9]{2}-[0-9]{2}[Tt ][0-9]{2}:[0-9]{2}(?::[0-9]{2})?)"
                         r"(?:[.,][0-9]+)?(Z|[+-][0-9]{2}:[0-9]{2})", value)
    if match is None:
        return False
    # Python 3.10 rejects the seven fractional digits emitted by PowerShell.
    # Validate calendar/offset separately from the numeric fraction; keep the original
    # timestamp string and all its digits unchanged in the session/result.
    calendar, zone = match.groups()
    try:
        return datetime.fromisoformat(calendar + ("+00:00" if zone == "Z" else zone)).tzinfo is not None
    except ValueError:
        return False


def valid_session(session: dict, filename: str) -> bool:
    required = {"session_id", "worktree_path", "branch", "head", "scope_paths", "scope_topics",
                "activity", "updated_at", "next_action", "evidence"}
    if not required.issubset(session):
        return False
    for field in ("session_id", "worktree_path", "head", "activity", "updated_at", "next_action"):
        if not isinstance(session[field], str) or not session[field].strip():
            return False
    return (isinstance(session["branch"], str)
            and all(string_list(session[field]) for field in ("scope_paths", "scope_topics", "evidence"))
            and UUID_PATTERN.fullmatch(session["session_id"]) is not None
            and filename.casefold() == session["session_id"].casefold()
            and valid_timestamp(session["updated_at"]))


def inspect_sessions(common: Path, result: dict) -> None:
    directory = common / "agent-state/sessions"
    if not directory.exists():
        diagnostic(result, "info", "no-session-records", directory,
                   "No local session records; activity outside this store is unknown.")
        return
    for file in sorted(directory.glob("*.json")):
        if linked_path(file):
            diagnostic(result, "error", "linked-session-path", file,
                       "A linked session file is not read; inspect its source explicitly.")
            continue
        try:
            session = read_json(file.read_text(encoding="utf-8-sig"))
        except (OSError, UnicodeError, ValueError, RecursionError) as error:
            diagnostic(result, "error", "invalid-session-json", file, str(error))
            continue
        if not isinstance(session, dict) or "schema_version" not in session:
            diagnostic(result, "error", "invalid-session-schema", file,
                       "Session must be an object with schema_version.")
            continue
        if type(session["schema_version"]) is not int or session["schema_version"] != 1:
            diagnostic(result, "error", "unsupported-session-version", file,
                       f"Unsupported schema_version: {session['schema_version']}")
            continue
        if not valid_session(session, file.stem):
            diagnostic(result, "error", "invalid-session-schema", file,
                       "Invalid field type, required fields, identity/filename, scope arrays, or timestamp.")
            continue
        if not Path(session["worktree_path"]).is_dir():
            diagnostic(result, "warning", "missing-session-worktree", file,
                       f"Recorded worktree is unavailable on this host: {session['worktree_path']}")
        result["sessions"].append(session)
    if not result["sessions"] and not any(d["severity"] == "error" for d in result["diagnostics"]):
        diagnostic(result, "info", "no-session-records", directory,
                   "No local session records; activity outside this store is unknown.")
    sessions = result["sessions"]
    for i, first in enumerate(sessions):
        for second in sessions[i+1:]:
            if first["activity"] == "finished" or second["activity"] == "finished":
                continue
            topics = {topic.casefold() for topic in second["scope_topics"]}
            overlap = [topic for topic in first["scope_topics"] if topic.casefold() in topics]
            for a in first["scope_paths"]:
                for b in second["scope_paths"]:
                    a_key, b_key = path_key(a), path_key(b)
                    if a_key == b_key or a_key.startswith(b_key + "/") or b_key.startswith(a_key + "/"):
                        overlap.append(a_key)
            if overlap:
                diagnostic(result, "warning", "scope-overlap", ", ".join(overlap),
                           f"Coordinate sessions {first['session_id']} and {second['session_id']}; registration is not a lock.")


def valid_metadata(metadata) -> bool:
    if not isinstance(metadata, dict) or not {"kind", "status", "scope"}.issubset(metadata):
        return False
    kind, status = metadata["kind"], metadata["status"]
    if not isinstance(kind, str) or kind not in KINDS or not isinstance(status, str):
        return False
    if status not in (WORK_STATUSES if kind == "work" else DOCUMENT_STATUSES):
        return False
    if not string_list(metadata["scope"], nonblank=True) or not metadata["scope"]:
        return False
    if kind in {"decision", "work"}:
        identity = metadata.get("id")
        if not isinstance(identity, str) or UUID_PATTERN.fullmatch(identity) is None:
            return False
    return all(string_list(metadata[field], nonblank=True)
               for field in ("sources", "supersedes", "optional_sources", "archived_sources") if field in metadata)


def check_links(file: Path, text: str, metadata: dict, managed: bool, root: Path, result: dict) -> None:
    prose = re.sub(r"`+[^`\r\n]*`+", "", text)
    prose = re.sub(r"<!--.*?-->", "", prose, flags=re.DOTALL)
    for match in LINK_PATTERN.finditer(prose):
        target = match[1] if match[1] is not None else match[2]
        if re.match(r"(?:https?://|mailto:|#)", target, re.IGNORECASE):
            continue
        # Split the URL fragment before decoding, so encoded '#' remains a filename character.
        path = referenced_path(file.parent, unquote(target.split("#", 1)[0]))
        if path.exists():
            continue
        normalized = relative_path(path, root)
        optional = {path_key(value) for value in metadata.get("optional_sources", [])}
        if path_key(normalized) in optional:
            diagnostic(result, "info", "optional-source-unavailable", relative_path(file, root),
                       f"Optional source unavailable: {target}")
        elif managed:
            diagnostic(result, "error", "missing-link", relative_path(file, root), f"Missing local target: {target}")
        else:
            diagnostic(result, "warning", "legacy-missing-link", relative_path(file, root), f"Missing historical target: {target}")


def check_history(root: Path, result: dict) -> None:
    """Check the public lookup data. Never require or open the private repository."""
    table = root / "docs/history/paths.json"
    if table.is_file() and not linked_path(table):
        try:
            data = read_json(table.read_text(encoding="utf-8-sig"))
            if data["schema_version"] != 1 or not isinstance(data["entries"], list):
                raise ValueError("Invalid path index")
            for entry in data["entries"]:
                targets = entry["current_owners"]
                if not string_list(targets, nonblank=True):
                    raise ValueError("Invalid owner list")
                if entry["public_path"] is not None:
                    targets = [*targets, entry["public_path"]]
                for target in targets:
                    path = referenced_path(root, target)
                    if not path.is_relative_to(root) or not path.is_file():
                        diagnostic(result, "error", "missing-history-target", entry["source_path"], target)
        except (ValueError, TypeError, KeyError, AttributeError) as error:
            diagnostic(result, "error", "invalid-history-index", table, str(error))

    index = root / "docs/history/archive.md"
    text = index.read_text(encoding="utf-8-sig") if index.is_file() and not linked_path(index) else ""
    entries = re.findall(r"^### (source-[0-9a-f]{40})\n\n[^\n]+\n\n- `([^`\n]+)`\n- SHA-256 `[0-9a-f]{64}`$", text, re.M)
    paths = {path for _, path in entries}
    anchors = {anchor for anchor, _ in entries}
    if len(entries) != len(paths) or len(entries) != len(anchors) or len(entries) != text.count("### source-"):
        diagnostic(result, "error", "invalid-archive-index", index, "Incomplete or duplicate archive entries")
    for document in result["documents"]:
        name = document["path"]
        for path in document["metadata"].get("archived_sources", []):
            if path not in paths:
                diagnostic(result, "error", "missing-archive-entry", name, path)
        for anchor in re.findall(r"history/archive\.md#(source-[^\s)]+)", (root / name).read_text(encoding="utf-8-sig")):
            if anchor not in anchors:
                diagnostic(result, "error", "missing-archive-entry", name, anchor)
    if entries:
        diagnostic(result, "info", "archive-index-only", index,
                   f"{len(entries)} historical sources indexed. Original bytes unavailable in public clones.")


def check_references_and_ids(root: Path, result: dict) -> None:
    graph = {}
    identities = defaultdict(list)
    for document in result["documents"]:
        name, metadata = document["path"], document["metadata"]
        key = path_key(name)
        graph[key] = []
        for field in ("sources", "supersedes"):
            for reference in metadata.get(field, []):
                absolute = referenced_path(root, reference)
                if not absolute.exists():
                    diagnostic(result, "error", "missing-reference", name, f"Missing {field}: {reference}")
                if field == "supersedes":
                    graph[key].append(path_key(relative_path(absolute, root)))
        if "id" in metadata:
            identity = metadata["id"]
            if not isinstance(identity, str) or UUID_PATTERN.fullmatch(identity) is None:
                diagnostic(result, "error", "invalid-document-schema", name, "Document id must be a complete UUID.")
            else:
                identities[identity.casefold()].append(name)
    # An explicit traversal stack accepts long valid chains without an imposed depth limit.
    visited, visiting = set(), set()
    for initial in graph:
        if initial in visited:
            continue
        stack = [(initial, False)]
        while stack:
            node, leaving = stack.pop()
            if leaving:
                visiting.remove(node)
                visited.add(node)
            elif node in visiting:
                diagnostic(result, "error", "supersedes-cycle", node, "Replacement relationships form a cycle.")
            elif node not in visited and node in graph:
                visiting.add(node)
                stack.append((node, True))
                stack.extend((child, False) for child in reversed(graph[node]))
    for identity, paths in identities.items():
        if len(paths) > 1:
            diagnostic(result, "error", "duplicate-id", ", ".join(paths), f"Duplicate document id: {identity}")


def inspect_documents(command: str, root: Path, result: dict) -> None:
    candidates = []
    for name in ("AGENTS.md", "CLAUDE.md", "CONTEXT.md", "PLAN.md", "README.md"):
        candidate = root / name
        if candidate.is_symlink() or candidate.exists():
            if linked_path(candidate):
                diagnostic(result, "warning", "linked-document-path", candidate,
                           "Linked paths are not traversed; inspect their source explicitly.")
            else:
                candidates.append(candidate)
    docs = root / "docs"
    if docs.is_symlink() or docs.exists():
        candidates.extend(markdown_files(docs, root, result))
    for file in sorted(candidates, key=lambda p: relative_path(p, root)):
        relative = relative_path(file, root)
        try:
            text = remove_fenced_code(file.read_text(encoding="utf-8-sig"))
        except (OSError, UnicodeError) as error:
            diagnostic(result, "error", "document-read-failed", relative, str(error))
            continue
        match = METADATA_PATTERN.search(text)
        metadata = {}
        if match:
            try:
                metadata = read_json(match[1])
            except (ValueError, RecursionError) as error:
                diagnostic(result, "error", "invalid-document-metadata", relative, str(error))
                continue
            if not valid_metadata(metadata):
                diagnostic(result, "error", "invalid-document-schema", relative,
                           "Invalid kind/status/scope, identity, or reference fields.")
                continue
        elif re.search(r"<!--\s*agent-docs\b", text):
            diagnostic(result, "error", "invalid-document-metadata", relative, "Malformed agent-docs declaration.")
            continue
        result["documents"].append(dict(path=relative, managed=bool(match), metadata=metadata))
        if command == "Check":
            check_links(file, text, metadata, bool(match), root, result)
    legacy = defaultdict(list)
    for document in result["documents"]:
        normalized = document["path"].replace("docs/history/legacy/", "docs/", 1)
        match = re.match(r"^docs/(?:adr/|mediamp-mpv/adr-)\d{4}-", normalized)
        if match:
            legacy[match[0][:-1]].append(document["path"])
    for paths in legacy.values():
        if len(paths) > 1:
            diagnostic(result, "warning", "legacy-number-collision", ", ".join(paths),
                       "Legacy number is ambiguous; use the full document path.")
    if command == "Check":
        check_history(root, result)
        check_references_and_ids(root, result)


def inspect_repository(command: str, root: Path) -> dict:
    result = new_result(command)
    try:
        repository_root = read_git(root, "rev-parse", "--show-toplevel")
        common = read_git(root, "rev-parse", "--path-format=absolute", "--git-common-dir")
        result["repository"] = dict(root=repository_root, common_dir=common,
                                    branch=read_git(root, "branch", "--show-current"),
                                    head=read_git(root, "rev-parse", "HEAD"),
                                    dirty_status=read_git(root, "status", "--short"),
                                    worktree_porcelain=read_git(root, "worktree", "list", "--porcelain"))
        inspect_sessions(Path(common), result)
        if command in {"Check", "List"}:
            inspect_documents(command, Path(repository_root), result)
    except (OSError, ValueError, RuntimeError) as error:
        diagnostic(result, "error", "inspection-failed", root, str(error))
    result["ok"] = not any(d["severity"] == "error" for d in result["diagnostics"])
    return result


def emit_result(result: dict, json_output: bool) -> int:
    if json_output:
        try:
            serialized = json.dumps(result, ensure_ascii=False, allow_nan=False, indent=2)
        except (ValueError, TypeError, RecursionError) as error:
            diagnostic(result, "error", "output-serialization-failed",
                       (result.get("repository") or {}).get("root", ""), str(error))
            failure = dict(schema_version=1, command=result["command"], ok=False,
                           diagnostics=result["diagnostics"])
            print(json.dumps(failure, ensure_ascii=False, allow_nan=False, indent=2))
            return 1
        print(serialized)
    else:
        print(f"{result['command']} ok={str(result['ok']).lower()}")
        if result["repository"]:
            for key, value in result["repository"].items():
                print(f"{key}: {value}")
        if result["command"] == "List":
            for document in result["documents"]:
                metadata = document["metadata"]
                print(f"{document['path']}\t{metadata.get('kind', 'legacy')}\t{metadata.get('status', 'unreviewed')}")
        elif result["command"] == "Inspect":
            for session in result["sessions"]:
                print(f"{session['session_id']}\t{session['activity']}\t{session['worktree_path']}\t{session['next_action']}")
        else:
            print(f"Documents={len(result['documents'])} Managed={sum(d['managed'] for d in result['documents'])}")
        for item in result["diagnostics"]:
            print(f"{item['severity']}\t{item['code']}\t{item['path']}\t{item['message']}")
    return 0 if result["ok"] else 1


def main(argv: list[str] | None = None) -> int:
    # Pipe output is UTF-8 on every host, independent of Windows code pages or locale.
    sys.stdout.reconfigure(encoding="utf-8")
    sys.stderr.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", nargs="?", default="inspect", type=str.capitalize,
                        choices=("Inspect", "Check", "List"))
    parser.add_argument("--root", type=Path, default=Path.cwd(), help="Git working directory (default: current directory)")
    parser.add_argument("--json", action="store_true", help="Emit structured UTF-8 JSON")
    arguments = parser.parse_args(argv)
    return emit_result(inspect_repository(arguments.command, arguments.root), arguments.json)


if __name__ == "__main__":
    raise SystemExit(main())
