#!/usr/bin/env python3
"""Unit tests for tools/ci/check_feedback_ui.py."""

from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_feedback_ui as checker


class CheckFeedbackUiTest(unittest.TestCase):
    def test_rejects_bare_error_text(self) -> None:
        source = """
package me.paxton.yanamix.feature.example

@Composable
fun ExampleScreen(error: String) {
    Text(
        text = error,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
}
"""
        violations = checker.scan_kotlin_source(
            "shared/feature/example/src/commonMain/kotlin/ExampleScreen.kt",
            source,
        )
        self.assertEqual(len(violations), 1)
        self.assertEqual(violations[0].line, 6)

    def test_rejects_bare_warning_text(self) -> None:
        source = """
package me.paxton.yanamix.feature.example

@Composable
fun ExampleScreen(warning: String) {
    Text(
        text = warning,
        color = MaterialTheme.colorScheme.semanticColors.warning,
    )
}
"""
        violations = checker.scan_kotlin_source(
            "shared/feature/example/src/commonMain/kotlin/ExampleScreen.kt",
            source,
        )
        self.assertEqual(len(violations), 1)
        self.assertEqual(violations[0].line, 6)

    def test_allows_snackbar_error_state_banner_colors_and_text_field_supporting_text(self) -> None:
        source = """
package me.paxton.yanamix.feature.example

@Composable
fun ExampleScreen(error: String) {
    val snackbarManager = LocalAppSnackbarManager.current
    val colors = resolveAppBannerColors(AppBannerSeverity.Warning, MaterialTheme.colorScheme)
    ErrorState(
        message = error,
        onRetry = {},
    )
    YanamixTextField(
        value = "",
        onValueChange = {},
        isError = true,
        supportingText = error,
    )
}
"""
        violations = checker.scan_kotlin_source(
            "shared/feature/example/src/commonMain/kotlin/ExampleScreen.kt",
            source,
        )
        self.assertEqual(violations, [])

    def test_rejects_app_banner_and_inline_error_banner(self) -> None:
        source = """
package me.paxton.yanamix.feature.example

@Composable
fun ExampleScreen(error: String) {
    AppBanner(
        message = error,
        severity = AppBannerSeverity.Error,
    )
    InlineErrorBanner(
        message = error,
        onRetry = {},
    )
}
"""
        violations = checker.scan_kotlin_source(
            "shared/feature/example/src/commonMain/kotlin/ExampleScreen.kt",
            source,
        )
        self.assertEqual(len(violations), 2)
        self.assertEqual([v.line for v in violations], [6, 10])

    def test_allows_foundation_primitives_and_log_viewer_throwable_rows(self) -> None:
        source = """
@Composable
fun Primitive(message: String) {
    Text(text = message, color = MaterialTheme.colorScheme.error)
}
"""
        self.assertEqual(
            checker.scan_kotlin_source(
                "shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/AppBanner.kt",
                source,
            ),
            [],
        )

        throwable_source = """
@Composable
fun LogRow(entry: LogEntry) {
    Text(
        text = entry.throwable,
        color = MaterialTheme.colorScheme.error,
    )
}
"""
        self.assertEqual(
            checker.scan_kotlin_source(checker.LOG_VIEWER_SCREEN_REL, throwable_source),
            [],
        )

    def test_ignores_commented_out_text_calls(self) -> None:
        source = """
// Text(text = error, color = MaterialTheme.colorScheme.error)
/* Text(text = warning, color = MaterialTheme.colorScheme.semanticColors.warning) */
"""
        violations = checker.scan_kotlin_source(
            "shared/feature/example/src/commonMain/kotlin/ExampleScreen.kt",
            source,
        )
        self.assertEqual(violations, [])

    def test_current_repository_passes(self) -> None:
        repo_root = Path(__file__).resolve().parents[2]
        violations = checker.check_repository(repo_root)
        self.assertEqual(violations, [])


if __name__ == "__main__":
    unittest.main()
