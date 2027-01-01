#!/usr/bin/env python3
"""Unit tests for tools/ci/check_logging_bypasses.py."""

from __future__ import annotations

import tempfile
import unittest
from pathlib import Path

from tools.ci import check_logging_bypasses as checker


class CheckLoggingBypassesTest(unittest.TestCase):
    def test_detects_all_disallowed_logging_bypasses(self) -> None:
        source = """\
package me.paxton.yanamix.sample

import android.util.Log

fun demo(err: Throwable) {
    println("hi")
    print("partial")
    System.err.println("bad")
    System.out.println("also bad")
    err.printStackTrace()
    Log.e("Tag", "msg", err)
}
"""
        violations = checker.scan_kotlin_source(
            "shared/feature/player/src/commonMain/kotlin/Demo.kt",
            source,
        )
        rules = {v.rule for v in violations}
        self.assertIn("android-log-import", rules)
        self.assertIn("println", rules)
        self.assertIn("print", rules)
        self.assertIn("system-stream", rules)
        self.assertIn("printStackTrace", rules)
        self.assertIn("android-log-call", rules)

    def test_ignores_comments_strings_and_system_set_streams(self) -> None:
        source = '''\
package me.paxton.yanamix.sample

// println("commented out")
/* System.err.println("block comment")
   /* nested Log.e("Tag", "msg") */
*/
fun clean(logger: Any) {
    val text = "System.err.println and printStackTrace() and Log.e("
    val raw = """
        println("inside raw string")
        System.out.println("still raw")
    """
    System.setOut(java.io.PrintStream(java.io.ByteArrayOutputStream()))
    System.setErr(java.io.PrintStream(java.io.ByteArrayOutputStream()))
}
'''
        violations = checker.scan_kotlin_source(
            "app/desktop/src/main/kotlin/Clean.kt",
            source,
        )
        self.assertEqual(violations, [])

    def test_ignores_test_source_sets_and_build_dirs(self) -> None:
        bad = 'fun t() { println("ok in test"); System.err.println("ok") }\n'
        self.assertEqual(
            checker.scan_kotlin_source("app/desktop/src/test/kotlin/FooTest.kt", bad),
            [],
        )
        self.assertEqual(
            checker.scan_kotlin_source("shared/feature/player/src/commonTest/kotlin/FooTest.kt", bad),
            [],
        )
        self.assertEqual(
            checker.scan_kotlin_source("shared/feature/player/build/generated/src/commonMain/kotlin/Gen.kt", bad),
            [],
        )

    def test_allowlisted_platform_sinks_and_probe_are_exempt(self) -> None:
        sink_code = 'fun sink(e: Throwable) { System.err.println("sink"); e.printStackTrace() }\n'
        for path in checker.ALLOWLISTED_FILES:
            self.assertEqual(checker.scan_kotlin_source(path, sink_code), [], msg=path)
        self.assertEqual(
            checker.scan_kotlin_source(
                "experiments/transparent-overlay-probe/src/main/kotlin/Probe.kt",
                sink_code,
            ),
            [],
        )

    def test_scan_repository_reports_regression_in_temp_tree(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            target = root / "shared/danmaku/danmaku-ui/src/desktopMain/kotlin/Bad.kt"
            target.parent.mkdir(parents=True)
            target.write_text('fun bad() { System.err.println("regression") }\n', encoding="utf-8")
            violations = checker.scan_repository(root)
            self.assertEqual(len(violations), 1)
            self.assertEqual(violations[0].rule, "system-stream")
            self.assertEqual(violations[0].line_no, 1)

    def test_repository_currently_has_zero_unallowlisted_bypasses(self) -> None:
        repo_root = Path(__file__).resolve().parents[2]
        violations = checker.scan_repository(repo_root)
        self.assertEqual(violations, [])


if __name__ == "__main__":
    unittest.main()
