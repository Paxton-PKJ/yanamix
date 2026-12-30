import tempfile
import unittest
from pathlib import Path

import check_ui_i18n

REPO_ROOT = Path(__file__).resolve().parents[2]


class CheckUiI18nTest(unittest.TestCase):
    def test_repository_passes_ui_i18n_check(self) -> None:
        violations = check_ui_i18n.run_checks(REPO_ROOT)
        self.assertEqual(
            violations,
            [],
            msg="Unexpected UI i18n violations:\n" + "\n".join(v.format() for v in violations),
        )

    def test_detects_unexempted_hardcoded_cjk_literal_in_ui_file(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            kt_file = root / "shared/feature/sample/src/commonMain/kotlin/SampleScreen.kt"
            kt_file.parent.mkdir(parents=True)
            kt_file.write_text(
                'package sample\n'
                '// 中文注释不报错\n'
                'fun label(): String = "未本地化文案"\n',
                encoding="utf-8",
            )
            violations = check_ui_i18n.scan_kotlin_file(
                kt_file,
                kt_file.relative_to(root).as_posix(),
            )
            self.assertEqual(len(violations), 1)
            self.assertEqual(violations[0].line, 3)
            self.assertIn("未本地化文案", violations[0].message)

    def test_ignores_comments_and_explicit_localized_helpers(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            kt_file = root / "shared/feature/sample/src/commonMain/kotlin/LocalizedSample.kt"
            kt_file.parent.mkdir(parents=True)
            kt_file.write_text(
                'package sample\n'
                '/* 块注释 /* 嵌套中文 */ 仍忽略 */\n'
                'val a = localizedAppText(english = "Save", simplifiedChinese = "保存")\n'
                'fun b(lang: AppDisplayLanguage) = when (lang) {\n'
                '    AppDisplayLanguage.SimplifiedChinese -> "确定"\n'
                '    else -> "OK"\n'
                '}\n',
                encoding="utf-8",
            )
            violations = check_ui_i18n.scan_kotlin_file(
                kt_file,
                kt_file.relative_to(root).as_posix(),
            )
            self.assertEqual(violations, [])

    def test_allowlisted_file_is_exempt(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            rel = "shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/text/TraditionalToSimplified.kt"
            kt_file = root / rel
            kt_file.parent.mkdir(parents=True)
            kt_file.write_text('val map = mapOf("繁體" to "简体")\n', encoding="utf-8")
            violations = check_ui_i18n.scan_kotlin_file(kt_file, rel)
            self.assertEqual(violations, [])

    def test_detects_missing_translation_key_and_format_specifier_mismatch(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            res_root = root / check_ui_i18n.RESOURCES_DIR
            (res_root / "values").mkdir(parents=True)
            (res_root / "values-zh-rCN").mkdir(parents=True)
            (res_root / "values-zh-rTW").mkdir(parents=True)

            (res_root / "values/strings.xml").write_text(
                '<resources>\n'
                '    <string name="greeting">Hello %1$s</string>\n'
                '    <string name="missing_in_cn">Only English</string>\n'
                '</resources>\n',
                encoding="utf-8",
            )
            (res_root / "values-zh-rCN/strings.xml").write_text(
                '<resources>\n'
                '    <string name="greeting">你好 %1$d</string>\n'
                '    <string name="orphan_cn">多余键</string>\n'
                '</resources>\n',
                encoding="utf-8",
            )
            (res_root / "values-zh-rTW/strings.xml").write_text(
                '<resources>\n'
                '    <string name="orphan_tw">多餘鍵</string>\n'
                '</resources>\n',
                encoding="utf-8",
            )

            violations = check_ui_i18n.validate_string_resources(root)
            messages = [v.message for v in violations]
            self.assertTrue(any("missing_in_cn" in m for m in messages), messages)
            self.assertTrue(any("orphan_cn" in m for m in messages), messages)
            self.assertTrue(any("orphan_tw" in m for m in messages), messages)
            self.assertTrue(any("Format specifier mismatch for key 'greeting'" in m for m in messages), messages)


if __name__ == "__main__":
    unittest.main()
