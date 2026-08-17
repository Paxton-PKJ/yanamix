package me.paxton.yanamix.ui.foundation.image

import coil3.Extras
import coil3.request.ImageRequest
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText

/**
 * 图片请求的日志归组标签：随 Coil `ImageRequest` 的 extras 传递，由 app-shell 的 Coil Interceptor 读出，
 * 按「页面 + 图片类型」把请求聚成一个日志操作节点。
 *
 * 为什么走 extras 而非 HTTP header：extras 只在进程内传递，Coil 的 ktor3 桥接
 * （`UtilsKt.toHttpRequestBuilder`）只搬运 url/method/headers/body、**丢弃 extras**（已由字节码证实），
 * 因此 extras 不会被发到服务器——用 header 会把内部 UI 状态泄漏到网络请求里，仅为本地日志分组不值得。
 * Coil Interceptor 位于网络层之前，`chain.request` 能完整读到 extras，正是归组所需的位置。
 */
object ImageLogScope {
    /** 发起该图片请求的页面标识（路由类简单名，如 `Library`）；未提供时由读取方按未知页面处理。 */
    val PageKey: Extras.Key<String?> = Extras.Key(default = null)

    /** 图片类型标识（如 `Images/Primary`），与页面共同决定归组粒度。 */
    val KindKey: Extras.Key<String?> = Extras.Key(default = null)

    /**
     * 未能取得页面标识时写入的占位值。定为常量而非各处字面量：写入方（Coil 拦截器）与读取方
     * （日志查看器 [logPageLabel]）必须用同一个值，否则占位值会漏出内部标识给用户看。
     */
    const val UnknownPage: String = "UnknownRoute"
}

/** 读取请求上的页面标识；缺省返回 null。 */
fun ImageRequest.imageLogPage(): String? = extras[ImageLogScope.PageKey]

/** 读取请求上的图片类型标识；缺省返回 null。 */
fun ImageRequest.imageLogKind(): String? = extras[ImageLogScope.KindKey]

/**
 * 把页面标识（路由类简单名）映射为用户可读的页面名，供日志查看器展示。
 *
 * 服务于**全部**日志而非仅图片：页面归属现由日志框架经协程上下文自动注入到每条日志
 * （[me.paxton.yanamix.platform.api.logging.LogEntry.pageScope]，见 ADR-0048 决策 15），图片的
 * [ImageLogScope.PageKey] extras 只是另一条并存通道。
 *
 * 为什么映射在此而非数据层：存的是内部路由标识（`Library`/`Details`），而展示给用户的页面名须遵守
 * 应用语言设置（AGENTS 全局 i18n 前提），故数据层只存 key、文案在展示侧解析。放 `ui/foundation`
 * 而非 log-viewer：与图片日志词表（[imageLogKindOf]）同处，且 log-viewer 不能依赖 app-shell
 * （会使 feature 反向依赖壳层）。
 *
 * 未知标识按原样返回：宁可露出内部名让人一眼看出「这里漏了映射」，也不做「未知页面」式吞掉——
 * 新增路由若忘记补映射，前者能被发现，后者会静默混作一团。
 */
fun logPageLabel(page: String): String = when (page) {
    "Library" -> localizedAppText("媒体库", "Library")
    "LibraryBrowse" -> localizedAppText("媒体库浏览", "Library browse")
    "MediaList" -> localizedAppText("媒体列表", "Media list")
    "Details" -> localizedAppText("媒体详情", "Details")
    "PersonDetails" -> localizedAppText("人物详情", "Person details")
    "Search" -> localizedAppText("搜索", "Search")
    "Favorites" -> localizedAppText("收藏", "Favorites")
    "AggregateHistory" -> localizedAppText("聚合历史", "Aggregate history")
    "ServerManagement" -> localizedAppText("服务器管理", "Servers")
    "IconManagement" -> localizedAppText("图标管理", "Icon management")
    "Player" -> localizedAppText("播放器", "Player")
    "Settings" -> localizedAppText("设置", "Settings")
    "AppearanceSettings" -> localizedAppText("外观设置", "Appearance")
    "AggregationSettings" -> localizedAppText("聚合设置", "Aggregation")
    "PlayerInteractionSettings" -> localizedAppText("播放交互设置", "Player interaction")
    "PlayerBackendSettings" -> localizedAppText("播放器设置", "Player backend")
    "DanmakuSettings" -> localizedAppText("弹幕设置", "Danmaku")
    "LogViewer" -> localizedAppText("日志", "Logs")
    "About" -> localizedAppText("关于", "About")
    "OpenSourceLicenses" -> localizedAppText("开源许可", "Licenses")
    "Diagnostics" -> localizedAppText("诊断", "Diagnostics")
    "Splash" -> localizedAppText("启动", "Splash")
    ImageLogScope.UnknownPage -> localizedAppText("未知页面", "Unknown page")
    else -> page
}

/**
 * 从图片 URL 派生「图片类型」标识，用于日志归组与节点标题：取 Emby 图片端点的类型片段
 * （含章节序号），如 `Images/Primary`、`Images/Chapter/3`；不匹配该形状（本地图标包等）时回退末段路径。
 *
 * 只取路径片段、剥掉 query：URL 上带 Tag / MaxWidth / 可能的 token，不应进入日志标题。
 */
fun imageLogKindOf(url: String): String {
    val path = url.substringBefore('?').substringBefore('#').trim('/')
    val segments = path.split('/').filter { it.isNotBlank() }
    val imagesIndex = segments.indexOfLast { it == "Images" }
    return if (imagesIndex >= 0 && imagesIndex < segments.lastIndex) {
        segments.subList(imagesIndex, segments.size).joinToString("/")
    } else {
        segments.lastOrNull() ?: url
    }
}
