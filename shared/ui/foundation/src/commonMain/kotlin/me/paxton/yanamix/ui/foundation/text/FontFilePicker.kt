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

enum class FontPickFailureReason {
    PickerUnavailable,
    DialogFailed,
    ReadFailed,
}

sealed interface FontPickResult {
    data class Picked(val pick: FontPick) : FontPickResult
    data object Cancelled : FontPickResult
    data class Failed(
        val reason: FontPickFailureReason,
        val cause: Throwable? = null,
    ) : FontPickResult
}

/**
 * 字体文件选择器（ADR-0035）。返回一个启动函数，调用时弹出系统文件选择对话框；
 * 通过 [onResult] 明确区分选中文件（[FontPickResult.Picked]）、用户取消（[FontPickResult.Cancelled]）
 * 与系统/读取错误（[FontPickResult.Failed]）。
 *
 * 桌面侧按文件扩展名过滤（仅 .ttf/.otf）；Android 侧因字体 MIME 不可靠用通配放行，
 * 扩展名校验留给导入编排 DanmakuSettingsStateHolder.importFont，拒绝非 ttf/otf 时显式提示。
 *
 * [onResult] 经 rememberUpdatedState 捕获最新值，重组后启动函数仍回调最新闭包。
 */
@Composable
expect fun rememberFontFilePicker(onResult: (FontPickResult) -> Unit): () -> Unit
