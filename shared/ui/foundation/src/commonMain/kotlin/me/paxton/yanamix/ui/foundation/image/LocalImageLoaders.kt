package me.paxton.yanamix.ui.foundation.image

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import coil3.ImageLoader

/**
 * 进程级失败注册表注入点。App 顶层提供与全局 ImageLoader 同生命周期的实例，
 * 供所有 [AsyncMediaImage] 共享；未 provide 时回退到一个共享默认实例，保证 preview / 测试可用。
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

/**
 * URL 到认证/公开 source identity 的解析器。生产 App 必须提供读取当前服务器 session 的实现；
 * 默认实现仅供 preview / 独立 UI 测试，将传入 URL 视为公开内容 identity。
 */
val LocalImageSourceIdentityResolver: ProvidableCompositionLocal<ImageSourceIdentityResolver> =
    staticCompositionLocalOf {
        ImageSourceIdentityResolver { url ->
            ImageSourceResolution.Ready(ImageSourceIdentity.Public(url = url, contentKey = url))
        }
    }

/**
 * 服务器认证存储成功变更时推进。作为 [AsyncMediaImage] 的解析 key，使同 URL 在切换用户后重新派生 scope。
 */
val LocalImageIdentityRevision: ProvidableCompositionLocal<Int> = staticCompositionLocalOf { 0 }

/**
 * Process/app-lifecycle cache of successful source resolutions. It restores synchronous hot-image remount
 * without weakening authenticated server/user cache keys; revision changes invalidate prior auth snapshots.
 */
val LocalImageSourceResolutionCache: ProvidableCompositionLocal<ImageSourceResolutionCache> =
    staticCompositionLocalOf { DefaultImageSourceResolutionCache }

private val DefaultImageSourceResolutionCache = ImageSourceResolutionCache()
