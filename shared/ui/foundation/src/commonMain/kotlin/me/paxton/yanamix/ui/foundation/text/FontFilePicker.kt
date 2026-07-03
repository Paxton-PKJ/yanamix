package me.paxton.yanamix.ui.foundation.text

import androidx.compose.runtime.Composable

/**
 * 用户从系统文件选择器选中并读入内存的字体文件（ADR-0035）。
 *
 * - [fileName]：原始文件名（用于推导扩展名，决定存储文件名 `$id.$ext`）。
 * - [bytes]：文件字节（用于解析 family name + 写入 app 私有 fonts 目录）。
 */
data class FontPick(
    val fileName: String,
    val bytes: ByteArray,
)

/**
 * 字体文件选择器（ADR-0035）。返回一个启动函数，调用时弹出系统文件选择对话框；
 * 用户选中文件后回调 [onPicked]（携带文件名与字节），取消则回调 null。
 *
 * 桌面侧按文件扩展名过滤（仅 .ttf/.otf）；Android 侧因字体 MIME 不可靠用通配放行，
 * 扩展名校验留给导入编排 SettingsStateHolder.importFont，拒绝非 ttf/otf 时显式提示。
 *
 * [onPicked] 经 rememberUpdatedState 捕获最新值，重组后启动函数仍回调最新闭包。
 */
@Composable
expect fun rememberFontFilePicker(onPicked: (FontPick?) -> Unit): () -> Unit
