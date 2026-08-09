package me.paxton.yanamix.ui.foundation.image

import coil3.Extras
import coil3.request.ImageRequest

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
    /** 发起该图片请求的页面标识（如路由名）；未提供时由读取方按「未知页面」处理。 */
    val PageKey: Extras.Key<String?> = Extras.Key(default = null)

    /** 图片类型标识（如 `Images/Primary`），与页面共同决定归组粒度。 */
    val KindKey: Extras.Key<String?> = Extras.Key(default = null)
}

/** 读取请求上的页面标识；缺省返回 null。 */
fun ImageRequest.imageLogPage(): String? = extras[ImageLogScope.PageKey]

/** 读取请求上的图片类型标识；缺省返回 null。 */
fun ImageRequest.imageLogKind(): String? = extras[ImageLogScope.KindKey]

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
