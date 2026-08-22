package me.paxton.yanamix.appshell.route

import androidx.navigation3.runtime.NavKey
import kotlin.time.Duration
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaListFilter
import me.paxton.yanamix.feature.iconmanagement.IconManagementMode

/**
 * 应用路由密封模型。ADR-0033 §1：`AppRoute` 实现 Navigation 3 的 [NavKey] **标记接口**，使每条路由可直接作为
 * `NavDisplay` 回退栈条目键。仅加标记，不加 `@Serializable`、不改动携带的 domain 参数类型——回退栈由壳层
 * [me.paxton.yanamix.appshell.navigation.AppNavigationState] 以 `SnapshotStateList` 内存持有，无进程死亡恢复需求。
 */
sealed interface AppRoute : NavKey {
    data object Splash : AppRoute
    data object ServerManagement : AppRoute
    data object Library : AppRoute
    data object Search : AppRoute
    data object Favorites : AppRoute
    // 聚合历史：第 6 个顶层目的地，仅聚合模式开启时出现（ADR-0042）。内容仅「继续观看」，按服务器分区。
    data object AggregateHistory : AppRoute
    data object Settings : AppRoute
    data object AppearanceSettings : AppRoute
    data object AggregationSettings : AppRoute
    data object MediaLibrarySettings : AppRoute
    data class Details(val mediaRef: MediaRef, val playbackTargetRef: MediaRef? = null) : AppRoute
    data class PersonDetails(val personRef: PersonRef) : AppRoute
    data class LibraryBrowse(val libraryId: LibraryId, val libraryName: String) : AppRoute
    data class MediaList(
        val serverId: ServerId,
        /**
         * 所属媒体库。库浏览器下钻时非空；详情页流派链在 ParentId 缺失时可为 null，
         * 列表查询不带 ParentId、按 filter（如流派名）在服务器可见范围内过滤。
         */
        val libraryId: LibraryId? = null,
        val title: String,
        val filter: MediaListFilter,
    ) : AppRoute
    data class IconManagement(val mode: IconManagementMode) : AppRoute
    // startPosition：非空时从该位置起播（章节点播），优先于 resume 的服务端续播位置；null 时沿用原续播逻辑。
    data class Player(
        val mediaRef: MediaRef,
        val resume: Boolean = false,
        val startPosition: Duration? = null,
    ) : AppRoute
    data object Diagnostics : AppRoute
    data object PlayerInteractionSettings : AppRoute
    // 播放器设置（桌面播放后端选择）：仅桌面端从设置页进入（Android/TV 后端固定，不注册入口）。
    data object PlayerBackendSettings : AppRoute
    data object MpvOptionsSettings : AppRoute
    data object DanmakuSettings : AppRoute
    // 日志查看器：从主设置页进入，查看应用日志历史记录。
    data object LogViewer : AppRoute
    data object About : AppRoute
    // 开源许可：关于页内 Licenses 入口 push 进入的列表子页，点击条目跳转对应项目主页。
    data object OpenSourceLicenses : AppRoute
}
