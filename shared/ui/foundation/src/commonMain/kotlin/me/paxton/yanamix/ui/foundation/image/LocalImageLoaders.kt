package me.paxton.yanamix.ui.foundation.image

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import coil3.ImageLoader

/**
 * 进程级 [FailedImageRegistry] 注入点。在 app-shell 顶层 provide，供 [AsyncMediaImage] 读取。
 * 未 provide 时回退到一个共享默认实例，保证 preview / 测试可用。
 */
val LocalFailedImageRegistry: ProvidableCompositionLocal<FailedImageRegistry> =
    staticCompositionLocalOf { DefaultFailedImageRegistry }

private val DefaultFailedImageRegistry = FailedImageRegistry()

/**
 * 进程级 Coil [ImageLoader] 注入点。在 app-shell 顶层 provide 统一实例，
 * 供 [AsyncMediaImage] 做内存缓存命中预判与请求执行。未 provide 时各调用点自行构建默认 loader。
 */
val LocalImageLoader: ProvidableCompositionLocal<ImageLoader?> =
    staticCompositionLocalOf { null }
