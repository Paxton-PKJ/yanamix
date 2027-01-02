#!/usr/bin/env python3
"""Static UI feedback component lint for Yanamix.

Rejects bare inline error/warning `Text(...)` calls and inline `AppBanner(...)` /
`InlineErrorBanner(...)` calls in production UI modules outside approved foundation
feedback components. Callers must use structured feedback primitives
(`LocalAppSnackbarManager` / `AppSnackbar`, `ErrorState`,
`YanamixTextField(isError = true, supportingText = ...)`, or compact capsule pills
using `resolveAppBannerColors`).
"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path

UI_SCAN_ROOTS = (
    "shared/feature",
    "shared/app-shell",
    "shared/ui",
    "shared/video-player/video-player-ui",
    "shared/danmaku/danmaku-ui",
    "app",
)

PRODUCTION_SOURCE_MARKERS = (
    "/src/commonMain/",
    "/src/main/",
    "/src/desktopMain/",
    "/src/androidMain/",
)

# Narrow file-level allowlist restricted strictly to shared foundation feedback
# primitives that intentionally render error/warning text internally.
ALLOWLISTED_FILES: dict[str, str] = {
    "shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/AppBanner.kt": (
        "Shared inline feedback banner primitive"
    ),
    "shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/AppSnackbar.kt": (
        "Shared transient snackbar primitive"
    ),
    "shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/state/ErrorState.kt": (
        "Shared full-screen error state primitive"
    ),
    "shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixForm.kt": (
        "Shared text field supportingText error primitive"
    ),
    "shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/NavigationItems.kt": (
        "Shared navigation error badge primitive"
    ),
}

# Patterns matching bare error/warning color arguments inside a Text(...) call.
BARE_ERROR_OR_WARNING_COLOR_RE = re.compile(
    r"\bcolor\s*=\s*(?:"
    r"MaterialTheme\.colorScheme\.error\b"
    r"|MaterialTheme\.colorScheme\.semanticColors\.(?:error|warning)\b"
    r"|semanticColors\.(?:error|warning)\b"
    r"|ColorError\b"
    r"|ColorWarning\b"
    r")"
)

TEXT_CALL_RE = re.compile(r"(?<![A-Za-z0-9_.])Text\s*\(")
DISALLOWED_BANNER_CALL_RE = re.compile(r"(?<![A-Za-z0-9_.])(?:AppBanner|InlineErrorBanner)\s*\(")
THROWABLE_TEXT_ARG_RE = re.compile(r"\btext\s*=\s*(?:entry\.)?throwable\b")

# File-scoped call-site exemption for domain log throwable stacktrace rows in LogViewerScreen.
LOG_VIEWER_SCREEN_REL = (
    "shared/feature/log-viewer/src/commonMain/kotlin/"
    "me/paxton/yanamix/feature/logviewer/LogViewerScreen.kt"
)


@dataclass(frozen=True)
class Violation:
    rel_path: str
    line: int
    message: str


def strip_kotlin_comments(source: str) -> str:
    """Replace line and block comments with spaces while preserving line numbers."""
    result: list[str] = []
    i = 0
    n = len(source)
    in_string = False
    in_triple_string = False
    in_char = False
    block_comment_depth = 0

    while i < n:
        ch = source[i]
        nxt = source[i + 1] if i + 1 < n else ""

        if block_comment_depth > 0:
            if ch == "/" and nxt == "*":
                block_comment_depth += 1
                result.append("  ")
                i += 2
            elif ch == "*" and nxt == "/":
                block_comment_depth -= 1
                result.append("  ")
                i += 2
            elif ch == "\n":
                result.append("\n")
                i += 1
            else:
                result.append(" ")
                i += 1
            continue

        if in_triple_string:
            if source[i : i + 3] == '"""':
                in_triple_string = False
                result.append('"""')
                i += 3
            else:
                result.append(ch)
                i += 1
            continue

        if in_string:
            result.append(ch)
            if ch == "\\" and i + 1 < n:
                result.append(source[i + 1])
                i += 2
            else:
                if ch == '"':
                    in_string = False
                i += 1
            continue

        if in_char:
            result.append(ch)
            if ch == "\\" and i + 1 < n:
                result.append(source[i + 1])
                i += 2
            else:
                if ch == "'":
                    in_char = False
                i += 1
            continue

        if ch == "/" and nxt == "/":
            while i < n and source[i] != "\n":
                result.append(" ")
                i += 1
            continue

        if ch == "/" and nxt == "*":
            block_comment_depth = 1
            result.append("  ")
            i += 2
            continue

        if source[i : i + 3] == '"""':
            in_triple_string = True
            result.append('"""')
            i += 3
            continue

        if ch == '"':
            in_string = True
            result.append(ch)
            i += 1
            continue

        if ch == "'":
            in_char = True
            result.append(ch)
            i += 1
            continue

        result.append(ch)
        i += 1

    return "".join(result)


def extract_balanced_parens(source: str, open_paren_index: int) -> tuple[str, int]:
    """Return substring inside (...) starting at open_paren_index and closing index."""
    depth = 0
    in_string = False
    in_triple_string = False
    in_char = False
    i = open_paren_index
    n = len(source)

    while i < n:
        ch = source[i]
        if in_triple_string:
            if source[i : i + 3] == '"""':
                in_triple_string = False
                i += 3
            else:
                i += 1
            continue
        if in_string:
            if ch == "\\" and i + 1 < n:
                i += 2
            else:
                if ch == '"':
                    in_string = False
                i += 1
            continue
        if in_char:
            if ch == "\\" and i + 1 < n:
                i += 2
            else:
                if ch == "'":
                    in_char = False
                i += 1
            continue

        if source[i : i + 3] == '"""':
            in_triple_string = True
            i += 3
            continue
        if ch == '"':
            in_string = True
            i += 1
            continue
        if ch == "'":
            in_char = True
            i += 1
            continue

        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                return source[open_paren_index + 1 : i], i
        i += 1

    return source[open_paren_index + 1 :], n - 1


def is_production_ui_kotlin_file(rel_path: str) -> bool:
    normalized = rel_path.replace("\\", "/")
    if not normalized.endswith(".kt"):
        return False
    if not any(normalized.startswith(f"{root}/") for root in UI_SCAN_ROOTS):
        return False
    return any(marker in normalized for marker in PRODUCTION_SOURCE_MARKERS)


def scan_kotlin_source(rel_path: str, source: str) -> list[Violation]:
    normalized = rel_path.replace("\\", "/")
    if normalized in ALLOWLISTED_FILES:
        return []

    cleaned = strip_kotlin_comments(source)
    violations: list[Violation] = []

    for match in TEXT_CALL_RE.finditer(cleaned):
        open_idx = match.end() - 1
        args_text, _ = extract_balanced_parens(cleaned, open_idx)
        if not BARE_ERROR_OR_WARNING_COLOR_RE.search(args_text):
            continue
        if normalized == LOG_VIEWER_SCREEN_REL and THROWABLE_TEXT_ARG_RE.search(args_text):
            continue

        line_number = cleaned.count("\n", 0, match.start()) + 1
        violations.append(
            Violation(
                rel_path=normalized,
                line=line_number,
                message=(
                    "Bare inline error/warning Text(...) is disallowed in UI code. "
                    "Use LocalAppSnackbarManager/AppSnackbar, ErrorState, "
                    "or YanamixTextField(isError = true, supportingText = ...)."
                ),
            )
        )

    for match in DISALLOWED_BANNER_CALL_RE.finditer(cleaned):
        line_number = cleaned.count("\n", 0, match.start()) + 1
        violations.append(
            Violation(
                rel_path=normalized,
                line=line_number,
                message=(
                    "Inline AppBanner(...)/InlineErrorBanner(...) is disallowed in UI code. "
                    "Emit transient feedback via LocalAppSnackbarManager/AppSnackbar, "
                    "or use ErrorState for full-screen load failures."
                ),
            )
        )

    violations.sort(key=lambda v: (v.line, v.message))
    return violations


def collect_target_files(root: Path, base_ref: str | None = None) -> list[Path]:
    if base_ref:
        proc = subprocess.run(
            ["git", "-c", "core.quotepath=false", "diff", "--name-only", "--diff-filter=ACMR", base_ref],
            cwd=root,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
            check=True,
        )
        candidates = [root / line.strip() for line in proc.stdout.splitlines() if line.strip()]
        return [
            path
            for path in candidates
            if path.is_file() and is_production_ui_kotlin_file(path.relative_to(root).as_posix())
        ]

    files: list[Path] = []
    for scan_root in UI_SCAN_ROOTS:
        base = root / scan_root
        if not base.exists():
            continue
        for path in sorted(base.rglob("*.kt")):
            rel = path.relative_to(root).as_posix()
            if is_production_ui_kotlin_file(rel):
                files.append(path)
    return files


def check_repository(root: Path, base_ref: str | None = None) -> list[Violation]:
    violations: list[Violation] = []
    for path in collect_target_files(root, base_ref=base_ref):
        rel = path.relative_to(root).as_posix()
        source = path.read_text(encoding="utf-8", errors="replace")
        violations.extend(scan_kotlin_source(rel, source))
    return violations


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Check UI modules for bare inline error/warning Text calls.")
    parser.add_argument("--root", type=Path, default=Path("."), help="Repository root directory")
    parser.add_argument("--base-ref", default=None, help="Optional Git ref to scan only changed files")
    args = parser.parse_args(argv)

    root = args.root.resolve()
    violations = check_repository(root, base_ref=args.base_ref)
    if violations:
        for violation in violations:
            print(f"{violation.rel_path}:{violation.line}: {violation.message}", file=sys.stderr)
        print(
            f"Found {len(violations)} feedback UI violation(s).",
            file=sys.stderr,
        )
        return 1

    print("check_feedback_ui: OK (0 feedback UI violations)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
