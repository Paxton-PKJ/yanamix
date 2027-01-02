package me.paxton.yanamix.appshell.navigation

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.appshell.route.AppRoute
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.pageScopeContextElement
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * 带栈的顶层标签（ADR-0032）。四个顶层目的地各自保留一条独立回退栈；标签互切不清栈，只切活动指针。
 * `Splash` / `Player` 不属于任何标签（见 [AppNavigationState]），故不在此枚举内。
 */
enum class NavTab(val rootRoute: AppRoute) {
    ServerManagement(AppRoute.ServerManagement),
    Library(AppRoute.Library),
    Favorites(AppRoute.Favorites),
    Search(AppRoute.Search),
    // 聚合历史为条件顶层目的地（ADR-0042 §6）：仅聚合模式开启时出现于导航栏；关闭时隐藏顶层项并清空其独立回退栈。
    // 枚举成员恒定（其栈始终存在），显隐由壳层依据聚合开关决定，切关时经 [AppNavigationState.clearAggregateHistory] 清栈。
    AggregateHistory(AppRoute.AggregateHistory),
    Settings(AppRoute.Settings),
    ;

    companion object {
        /** 顶层标签 root 路由 → 对应 [NavTab]；非顶层 root 路由返回 null。 */
        fun forTopLevelRoute(route: AppRoute): NavTab? = when (route) {
            AppRoute.ServerManagement -> ServerManagement
            AppRoute.Library -> Library
            AppRoute.Favorites -> Favorites
            AppRoute.Search -> Search
            AppRoute.AggregateHistory -> AggregateHistory
            AppRoute.Settings -> Settings
            else -> null
        }
    }
}

/**
 * 页面切换的过渡性质（ADR-0032 §3）。由 [AppNavigationState] 在每次导航时确定性写入，供导航宿主选择动画：
 * 标签互切 = 淡入淡出（[TabSwitch]）；栈内进出 = 横向滑动（[Push] 右滑入 / [Pop] 反向）；[Replace] 用于
 * Splash→标签的一次性替换；[None] 表示当前无可见切换（如重选已激活标签）。纯 UI 呈现语义，不含功能限制。
 */
enum class NavTransition { None, Replace, TabSwitch, Push, Pop }

/**
 * app-shell 导航状态门面（ADR-0006 扩展；per-tab 多栈 UX 见 ADR-0032；Nav3 实现机制见 ADR-0033）。
 *
 * ADR-0033 D3-A：本类是 Navigation 3 的**背书门面**——feature 仍只调 [navigateTo] / [goBack]，不直接接触
 * Nav3；壳层 [me.paxton.yanamix.appshell.App] 用 [backStackFor] 取每个标签的 `SnapshotStateList` 喂给
 * `NavDisplay`。模型：四个顶层标签（[NavTab]）各持一条独立回退栈，`activeTab` 指向当前活动标签；
 * `playerOverlay` 承载全屏播放覆盖层（不入任何标签栈，退出即释放）；`Splash` 为 app 级前置态
 * （`activeTab == null` 且无 overlay）。
 *
 * - 切顶层标签**不清任何栈**，只切 `activeTab`（[NavTransition.TabSwitch]）；离开的标签栈原样保留。
 * - push 子页压入当前活动标签栈（[NavTransition.Push]）；[goBack] 只弹当前活动标签栈、到根不跨标签。
 * - 切换活动服务器时清空依赖服务器的标签栈（Library / Search 回根），见 [setActiveServer]。
 * - ADR-0033 D2-A：子页 feature Holder 由 [entryHolder] 以栈条目为键懒建、出栈时随条目 [disposeEntry] 释放，
 *   与 Nav3 内建 `SaveableStateHolder` 叠加 = 数据 + 界面位置全保留、返回不重载。
 *
 * @param holderScope 壳层 app 级协程作用域；每个条目 Holder 分配其子作用域，出栈仅取消该子作用域。
 */
class AppNavigationState(
    private val holderScope: CoroutineScope,
    private val logger: AppLogger? = null,
) {

    private val _currentRoute = MutableStateFlow<AppRoute>(AppRoute.Splash)
    val currentRoute: StateFlow<AppRoute> = _currentRoute.asStateFlow()

    private val _activeServer = MutableStateFlow<ServerProfile?>(null)
    val activeServer: StateFlow<ServerProfile?> = _activeServer.asStateFlow()

    private val _canGoBack = MutableStateFlow(false)
    val canGoBack: StateFlow<Boolean> = _canGoBack.asStateFlow()

    /** 当前活动标签；`Splash` 前置态为 null。驱动导航栏高亮（不再靠 inspect currentRoute 推断）。 */
    private val _activeTab = MutableStateFlow<NavTab?>(null)
    val activeTab: StateFlow<NavTab?> = _activeTab.asStateFlow()

    /** 最近一次导航的过渡性质，供导航宿主选择切换动画（ADR-0032 §3）。 */
    private val _lastTransition = MutableStateFlow(NavTransition.None)
    val lastTransition: StateFlow<NavTransition> = _lastTransition.asStateFlow()

    /**
     * 每个标签一条独立回退栈，栈底恒为该标签 root。ADR-0033 D3：值为 [SnapshotStateList]，`NavDisplay`
     * 直接观察其增删以驱动栈内 push/pop 横向滑动。换服务器等清栈须**原地**改这些实例，不替换 Map 项，
     * 以保持壳层 `NavDisplay` 已捕获的引用有效。
     */
    private var nextEntryId = 0L
    private fun newEntry(route: AppRoute) = AppNavigationEntry(
        route = route,
        contentKey = "navigation-entry:${nextEntryId++}",
    )

    private val tabStacks: Map<NavTab, SnapshotStateList<AppNavigationEntry>> =
        NavTab.entries.associateWith { tab ->
            // Keep the existing root saveable-state key. Child visits have independent keys,
            // including equal routes in one stack or different tabs.
            mutableStateListOf(AppNavigationEntry(tab.rootRoute, tab.rootRoute.toString()))
        }

    /** 供壳层 `NavDisplay` 观察指定标签的回退栈（ADR-0033 D3）。 */
    fun backStackFor(tab: NavTab): SnapshotStateList<AppNavigationEntry> = tabStacks.getValue(tab)

    private val _currentEntry = MutableStateFlow<AppNavigationEntry?>(null)
    /** Visible stack entry, excluding Splash and the independent player overlay. */
    val currentEntry: StateFlow<AppNavigationEntry?> = _currentEntry.asStateFlow()

    /** 当前活动标签；null 表示尚在 `Splash` 前置态。作为 [_activeTab] StateFlow 的可变后备字段。 */
    private var activeTabRef: NavTab? = null

    /** 全屏播放覆盖层（ADR-0032 §5）：不入标签栈，退出即释放；null 表示无覆盖层。 */
    private var playerOverlay: AppRoute.Player? = null

    /** 条目键控 feature Holder 表：相等路由的每次入栈各有独立身份与子作用域。 */
    private val entryHolders = mutableMapOf<AppNavigationEntry, EntryHolder>()

    private class EntryHolder(val value: Any, val scope: CoroutineScope)

    /**
     * 取（或懒建）某栈条目作用域内的 feature Holder（ADR-0033 D2-A）。壳层 `NavDisplay` 的 entry 组合首次
     * 命中时以 [factory] 建、之后复用同一实例；条目出栈时由 [disposeEntry] 取消其子作用域 = 释放该 Holder。
     *
     * 每个条目分配 [holderScope] 的**独立子作用域**（[SupervisorJob] 挂到 app 级 Job 下），出栈只取消该条目
     * 作用域、不波及其它条目；app 级 [holderScope] 取消时随之全部取消。返回既有 Holder 时不重跑 [factory]，
     * 因此返回父页不触发 Holder `init` 重新加载。
     *
     * 该作用域同时并入**页面归属**（[pageScopeContextElement]，取 [key] 内的路由类简单名），使这个 Holder
     * 内一切协程发出的日志自动带上「哪个页面发起的」，业务代码无需感知页面概念（ADR-0048 决策 15）。
     * 绑定在条目作用域上而非读全局当前路由，故后台刷新、离屏完成的请求也仍归属发起页面。
     */
    fun <T : Any> entryHolder(key: AppNavigationEntry, factory: (CoroutineScope) -> T): T {
        entryHolders[key]?.let {
            @Suppress("UNCHECKED_CAST")
            return it.value as T
        }
        val scope = CoroutineScope(
            holderScope.coroutineContext +
                SupervisorJob(holderScope.coroutineContext[Job]) +
                pageScopeContextElement(key.route::class.simpleName),
        )
        val created = try {
            factory(scope)
        } catch (failure: Throwable) {
            scope.cancel()
            throw failure
        }
        entryHolders[key] = EntryHolder(created, scope)
        return created
    }

    /** 释放某栈条目的 Holder（出栈 / 清栈时调用）：取消其子作用域并移出表。无 Holder 的条目为安全空操作。 */
    private fun disposeEntry(entry: AppNavigationEntry) {
        entryHolders.remove(entry)?.scope?.cancel()
    }

    private fun retireEntry(entry: AppNavigationEntry) {
        // Existing navigation contract: retain departing content through the 400 ms exit window
        // (docs/architecture/navigation.md). Capture the visit, never its equal route value.
        holderScope.launch {
            delay(400)
            disposeEntry(entry)
        }
    }

    fun navigateTo(route: AppRoute) {
        val previousRoute = _currentRoute.value
        val previousPlayerOverlay = playerOverlay
        when {
            route is AppRoute.Splash -> {
                // 回到 Splash 前置态（启动期语义）：离开标签系统，清覆盖层。标签栈保留但不再可见。
                playerOverlay = null
                activeTabRef = null
                _lastTransition.value = NavTransition.Replace
            }

            route is AppRoute.Player -> {
                // 全屏播放覆盖层：盖在标签之上，不入任何标签栈（ADR-0032 §5）。
                playerOverlay = route
                _lastTransition.value = NavTransition.Push
            }

            else -> {
                val topLevelTab = NavTab.forTopLevelRoute(route)
                if (topLevelTab != null) {
                    // 顶层标签：切活动指针，不清任何栈（ADR-0032 §1）。
                    playerOverlay = null
                    when {
                        activeTabRef == null -> {
                            // Splash → 标签：一次性替换进入。
                            activeTabRef = topLevelTab
                            _lastTransition.value = NavTransition.Replace
                        }
                        topLevelTab == activeTabRef -> {
                            // 重选当前活动标签：保留该标签栈现状（不 pop-to-root），避免破坏用户要求保留的栈。
                            _lastTransition.value = NavTransition.None
                        }
                        else -> {
                            activeTabRef = topLevelTab
                            _lastTransition.value = NavTransition.TabSwitch
                        }
                    }
                } else {
                    // push 子页：压入当前活动标签栈。activeTabRef 在 Splash 解析后恒非 null。
                    val tab = activeTabRef ?: return
                    tabStacks.getValue(tab).add(newEntry(route))
                    _lastTransition.value = NavTransition.Push
                }
            }
        }
        recompute()
        val nextRoute = _currentRoute.value
        val transition = _lastTransition.value
        if (transition == NavTransition.None && nextRoute == previousRoute) return
        val operation = when {
            route is AppRoute.Player -> "nav_player_open"
            previousPlayerOverlay != null && playerOverlay == null -> "nav_player_close"
            transition == NavTransition.TabSwitch -> "nav_tab_switch"
            transition == NavTransition.Replace -> "nav_replace"
            else -> "nav_push"
        }
        logNavigationEvent(
            operation = operation,
            message = "Navigated from ${routeName(previousRoute)} to ${routeName(nextRoute)} ($transition)",
            from = previousRoute,
            to = nextRoute,
            transition = transition,
            tab = activeTabRef,
        )
    }

    /**
     * 切到指定顶层标签并把子页压入**该标签**栈（保留其现有栈内容），而非当前活动标签栈。用于「搜索结果进入
     * 详情 / 演职人员」——结果详情语义上属于媒体库分支，应挂到 Library 标签栈下、侧边栏高亮媒体库，而非留在
     * Search 栈里。若目标标签栈此前已有浏览栈（如 `[Library, LibraryBrowse, MediaList]`），子页追加到其栈顶，
     * 返回时回到用户之前的浏览页；Search 栈原样保留（查询状态不丢）。
     *
     * 过渡用 [NavTransition.TabSwitch]（淡入淡出）：本次导航主语义是「切到另一标签」，虽同时压入一层子页，
     * 但用户感知为标签切换，故不采用栈内 push 的横向滑动，避免切标签淡入与压栈横滑两种动画冲突。
     *
     * @param tab 目标顶层标签（子页压入其栈）。
     * @param route 要压入的子页路由（非顶层 root 路由）。
     */
    fun navigateToInTab(tab: NavTab, route: AppRoute) {
        val previousRoute = _currentRoute.value
        playerOverlay = null
        activeTabRef = tab
        tabStacks.getValue(tab).add(newEntry(route))
        _lastTransition.value = NavTransition.TabSwitch
        recompute()
        logNavigationEvent(
            operation = "nav_tab_push",
            message = "Navigated from ${routeName(previousRoute)} to ${routeName(_currentRoute.value)} (TabSwitch)",
            from = previousRoute,
            to = _currentRoute.value,
            transition = NavTransition.TabSwitch,
            tab = tab,
        )
    }

    /**
     * 原地替换当前路由，不压栈也不弹栈，故随后的 [goBack] 仍回到被替换路由之前的目标。用于把播放器切到兄弟
     * 集：返回目标保持为详情页，而非上一集。
     *
     * new-ui 的 Nav3 模型里播放器是 [playerOverlay]（不入任何标签栈），`_currentRoute` 由 [recompute] 从
     * overlay / 活动标签栈派生。因此换集时原地替换 overlay 实例即可：`playerRoute != null` 保持为真，壳层
     * [me.paxton.yanamix.appshell.App] 的 `PlayerRoute` composable 身份不变（`remember` 的 player/surface/
     * 全屏状态全部存活），仅 `mediaRef` prop 变化触发媒体生命周期 effect 原地换源（ADR-0029）。非 Player 路由
     * 则原地替换活动标签栈栈顶，并释放被丢弃栈顶条目的 Holder。用 [NavTransition.None]：换集为原地换源，
     * 无横向滑动 / 淡入淡出切换动画。
     */
    fun replaceCurrent(route: AppRoute) {
        val previousRoute = _currentRoute.value
        if (route is AppRoute.Player) {
            playerOverlay = route
        } else {
            val tab = activeTabRef ?: return
            val stack = tabStacks.getValue(tab)
            retireEntry(stack.removeAt(stack.lastIndex))
            stack.add(newEntry(route))
        }
        _lastTransition.value = NavTransition.None
        recompute()
        logNavigationEvent(
            operation = "nav_replace_current",
            message = "Replaced route ${routeName(previousRoute)} with ${routeName(_currentRoute.value)}",
            from = previousRoute,
            to = _currentRoute.value,
            transition = NavTransition.None,
            tab = activeTabRef,
        )
    }

    fun goBack(): Boolean {
        val previousRoute = _currentRoute.value
        // 全屏播放覆盖层优先出栈（退出播放）。
        if (playerOverlay != null) {
            playerOverlay = null
            _lastTransition.value = NavTransition.Pop
            recompute()
            logNavigationEvent(
                operation = "nav_player_close",
                message = "Closed player overlay to ${routeName(_currentRoute.value)}",
                from = previousRoute,
                to = _currentRoute.value,
                transition = NavTransition.Pop,
                tab = activeTabRef,
            )
            return true
        }
        // 只弹当前活动标签栈；到根不跨标签（ADR-0032 §1），交还系统。
        val tab = activeTabRef ?: return false
        val stack = tabStacks.getValue(tab)
        if (stack.size <= 1) return false
        // Android runtime may not provide Java's list tail-removal API; keep removal on the
        // long-supported MutableList.removeAt path.
        val popped = stack.removeAt(stack.lastIndex)
        _lastTransition.value = NavTransition.Pop
        recompute()
        logNavigationEvent(
            operation = "nav_pop",
            message = "Navigated back from ${routeName(previousRoute)} to ${routeName(_currentRoute.value)}",
            from = previousRoute,
            to = _currentRoute.value,
            transition = NavTransition.Pop,
            tab = tab,
        )
        // 延迟释放该条目的 feature Holder，等待 pop 动画完成（典型动画时长 300ms，预留 400ms）。
        // 立即释放会导致正在滑出的页面 Holder 被销毁，状态变回 Loading，用户看到"正在加载详情..."。
        retireEntry(popped)
        return true
    }

    fun setActiveServer(server: ServerProfile) {
        val changed = _activeServer.value?.id != server.id
        _activeServer.value = server
        if (!changed) return
        // 换活动服务器：清空依赖服务器的标签栈（ADR-0032 §6）。旧服务器的详情 / 列表对新服务器无效——
        // 数据正确性要求，非无依据兜底。Settings / ServerManagement 栈不依赖具体服务器，不清。
        // ADR-0033 D3：**原地**弹空（保 `NavDisplay` 已捕获的 SnapshotStateList 引用有效），逐条释放子页 Holder。
        clearToRoot(NavTab.Library)
        clearToRoot(NavTab.Favorites)
        clearToRoot(NavTab.Search)
        // Player 的 mediaRef 绑定具体服务器；换服务器时其内容已失效，清覆盖层。
        playerOverlay = null
        recompute()
        logNavigationEvent(
            operation = "nav_active_server_changed",
            message = "Navigation active server changed",
            to = _currentRoute.value,
            tab = activeTabRef,
            extras = mapOf(LogContext.EXTRA_SERVER_ID to server.id.value),
        )
    }

    /**
     * 删除当前服务器记录后显式清空活动服务器。服务器相关标签回到各自 root，绑定旧服务器的播放器关闭；
     * 不自动选择其他服务器。取消侧边栏钉选不调用本方法，因为钉选状态与活动服务器身份彼此独立。
     */
    fun clearActiveServer() {
        val previousServerId = _activeServer.value?.id
        _activeServer.value = null
        clearToRoot(NavTab.Library)
        clearToRoot(NavTab.Favorites)
        clearToRoot(NavTab.Search)
        playerOverlay = null
        recompute()
        if (previousServerId != null) {
            logNavigationEvent(
                operation = "nav_active_server_cleared",
                message = "Navigation active server cleared",
                to = _currentRoute.value,
                tab = activeTabRef,
                extras = mapOf(LogContext.EXTRA_SERVER_ID to previousServerId.value),
            )
        }
    }

    /**
     * 关闭聚合模式时清空「聚合历史」标签的独立回退栈（ADR-0042 §6）。因每 tab 独立回退栈（ADR-0032），
     * 切设置关开关时用户已不在该 tab，不存在「停在栈内被关闭」问题；此处只需把该栈弹回 root 并释放子页 Holder，
     * 使下次开启聚合模式重新进入时为干净初始态。若当前活动标签恰为 AggregateHistory（边角场景），一并切回
     * Library 顶层，避免壳层渲染已隐藏的顶层项。
     */
    fun clearAggregateHistory() {
        val hadChildren = tabStacks.getValue(NavTab.AggregateHistory).size > 1
        val wasActive = activeTabRef == NavTab.AggregateHistory
        clearToRoot(NavTab.AggregateHistory)
        if (wasActive) {
            activeTabRef = NavTab.Library
            _lastTransition.value = NavTransition.TabSwitch
        }
        recompute()
        if (hadChildren || wasActive) {
            logNavigationEvent(
                operation = "nav_aggregate_history_cleared",
                message = "Cleared aggregate history stack",
                to = _currentRoute.value,
                tab = activeTabRef,
            )
        }
    }

    private fun routeName(route: AppRoute): String = route::class.simpleName ?: "UnknownRoute"

    private fun logNavigationEvent(
        operation: String,
        message: String,
        from: AppRoute? = null,
        to: AppRoute? = null,
        transition: NavTransition? = null,
        tab: NavTab? = null,
        extras: Map<String, String> = emptyMap(),
    ) {
        val mergedExtras = buildMap {
            from?.let { put(LogContext.EXTRA_NAV_FROM, routeName(it)) }
            to?.let { put(LogContext.EXTRA_NAV_TO, routeName(it)) }
            transition?.let { put(LogContext.EXTRA_NAV_TRANSITION, it.name) }
            tab?.let { put(LogContext.EXTRA_NAV_TAB, it.name) }
            putAll(extras)
        }
        logger?.log(
            level = LogLevel.Info,
            tag = "AppNavigationState",
            message = message,
            context = LogContext(
                operation = operation,
                extras = mergedExtras,
            ),
        )
    }

    /** 原地弹回 root，保栈与 root 身份；被丢弃子页的 Holder 在既有退场窗口后释放。 */
    private fun clearToRoot(tab: NavTab) {
        val stack = tabStacks.getValue(tab)
        while (stack.size > 1) {
            retireEntry(stack.removeAt(stack.lastIndex))
        }
    }

    private fun recompute() {
        val tab = activeTabRef
        _currentRoute.value = when {
            playerOverlay != null -> playerOverlay!!
            tab != null -> tabStacks.getValue(tab).last().route
            else -> AppRoute.Splash
        }
        _canGoBack.value = playerOverlay != null || (tab != null && tabStacks.getValue(tab).size > 1)
        _currentEntry.value = if (playerOverlay == null && tab != null) tabStacks.getValue(tab).last() else null
        _activeTab.value = tab
    }
}
