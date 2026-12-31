#!/usr/bin/env python3
"""Static UI i18n lint for Yanamix.

Checks two invariants:
1. Shared Compose Multiplatform string resource bundles under
   shared/ui/strings/src/commonMain/composeResources (values, values-zh-rCN,
   values-zh-rTW) must exist, have no empty directories, contain no duplicate
   keys, maintain three-way key/type parity, use language-applicable CLDR
   plural categories (including required 'other'), and keep positional format
   argument indices and types consistent across locales.
2. Production Kotlin files in UI, feature, app-shell, and app entrypoint
   modules must not contain unexempted hardcoded CJK UI string literals.
   Existing non-UI logging/diagnostic calls are exempted at the call-site level
   rather than via broad whole-directory allowlists. Optional --base-ref limits
   Kotlin scanning to newly added/modified lines while still validating all
   Compose string resources in full.
"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path

CJK_RE = re.compile(r"[\u3400-\u4dbf\u4e00-\u9fff]")

# Positional printf-style specifier: %1$s, %2$d, %1$.1f, %1$02d, etc.
POSITIONAL_SPEC_RE = re.compile(r"%(\d+)\$([-#+ 0,(]*\d*(?:\.\d+)?)([a-zA-Z])")
# Non-positional specifier: %s, %d, %.1f, etc. (disallowed in Compose resources).
NON_POSITIONAL_SPEC_RE = re.compile(r"%([-#+ 0,(]*\d*(?:\.\d+)?)([sdfoxXeEgGcbaAhH])")
VALID_FORMAT_CONVERSIONS = frozenset("sdfoxXeEgGcbaAhH")

VALID_PLURAL_QUANTITIES = frozenset({"zero", "one", "two", "few", "many", "other"})
SUPPORTED_RESOURCE_TAGS = frozenset({"string", "plurals", "string-array"})

RESOURCES_DIR = Path("shared/ui/strings/src/commonMain/composeResources")


@dataclass(frozen=True)
class LocaleBundleSpec:
    dir_name: str
    locale_label: str
    allowed_plurals: frozenset[str]
    required_plurals: frozenset[str]


DEFAULT_LOCALE_SPEC = LocaleBundleSpec(
    dir_name="values",
    locale_label="default (en)",
    allowed_plurals=frozenset({"one", "other"}),
    required_plurals=frozenset({"one", "other"}),
)

REQUIRED_LOCALE_SPECS: tuple[LocaleBundleSpec, ...] = (
    DEFAULT_LOCALE_SPEC,
    LocaleBundleSpec(
        dir_name="values-zh-rCN",
        locale_label="Simplified Chinese (zh-rCN)",
        allowed_plurals=frozenset({"other"}),
        required_plurals=frozenset({"other"}),
    ),
    LocaleBundleSpec(
        dir_name="values-zh-rTW",
        locale_label="Traditional Chinese (zh-rTW)",
        allowed_plurals=frozenset({"other"}),
        required_plurals=frozenset({"other"}),
    ),
)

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

# Narrow file-level allowlist restricted strictly to pure non-UI domain lookup
# tables and pure structured-log formatting helpers (never UI screens or whole
# directories).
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
    "shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/image/ImageLoadLoggingInterceptor.kt": (
        "Pure structured image loader logging interceptor"
    ),
    "shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerDanmakuSettingsWriter.kt": (
        "Pure danmaku settings persistence and log writer"
    ),
    "shared/feature/player/src/commonMain/kotlin/me/paxton/yanamix/feature/player/PlayerTrackSwitchLogging.kt": (
        "Pure track switch log formatting helper"
    ),
}

# Call-site patterns for non-UI logging and diagnostic messages. Matching at
# call sites avoids exempting entire UI files or directories.
NON_UI_CALL_PATTERNS: tuple[re.Pattern[str], ...] = (
    # Structured/app logger calls: logger.log(...), appLogger?.log(...), logger.warn(...)
    re.compile(
        r"(?:\b\w*[Ll]ogger|\blog)\s*\??\.\s*(?:log|d|i|w|e|v|debug|info|warn|warning|error|verbose|trace)\s*\("
    ),
    # Android Log.d/i/w/e/v/wtf(...)
    re.compile(r"\bLog\s*\.\s*(?:d|i|w|e|v|wtf)\s*\("),
    # Stdout / stderr diagnostics
    re.compile(r"\bSystem\s*\.\s*(?:err|out)\s*\.\s*print(?:ln)?\s*\("),
    # Kotlin exceptions and preconditions
    re.compile(
        r"\b(?:IllegalStateException|IllegalArgumentException|UnsupportedOperationException|"
        r"RuntimeException|IOException|AssertionError|require|check|error)\s*\("
    ),
    # Internal domain error diagnostic constructors
    re.compile(r"\bDomainError\s*\.\s*\w+\s*\("),
    # Internal settings/log reporting helpers
    re.compile(r"\b(?:reportRead|reportReadFailure|reportFailure|launchWrite|launchSettingsWrite)\s*\("),
    re.compile(r"\bwriteErrors\s*\??\.\s*(?:report|reportRead)\s*\("),
)

# Named arguments / parameters that exclusively carry internal log/diagnostic strings.
NON_UI_NAMED_ARG_RE = re.compile(
    r"\b(?:logMessage|logPrefix|diagnosticMessage)(?:\s*:\s*[\w.?<>]+)?\s*="
)

HUNK_HEADER_RE = re.compile(r"^@@ -\d+(?:,\d+)? \+(\d+)(?:,(\d+))? @@")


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
    end_line: int
    text: str
    start_index: int
    end_index: int


@dataclass(frozen=True)
class ResourceEntry:
    kind: str  # "string", "plurals", "string-array"
    name: str
    formatted: bool = True
    string_value: str | None = None
    plural_items: dict[str, str] | None = None
    array_items: tuple[str, ...] | None = None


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
            literals.append(StringLiteral(start_line, line, content, start_idx, i))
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
            literals.append(StringLiteral(start_line, line, "".join(buf), start_idx, i))
            continue

        if ch == "\n":
            line += 1
        i += 1

    return literals


def _scan_delimited(source: str, open_idx: int, open_ch: str, close_ch: str) -> int:
    """Scan a balanced delimited region while skipping comments and strings."""
    depth = 0
    i = open_idx
    n = len(source)
    while i < n:
        c = source[i]
        # Line comment
        if c == "/" and i + 1 < n and source[i + 1] == "/":
            i += 2
            while i < n and source[i] != "\n":
                i += 1
            continue
        # Block comment
        if c == "/" and i + 1 < n and source[i + 1] == "*":
            comment_depth = 1
            i += 2
            while i < n and comment_depth > 0:
                if source[i] == "/" and i + 1 < n and source[i + 1] == "*":
                    comment_depth += 1
                    i += 2
                elif source[i] == "*" and i + 1 < n and source[i + 1] == "/":
                    comment_depth -= 1
                    i += 2
                else:
                    i += 1
            continue
        # Triple-quoted string
        if source.startswith('"""', i):
            i += 3
            while i < n and not source.startswith('"""', i):
                i += 1
            if source.startswith('"""', i):
                i += 3
            continue
        # Standard string
        if c == '"':
            i += 1
            while i < n:
                if source[i] == "\\":
                    i += 2
                    continue
                if source[i] == '"':
                    i += 1
                    break
                i += 1
            continue
        # Char literal
        if c == "'":
            i += 1
            if i < n and source[i] == "\\":
                i += 2
            elif i < n:
                i += 1
            if i < n and source[i] == "'":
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


def _scan_expression_end(source: str, start_idx: int) -> int:
    """Scan the end of a named argument value expression (until top-level ',', ')', or newline)."""
    i = start_idx
    n = len(source)
    paren_depth = 0
    brace_depth = 0
    while i < n:
        c = source[i]
        if source.startswith('"""', i):
            i += 3
            while i < n and not source.startswith('"""', i):
                i += 1
            if source.startswith('"""', i):
                i += 3
            continue
        if c == '"':
            i += 1
            while i < n:
                if source[i] == "\\":
                    i += 2
                    continue
                if source[i] == '"':
                    i += 1
                    break
                i += 1
            continue
        if c == "(":
            paren_depth += 1
        elif c == ")":
            if paren_depth == 0 and brace_depth == 0:
                return i
            paren_depth -= 1
        elif c == "{":
            brace_depth += 1
        elif c == "}":
            if brace_depth == 0 and paren_depth == 0:
                return i
            brace_depth -= 1
        elif c in (",", "\n") and paren_depth == 0 and brace_depth == 0:
            return i
        i += 1
    return n


def _find_exempt_context_ranges(source: str) -> list[tuple[int, int]]:
    """Return character ranges that are exempt from hardcoded UI CJK checks.

    Covers:
    1. Explicit multi-locale UI constructs (localizedAppText, AppDisplayLanguage
       when/if branches).
    2. Non-UI logging and diagnostic call sites (logger.log, System.err.println,
       Log.*, DomainError.*, precondition/exception constructors, and named
       logMessage/logPrefix/diagnosticMessage arguments).
    """
    ranges: list[tuple[int, int]] = []

    # 1. localizedAppText(...) calls
    for match in re.finditer(r"\blocalizedAppText\s*\(", source):
        paren_idx = match.end() - 1
        ranges.append((match.start(), _scan_delimited(source, paren_idx, "(", ")")))

    # 2. when (...) blocks dispatching on AppDisplayLanguage
    for match in re.finditer(r"\bwhen\s*\([^)]*\)\s*\{", source):
        brace_idx = match.end() - 1
        end_idx = _scan_delimited(source, brace_idx, "{", "}")
        block = source[brace_idx:end_idx]
        if "AppDisplayLanguage." in block:
            ranges.append((match.start(), end_idx))

    # 3. Explicit language-conditional if (...) blocks
    for match in re.finditer(
        r"\bif\s*\(([^)]*(?:isChinese|isSimplifiedChinese|AppDisplayLanguage\.)[^)]*)\)",
        source,
    ):
        pos = match.end()
        while pos < len(source) and source[pos].isspace():
            pos += 1
        if pos < len(source) and source[pos] == "{":
            end_idx = _scan_delimited(source, pos, "{", "}")
            ranges.append((match.start(), end_idx))
        else:
            newline_idx = source.find("\n", pos)
            ranges.append((match.start(), len(source) if newline_idx == -1 else newline_idx))

    # 4. Inline AppDisplayLanguage.SimplifiedChinese / TraditionalChinese -> ...
    for match in re.finditer(r"AppDisplayLanguage\.(?:SimplifiedChinese|TraditionalChinese)\s*->", source):
        newline_idx = source.find("\n", match.end())
        ranges.append((match.start(), len(source) if newline_idx == -1 else newline_idx))

    # 5. Non-UI logging and diagnostic call sites
    for pattern in NON_UI_CALL_PATTERNS:
        for match in pattern.finditer(source):
            paren_idx = match.end() - 1
            ranges.append((match.start(), _scan_delimited(source, paren_idx, "(", ")")))

    # 6. Named internal logging/diagnostic arguments (e.g., logMessage = "...")
    for match in NON_UI_NAMED_ARG_RE.finditer(source):
        ranges.append((match.start(), _scan_expression_end(source, match.end())))

    return ranges


def _is_in_ranges(index: int, ranges: list[tuple[int, int]]) -> bool:
    return any(start <= index < end for start, end in ranges)


def scan_kotlin_file(
    path: Path,
    rel_path: str,
    *,
    only_lines: set[int] | None = None,
) -> list[Violation]:
    """Scan a single Kotlin file for unexempted hardcoded CJK UI string literals."""
    if rel_path in ALLOWLISTED_FILES:
        return []

    source = path.read_text(encoding="utf-8")
    if not CJK_RE.search(source):
        return []

    literals = _extract_kotlin_string_literals(source)
    if not literals:
        return []

    exempt_ranges = _find_exempt_context_ranges(source)
    violations: list[Violation] = []
    for literal in literals:
        if only_lines is not None:
            literal_lines = set(range(literal.line, literal.end_line + 1))
            if not (literal_lines & only_lines):
                continue
        if not CJK_RE.search(literal.text):
            continue
        if _is_in_ranges(literal.start_index, exempt_ranges):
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


def _collect_added_lines(repo_root: Path, base_ref: str) -> dict[str, set[int]]:
    """Collect added/modified line numbers per file relative to base_ref."""
    proc = subprocess.run(
        ["git", "-c", "core.quotepath=false", "diff", "-U0", "--no-color", base_ref],
        cwd=repo_root,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
        check=False,
    )
    if proc.returncode != 0:
        raise RuntimeError(f"git diff against '{base_ref}' failed: {proc.stderr.strip()}")

    added_by_file: dict[str, set[int]] = {}
    current_file: str | None = None
    for raw_line in proc.stdout.splitlines():
        if raw_line.startswith("+++ b/"):
            current_file = raw_line[6:]
            continue
        if raw_line.startswith("+++ /dev/null"):
            current_file = None
            continue
        if current_file is None:
            continue
        match = HUNK_HEADER_RE.match(raw_line)
        if not match:
            continue
        start_line = int(match.group(1))
        count = int(match.group(2)) if match.group(2) is not None else 1
        if count == 0:
            continue
        file_lines = added_by_file.setdefault(current_file, set())
        file_lines.update(range(start_line, start_line + count))
    return added_by_file


def _parse_format_specifiers(
    text: str,
    *,
    formatted: bool = True,
    check_contiguous: bool = True,
) -> tuple[dict[int, str], list[str]]:
    """Parse positional format specifiers left-to-right, handling %% escapes.

    Returns (index_to_conversion_type, error_messages).
    """
    if not formatted:
        return {}, []

    index_types: dict[int, str] = {}
    errors: list[str] = []
    n = len(text)
    i = 0

    while i < n:
        if text[i] != "%":
            i += 1
            continue

        # Escaped literal percent: %%
        if i + 1 < n and text[i + 1] == "%":
            i += 2
            continue

        pos_match = POSITIONAL_SPEC_RE.match(text, i)
        if pos_match:
            pos_index = int(pos_match.group(1))
            conv = pos_match.group(3)
            if pos_index == 0:
                errors.append(
                    f"Invalid 0-based positional argument '{pos_match.group(0)}'; indices must start at 1"
                )
            elif conv not in VALID_FORMAT_CONVERSIONS:
                errors.append(f"Unsupported format conversion '{pos_match.group(0)}'")
            elif pos_index in index_types and index_types[pos_index] != conv:
                errors.append(
                    f"Conflicting format types for positional argument %{pos_index}$: "
                    f"'{index_types[pos_index]}' vs '{conv}'"
                )
            else:
                index_types[pos_index] = conv
            i = pos_match.end()
            continue

        bare_match = NON_POSITIONAL_SPEC_RE.match(text, i)
        if bare_match:
            errors.append(
                f"Non-positional format specifier '{bare_match.group(0)}' is not allowed; "
                f"use explicit positional syntax (e.g. '%1${bare_match.group(2)}')"
            )
            i = bare_match.end()
            continue

        snippet = text[i : i + 8].replace("\n", "\\n")
        errors.append(f"Unescaped or malformed '%' sequence near '{snippet}' (escape literal percent as '%%')")
        i += 1

    if check_contiguous and index_types:
        max_index = max(index_types)
        missing_indices = [idx for idx in range(1, max_index + 1) if idx not in index_types]
        if missing_indices:
            errors.append(
                f"Non-contiguous positional argument indices: missing {missing_indices} "
                f"(found {sorted(index_types)})"
            )

    return index_types, errors


def _parse_resource_bundle(
    path: Path,
    rel_path: str,
    spec: LocaleBundleSpec,
) -> tuple[dict[str, ResourceEntry], list[Violation]]:
    violations: list[Violation] = []
    entries: dict[str, ResourceEntry] = {}

    try:
        tree = ET.parse(path)
    except ET.ParseError as exc:
        return entries, [Violation(rel_path, 0, f"Invalid XML: {exc}")]

    root = tree.getroot()
    if root.tag != "resources":
        violations.append(Violation(rel_path, 0, f"Expected <resources> root element, found <{root.tag}>"))
        return entries, violations

    for elem in list(root):
        tag = elem.tag
        if tag not in SUPPORTED_RESOURCE_TAGS:
            violations.append(Violation(rel_path, 0, f"Unsupported resource element <{tag}>"))
            continue

        name = elem.attrib.get("name", "").strip()
        if not name:
            violations.append(Violation(rel_path, 0, f"<{tag}> entry missing required 'name' attribute"))
            continue

        if name in entries:
            existing_kind = entries[name].kind
            if existing_kind == tag:
                violations.append(Violation(rel_path, 0, f"Duplicate <{tag}> resource key '{name}'"))
            else:
                violations.append(
                    Violation(
                        rel_path,
                        0,
                        f"Duplicate resource key '{name}' declared as both <{existing_kind}> and <{tag}>",
                    )
                )
            continue

        formatted = elem.attrib.get("formatted", "true").lower() != "false"

        if tag == "string":
            entries[name] = ResourceEntry(
                kind="string",
                name=name,
                formatted=formatted,
                string_value="".join(elem.itertext()),
            )
            continue

        if tag == "plurals":
            plural_items: dict[str, str] = {}
            for child in list(elem):
                if child.tag != "item":
                    violations.append(
                        Violation(
                            rel_path,
                            0,
                            f"Plurals '{name}' contains unexpected child element <{child.tag}>",
                        )
                    )
                    continue
                quantity = child.attrib.get("quantity", "").strip()
                if not quantity:
                    violations.append(
                        Violation(rel_path, 0, f"Plurals '{name}' has <item> missing required 'quantity' attribute")
                    )
                    continue
                if quantity not in VALID_PLURAL_QUANTITIES:
                    violations.append(
                        Violation(
                            rel_path,
                            0,
                            f"Plurals '{name}' has invalid quantity '{quantity}' "
                            f"(valid: {sorted(VALID_PLURAL_QUANTITIES)})",
                        )
                    )
                    continue
                if quantity in plural_items:
                    violations.append(
                        Violation(rel_path, 0, f"Plurals '{name}' has duplicate quantity '{quantity}'")
                    )
                    continue
                plural_items[quantity] = "".join(child.itertext())

            if not plural_items:
                violations.append(Violation(rel_path, 0, f"Plurals '{name}' contains no valid <item> entries"))
            else:
                if "other" not in plural_items:
                    violations.append(
                        Violation(rel_path, 0, f"Plurals '{name}' is missing required quantity 'other'")
                    )
                for req_qty in sorted(spec.required_plurals - {"other"}):
                    if req_qty not in plural_items:
                        violations.append(
                            Violation(
                                rel_path,
                                0,
                                f"Plurals '{name}' for {spec.locale_label} is missing required quantity '{req_qty}'",
                            )
                        )
                for extra_qty in sorted(set(plural_items) - spec.allowed_plurals):
                    violations.append(
                        Violation(
                            rel_path,
                            0,
                            f"Plurals '{name}' uses quantity '{extra_qty}' which is not applicable to "
                            f"{spec.locale_label} (allowed: {sorted(spec.allowed_plurals)})",
                        )
                    )

            entries[name] = ResourceEntry(
                kind="plurals",
                name=name,
                formatted=formatted,
                plural_items=plural_items,
            )
            continue

        if tag == "string-array":
            array_items: list[str] = []
            for child in list(elem):
                if child.tag != "item":
                    violations.append(
                        Violation(
                            rel_path,
                            0,
                            f"String-array '{name}' contains unexpected child element <{child.tag}>",
                        )
                    )
                    continue
                array_items.append("".join(child.itertext()))
            if not array_items:
                violations.append(Violation(rel_path, 0, f"String-array '{name}' contains no <item> entries"))
            entries[name] = ResourceEntry(
                kind="string-array",
                name=name,
                formatted=formatted,
                array_items=tuple(array_items),
            )

    if not entries and not violations:
        violations.append(Violation(rel_path, 0, "Resource file contains no entries"))

    return entries, violations


def _validate_entry_format_specs(
    rel_path: str,
    entry: ResourceEntry,
) -> tuple[dict[int, str] | tuple[dict[int, str], ...] | None, list[Violation]]:
    """Validate format specifiers inside a single entry and return its canonical signature."""
    violations: list[Violation] = []

    if entry.kind == "string":
        specs, errors = _parse_format_specifiers(
            entry.string_value or "",
            formatted=entry.formatted,
            check_contiguous=True,
        )
        for err in errors:
            violations.append(Violation(rel_path, 0, f"Key '{entry.name}': {err}"))
        return specs, violations

    if entry.kind == "plurals":
        items = entry.plural_items or {}
        if "other" not in items:
            return None, violations
        other_specs, other_errors = _parse_format_specifiers(
            items["other"],
            formatted=entry.formatted,
            check_contiguous=True,
        )
        for err in other_errors:
            violations.append(Violation(rel_path, 0, f"Plurals '{entry.name}' [other]: {err}"))

        for qty, text in sorted(items.items()):
            if qty == "other":
                continue
            qty_specs, qty_errors = _parse_format_specifiers(
                text,
                formatted=entry.formatted,
                check_contiguous=False,
            )
            for err in qty_errors:
                violations.append(Violation(rel_path, 0, f"Plurals '{entry.name}' [{qty}]: {err}"))
            for idx, conv in sorted(qty_specs.items()):
                if idx not in other_specs:
                    violations.append(
                        Violation(
                            rel_path,
                            0,
                            f"Plurals '{entry.name}' [{qty}]: positional argument %{idx}${conv} "
                            f"is not present in quantity 'other'",
                        )
                    )
                elif other_specs[idx] != conv:
                    violations.append(
                        Violation(
                            rel_path,
                            0,
                            f"Plurals '{entry.name}' [{qty}]: positional argument %{idx}$ type "
                            f"'{conv}' does not match quantity 'other' type '{other_specs[idx]}'",
                        )
                    )
        return other_specs, violations

    if entry.kind == "string-array":
        signatures: list[dict[int, str]] = []
        for idx, item_text in enumerate(entry.array_items or ()):
            specs, errors = _parse_format_specifiers(
                item_text,
                formatted=entry.formatted,
                check_contiguous=True,
            )
            for err in errors:
                violations.append(Violation(rel_path, 0, f"String-array '{entry.name}'[{idx}]: {err}"))
            signatures.append(specs)
        return tuple(signatures), violations

    return None, violations


def validate_string_resources(repo_root: Path) -> list[Violation]:
    """Validate Compose string bundles across values, values-zh-rCN, and values-zh-rTW."""
    resources_root = repo_root / RESOURCES_DIR
    resources_rel = RESOURCES_DIR.as_posix()

    if not resources_root.exists() or not resources_root.is_dir():
        return [
            Violation(
                resources_rel,
                0,
                f"Missing Compose resources directory '{resources_rel}'",
            )
        ]

    violations: list[Violation] = []

    if not any(resources_root.iterdir()):
        violations.append(Violation(resources_rel, 0, f"Empty Compose resources directory '{resources_rel}'"))
    else:
        for subdir in sorted(p for p in resources_root.rglob("*") if p.is_dir()):
            if not any(subdir.iterdir()):
                violations.append(
                    Violation(
                        subdir.relative_to(repo_root).as_posix(),
                        0,
                        f"Empty resource directory '{subdir.relative_to(repo_root).as_posix()}'",
                    )
                )

    parsed_bundles: dict[str, tuple[str, dict[str, ResourceEntry]]] = {}
    missing_required = False
    for spec in REQUIRED_LOCALE_SPECS:
        locale_dir = resources_root / spec.dir_name
        xml_path = locale_dir / "strings.xml"
        xml_rel = xml_path.relative_to(repo_root).as_posix()
        if not locale_dir.exists() or not locale_dir.is_dir():
            violations.append(
                Violation(
                    locale_dir.relative_to(repo_root).as_posix(),
                    0,
                    f"Missing required locale directory '{spec.dir_name}'",
                )
            )
            missing_required = True
            continue
        if not xml_path.exists():
            violations.append(Violation(xml_rel, 0, f"Missing required '{spec.dir_name}/strings.xml' bundle"))
            missing_required = True
            continue

        entries, parse_errors = _parse_resource_bundle(xml_path, xml_rel, spec)
        violations.extend(parse_errors)
        parsed_bundles[spec.dir_name] = (xml_rel, entries)

    if missing_required or DEFAULT_LOCALE_SPEC.dir_name not in parsed_bundles:
        return violations

    default_rel, default_entries = parsed_bundles[DEFAULT_LOCALE_SPEC.dir_name]
    default_signatures: dict[str, dict[int, str] | tuple[dict[int, str], ...] | None] = {}
    for key in sorted(default_entries):
        sig, spec_errors = _validate_entry_format_specs(default_rel, default_entries[key])
        violations.extend(spec_errors)
        default_signatures[key] = sig

    for spec in REQUIRED_LOCALE_SPECS[1:]:
        locale_rel, locale_entries = parsed_bundles[spec.dir_name]

        for key in sorted(set(default_entries) - set(locale_entries)):
            violations.append(
                Violation(
                    locale_rel,
                    0,
                    f"Missing {spec.locale_label} translation for <{default_entries[key].kind}> key '{key}'",
                )
            )

        for key in sorted(set(locale_entries) - set(default_entries)):
            violations.append(
                Violation(
                    locale_rel,
                    0,
                    f"Orphan <{locale_entries[key].kind}> key '{key}' not present in values/strings.xml",
                )
            )

        for key in sorted(set(default_entries) & set(locale_entries)):
            default_entry = default_entries[key]
            locale_entry = locale_entries[key]
            if default_entry.kind != locale_entry.kind:
                violations.append(
                    Violation(
                        locale_rel,
                        0,
                        f"Resource type mismatch for key '{key}': expected <{default_entry.kind}>, "
                        f"got <{locale_entry.kind}>",
                    )
                )
                continue

            locale_sig, spec_errors = _validate_entry_format_specs(locale_rel, locale_entry)
            violations.extend(spec_errors)

            expected_sig = default_signatures.get(key)
            if expected_sig is None or locale_sig is None:
                continue

            if default_entry.kind == "string-array":
                assert isinstance(expected_sig, tuple) and isinstance(locale_sig, tuple)
                if len(expected_sig) != len(locale_sig):
                    violations.append(
                        Violation(
                            locale_rel,
                            0,
                            f"String-array '{key}' item count mismatch: expected {len(expected_sig)}, "
                            f"got {len(locale_sig)}",
                        )
                    )
                    continue
                for idx, (exp_item, act_item) in enumerate(zip(expected_sig, locale_sig)):
                    if exp_item != act_item:
                        violations.append(
                            Violation(
                                locale_rel,
                                0,
                                f"Positional argument mismatch for string-array '{key}'[{idx}]: "
                                f"expected {exp_item}, got {act_item}",
                            )
                        )
            elif expected_sig != locale_sig:
                violations.append(
                    Violation(
                        locale_rel,
                        0,
                        f"Positional argument mismatch for <{default_entry.kind}> key '{key}': "
                        f"expected {expected_sig}, got {locale_sig}",
                    )
                )

    return violations


def run_checks(repo_root: Path, *, base_ref: str | None = None) -> list[Violation]:
    violations: list[Violation] = []
    added_lines_by_file: dict[str, set[int]] | None = None
    if base_ref is not None:
        added_lines_by_file = _collect_added_lines(repo_root, base_ref)

    for kt_file, rel_posix in iter_ui_kotlin_files(repo_root):
        if added_lines_by_file is not None:
            only_lines = added_lines_by_file.get(rel_posix)
            if not only_lines:
                continue
            violations.extend(scan_kotlin_file(kt_file, rel_posix, only_lines=only_lines))
        else:
            violations.extend(scan_kotlin_file(kt_file, rel_posix))

    violations.extend(validate_string_resources(repo_root))
    return violations


def _safe_print(text: str, *, file=sys.stdout) -> None:
    try:
        print(text, file=file)
    except UnicodeEncodeError:
        encoding = getattr(file, "encoding", None) or "ascii"
        safe_text = text.encode(encoding, errors="replace").decode(encoding)
        print(safe_text, file=file)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Check UI modules for hardcoded CJK UI strings and Compose string resource parity."
    )
    parser.add_argument(
        "--root",
        type=Path,
        default=Path(__file__).resolve().parents[2],
        help="Repository root directory (defaults to repo root).",
    )
    parser.add_argument(
        "--base-ref",
        type=str,
        default=None,
        help="Optional Git ref to restrict Kotlin static scanning to newly added/modified lines.",
    )
    args = parser.parse_args(argv)
    repo_root = args.root.resolve()

    try:
        violations = run_checks(repo_root, base_ref=args.base_ref)
    except RuntimeError as exc:
        _safe_print(f"UI i18n check error: {exc}", file=sys.stderr)
        return 2

    if violations:
        _safe_print(f"UI i18n check failed with {len(violations)} violation(s):", file=sys.stderr)
        for violation in violations:
            _safe_print(f"  - {violation.format()}", file=sys.stderr)
        return 1

    checked_files = len(iter_ui_kotlin_files(repo_root))
    _safe_print(f"UI i18n check passed ({checked_files} Kotlin files + Compose string resource bundles verified).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
