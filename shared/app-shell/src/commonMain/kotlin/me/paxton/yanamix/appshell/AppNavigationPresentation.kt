package me.paxton.yanamix.appshell

import me.paxton.yanamix.ui.foundation.i18n.resolveAppString
import me.paxton.yanamix.ui.foundation.resources.Res
import me.paxton.yanamix.ui.foundation.resources.nav_library
import me.paxton.yanamix.ui.foundation.resources.nav_search
import me.paxton.yanamix.ui.foundation.resources.nav_servers
import me.paxton.yanamix.ui.foundation.resources.nav_settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Settings
import me.paxton.yanamix.appshell.navigation.NavTab
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.data.sync.SyncAttention
import me.paxton.yanamix.data.sync.SyncQueueSnapshot
import me.paxton.yanamix.ui.adaptive.AdaptiveLayoutSize
import me.paxton.yanamix.ui.adaptive.OrientationUi
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationItem
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationLayout
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationPlacement
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationBadge
import me.paxton.yanamix.ui.foundation.component.YanamixNavigationBadgeSeverity

internal object NavId {
    const val ServerManagement = "server-management"
    const val Library = "library"
    const val Favorites = "favorites"
    const val Search = "search"
    const val Settings = "settings"
    const val Cache = "cache"
    // 聚合历史顶层入口 id（ADR-0042 §6）：仅聚合模式开启时出现于导航项列表。
    const val AggregateHistory = "aggregate-history"
    // 同步中心入口 id（ADR-0072 决策 G）：Bottom 区的**动作**项，点击开 side sheet，不是目的地。
    const val Sync = "sync"
}

// 侧边栏 / 底部栏高亮由**活动标签**驱动（ADR-0032：activeTab 是高亮的单一事实源），而非 currentRoute。
// 这样标签栈内的子页（如媒体库栈里的 LibraryBrowse / MediaList / Details）统一高亮所属标签；搜索结果跨标签
// 进入媒体库栈（navigateToInTab）后 activeTab==Library，媒体库随之高亮。activeTab==null 为 Splash 前置态，
// 各项均不高亮。
// aggregationEnabled 为 true 时追加聚合历史顶层入口（ADR-0042 §6）：位于收藏之下、设置之上；关闭时不出现。
internal fun appNavigationItems(
    activeTab: NavTab?,
    aggregationEnabled: Boolean,
    syncSnapshot: SyncQueueSnapshot?,
): List<YanamixNavigationItem> = appNavigationItemsWithSyncBadge(
    activeTab = activeTab,
    aggregationEnabled = aggregationEnabled,
    syncBadge = syncNavigationBadge(syncSnapshot),
)

/**
 * [appNavigationItems] 的**投影输入**版本：直接吞下已折好的角标，其余（项集合、顺序、placement、
 * 文案、compact 子集归属）与快照版逐字相同——两函数共用同一段 `listOfNotNull`，不复制两份列表实现。
 *
 * 壳层现在走这一条：`AppShell` 只读 [SyncQueueShellUiState]（见 `SyncQueueShellUiState.kt`），
 * 不再为了一个角标订阅整份队列快照。快照版保留给「手上已有快照」的调用方与既有纯函数测试。
 */
internal fun appNavigationItemsWithSyncBadge(
    activeTab: NavTab?,
    aggregationEnabled: Boolean,
    syncBadge: YanamixNavigationBadge?,
): List<YanamixNavigationItem> = listOfNotNull(
    // 聚合模式开启时，搜索入口更名为“聚合搜索”（ADR-0042 聚合搜索 surface）。新增文案经 appShellStrings 走 i18n 分支。
    YanamixNavigationItem(
        id = NavId.Search,
        label = if (aggregationEnabled) appShellStrings().aggregateSearch else resolveAppString(Res.string.nav_search),
        icon = Icons.Filled.Search,
        selected = activeTab == NavTab.Search,
        placement = YanamixNavigationPlacement.Top,
    ),
    YanamixNavigationItem(
        id = NavId.ServerManagement,
        label = resolveAppString(Res.string.nav_servers),
        icon = Icons.Filled.Dns,
        selected = activeTab == NavTab.ServerManagement,
    ),
    YanamixNavigationItem(
        id = NavId.Library,
        label = resolveAppString(Res.string.nav_library),
        icon = Icons.Filled.VideoLibrary,
        selected = activeTab == NavTab.Library,
    ),
    // 收藏为主区第 6 个顶层入口，位于媒体库之下（ADR-0037）。新增文案经 appShellStrings 走 i18n 分支。
    // 聚合模式开启时，收藏入口更名为“聚合收藏”（ADR-0042 聚合收藏 surface）。
    YanamixNavigationItem(
        id = NavId.Favorites,
        label = if (aggregationEnabled) appShellStrings().aggregateFavorites else appShellStrings().favorites,
        icon = Icons.Filled.Favorite,
        selected = activeTab == NavTab.Favorites,
    ),
    // 聚合历史：条件顶层入口（ADR-0042 §6），仅聚合模式开启时出现。文案经 appShellStrings 走 i18n 分支。
    if (aggregationEnabled) {
        YanamixNavigationItem(
            id = NavId.AggregateHistory,
            label = appShellStrings().aggregateHistory,
            icon = Icons.Filled.History,
            selected = activeTab == NavTab.AggregateHistory,
        )
    } else {
        null
    },
    // 同步中心（ADR-0072 决策 G）：Bottom 区的**动作**项，置于「设置」之前。它不是目的地——
    // `navRouteFor` 对它返回 null（与缓存项同形），点击只把 `syncSheetOpen` 置真：不切 tab、不动任何标签栈，
    // 故它不进导航地图的目的地表。角标按队列聚合档位（Blocked > Failed > Backlog，决策 D）。
    YanamixNavigationItem(
        id = NavId.Sync,
        label = appShellStrings().sync,
        icon = Icons.Filled.Sync,
        // 它不参与标签高亮推导（不是目的地，没有对应 NavTab）——恒 false，与缓存项同处理。
        selected = false,
        placement = YanamixNavigationPlacement.Bottom,
        badge = syncBadge,
    ),
    YanamixNavigationItem(
        id = NavId.Settings,
        label = resolveAppString(Res.string.nav_settings),
        icon = Icons.Filled.Settings,
        selected = activeTab == NavTab.Settings,
        placement = YanamixNavigationPlacement.Bottom,
    ),
)

internal fun navRouteFor(id: String): AppRoute? = when (id) {
    NavId.ServerManagement -> AppRoute.ServerManagement
    NavId.Library -> AppRoute.Library
    NavId.Favorites -> AppRoute.Favorites
    NavId.AggregateHistory -> AppRoute.AggregateHistory
    NavId.Search -> AppRoute.Search
    NavId.Settings -> AppRoute.Settings
    // 两个「不是目的地」的项：缓存是预留 slot（route 未接入）、同步中心是壳层覆盖层的动作项
    //（ADR-0072 决策 E/G）。常量与这个 null 分支都**保留**——前者备接入，后者备回滚，届时只改渲染层。
    NavId.Cache, NavId.Sync -> null
    else -> null
}

/**
 * 竖屏底部栏的高频子集。同步中心**不**进这个子集（ADR-0072 决策 G 第 4 条）：底部栏席位有限
 * （Material ≤5），同步是低频查看动作而非高频切换入口，竖屏经 Drawer 两跳可达即可。
 *
 * 缓存占位自 .4 起**不在导航面任何位置**（决策 H），故这里也不再列它。
 *
 * 抽成独立函数是为了让「底部栏里到底有哪些项」可被单测直接断言（此前是内联在组合体里的一段 filter，
 * 只能靠读代码判断）。
 */
internal fun compactNavigationItems(items: List<YanamixNavigationItem>): List<YanamixNavigationItem> =
    items.filter { item ->
        item.id == NavId.ServerManagement ||
            item.id == NavId.Library
    }

/**
 * 队列快照 → 导航项角标（ADR-0072 决策 D 的判据 + v1.2 写死的档位映射）。
 *
 * 逐档显式映射，**不**拿两套枚举的 ordinal 做算术：`SyncAttention` 与
 * `YanamixNavigationBadgeSeverity` 的成员各自演进，任一侧插入新档位都会让算术映射静默错档。
 *
 * `SyncAttention.None` 与「快照还没到」（null）都给 null：正常排队 / 在飞不该亮灯（决策 D 的 ④ 态），
 * 而「还没读到」也不该先亮一个假角标。
 */
internal fun syncNavigationBadge(snapshot: SyncQueueSnapshot?): YanamixNavigationBadge? = when (snapshot?.attention) {
    null, SyncAttention.None -> null
    SyncAttention.Backlog -> YanamixNavigationBadge(
        severity = YanamixNavigationBadgeSeverity.Notice,
        count = snapshot.attentionCount,
    )

    SyncAttention.Failed -> YanamixNavigationBadge(
        severity = YanamixNavigationBadgeSeverity.Failure,
        count = snapshot.attentionCount,
    )

    SyncAttention.Blocked -> YanamixNavigationBadge(
        severity = YanamixNavigationBadgeSeverity.Critical,
        count = snapshot.attentionCount,
    )
}

/**
 * 「新出现的失败行」＝ 当前失败 id 集合与已提示集合的差集（ADR-0072 决策 F：去重按 id 集合、**零时间窗**）。
 *
 * 纯函数：反复重组时同一集合得空集，故不会重复弹；行被丢弃 / 重试成功后集合变小也不重弹
 * （差集朝「新增」一个方向）。
 */
internal fun newlyFailed(announced: Set<Long>, current: Set<Long>): Set<Long> = current - announced

internal fun navigationLayoutFor(
    orientationUi: OrientationUi,
    adaptiveLayoutSize: AdaptiveLayoutSize,
): YanamixNavigationLayout = when (orientationUi) {
    OrientationUi.PortraitUi -> YanamixNavigationLayout.Bottom
    OrientationUi.LandscapeUi -> when (adaptiveLayoutSize) {
        AdaptiveLayoutSize.Touch -> YanamixNavigationLayout.Rail
        AdaptiveLayoutSize.Pointer,
        AdaptiveLayoutSize.Remote,
        -> YanamixNavigationLayout.Side
    }
}
