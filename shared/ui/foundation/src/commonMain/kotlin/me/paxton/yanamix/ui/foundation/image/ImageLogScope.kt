package me.paxton.yanamix.ui.foundation.image

import androidx.compose.runtime.Composable
import coil3.Extras
import coil3.request.ImageRequest
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.applyPlatformLocale
import me.paxton.yanamix.ui.strings.log_image_kind_icon_pack
import me.paxton.yanamix.ui.strings.log_image_kind_server_icon
import me.paxton.yanamix.ui.strings.log_page_about
import me.paxton.yanamix.ui.strings.log_page_aggregate_history
import me.paxton.yanamix.ui.strings.log_page_aggregation_settings
import me.paxton.yanamix.ui.strings.log_page_appearance_settings
import me.paxton.yanamix.ui.strings.log_page_danmaku_settings
import me.paxton.yanamix.ui.strings.log_page_details
import me.paxton.yanamix.ui.strings.log_page_diagnostics
import me.paxton.yanamix.ui.strings.log_page_favorites
import me.paxton.yanamix.ui.strings.log_page_icon_management
import me.paxton.yanamix.ui.strings.log_page_library
import me.paxton.yanamix.ui.strings.log_page_library_browse
import me.paxton.yanamix.ui.strings.log_page_log_viewer
import me.paxton.yanamix.ui.strings.log_page_media_list
import me.paxton.yanamix.ui.strings.log_page_open_source_licenses
import me.paxton.yanamix.ui.strings.log_page_person_details
import me.paxton.yanamix.ui.strings.log_page_player
import me.paxton.yanamix.ui.strings.log_page_player_interaction_settings
import me.paxton.yanamix.ui.strings.log_page_player_settings
import me.paxton.yanamix.ui.strings.log_page_search
import me.paxton.yanamix.ui.strings.log_page_server_management
import me.paxton.yanamix.ui.strings.log_page_session_restore
import me.paxton.yanamix.ui.strings.log_page_settings
import me.paxton.yanamix.ui.strings.log_page_splash
import me.paxton.yanamix.ui.strings.log_page_sync
import me.paxton.yanamix.ui.strings.log_page_unknown
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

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
     * [KindKey] 值：服务器图标（侧边栏图标、服务器卡片的前导图与背景图）。
     *
     * 为什么必须由调用方显式给出、不能靠 [imageLogKindOf] 从路径推：图标包落盘的文件名就是
     * `stableHash(remoteUrl)` 的十六进制（见 `RealIconPackRepository`），既无扩展名也无图标名。
     * [imageLogKindOf] 对本地文件回退「取末段路径」，于是类型变成 `773a40051c2639c2` 这种内容哈希——
     * 对人毫无意义，且**每张图各不相同**，导致 8 个服务器图标裂成 8 棵各含 1 条的日志树。
     *
     * 取稳定 key 而非直接写文案：类型是用户可见文本，须走 `:shared:ui:strings` 的 Compose 字符串资源（AGENTS 全局 i18n 前提），
     * 故数据层只存 key、文案由 [imageLogKindLabel] 在展示侧解析（同页面标识与请求用途的既有范式）。
     */
    const val KindServerIcon: String = "icon.server"

    /** [KindKey] 值：图标管理页浏览图标包时的图标网格（与 [KindServerIcon] 分开：不是某台服务器的图标）。 */
    const val KindIconPack: String = "icon.pack"

    /**
     * 发起该图片请求的**服务器显示名**（含用户自定义名），与页面、类型共同决定归组粒度
     * （ADR-0048 决策 23）。
     *
     * 为什么必须是归组维度而非单纯的展示字段：聚合历史/搜索/收藏与详情页的跨服横幅会在**同一页**
     * 渲染多台服务器的海报，而日志查看器取服务器名用的是「组内首个非空」。若只写标签不参与归组，
     * 混服节点会随机挑一台的名字挂上去——一个看起来精确、实际错误的标签，比不显示更糟。
     *
     * 公共图片（本地图标包等）与未登录的服务器为 null：前者本就无服务器归属，后者取名依赖 token 存在。
     */
    val ServerNameKey: Extras.Key<String?> = Extras.Key(default = null)

    /**
     * **本次页面访问**的令牌（如 `Library#7`），是图片日志树的硬边界（ADR-0048 决策 24）。
     *
     * 页面标识本身不含「第几次访问」，故离开页面再回来会生成完全相同的分组键、新一批图片被追加进上次
     * 那个节点——而该节点的排序时间被钉在首次出现的时刻、早已沉到列表底部，于是新请求等于看不见。
     * 令牌随路由条目的组合实例存活、随条目重建而变，从而使「再次进入」必然另开一棵树。
     *
     * 不在标签栈内渲染的图片（侧边栏服务器图标、播放覆盖层 logo）为 null，其批次边界仅由拦截器侧的
     * 「在途计数 + 空闲间隔」决定。
     */
    val PageVisitKey: Extras.Key<String?> = Extras.Key(default = null)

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

/** 读取请求上的服务器显示名；公共图片与未登录服务器返回 null。 */
fun ImageRequest.imageLogServerName(): String? = extras[ImageLogScope.ServerNameKey]

/** 读取请求上的本次页面访问令牌；不在标签栈内渲染的图片返回 null。 */
fun ImageRequest.imageLogPageVisit(): String? = extras[ImageLogScope.PageVisitKey]

/**
 * 把页面标识（路由类简单名）映射为用户可读的页面名，供日志查看器展示。
 *
 * 服务于**全部**日志而非仅图片：页面归属现由日志框架经协程上下文自动注入到每条日志
 * （[me.paxton.yanamix.platform.api.logging.LogEntry.pageScope]，见 ADR-0048 决策 15），图片的
 * [ImageLogScope.PageKey] extras 只是另一条并存通道。
 *
 * 取值不限于页面标识：`pageScope` 的语义是「谁发起」，其中两个保留取值表示非页面发起方
 * （后台同步 / 启动期会话恢复），同样经此映射——它们此前只能留空、标签退回业务域，与从对应页面
 * 发起的显示无从区分。
 *
 * 为什么映射在此而非数据层：存的是内部路由标识（`Library`/`Details`），而展示给用户的页面名须遵守
 * 应用语言设置（AGENTS 全局 i18n 前提），故数据层只存 key、文案在展示侧解析。放 `ui/foundation`
 * 而非 log-viewer：与图片日志词表（[imageLogKindOf]）同处，且 log-viewer 不能依赖 app-shell
 * （会使 feature 反向依赖壳层）。
 *
 * 未知标识按原样返回：宁可露出内部名让人一眼看出「这里漏了映射」，也不做「未知页面」式吞掉——
 * 新增路由若忘记补映射，前者能被发现，后者会静默混作一团。
 */
fun logPageLabelResource(page: String): StringResource? = when (page) {
    "Library" -> Res.string.log_page_library
    "LibraryBrowse" -> Res.string.log_page_library_browse
    "MediaList" -> Res.string.log_page_media_list
    "Details" -> Res.string.log_page_details
    "PersonDetails" -> Res.string.log_page_person_details
    "Search" -> Res.string.log_page_search
    "Favorites" -> Res.string.log_page_favorites
    "AggregateHistory" -> Res.string.log_page_aggregate_history
    "ServerManagement" -> Res.string.log_page_server_management
    "IconManagement" -> Res.string.log_page_icon_management
    "Player" -> Res.string.log_page_player
    "Settings" -> Res.string.log_page_settings
    "AppearanceSettings" -> Res.string.log_page_appearance_settings
    "AggregationSettings" -> Res.string.log_page_aggregation_settings
    "PlayerInteractionSettings" -> Res.string.log_page_player_interaction_settings
    // 保留旧标识以显示已有日志；当前路由使用 PlayerSettings。
    "PlayerBackendSettings", "PlayerSettings" -> Res.string.log_page_player_settings
    "DanmakuSettings" -> Res.string.log_page_danmaku_settings
    "LogViewer" -> Res.string.log_page_log_viewer
    "About" -> Res.string.log_page_about
    "OpenSourceLicenses" -> Res.string.log_page_open_source_licenses
    "Diagnostics" -> Res.string.log_page_diagnostics
    "Splash" -> Res.string.log_page_splash
    // 非页面发起方：值定义在 platform/api 的 `LogEntry` 伴生对象（PAGE_SCOPE_SYNC /
    // PAGE_SCOPE_SESSION_RESTORE）。此处写字面量而非引用常量——ui/foundation 不依赖 platform/api，
    // 上面 KDoc 提到 LogEntry 只是文档引用；故两处取值的一致靠「改任一处时同步改另一处」维护。
    "Sync" -> Res.string.log_page_sync
    "SessionRestore" -> Res.string.log_page_session_restore
    ImageLogScope.UnknownPage -> Res.string.log_page_unknown
    else -> null
}

@Composable
fun logPageLabel(page: String): String =
    logPageLabelResource(page)?.let { stringResource(it) } ?: page

suspend fun resolveLogPageLabel(page: String, language: AppDisplayLanguage? = null): String {
    if (language != null) applyPlatformLocale(language)
    return logPageLabelResource(page)?.let { getString(it) } ?: page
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

/**
 * 把图片类型标识映射为用户可读文案，供日志查看器展示。
 *
 * 只有**稳定 key**（[ImageLogScope.KindServerIcon] 等）需要映射；由 [imageLogKindOf] 从 URL 派生的
 * Emby 类型（`Images/Primary`、`Images/Chapter/3`）本身就是可读的技术标识，按原样返回。
 *
 * 未知值按原样返回而非吞成「未知类型」：与 [logPageLabel] 同一取舍——新增类型若忘记补映射，露出内部 key
 * 能被一眼发现，吞掉则会静默混作一团。
 */
fun imageLogKindLabelResource(kind: String): StringResource? = when (kind) {
    ImageLogScope.KindServerIcon -> Res.string.log_image_kind_server_icon
    ImageLogScope.KindIconPack -> Res.string.log_image_kind_icon_pack
    else -> null
}

@Composable
fun imageLogKindLabel(kind: String): String =
    imageLogKindLabelResource(kind)?.let { stringResource(it) } ?: kind

suspend fun resolveImageLogKindLabel(kind: String, language: AppDisplayLanguage? = null): String {
    if (language != null) applyPlatformLocale(language)
    return imageLogKindLabelResource(kind)?.let { getString(it) } ?: kind
}

