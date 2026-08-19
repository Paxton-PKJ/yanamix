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

/**
 * 当前页面标识注入点，用于日志归组：图片请求按「页面 + 服务器 + 图片类型」聚为一个操作节点，
 * 使日志查看器里同一页同一服同一类型的图片请求收在一处，而非每张图各占一个节点。
 *
 * 由所在路由条目 provide（ADR-0048 决策 17：按组合树位置固定，不随导航变化）。
 * [AsyncMediaImage] 就地读取并写入 Coil `ImageRequest` 的 extras，故 27 处调用点无需改动、
 * 也无需把内部 UI 状态经 HTTP header 泄漏到服务器（Coil extras 到 Ktor 层会被丢弃，仅供本地拦截器读取）。
 *
 * 未 provide 时为 null，日志按「未知页面」归组，不影响图片加载本身。
 *
 * **注意本值不含「第几次访问」信息**——它是路由类简单名，离开页面再回来完全相同。批次边界另由
 * [LocalImagePageVisit] 提供。（此处原注释写着「离开页面即变化 → 旧节点自然封口」，那是错的：
 * 路由名不随离开而变，故旧节点从不封口，新一批图片会被追加进上次那个已下沉的节点。见 ADR-0048 决策 24。）
 */
val LocalImagePageScope: ProvidableCompositionLocal<String?> = staticCompositionLocalOf { null }

/**
 * **本次页面访问**的令牌，用于给图片日志树划出硬边界：离开页面后再进来即换新令牌，因而新一批图片会
 * 另开一棵日志树，而不是追加进上次那棵（ADR-0048 决策 24）。
 *
 * 与 [LocalImagePageScope] 分开而非合并：页面标识是**展示用**的（经 `logPageLabel` 映射成本地化页面名），
 * 也是 `LogEntry.pageScope` 的取值；把访问序号混进去会让展示层看到「Library#7」这种内部标识。
 *
 * 由 app-shell 在 `NavDisplay` 的 `entryProvider` 里按条目 `remember` 一次 provide，故随条目组合实例存活、
 * 随条目重建而变。未 provide 时为 null（不在标签栈内渲染的图片，如侧边栏服务器图标、播放覆盖层 logo），
 * 此时批次边界仅由拦截器侧的「在途计数 + 空闲间隔」决定。
 */
val LocalImagePageVisit: ProvidableCompositionLocal<String?> = staticCompositionLocalOf { null }

/**
 * 生成下一个页面访问令牌。
 *
 * 只在组合期间调用（`remember` 的计算块内），故为 UI 单线程访问，无需原子量。用递增计数而非对象
 * identity hash：日志里出现的是可读且严格递增的序号，排查时能一眼看出「这是第几次进这一页」。
 */
fun nextImagePageVisitToken(pageScope: String): String {
    imagePageVisitCounter += 1
    return "$pageScope#$imagePageVisitCounter"
}

private var imagePageVisitCounter: Long = 0L

