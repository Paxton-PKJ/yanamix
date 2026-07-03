package me.paxton.yanamix.ui.foundation.text

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontFamily

/**
 * 按字体文件路径加载 [FontFamily]（ADR-0035）。供弹幕渲染层把用户导入的字体应用到 TextMeasurer。
 *
 * @param filePath 字体文件绝对路径；null 表示用平台默认字体（返回 null，由调用方走默认）。
 * @return 加载成功的 FontFamily；路径为 null 或加载失败（文件不存在/不是合法字体）时返回 null，
 *   调用方回退默认字体。加载结果按 [filePath] 缓存（remember），路径不变时跨重组复用同一 FontFamily。
 */
@Composable
expect fun rememberFontFamilyFromFile(filePath: String?): FontFamily?
