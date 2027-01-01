#!/usr/bin/env python3
"""Static lint guard against direct logging bypasses in Yanamix production Kotlin sources.

Production Kotlin code must route diagnostics through AppLogger (or module-boundary
diagnostic callbacks bridged to AppLogger) rather than writing directly to stdout/stderr,
calling printStackTrace(), or calling android.util.Log directly.

Only a narrow, explicitly justified set of platform sinks, pre-DI bootstrap code,
recursion-safe log-store fallbacks, and standalone experimental probes are allowlisted.
"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path

PRODUCTION_SOURCE_RE = re.compile(r"(?:^|/)src/(?:[A-Za-z0-9_]*Main|main)/")
EXCLUDED_DIR_PARTS = frozenset({"build", ".gradle", ".git", ".idea"})

ALLOWLISTED_FILES = frozenset(
    {
        # Desktop AppLogger stdout/stderr sink and lock-free mpv native log fallback.
        "shared/platform/desktop/src/desktopMain/kotlin/me/paxton/yanamix/platform/desktop/DesktopPlatformModule.kt",
        # Android AppLogger Logcat sink.
        "shared/platform/android/src/androidMain/kotlin/me/paxton/yanamix/platform/android/AndroidPlatformModule.kt",
        # Log file store self-diagnostic fallback (cannot recurse into AppLogger).
        "shared/platform/api/src/commonMain/kotlin/me/paxton/yanamix/platform/api/logging/LaunchLogFileStore.kt",
        # Crash writer self-diagnostic stderr fallback (cannot recurse into AppLogger).
        "shared/platform/api/src/commonMain/kotlin/me/paxton/yanamix/platform/api/logging/FileCrashReporter.kt",
        # Uncaught coroutine failure stderr fallback used only when AppLogger is absent or throws.
        "shared/platform/api/src/commonMain/kotlin/me/paxton/yanamix/platform/api/logging/CoroutineFailureReporter.kt",
        # Formats Throwable stack traces into an in-memory StringWriter via PrintWriter for log/crash persistence.
        "shared/platform/api/src/commonMain/kotlin/me/paxton/yanamix/platform/api/logging/StackTraceFormatter.kt",
        # Pre-DI interactive CLI portable maintenance command.
        "app/desktop/src/main/kotlin/me/paxton/yanamix/PortableStartup.kt",
    }
)

ALLOWLISTED_PREFIXES = (
    # Standalone experimental probe outside the main app runtime.
    "experiments/transparent-overlay-probe/",
)


@dataclass(frozen=True)
class BypassRule:
    name: str
    pattern: re.Pattern[str]
    message: str


BYPASS_RULES: tuple[BypassRule, ...] = (
    BypassRule(
        name="println",
        pattern=re.compile(r"(?:\bkotlin\.io\.|(?<!\.)\b)println\s*\("),
        message="Direct println(...) bypasses AppLogger",
    ),
    BypassRule(
        name="print",
        pattern=re.compile(r"(?<!\bfun\s)(?:\bkotlin\.io\.|(?<!\.)\b)print\s*\("),
        message="Direct print(...) bypasses AppLogger",
    ),
    BypassRule(
        name="system-stream",
        pattern=re.compile(r"\bSystem\.(?:out|err)\b"),
        message="Direct System.out/System.err access bypasses AppLogger",
    ),
    BypassRule(
        name="printStackTrace",
        pattern=re.compile(r"\.\s*printStackTrace\s*\("),
        message="Direct printStackTrace() bypasses AppLogger",
    ),
    BypassRule(
        name="android-log-import",
        pattern=re.compile(r"\bandroid\.util\.Log\b"),
        message="Direct android.util.Log reference bypasses AppLogger",
    ),
    BypassRule(
        name="android-log-call",
        pattern=re.compile(r"(?<!\.)\bLog\.(?:v|d|i|w|e|wtf)\s*\("),
        message="Direct Log.<level>(...) call bypasses AppLogger",
    ),
)


@dataclass(frozen=True)
class Violation:
    rel_path: str
    line_no: int
    rule: str
    message: str
    source_line: str


def is_production_kotlin_path(rel_posix_path: str) -> bool:
    if not rel_posix_path.endswith(".kt"):
        return False
    parts = rel_posix_path.split("/")
    if any(part in EXCLUDED_DIR_PARTS for part in parts):
        return False
    return PRODUCTION_SOURCE_RE.search(rel_posix_path) is not None


def is_allowlisted(rel_posix_path: str) -> bool:
    if rel_posix_path in ALLOWLISTED_FILES:
        return True
    return any(rel_posix_path.startswith(prefix) for prefix in ALLOWLISTED_PREFIXES)


def strip_kotlin_comments_and_strings(source: str) -> str:
    """Replace Kotlin comments and string/char literals with spaces while preserving newlines."""
    out: list[str] = []
    n = len(source)
    i = 0
    block_comment_depth = 0

    while i < n:
        ch = source[i]

        if block_comment_depth > 0:
            if ch == "/" and i + 1 < n and source[i + 1] == "*":
                block_comment_depth += 1
                out.append("  ")
                i += 2
            elif ch == "*" and i + 1 < n and source[i + 1] == "/":
                block_comment_depth -= 1
                out.append("  ")
                i += 2
            elif ch == "\n":
                out.append("\n")
                i += 1
            else:
                out.append(" ")
                i += 1
            continue

        # Line comment: // ...
        if ch == "/" and i + 1 < n and source[i + 1] == "/":
            out.append("  ")
            i += 2
            while i < n and source[i] != "\n":
                out.append(" ")
                i += 1
            continue

        # Block comment: /* ... */ (supports Kotlin nesting)
        if ch == "/" and i + 1 < n and source[i + 1] == "*":
            block_comment_depth = 1
            out.append("  ")
            i += 2
            continue

        # Triple-quoted raw string: """ ... """
        if ch == '"' and i + 2 < n and source[i + 1] == '"' and source[i + 2] == '"':
            out.append("   ")
            i += 3
            while i < n:
                if source[i] == '"' and i + 2 < n and source[i + 1] == '"' and source[i + 2] == '"':
                    # Consume trailing quotes in sequences of >3 quotes (e.g. """"foo"""").
                    while i + 3 < n and source[i + 3] == '"':
                        out.append(" ")
                        i += 1
                    out.append("   ")
                    i += 3
                    break
                out.append("\n" if source[i] == "\n" else " ")
                i += 1
            continue

        # Regular string literal: "..."
        if ch == '"':
            out.append(" ")
            i += 1
            while i < n:
                c = source[i]
                if c == "\\" and i + 1 < n:
                    out.append(" ")
                    out.append("\n" if source[i + 1] == "\n" else " ")
                    i += 2
                    continue
                if c == '"':
                    out.append(" ")
                    i += 1
                    break
                if c == "\n":
                    out.append("\n")
                    i += 1
                    break
                out.append(" ")
                i += 1
            continue

        # Character literal: '...'
        if ch == "'":
            out.append(" ")
            i += 1
            while i < n:
                c = source[i]
                if c == "\\" and i + 1 < n:
                    out.append("  ")
                    i += 2
                    continue
                if c == "'":
                    out.append(" ")
                    i += 1
                    break
                if c == "\n":
                    out.append("\n")
                    i += 1
                    break
                out.append(" ")
                i += 1
            continue

        out.append(ch)
        i += 1

    return "".join(out)


def scan_kotlin_source(rel_posix_path: str, source: str) -> list[Violation]:
    if not is_production_kotlin_path(rel_posix_path) or is_allowlisted(rel_posix_path):
        return []

    raw_lines = source.splitlines()
    stripped_lines = strip_kotlin_comments_and_strings(source).splitlines()
    violations: list[Violation] = []

    for index, stripped_line in enumerate(stripped_lines):
        if not stripped_line.strip():
            continue
        raw_line = raw_lines[index] if index < len(raw_lines) else stripped_line
        for rule in BYPASS_RULES:
            if rule.pattern.search(stripped_line):
                violations.append(
                    Violation(
                        rel_path=rel_posix_path,
                        line_no=index + 1,
                        rule=rule.name,
                        message=rule.message,
                        source_line=raw_line.strip(),
                    )
                )

    return violations


def collect_candidate_files(repo_root: Path, base_ref: str | None = None) -> list[Path]:
    if base_ref:
        proc = subprocess.run(
            ["git", "-c", "core.quotepath=false", "diff", "--name-only", "--diff-filter=ACMR", f"{base_ref}...HEAD"],
            cwd=repo_root,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            check=True,
        )
        paths: list[Path] = []
        for line in proc.stdout.splitlines():
            rel = line.strip().replace("\\", "/")
            if not rel or not is_production_kotlin_path(rel) or is_allowlisted(rel):
                continue
            full = repo_root / rel
            if full.is_file():
                paths.append(full)
        return sorted(paths)

    candidates: list[Path] = []
    for path in repo_root.rglob("*.kt"):
        if not path.is_file():
            continue
        rel = path.relative_to(repo_root).as_posix()
        if is_production_kotlin_path(rel) and not is_allowlisted(rel):
            candidates.append(path)
    return sorted(candidates)


def scan_repository(repo_root: Path, base_ref: str | None = None) -> list[Violation]:
    violations: list[Violation] = []
    for file_path in collect_candidate_files(repo_root, base_ref=base_ref):
        rel = file_path.relative_to(repo_root).as_posix()
        source = file_path.read_text(encoding="utf-8", errors="replace")
        violations.extend(scan_kotlin_source(rel, source))
    return violations


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Check production Kotlin sources for direct logging bypasses."
    )
    parser.add_argument(
        "--root",
        type=Path,
        default=Path(__file__).resolve().parents[2],
        help="Repository root directory (defaults to repo root containing tools/ci).",
    )
    parser.add_argument(
        "--base-ref",
        default=None,
        help="Optional git base ref to limit scanning to files changed since base-ref...HEAD.",
    )
    args = parser.parse_args(argv)

    repo_root = args.root.resolve()
    violations = scan_repository(repo_root, base_ref=args.base_ref)
    if violations:
        print(f"Found {len(violations)} production logging bypass(es):", file=sys.stderr)
        for v in violations:
            print(f"  {v.rel_path}:{v.line_no}: [{v.rule}] {v.message}", file=sys.stderr)
            print(f"    {v.source_line}", file=sys.stderr)
        return 1

    print("check_logging_bypasses: OK (0 unallowlisted production logging bypasses).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
