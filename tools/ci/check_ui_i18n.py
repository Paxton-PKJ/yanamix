#!/usr/bin/env python3
"""Static UI i18n lint for Yanamix.

Checks two invariants:
1. Production Kotlin files in UI, feature, app-shell, and app entrypoint modules
   must not contain unexempted hardcoded CJK string literals.
2. Shared Compose Multiplatform string resource bundles under
   shared/ui/foundation/src/commonMain/composeResources must maintain key and
   format-specifier parity across locales.
"""

from __future__ import annotations

import argparse
import re
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path

CJK_RE = re.compile(r"[\u3400-\u4dbf\u4e00-\u9fff]")
FORMAT_SPECIFIER_RE = re.compile(r"%(%|(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z])")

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

# Explicit, narrow allowlist for non-UI domain tables, language/filename matchers,
# and internal structured logger files whose log messages are not user-facing UI copy.
ALLOWLISTED_FILES: dict[str, str] = {
    "shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/text/TraditionalToSimplified.kt": (
        "Traditional-to-Simplified Chinese character mapping table"
    ),
    "shared/ui/mediaselect/src/commonMain/kotlin/me/paxton/yanamix/ui/mediaselect/TrackLanguageCodeFormatter.kt": (
        "Audio/subtitle track language code and name matching table"
    ),
    "shared/ui/mediaselect/src/commonMain/kotlin/me/paxton/yanamix/ui/mediaselect/MediaVersionNameCleaner.kt": (
        "Media version filename normalization patterns"
    ),
    "shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/image/EmbyImageInterceptor.kt": (
        "Internal structured image loader logging"
    ),
    "shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/image/ImageLoadLoggingInterceptor.kt": (
        "Internal structured image loader logging (asserted by BuildLogTreeTest)"
    ),
    "shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerDanmakuEffect.kt": (
        "Internal structured player danmaku logging"
    ),
    "shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerDanmakuLoader.kt": (
        "Internal structured player danmaku loader logging"
    ),
    "shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerDanmakuSettingsWriter.kt": (
        "Internal structured player danmaku settings logging"
    ),
    "shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerPageLockController.kt": (
        "Internal structured player lock controller logging"
    ),
    "shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerPlaybackEventQueue.kt": (
        "Internal player playback event queue failure diagnostic message"
    ),
    "shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerRoute.kt": (
        "Internal structured player route logging"
    ),
    "shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerScreenshotAction.kt": (
        "Internal structured screenshot logging (asserted by PlayerScreenshotActionTest)"
    ),
    "shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerTrackSwitchLogging.kt": (
        "Internal structured track switch logging"
    ),
    "shared/feature/server-management/src/commonMain/kotlin/me/paxton/yanamix/feature/servermanagement/ServerCardDetailsCacheStoreImpl.kt": (
        "Internal structured server card cache decode warning log"
    ),
    "shared/feature/settings/src/commonMain/kotlin/me/paxton/yanamix/feature/settings/DanmakuSettingsStateHolder.kt": (
        "Internal structured danmaku settings state logging"
    ),
    "shared/feature/settings/src/commonMain/kotlin/me/paxton/yanamix/feature/settings/SettingsWriteErrors.kt": (
        "Internal structured settings persistence error logging"
    ),
}

RESOURCES_DIR = Path("shared/ui/foundation/src/commonMain/composeResources")


@dataclass(frozen=True)
class Violation:
    path: str
    line: int
    message: str

    def format(self) -> str:
        if self.line > 0:
            return f"{self.path}:{self.line}: {self.message}"
        return f"{self.path}: {self.message}"


@dataclass(frozen=True)
class StringLiteral:
    line: int
    text: str
    start_index: int
    end_index: int


def _extract_kotlin_string_literals(source: str) -> list[StringLiteral]:
    """Extract string literals from Kotlin source while ignoring comments."""
    literals: list[StringLiteral] = []
    n = len(source)
    i = 0
    line = 1

    while i < n:
        ch = source[i]

        # Line comment
        if ch == "/" and i + 1 < n and source[i + 1] == "/":
            i += 2
            while i < n and source[i] != "\n":
                i += 1
            continue

        # Block comment (Kotlin supports nested block comments)
        if ch == "/" and i + 1 < n and source[i + 1] == "*":
            depth = 1
            i += 2
            while i < n and depth > 0:
                if source[i] == "\n":
                    line += 1
                    i += 1
                elif source[i] == "/" and i + 1 < n and source[i + 1] == "*":
                    depth += 1
                    i += 2
                elif source[i] == "*" and i + 1 < n and source[i + 1] == "/":
                    depth -= 1
                    i += 2
                else:
                    i += 1
            continue

        # Char literal
        if ch == "'":
            i += 1
            if i < n and source[i] == "\\":
                i += 2
            elif i < n:
                i += 1
            if i < n and source[i] == "'":
                i += 1
            continue

        # Raw triple-quoted string literal
        if source.startswith('"""', i):
            start_idx = i
            start_line = line
            i += 3
            content_start = i
            while i < n and not source.startswith('"""', i):
                if source[i] == "\n":
                    line += 1
                i += 1
            content = source[content_start:i]
            if source.startswith('"""', i):
                i += 3
            literals.append(StringLiteral(start_line, content, start_idx, i))
            continue

        # Standard double-quoted string literal
        if ch == '"':
            start_idx = i
            start_line = line
            i += 1
            buf: list[str] = []
            while i < n:
                c = source[i]
                if c == "\\":
                    if i + 1 < n:
                        buf.append(source[i : i + 2])
                        if source[i + 1] == "\n":
                            line += 1
                        i += 2
                    else:
                        i += 1
                    continue
                if c == '"':
                    i += 1
                    break
                if c == "\n":
                    line += 1
                buf.append(c)
                i += 1
            literals.append(StringLiteral(start_line, "".join(buf), start_idx, i))
            continue

        if ch == "\n":
            line += 1
        i += 1

    return literals


def _find_localized_context_ranges(source: str) -> list[tuple[int, int]]:
    """Return character ranges that belong to explicit multi-locale UI tables/branches.

    The codebase already contains structured bilingual helpers using:
    - localizedAppText(english = ..., simplifiedChinese = ...)
    - when (language / appDisplayLanguage / AppLanguageSettings.lockedDisplayLanguage) {
          AppDisplayLanguage.SimplifiedChinese -> ...
      }
    - if (isChinese) ... / if (language == AppDisplayLanguage.SimplifiedChinese) ...
    Strings inside those explicit multi-locale constructs are exempt; standalone
    unlocalized CJK literals outside them are flagged.
    """
    ranges: list[tuple[int, int]] = []

    def scan_delimited(open_idx: int, open_ch: str, close_ch: str) -> int:
        depth = 0
        i = open_idx
        n = len(source)
        in_str = False
        while i < n:
            c = source[i]
            if in_str:
                if c == "\\":
                    i += 2
                    continue
                if c == '"':
                    in_str = False
                i += 1
                continue
            if c == '"':
                in_str = True
                i += 1
                continue
            if c == open_ch:
                depth += 1
            elif c == close_ch:
                depth -= 1
                if depth == 0:
                    return i + 1
            i += 1
        return n

    # 1. localizedAppText(...) calls
    for match in re.finditer(r"\blocalizedAppText\s*\(", source):
        paren_idx = match.end() - 1
        ranges.append((match.start(), scan_delimited(paren_idx, "(", ")")))

    # 2. when (...) blocks dispatching on AppDisplayLanguage
    for match in re.finditer(r"\bwhen\s*\([^)]*\)\s*\{", source):
        brace_idx = match.end() - 1
        end_idx = scan_delimited(brace_idx, "{", "}")
        block = source[brace_idx:end_idx]
        if "AppDisplayLanguage." in block:
            ranges.append((match.start(), end_idx))

    # 3. Explicit language-conditional if (...) blocks (e.g., if (isChinese) / if (language == AppDisplayLanguage...))
    for match in re.finditer(
        r"\bif\s*\(([^)]*(?:isChinese|isSimplifiedChinese|AppDisplayLanguage\.)[^)]*)\)",
        source,
    ):
        pos = match.end()
        while pos < len(source) and source[pos].isspace():
            pos += 1
        if pos < len(source) and source[pos] == "{":
            end_idx = scan_delimited(pos, "{", "}")
            ranges.append((match.start(), end_idx))
        else:
            # Single-line expression if-branch (up to end of line or else)
            newline_idx = source.find("\n", pos)
            ranges.append((match.start(), len(source) if newline_idx == -1 else newline_idx))

    # 4. Inline AppDisplayLanguage.SimplifiedChinese -> ... expressions
    for match in re.finditer(r"AppDisplayLanguage\.(?:SimplifiedChinese|TraditionalChinese)\s*->", source):
        newline_idx = source.find("\n", match.end())
        ranges.append((match.start(), len(source) if newline_idx == -1 else newline_idx))

    return ranges


def _is_in_ranges(index: int, ranges: list[tuple[int, int]]) -> bool:
    return any(start <= index < end for start, end in ranges)


def scan_kotlin_file(path: Path, rel_path: str) -> list[Violation]:
    """Scan a single Kotlin file for unexempted hardcoded CJK string literals."""
    if rel_path in ALLOWLISTED_FILES:
        return []

    source = path.read_text(encoding="utf-8")
    if not CJK_RE.search(source):
        return []

    literals = _extract_kotlin_string_literals(source)
    if not literals:
        return []

    localized_ranges = _find_localized_context_ranges(source)
    violations: list[Violation] = []
    for literal in literals:
        if not CJK_RE.search(literal.text):
            continue
        if _is_in_ranges(literal.start_index, localized_ranges):
            continue
        snippet = literal.text.replace("\n", "\\n")
        if len(snippet) > 60:
            snippet = snippet[:57] + "..."
        violations.append(
            Violation(
                path=rel_path,
                line=literal.line,
                message=f'Hardcoded CJK UI string literal: "{snippet}"',
            )
        )
    return violations


def iter_ui_kotlin_files(repo_root: Path) -> list[tuple[Path, str]]:
    """Collect production Kotlin files across UI, feature, app-shell, and app modules."""
    results: list[tuple[Path, str]] = []
    for root_rel in UI_SCAN_ROOTS:
        scan_root = repo_root / root_rel
        if not scan_root.exists():
            continue
        for kt_file in sorted(scan_root.rglob("*.kt")):
            rel_posix = kt_file.relative_to(repo_root).as_posix()
            if "/build/" in f"/{rel_posix}":
                continue
            if any(marker in f"/{rel_posix}" for marker in PRODUCTION_SOURCE_MARKERS):
                results.append((kt_file, rel_posix))
    return results


def _parse_strings_xml(path: Path, rel_path: str) -> tuple[dict[str, str], list[Violation]]:
    violations: list[Violation] = []
    entries: dict[str, str] = {}
    try:
        tree = ET.parse(path)
    except ET.ParseError as exc:
        return entries, [Violation(rel_path, 0, f"Invalid XML: {exc}")]

    root = tree.getroot()
    if root.tag != "resources":
        violations.append(Violation(rel_path, 0, f"Expected <resources> root element, found <{root.tag}>"))
        return entries, violations

    for elem in root.findall("string"):
        name = elem.attrib.get("name")
        if not name:
            violations.append(Violation(rel_path, 0, "<string> entry missing required 'name' attribute"))
            continue
        if name in entries:
            violations.append(Violation(rel_path, 0, f"Duplicate string resource key '{name}'"))
            continue
        entries[name] = "".join(elem.itertext())
    return entries, violations


def _extract_format_specifiers(text: str) -> list[str]:
    specifiers: list[str] = []
    for match in FORMAT_SPECIFIER_RE.finditer(text):
        token = match.group(1)
        if token == "%":
            continue
        specifiers.append(match.group(0))
    return sorted(specifiers)


def validate_string_resources(repo_root: Path) -> list[Violation]:
    """Validate key parity and format-specifier parity across Compose string bundles."""
    resources_root = repo_root / RESOURCES_DIR
    default_xml = resources_root / "values" / "strings.xml"
    zh_cn_xml = resources_root / "values-zh-rCN" / "strings.xml"
    zh_tw_xml = resources_root / "values-zh-rTW" / "strings.xml"

    violations: list[Violation] = []
    if not default_xml.exists():
        return [Violation(default_xml.relative_to(repo_root).as_posix(), 0, "Missing default strings.xml bundle")]
    if not zh_cn_xml.exists():
        return [Violation(zh_cn_xml.relative_to(repo_root).as_posix(), 0, "Missing values-zh-rCN/strings.xml bundle")]

    default_rel = default_xml.relative_to(repo_root).as_posix()
    zh_cn_rel = zh_cn_xml.relative_to(repo_root).as_posix()
    default_entries, default_errors = _parse_strings_xml(default_xml, default_rel)
    zh_cn_entries, zh_cn_errors = _parse_strings_xml(zh_cn_xml, zh_cn_rel)
    violations.extend(default_errors)
    violations.extend(zh_cn_errors)

    missing_in_zh_cn = sorted(set(default_entries) - set(zh_cn_entries))
    extra_in_zh_cn = sorted(set(zh_cn_entries) - set(default_entries))
    for key in missing_in_zh_cn:
        violations.append(Violation(zh_cn_rel, 0, f"Missing Simplified Chinese translation for key '{key}'"))
    for key in extra_in_zh_cn:
        violations.append(Violation(zh_cn_rel, 0, f"Orphan key '{key}' not present in default values/strings.xml"))

    for key in sorted(set(default_entries) & set(zh_cn_entries)):
        expected_specs = _extract_format_specifiers(default_entries[key])
        actual_specs = _extract_format_specifiers(zh_cn_entries[key])
        if expected_specs != actual_specs:
            violations.append(
                Violation(
                    zh_cn_rel,
                    0,
                    f"Format specifier mismatch for key '{key}': expected {expected_specs}, got {actual_specs}",
                )
            )

    if zh_tw_xml.exists():
        zh_tw_rel = zh_tw_xml.relative_to(repo_root).as_posix()
        zh_tw_entries, zh_tw_errors = _parse_strings_xml(zh_tw_xml, zh_tw_rel)
        violations.extend(zh_tw_errors)
        for key in sorted(set(zh_tw_entries) - set(default_entries)):
            violations.append(Violation(zh_tw_rel, 0, f"Orphan key '{key}' not present in default values/strings.xml"))
        for key in sorted(set(default_entries) & set(zh_tw_entries)):
            expected_specs = _extract_format_specifiers(default_entries[key])
            actual_specs = _extract_format_specifiers(zh_tw_entries[key])
            if expected_specs != actual_specs:
                violations.append(
                    Violation(
                        zh_tw_rel,
                        0,
                        f"Format specifier mismatch for key '{key}': expected {expected_specs}, got {actual_specs}",
                    )
                )

    return violations


def run_checks(repo_root: Path) -> list[Violation]:
    violations: list[Violation] = []
    for kt_file, rel_posix in iter_ui_kotlin_files(repo_root):
        violations.extend(scan_kotlin_file(kt_file, rel_posix))
    violations.extend(validate_string_resources(repo_root))
    return violations


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Check UI modules for hardcoded CJK strings and resource parity.")
    parser.add_argument(
        "--root",
        type=Path,
        default=Path(__file__).resolve().parents[2],
        help="Repository root directory (defaults to repo root).",
    )
    args = parser.parse_args(argv)
    repo_root = args.root.resolve()

    violations = run_checks(repo_root)
    if violations:
        print(f"UI i18n check failed with {len(violations)} violation(s):", file=sys.stderr)
        for violation in violations:
            print(f"  - {violation.format()}", file=sys.stderr)
        return 1

    checked_files = len(iter_ui_kotlin_files(repo_root))
    print(f"UI i18n check passed ({checked_files} Kotlin files + Compose string resource bundles verified).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
