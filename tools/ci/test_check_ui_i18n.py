import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_ui_i18n

REPO_ROOT = Path(__file__).resolve().parents[2]


def _write_bundle(
    root: Path,
    *,
    en: str | None = None,
    zh_cn: str | None = None,
    zh_tw: str | None = None,
) -> Path:
    res_root = root / check_ui_i18n.RESOURCES_DIR
    res_root.mkdir(parents=True, exist_ok=True)
    for subdir, content in (
        ("values", en),
        ("values-zh-rCN", zh_cn),
        ("values-zh-rTW", zh_tw),
    ):
        if content is None:
            continue
        target_dir = res_root / subdir
        target_dir.mkdir(parents=True, exist_ok=True)
        (target_dir / "strings.xml").write_text(content, encoding="utf-8")
    return res_root


class CheckUiI18nResourceValidationTest(unittest.TestCase):
    def test_valid_three_locale_bundle_with_reordered_args_escapes_and_plural_differences(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            _write_bundle(
                root,
                en=(
                    "<resources>\n"
                    '    <string name="greeting">Hello %1$s &amp; welcome\\nLine 2</string>\n'
                    '    <string name="playback_progress">%1$s played %2$d episodes (%3$d%%)</string>\n'
                    '    <string name="escaped_percent_cases">100%% literal, %%1$s not arg, %%%1$s is arg</string>\n'
                    '    <string name="raw_percent" formatted="false">Progress 50% raw</string>\n'
                    '    <string name="repeated_arg">%1$s / %1$s</string>\n'
                    '    <plurals name="episode_count">\n'
                    '        <item quantity="one">1 episode</item>\n'
                    '        <item quantity="other">%1$d episodes</item>\n'
                    "    </plurals>\n"
                    '    <plurals name="server_episodes">\n'
                    '        <item quantity="one">%2$s has %1$d episode</item>\n'
                    '        <item quantity="other">%2$s has %1$d episodes</item>\n'
                    "    </plurals>\n"
                    '    <string-array name="sort_options">\n'
                    "        <item>Name (%1$s)</item>\n"
                    "        <item>Count (%1$d)</item>\n"
                    "    </string-array>\n"
                    "</resources>\n"
                ),
                zh_cn=(
                    "<resources>\n"
                    '    <string name="greeting">你好 %1$s &amp; 欢迎\\n第 2 行</string>\n'
                    '    <string name="playback_progress">已完成 %3$d%%：共播放 %2$d 集（%1$s）</string>\n'
                    '    <string name="escaped_percent_cases">100%% 字面量，%%1$s 非参数，%%%1$s 为参数</string>\n'
                    '    <string name="raw_percent" formatted="false">进度 50% 原始文本</string>\n'
                    '    <string name="repeated_arg">仅引用一次 %1$s</string>\n'
                    '    <plurals name="episode_count">\n'
                    '        <item quantity="other">共 %1$d 集</item>\n'
                    "    </plurals>\n"
                    '    <plurals name="server_episodes">\n'
                    '        <item quantity="other">共 %1$d 集（%2$s）</item>\n'
                    "    </plurals>\n"
                    '    <string-array name="sort_options">\n'
                    "        <item>名称（%1$s）</item>\n"
                    "        <item>数量（%1$d）</item>\n"
                    "    </string-array>\n"
                    "</resources>\n"
                ),
                zh_tw=(
                    "<resources>\n"
                    '    <string name="greeting">你好 %1$s &amp; 歡迎\\n第 2 行</string>\n'
                    '    <string name="playback_progress">已完成 %3$d%%：共播放 %2$d 集（%1$s）</string>\n'
                    '    <string name="escaped_percent_cases">100%% 字面量，%%1$s 非參數，%%%1$s 為參數</string>\n'
                    '    <string name="raw_percent" formatted="false">進度 50% 原始文字</string>\n'
                    '    <string name="repeated_arg">%1$s / %1$s</string>\n'
                    '    <plurals name="episode_count">\n'
                    '        <item quantity="other">共 %1$d 集</item>\n'
                    "    </plurals>\n"
                    '    <plurals name="server_episodes">\n'
                    '        <item quantity="other">共 %1$d 集（%2$s）</item>\n'
                    "    </plurals>\n"
                    '    <string-array name="sort_options">\n'
                    "        <item>名稱（%1$s）</item>\n"
                    "        <item>數量（%1$d）</item>\n"
                    "    </string-array>\n"
                    "</resources>\n"
                ),
            )
            violations = check_ui_i18n.validate_string_resources(root)
            self.assertEqual(violations, [], msg="\n".join(v.format() for v in violations))

    def test_missing_resources_directory_fails_without_false_success(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            violations = check_ui_i18n.validate_string_resources(root)
            self.assertEqual(len(violations), 1)
            self.assertIn("Missing Compose resources directory", violations[0].message)
            self.assertEqual(check_ui_i18n.main(["--root", str(root)]), 1)

    def test_current_repo_without_strings_module_does_not_report_false_success(self) -> None:
        strings_dir = REPO_ROOT / check_ui_i18n.RESOURCES_DIR
        if strings_dir.exists():
            self.skipTest("shared/ui/strings composeResources already exists in repository")
        violations = check_ui_i18n.validate_string_resources(REPO_ROOT)
        self.assertTrue(
            any("Missing Compose resources directory" in v.message for v in violations),
            [v.format() for v in violations],
        )

    def test_detects_empty_resource_directories_and_missing_locale_files(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            res_root = _write_bundle(
                root,
                en='<resources><string name="ok">OK</string></resources>\n',
                zh_cn='<resources><string name="ok">确定</string></resources>\n',
                zh_tw=None,
            )
            # Empty required locale directory + stray empty directory
            (res_root / "values-zh-rTW").mkdir(parents=True, exist_ok=True)
            (res_root / "values-ja").mkdir(parents=True, exist_ok=True)

            violations = check_ui_i18n.validate_string_resources(root)
            messages = [v.message for v in violations]
            self.assertTrue(any("Empty resource directory" in m and "values-zh-rTW" in m for m in messages), messages)
            self.assertTrue(any("Empty resource directory" in m and "values-ja" in m for m in messages), messages)
            self.assertTrue(any("Missing required 'values-zh-rTW/strings.xml'" in m for m in messages), messages)

    def test_detects_missing_orphan_and_type_mismatched_keys_across_all_three_locales(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            _write_bundle(
                root,
                en=(
                    "<resources>\n"
                    '    <string name="common_ok">OK</string>\n'
                    '    <string name="missing_cn">Only EN + TW</string>\n'
                    '    <string name="missing_tw">Only EN + CN</string>\n'
                    '    <plurals name="items">\n'
                    '        <item quantity="one">%1$d item</item>\n'
                    '        <item quantity="other">%1$d items</item>\n'
                    "    </plurals>\n"
                    "</resources>\n"
                ),
                zh_cn=(
                    "<resources>\n"
                    '    <string name="common_ok">确定</string>\n'
                    '    <string name="missing_tw">仅中英</string>\n'
                    '    <string name="orphan_cn">多余简中键</string>\n'
                    '    <string name="items">%1$d 项</string>\n'
                    "</resources>\n"
                ),
                zh_tw=(
                    "<resources>\n"
                    '    <string name="common_ok">確定</string>\n'
                    '    <string name="missing_cn">僅繁英</string>\n'
                    '    <string name="orphan_tw">多餘繁中鍵</string>\n'
                    '    <plurals name="items">\n'
                    '        <item quantity="other">%1$d 項</item>\n'
                    "    </plurals>\n"
                    "</resources>\n"
                ),
            )
            violations = check_ui_i18n.validate_string_resources(root)
            messages = [v.message for v in violations]
            self.assertTrue(any("missing_cn" in m and "zh-rCN" in m for m in messages), messages)
            self.assertTrue(any("missing_tw" in m and "zh-rTW" in m for m in messages), messages)
            self.assertTrue(any("orphan_cn" in m for m in messages), messages)
            self.assertTrue(any("orphan_tw" in m for m in messages), messages)
            self.assertTrue(
                any("Resource type mismatch for key 'items'" in m and "<plurals>" in m and "<string>" in m for m in messages),
                messages,
            )

    def test_detects_duplicate_keys_and_duplicate_plural_quantities(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            _write_bundle(
                root,
                en=(
                    "<resources>\n"
                    '    <string name="dup_str">First</string>\n'
                    '    <string name="dup_str">Second</string>\n'
                    '    <string name="cross_dup">As string</string>\n'
                    '    <plurals name="cross_dup">\n'
                    '        <item quantity="one">1</item>\n'
                    '        <item quantity="other">%1$d</item>\n'
                    "    </plurals>\n"
                    '    <plurals name="dup_qty">\n'
                    '        <item quantity="one">1</item>\n'
                    '        <item quantity="other">%1$d a</item>\n'
                    '        <item quantity="other">%1$d b</item>\n'
                    "    </plurals>\n"
                    "</resources>\n"
                ),
                zh_cn=(
                    "<resources>\n"
                    '    <string name="dup_str">第一</string>\n'
                    '    <string name="cross_dup">字符串</string>\n'
                    '    <plurals name="dup_qty">\n'
                    '        <item quantity="other">%1$d</item>\n'
                    "    </plurals>\n"
                    "</resources>\n"
                ),
                zh_tw=(
                    "<resources>\n"
                    '    <string name="dup_str">第一</string>\n'
                    '    <string name="cross_dup">字串</string>\n'
                    '    <plurals name="dup_qty">\n'
                    '        <item quantity="other">%1$d</item>\n'
                    "    </plurals>\n"
                    "</resources>\n"
                ),
            )
            violations = check_ui_i18n.validate_string_resources(root)
            messages = [v.message for v in violations]
            self.assertTrue(any("Duplicate <string> resource key 'dup_str'" in m for m in messages), messages)
            self.assertTrue(any("Duplicate resource key 'cross_dup'" in m for m in messages), messages)
            self.assertTrue(any("Plurals 'dup_qty' has duplicate quantity 'other'" in m for m in messages), messages)

    def test_detects_plural_category_violations_for_english_and_chinese(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            _write_bundle(
                root,
                en=(
                    "<resources>\n"
                    '    <plurals name="en_missing_one">\n'
                    '        <item quantity="other">%1$d items</item>\n'
                    "    </plurals>\n"
                    '    <plurals name="en_extra_few">\n'
                    '        <item quantity="one">%1$d item</item>\n'
                    '        <item quantity="few">%1$d items</item>\n'
                    '        <item quantity="other">%1$d items</item>\n'
                    "    </plurals>\n"
                    '    <plurals name="zh_extra_one">\n'
                    '        <item quantity="one">%1$d item</item>\n'
                    '        <item quantity="other">%1$d items</item>\n'
                    "    </plurals>\n"
                    '    <plurals name="missing_other">\n'
                    '        <item quantity="one">%1$d item</item>\n'
                    '        <item quantity="other">%1$d items</item>\n'
                    "    </plurals>\n"
                    "</resources>\n"
                ),
                zh_cn=(
                    "<resources>\n"
                    '    <plurals name="en_missing_one">\n'
                    '        <item quantity="other">%1$d 项</item>\n'
                    "    </plurals>\n"
                    '    <plurals name="en_extra_few">\n'
                    '        <item quantity="other">%1$d 项</item>\n'
                    "    </plurals>\n"
                    '    <plurals name="zh_extra_one">\n'
                    '        <item quantity="one">%1$d 项</item>\n'
                    '        <item quantity="other">%1$d 项</item>\n'
                    "    </plurals>\n"
                    '    <plurals name="missing_other">\n'
                    '        <item quantity="one">%1$d 项</item>\n'
                    "    </plurals>\n"
                    "</resources>\n"
                ),
                zh_tw=(
                    "<resources>\n"
                    '    <plurals name="en_missing_one">\n'
                    '        <item quantity="other">%1$d 項</item>\n'
                    "    </plurals>\n"
                    '    <plurals name="en_extra_few">\n'
                    '        <item quantity="other">%1$d 項</item>\n'
                    "    </plurals>\n"
                    '    <plurals name="zh_extra_one">\n'
                    '        <item quantity="other">%1$d 項</item>\n'
                    "    </plurals>\n"
                    '    <plurals name="missing_other">\n'
                    '        <item quantity="other">%1$d 項</item>\n'
                    "    </plurals>\n"
                    "</resources>\n"
                ),
            )
            violations = check_ui_i18n.validate_string_resources(root)
            messages = [v.message for v in violations]
            self.assertTrue(any("en_missing_one" in m and "missing required quantity 'one'" in m for m in messages), messages)
            self.assertTrue(any("en_extra_few" in m and "quantity 'few'" in m for m in messages), messages)
            self.assertTrue(any("zh_extra_one" in m and "quantity 'one'" in m for m in messages), messages)
            self.assertTrue(any("missing_other" in m and "missing required quantity 'other'" in m for m in messages), messages)

    def test_detects_positional_index_type_and_escape_errors(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            _write_bundle(
                root,
                en=(
                    "<resources>\n"
                    '    <string name="type_mismatch">%1$s has %2$d items</string>\n'
                    '    <string name="non_positional">Hello %s</string>\n'
                    '    <string name="zero_index">Hello %0$s</string>\n'
                    '    <string name="index_gap">Only %2$s</string>\n'
                    '    <string name="conflicting_index">%1$s and %1$d</string>\n'
                    '    <string name="unescaped_percent">Done %1$d%</string>\n'
                    '    <plurals name="plural_type_mismatch">\n'
                    '        <item quantity="one">%1$s item</item>\n'
                    '        <item quantity="other">%1$d items</item>\n'
                    "    </plurals>\n"
                    "</resources>\n"
                ),
                zh_cn=(
                    "<resources>\n"
                    '    <string name="type_mismatch">共 %2$s 项：%1$d</string>\n'
                    '    <string name="non_positional">你好 %1$s</string>\n'
                    '    <string name="zero_index">你好 %1$s</string>\n'
                    '    <string name="index_gap">仅 %1$s</string>\n'
                    '    <string name="conflicting_index">%1$s</string>\n'
                    '    <string name="unescaped_percent">完成 %1$d%%</string>\n'
                    '    <plurals name="plural_type_mismatch">\n'
                    '        <item quantity="other">%1$s 项</item>\n'
                    "    </plurals>\n"
                    "</resources>\n"
                ),
                zh_tw=(
                    "<resources>\n"
                    '    <string name="type_mismatch">%1$s 有 %2$d 項</string>\n'
                    '    <string name="non_positional">你好 %1$s</string>\n'
                    '    <string name="zero_index">你好 %1$s</string>\n'
                    '    <string name="index_gap">僅 %1$s</string>\n'
                    '    <string name="conflicting_index">%1$s</string>\n'
                    '    <string name="unescaped_percent">完成 %1$d%%</string>\n'
                    '    <plurals name="plural_type_mismatch">\n'
                    '        <item quantity="other">%1$d 項</item>\n'
                    "    </plurals>\n"
                    "</resources>\n"
                ),
            )
            violations = check_ui_i18n.validate_string_resources(root)
            messages = [v.message for v in violations]
            self.assertTrue(any("Positional argument mismatch for <string> key 'type_mismatch'" in m for m in messages), messages)
            self.assertTrue(any("Non-positional format specifier '%s'" in m for m in messages), messages)
            self.assertTrue(any("Invalid 0-based positional argument '%0$s'" in m for m in messages), messages)
            self.assertTrue(any("Non-contiguous positional argument indices" in m for m in messages), messages)
            self.assertTrue(any("Conflicting format types for positional argument %1$" in m for m in messages), messages)
            self.assertTrue(any("Unescaped or malformed '%' sequence" in m for m in messages), messages)
            self.assertTrue(any("Plurals 'plural_type_mismatch' [one]" in m and "does not match quantity 'other'" in m for m in messages), messages)
            self.assertTrue(any("Positional argument mismatch for <plurals> key 'plural_type_mismatch'" in m for m in messages), messages)


class CheckUiI18nKotlinScannerTest(unittest.TestCase):
    def test_detects_unexempted_hardcoded_cjk_literal_in_ui_file(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            kt_file = root / "shared/feature/sample/src/commonMain/kotlin/SampleScreen.kt"
            kt_file.parent.mkdir(parents=True)
            kt_file.write_text(
                "package sample\n"
                "// 中文注释不报错\n"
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
                "package sample\n"
                "/* 块注释 /* 嵌套中文 */ 仍忽略 */\n"
                'val a = localizedAppText(english = "Save", simplifiedChinese = "保存")\n'
                "fun b(lang: AppDisplayLanguage) = when (lang) {\n"
                '    AppDisplayLanguage.SimplifiedChinese -> "确定"\n'
                '    else -> "OK"\n'
                "}\n",
                encoding="utf-8",
            )
            violations = check_ui_i18n.scan_kotlin_file(
                kt_file,
                kt_file.relative_to(root).as_posix(),
            )
            self.assertEqual(violations, [])

    def test_exempts_logging_and_diagnostics_calls_without_exempting_ui_in_same_file(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            kt_file = root / "shared/feature/player/src/commonMain/kotlin/PlayerRoute.kt"
            kt_file.parent.mkdir(parents=True)
            kt_file.write_text(
                "package player\n"
                "fun handle(appLogger: AppLogger?, logPrefix: String = \"播放器会话关闭\") {\n"
                '    appLogger?.log(LogLevel.Error, "Player", "播放器实例创建失败: $logPrefix")\n'
                '    System.err.println("桌面窗口几何保存失败")\n'
                '    val err = DomainError.ExternalFailure(message = "内部诊断失败")\n'
                '    reportReadFailure("读取弹幕配置", err)\n'
                '    val uiButton = "新增未本地化按钮"\n'
                "}\n",
                encoding="utf-8",
            )
            violations = check_ui_i18n.scan_kotlin_file(
                kt_file,
                kt_file.relative_to(root).as_posix(),
            )
            self.assertEqual(len(violations), 1)
            self.assertEqual(violations[0].line, 7)
            self.assertIn("新增未本地化按钮", violations[0].message)

    def test_allowlisted_file_is_exempt_without_broad_directory_exemption(self) -> None:
        with tempfile.TemporaryDirectory() as tmpdir:
            root = Path(tmpdir)
            allowlisted_rel = (
                "shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/"
                "ui/foundation/text/TraditionalToSimplified.kt"
            )
            sibling_rel = (
                "shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/"
                "ui/foundation/text/OtherUiText.kt"
            )
            for rel, content in (
                (allowlisted_rel, 'val map = mapOf("繁體" to "简体")\n'),
                (sibling_rel, 'val title = "同目录新增硬编码UI"\n'),
            ):
                kt_file = root / rel
                kt_file.parent.mkdir(parents=True, exist_ok=True)
                kt_file.write_text(content, encoding="utf-8")

            self.assertEqual(check_ui_i18n.scan_kotlin_file(root / allowlisted_rel, allowlisted_rel), [])
            sibling_violations = check_ui_i18n.scan_kotlin_file(root / sibling_rel, sibling_rel)
            self.assertEqual(len(sibling_violations), 1)
            self.assertIn("同目录新增硬编码UI", sibling_violations[0].message)

    def test_base_ref_mode_flags_only_newly_added_unlocalized_ui_lines(self) -> None:
        with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as tmpdir:
            root = Path(tmpdir)
            _write_bundle(
                root,
                en='<resources><string name="ok">OK</string></resources>\n',
                zh_cn='<resources><string name="ok">确定</string></resources>\n',
                zh_tw='<resources><string name="ok">確定</string></resources>\n',
            )
            kt_file = root / "shared/feature/sample/src/commonMain/kotlin/SampleScreen.kt"
            kt_file.parent.mkdir(parents=True)
            kt_file.write_text(
                "package sample\n"
                'val legacy = "历史未迁移文案"\n'
                "fun ok() = Unit\n",
                encoding="utf-8",
            )
            git_env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
            git_env.update(GIT_CONFIG_GLOBAL=os.devnull, GIT_CONFIG_NOSYSTEM="1")
            subprocess.run(["git", "init"], cwd=root, env=git_env, check=True, capture_output=True)
            subprocess.run(["git", "config", "user.email", "ci@example.com"], cwd=root, env=git_env, check=True, capture_output=True)
            subprocess.run(["git", "config", "user.name", "CI"], cwd=root, env=git_env, check=True, capture_output=True)
            subprocess.run(["git", "config", "core.autocrlf", "false"], cwd=root, env=git_env, check=True, capture_output=True)
            subprocess.run(["git", "add", "."], cwd=root, env=git_env, check=True, capture_output=True)
            subprocess.run(["git", "commit", "-m", "base"], cwd=root, env=git_env, check=True, capture_output=True)

            # Adding only a log line passes in --base-ref HEAD mode despite legacy line
            kt_file.write_text(
                "package sample\n"
                'val legacy = "历史未迁移文案"\n'
                "fun ok(logger: AppLogger?) {\n"
                '    logger?.log(LogLevel.Info, "Sample", "新增日志不拦")\n'
                "}\n",
                encoding="utf-8",
            )
            self.assertEqual(check_ui_i18n.run_checks(root, base_ref="HEAD"), [])

            # Adding a new hardcoded UI literal fails on the new line only
            kt_file.write_text(
                "package sample\n"
                'val legacy = "历史未迁移文案"\n'
                "fun ok(logger: AppLogger?) {\n"
                '    logger?.log(LogLevel.Info, "Sample", "新增日志不拦")\n'
                '    val newLabel = "新增硬编码文案"\n'
                "}\n",
                encoding="utf-8",
            )
            violations = check_ui_i18n.run_checks(root, base_ref="HEAD")
            self.assertEqual(len(violations), 1)
            self.assertEqual(violations[0].line, 5)
            self.assertIn("新增硬编码文案", violations[0].message)


if __name__ == "__main__":
    unittest.main()
