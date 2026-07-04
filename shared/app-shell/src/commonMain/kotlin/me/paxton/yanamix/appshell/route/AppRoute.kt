package me.paxton.yanamix.appshell.route

import androidx.navigation3.runtime.NavKey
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
    data object Settings : AppRoute
    data object AppearanceSettings : AppRoute
    data class Details(val mediaRef: MediaRef, val playbackTargetRef: MediaRef? = null) : AppRoute
    data class PersonDetails(val personRef: PersonRef) : AppRoute
    data class LibraryBrowse(val libraryId: LibraryId, val libraryName: String) : AppRoute
    data class MediaList(
        val serverId: ServerId,
        val libraryId: LibraryId,
        val title: String,
        val filter: MediaListFilter,
    ) : AppRoute
    data class IconManagement(val mode: IconManagementMode) : AppRoute
    data class Player(val mediaRef: MediaRef, val resume: Boolean = false) : AppRoute
    data object Diagnostics : AppRoute
}
