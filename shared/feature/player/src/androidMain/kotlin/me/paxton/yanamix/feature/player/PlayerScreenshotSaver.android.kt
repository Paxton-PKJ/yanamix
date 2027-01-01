package me.paxton.yanamix.feature.player

import androidx.compose.runtime.Composable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import me.paxton.yanamix.platform.api.logging.AppLogger

/**
 * Android 当前**不提供**截图保存能力：写入相册/SAF 需要额外的平台装配（MediaStore 或 Activity Result
 * 的文档选择器），本轮未接入。用 `null` 如实表达「无此能力」，让工具栏入口整条不出现；
 * 不给一个必然返回失败的桩，以免用户点了才发现不行。
 *
 * 与桌面 actual 的签名完全一致（同为 `PlayerScreenshotSaver`，非空）。
 */
@Composable
actual fun rememberPlayerScreenshotSaver(logger: AppLogger?): PlayerScreenshotSaver? = null

internal actual fun screenshotFileTimestamp(epochMillis: Long): String =
    SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(epochMillis))
