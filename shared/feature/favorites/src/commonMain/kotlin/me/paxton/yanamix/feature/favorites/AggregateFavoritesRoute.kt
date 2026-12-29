package me.paxton.yanamix.feature.favorites

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.aggregation.AggregateContentUseCase
import me.paxton.yanamix.data.aggregation.ServerResourceUpdate
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.aggregation.replacePartition
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.component.LibraryMediaPosterCard
import me.paxton.yanamix.ui.foundation.component.RailImagePreloadLayers
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.YanamixMediaRail
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshButton
import me.paxton.yanamix.ui.foundation.component.ContinueWatchingCard
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshablePage
import me.paxton.yanamix.ui.foundation.component.rememberRailImageLoadState
import me.paxton.yanamix.ui.foundation.media.toWatchHistoryCardDisplay
import me.paxton.yanamix.ui.foundation.media.watchHistoryImageUrl
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.retry.retryContentLoad
import me.paxton.yanamix.ui.foundation.retry.hasRetryableContentFailure
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

/**
 * 聚合收藏页 Route（ADR-0042 §5）：聚合模式开启时替代单服务器 [FavoritesRoute]。
 *
 * 版式为「类型标签在外、服务器分区在内」：复用单服务器收藏页的 5 个类型标签（电影 / 剧集 / 演员 / 集 / 季，
 * ADR-0037），每个标签内把该类型收藏向各「参与聚合」服务器扇出，按服务器分区横向轨呈现，**不去重、不判同**。
 *
 * 与单服务器收藏页的差异（记入 docs/stage-follow-ups.md）：聚合收藏当前**不提供**筛选 / 展示样式切换
 * （筛选是单服务器已加载结果的本地聚合概念，展示样式是单服务器版式偏好）；ADR-0042 §5 只要求按服务器分区
 * 呈现收藏，筛选 / 样式是否下沉聚合链路留待后续阶段评估，本阶段不擅自扩展。
 */
@Composable
fun AggregateFavoritesRoute(
    holder: AggregateFavoritesStateHolder,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onEpisodeClick: (seriesRef: MediaRef, episodeRef: MediaRef) -> Unit,
) {
    val state by holder.state.collectAsState()
    AggregateFavoritesScreen(
        state = state,
        onTabSelected = holder::selectTab,
        onRetry = holder::retry,
        onPartitionRetry = holder::retryPartition,
        onRefresh = holder::forceRefresh,
        onMediaClick = onMediaClick,
        onPersonClick = onPersonClick,
        onEpisodeClick = onEpisodeClick,
    )
}

/**
 * 聚合收藏页状态持有者（ADR-0042 §5）。
 *
 * - 5 个类型标签（复用 [FavoritesTab]）各自独立查询、独立缓存于本次访问内。
 * - 每个标签经 [AggregateContentUseCase.favorites] 向各参与聚合服务器扇出，按服务器分区返回。
 * - 分区数即参与聚合服务器数：0 → 空态提示去「聚合服务器管理」标记服务器；1 → 单服务器回退提示
 *   （[UiState.Content.singleServerFallback]，显式暴露、非静默降级，ADR-0042 §3）；≥2 → 正常聚合。
 * - 订阅 [DataChangeBus]：收藏 / 已看 / 媒体库分类偏好变更会影响集合成员、已看角标或可见性，
 *   命中即标记所有已加载标签为脏，
 *   当前可见标签在 [onVisible] 时重读，其余标签在下次 [selectTab] 切换时重读（对齐单服务器收藏页 ADR-0041）。
 *   播放进度变更不影响继续观看以外的内容，不标脏。
 * - 媒体收藏自 ADR-0054 起是「缓存 + 永远重新校验」端点、演员页签自 ADR-0059 起同样如此，
 *   故本页首屏即可由本地快照画出。**当前标签下每台服务器各自持有一条长期数据库订阅**
 *   （ADR-0066 §2 / P2d）：后台刷新落库后由该服务器的订阅直接发出新值，不再需要一条粗粒度
 *   缓存事件把整页叫醒、再回头点查。媒体与演员是两个不同的缓存身份（不同键、不同表），
 *   订阅本身就按当前标签的查询建立，因此不再需要在 feature 层比对事件 kind。
 */
class AggregateFavoritesStateHolder(
    private val aggregateContentUseCase: AggregateContentUseCase,
    private val scope: CoroutineScope,
    private val dataChangeBus: DataChangeBus,
) {
    private val _state = MutableStateFlow(AggregateFavoritesUiState())
    val state: StateFlow<AggregateFavoritesUiState> = _state.asStateFlow()

    // 本次访问内被数据变更标记为「需重读」的标签集合（ADR-0041）。
    // 事件仅携带 ref 不含媒体类型，无法判定归属哪个标签，因此命中即标记所有已加载标签。
    private val dirtyTabs = mutableSetOf<FavoritesTab>()
    private var loadJob: Job? = null
    private var loadGeneration = 0L
    private val partitionRetryJobs = mutableMapOf<PartitionRetryKey, Job>()
    private var partitionRetrySequence = 0L
    private val partitionRetryTokens = mutableMapOf<PartitionRetryKey, Long>()

    // 页级手动刷新 isRefreshing 的归属（ADR-0043）：它表示「用户那次刷新还没拿到答复」，与数据层
    // Resource.isRevalidating 是两个轴，不得合并（ADR-0066 §2）。
    //
    // 按服务器记账而非「首次发射即清」的理由与聚合历史页一致：响应式路径的第一条发射来自本地缓存、
    // 几乎与订阅同时到达，沿用旧写法会让刷新指示器一闪而过。清除完全由各分区自己的终态驱动，
    // 不是超时也不是次数限制。
    private val revalidatingServers = mutableSetOf<String>()
    private var userRefreshActive = false

    init {
        startLoad(_state.value.selectedTab)
        observeDataChanges()
    }

    fun selectTab(tab: FavoritesTab) {
        if (tab == _state.value.selectedTab) return
        invalidateActiveRequests()
        _state.value = _state.value.copy(selectedTab = tab, isRefreshing = false)
        // 目标标签被标脏则重读；否则本次访问内已加载过就复用缓存，不重复请求。
        if (tab in dirtyTabs) {
            dirtyTabs.remove(tab)
            // 脏位的前提是「已知别处改过收藏 / 已看」，要的是服务器真值；拿缓存就清脏会破坏
            // 「只有成功取得真值才清脏」这条契约（ADR-0054）。
            startLoad(tab, cachePolicy = CachePolicy.ForceRefresh)
        } else if (_state.value.tabStates[tab] == null) {
            startLoad(tab)
        }
    }

    /**
     * 可见性边界回调（ADR-0041）：从其它页面返回时由 Route 层调用。
     * 当前可见标签若被标脏则重读；未标脏则不产生任何请求。走 `ForceRefresh`，理由同 [selectTab]。
     */
    fun onVisible() {
        val tab = _state.value.selectedTab
        if (tab !in dirtyTabs) return
        dirtyTabs.remove(tab)
        startLoad(tab, cachePolicy = CachePolicy.ForceRefresh)
    }

    fun retry() {
        startLoad(_state.value.selectedTab)
    }

    /**
     * ADR-0041 §5 / ADR-0043：手动刷新（触控下拉 / 桌面 F5 / TV 菜单键）。无条件重扇出当前标签，
     * 绕过本次访问内缓存与脏标记。当前标签已在 Content 态时保留旧分区、只置页级 `isRefreshing` 叠加态
     * （不闪整页 Loading）；重读失败保留旧数据（不以 Error 覆盖）、仅清 `isRefreshing`。
     * 语义独立于 [retry]（错误态整页重载）与 [onVisible]（脏标记重读）。
     *
     * **必须走 `ForceRefresh`**（ADR-0054）：媒体收藏已是缓存端点，`Default` 会立刻回填同一份本地快照
     * ⇒ 用户点了刷新却看不出任何变化，等于拿缓存冒充一次刷新成功。
     */
    fun forceRefresh() {
        if (_state.value.isRefreshing) return
        val tab = _state.value.selectedTab
        val current = _state.value.currentTabState
        if (current !is AggregateFavoritesTabState.Content) {
            startLoad(tab, cachePolicy = CachePolicy.ForceRefresh)
            return
        }
        _state.value = _state.value.copy(isRefreshing = true)
        startLoad(tab, cachePolicy = CachePolicy.ForceRefresh, preserveContent = current)
    }

    /** 单分区刷新 / 重试：与页级手动刷新同理走 `ForceRefresh`，否则这个按钮什么都刷不到（ADR-0054）。 */
    fun retryPartition(server: ServerProfile) {
        val tab = _state.value.selectedTab
        val current = _state.value.currentTabState as? AggregateFavoritesTabState.Content ?: return
        val generation = loadGeneration
        val key = PartitionRetryKey(tab, server.id.value)
        val retryToken = beginPartitionRetry(key)
        replacePartitionIfCurrent(
            generation = generation,
            tab = tab,
            partition = current.partitions.firstOrNull { it.server.id == server.id }
                ?.copy(status = PartitionStatus.Loading)
                ?: return,
        )
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = retryContentLoad(
                initialFailureCount = 0,
                isRetryableFailure = { it.hasRetryableContentFailure() },
            ) {
                aggregateContentUseCase.favoritesPartition(
                    server,
                    tab.mediaTypes,
                    tab.favoritePeople,
                    CachePolicy.ForceRefresh,
                )
            }
            if (isCurrentPartitionRetry(key, retryToken)) {
                replacePartitionIfCurrent(generation, tab, result)
            }
            finishPartitionRetry(key, retryToken)
        }
        partitionRetryJobs[key] = job
        job.start()
    }

    private fun observeDataChanges() {
        scope.launch {
            dataChangeBus.events.collect { event ->
                val relevant = when (event) {
                    is DataChangeEvent.FavoriteChanged,
                    is DataChangeEvent.WatchedChanged,
                    is DataChangeEvent.LibraryCategoryPreferenceChanged,
                    -> true
                    // 播放进度变更不改变收藏集合成员，也不改变已看布尔，聚合收藏无需重读。
                    is DataChangeEvent.PlaybackProgressChanged -> false
                }
                if (relevant) {
                    dirtyTabs += _state.value.tabStates.keys
                }
            }
        }
    }

    private fun startLoad(
        tab: FavoritesTab,
        cachePolicy: CachePolicy = CachePolicy.Default,
        preserveContent: AggregateFavoritesTabState.Content? = null,
    ) {
        val generation = invalidateActiveRequests()
        userRefreshActive = preserveContent != null
        if (preserveContent == null) {
            _state.value = _state.value.withTabState(tab, AggregateFavoritesTabState.Loading)
        }
        loadJob = scope.launch {
            aggregateContentUseCase.observeFavorites(
                mediaTypes = tab.mediaTypes,
                favoritePeople = tab.favoritePeople,
                cachePolicy = cachePolicy,
            ).collect { result ->
                if (!isCurrentRequest(generation, tab)) return@collect
                when (result) {
                    is DomainResult.Failure -> {
                        userRefreshActive = false
                        _state.value = if (preserveContent == null) {
                            _state.value.withTabState(tab, AggregateFavoritesTabState.Error(result.error.message))
                        } else {
                            _state.value.withTabState(tab, preserveContent).copy(isRefreshing = false)
                        }
                    }
                    is DomainResult.Success -> when (val update = result.value) {
                        is ServerResourceUpdate.Initialized -> {
                            // 骨架先按「本地还没读到」建立；手动刷新时沿用旧内容，
                            // 避免刷新过程中已在屏幕上的内容消失。
                            revalidatingServers += update.servers.map { it.id.value }
                            val skeleton = ServerPartitioned(
                                update.servers.map { server ->
                                    ServerPartition(
                                        server = server,
                                        items = emptyList<SearchResult>(),
                                        status = PartitionStatus.Loading,
                                    )
                                },
                            )
                            val snapshot = if (preserveContent == null) {
                                skeleton
                            } else {
                                skeleton.preserveItemsFrom(preserveContent.partitions)
                            }
                            _state.value = _state.value
                                .withTabState(tab, snapshot.toTabState())
                                .copy(isRefreshing = isUserRefreshStillPending())
                        }
                        is ServerResourceUpdate.Updated -> handlePartitionUpdate(
                            generation = generation,
                            tab = tab,
                            cachePolicy = cachePolicy,
                            server = update.server,
                            resource = update.resource,
                        )
                    }
                }
            }
        }
    }

    private fun handlePartitionUpdate(
        generation: Long,
        tab: FavoritesTab,
        cachePolicy: CachePolicy,
        server: ServerProfile,
        resource: Resource<List<SearchResult>>,
    ) {
        if (!resource.isRevalidating) revalidatingServers -= server.id.value
        val partition = resource.toPartition(server)
        if (shouldAutoRetry(partition, resource, cachePolicy, tab, server)) {
            replacePartitionIfCurrent(generation, tab, partition.copy(status = PartitionStatus.Loading))
            launchAutomaticPartitionRetry(generation, tab, server)
        } else {
            replacePartitionIfCurrent(generation, tab, partition)
        }
    }

    /**
     * 自动分区重试的触发判据。**它控制发不发网络请求**，因此这里刻意写全，不让它随
     * `Resource` 的字段语义漂移（ADR-0066 §2 保留 [PartitionStatus] 的直接原因）。
     *
     * [hasRetryableContentFailure] 单独用是**不够**的：响应式路径下「本地有陈旧内容 + 后台重新校验
     * 失败」也会带着 `lastFailure` 发出来，而迁移前这种情况根本不重试（陈旧命中返回 `Success`，
     * 后台刷新失败只记日志）。只靠 `Degraded` 判断等于把触发条件放宽。
     *
     * 于是显式收敛为「迁移前那次 suspend 读会返回 Failure」的两种情形，一个不多、一个不少：
     * - [Resource.value] 为 null：本地没有内容，对应旧的未命中回源失败；
     * - `cachePolicy == ForceRefresh`：holder 明确要服务器真值，旧路径直接跳过缓存回源，
     *   失败即 Failure（即便本地有陈旧内容）。
     *
     * 另外要求 `!isRevalidating`：还在重新校验中的失败不是终态答复，等它自己走完。
     * 同一（标签, 服务器）已有重试链在跑时不再另起一条——自然收敛，不是次数上限。
     */
    private fun shouldAutoRetry(
        partition: ServerPartition<SearchResult>,
        resource: Resource<List<SearchResult>>,
        cachePolicy: CachePolicy,
        tab: FavoritesTab,
        server: ServerProfile,
    ): Boolean {
        if (!partition.hasRetryableContentFailure()) return false
        if (resource.isRevalidating) return false
        if (partitionRetryTokens.containsKey(PartitionRetryKey(tab, server.id.value))) return false
        return resource.value == null || cachePolicy == CachePolicy.ForceRefresh
    }

    /**
     * 把一台服务器的 [Resource] 投影成该分区的 [PartitionStatus]（ADR-0066 §1 的四条判据）。
     *
     * - 从未成功加载过且没有失败 ⇒ [PartitionStatus.Loading]：这是「还没读到」，不是「读到空」。
     * - 有失败 ⇒ [PartitionStatus.Degraded]：有内容时 UI 渲染内容 + 轻提示，无内容时只有提示 +
     *   重试（决策 11：绝不清空已有内容）。
     * - 其余 ⇒ [PartitionStatus.Success]：**已加载且为空**落在这里，UI 显示真实空态，
     *   与上面的 Loading 明确区分。
     */
    private fun <T> Resource<List<T>>.toPartition(server: ServerProfile): ServerPartition<T> {
        val failure = lastFailure
        return ServerPartition(
            server = server,
            items = value ?: emptyList(),
            status = when {
                failure != null -> PartitionStatus.Degraded(failure)
                value == null && lastLoadedAt == null -> PartitionStatus.Loading
                else -> PartitionStatus.Success
            },
        )
    }

    /**
     * 页级手动刷新指示器是否仍应亮着：只在用户确实发起过刷新、且本代号下还有服务器在重新校验时。
     * 一旦全部分区到达终态就清——由数据自己驱动，不设时限。
     */
    private fun isUserRefreshStillPending(): Boolean {
        if (!userRefreshActive) return false
        if (revalidatingServers.isNotEmpty()) return true
        userRefreshActive = false
        return false
    }

    private fun launchAutomaticPartitionRetry(
        generation: Long,
        tab: FavoritesTab,
        server: ServerProfile,
    ) {
        val key = PartitionRetryKey(tab, server.id.value)
        val retryToken = beginPartitionRetry(key)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = retryContentLoad(
                initialFailureCount = 1,
                isRetryableFailure = { it.hasRetryableContentFailure() },
            ) {
                // 自动重试同样走 ForceRefresh：本分区刚失败过，要的是服务器真值而不是本地快照（ADR-0054）。
                aggregateContentUseCase.favoritesPartition(
                    server,
                    tab.mediaTypes,
                    tab.favoritePeople,
                    CachePolicy.ForceRefresh,
                )
            }
            if (isCurrentPartitionRetry(key, retryToken)) {
                replacePartitionIfCurrent(generation, tab, result)
            }
            finishPartitionRetry(key, retryToken)
        }
        partitionRetryJobs[key] = job
        job.start()
    }

    private fun replacePartitionIfCurrent(
        generation: Long,
        tab: FavoritesTab,
        partition: ServerPartition<SearchResult>,
    ) {
        if (!isCurrentRequest(generation, tab)) return
        val current = _state.value.tabStates[tab] as? AggregateFavoritesTabState.Content ?: return
        val previous = current.partitions.firstOrNull { it.server.id == partition.server.id }
        val retained = if (previous != null && partition.items.isEmpty() &&
            (partition.status is PartitionStatus.Loading || partition.status is PartitionStatus.Degraded)
        ) {
            partition.copy(items = previous.items)
        } else {
            partition
        }
        val snapshot = ServerPartitioned(current.partitions).replacePartition(retained)
        _state.value = _state.value
            .withTabState(tab, snapshot.toTabState())
            .copy(isRefreshing = isUserRefreshStillPending())
    }

    private fun isCurrentRequest(generation: Long, tab: FavoritesTab): Boolean =
        generation == loadGeneration && _state.value.selectedTab == tab

    private fun invalidateActiveRequests(): Long {
        loadGeneration++
        loadJob?.cancel()
        loadJob = null
        partitionRetryJobs.values.forEach(Job::cancel)
        partitionRetryJobs.clear()
        partitionRetryTokens.clear()
        // 新意图会重建全部订阅，旧代号的重新校验记账一并作废，否则上一次的残留会让刷新指示器不落。
        revalidatingServers.clear()
        userRefreshActive = false
        return loadGeneration
    }

    private fun beginPartitionRetry(key: PartitionRetryKey): Long {
        partitionRetryJobs.remove(key)?.cancel()
        val token = ++partitionRetrySequence
        partitionRetryTokens[key] = token
        return token
    }

    private fun isCurrentPartitionRetry(key: PartitionRetryKey, token: Long): Boolean =
        partitionRetryTokens[key] == token

    private fun finishPartitionRetry(key: PartitionRetryKey, token: Long) {
        if (partitionRetryTokens[key] != token) return
        partitionRetryTokens.remove(key)
        partitionRetryJobs.remove(key)
    }

    private fun ServerPartitioned<SearchResult>.toTabState(): AggregateFavoritesTabState =
        if (partitions.isEmpty()) {
            AggregateFavoritesTabState.Empty
        } else {
            AggregateFavoritesTabState.Content(
                partitions = partitions,
                // 参与聚合服务器 < 2 时显式提示「聚合回退单服务器」，不静默假装聚合（ADR-0042 §3）。
                singleServerFallback = partitions.size < 2,
            )
        }
}

private data class PartitionRetryKey(
    val tab: FavoritesTab,
    val serverId: String,
)

private fun <T> ServerPartitioned<T>.preserveItemsFrom(
    previous: List<ServerPartition<T>>,
): ServerPartitioned<T> = copy(
    partitions = partitions.map { partition ->
        val old = previous.firstOrNull { it.server.id == partition.server.id }
        if (old == null) partition else partition.copy(items = old.items)
    },
)

data class AggregateFavoritesUiState(
    val selectedTab: FavoritesTab = FavoritesTab.Movies,
    val tabStates: Map<FavoritesTab, AggregateFavoritesTabState> = emptyMap(),
    val isRefreshing: Boolean = false,
) {
    val currentTabState: AggregateFavoritesTabState
        get() = tabStates[selectedTab] ?: AggregateFavoritesTabState.Loading

    fun withTabState(tab: FavoritesTab, tabState: AggregateFavoritesTabState): AggregateFavoritesUiState =
        copy(tabStates = tabStates + (tab to tabState))
}

sealed interface AggregateFavoritesTabState {
    data object Loading : AggregateFavoritesTabState

    /** 无任何服务器参与聚合：空态提示去「聚合服务器管理」标记服务器。 */
    data object Empty : AggregateFavoritesTabState

    data class Content(
        val partitions: List<ServerPartition<SearchResult>>,
        val singleServerFallback: Boolean,
    ) : AggregateFavoritesTabState

    data class Error(val message: String) : AggregateFavoritesTabState
}

@Composable
internal fun AggregateFavoritesScreen(
    state: AggregateFavoritesUiState,
    onTabSelected: (FavoritesTab) -> Unit,
    onRetry: () -> Unit,
    onPartitionRetry: (ServerProfile) -> Unit,
    onRefresh: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
) {
    val favoritesStrings = favoritesStrings()
    val strings = aggregateFavoritesStrings()
    Column(modifier = Modifier.fillMaxSize()) {
        // 复用单服务器收藏页的类型标签头（标题 + 刷新按钮 + 5 个类型标签）。
        FavoritesHeader(
            selectedTab = state.selectedTab,
            strings = favoritesStrings,
            isRefreshing = state.isRefreshing,
            onRefresh = onRefresh,
            onTabSelected = onTabSelected,
        )
        when (val tabState = state.currentTabState) {
            AggregateFavoritesTabState.Loading -> LoadingState(
                message = favoritesStrings.loading,
                visibilityDelay = PageEntryLoadingIndicatorDelay,
            )
            is AggregateFavoritesTabState.Error -> ErrorState(message = tabState.message, onRetry = onRetry)
            AggregateFavoritesTabState.Empty -> CenteredNotice(message = strings.noParticipatingServers)
            is AggregateFavoritesTabState.Content -> YanamixRefreshablePage(
                isRefreshing = state.isRefreshing,
                onRefresh = onRefresh,
                // 刷新按钮改由 FavoritesHeader 标题行内嵌（ADR-0043 v1.1），抑制默认右上角浮层。
                showOverlayButton = false,
            ) {
                AggregateFavoritesContent(
                    tab = state.selectedTab,
                    content = tabState,
                    favoritesStrings = favoritesStrings,
                    strings = strings,
                    onPartitionRetry = onPartitionRetry,
                    onMediaClick = onMediaClick,
                    onPersonClick = onPersonClick,
                    onEpisodeClick = onEpisodeClick,
                )
            }
        }
    }
}

@Composable
private fun CenteredNotice(message: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = spacingL),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun AggregateFavoritesContent(
    tab: FavoritesTab,
    content: AggregateFavoritesTabState.Content,
    favoritesStrings: FavoritesStrings,
    strings: AggregateFavoritesStrings,
    onPartitionRetry: (ServerProfile) -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = spacingL),
        verticalArrangement = Arrangement.spacedBy(spacingM),
    ) {
        if (content.singleServerFallback) {
            item(key = "single-server-notice") {
                FallbackNotice(message = strings.singleServerFallback)
            }
        }
        content.partitions.forEach { partition ->
            item(key = "partition-${partition.server.id.value}") {
                ServerPartitionSection(
                    tab = tab,
                    partition = partition,
                    favoritesStrings = favoritesStrings,
                    strings = strings,
                    onRetry = { onPartitionRetry(partition.server) },
                    onMediaClick = onMediaClick,
                    onPersonClick = onPersonClick,
                    onEpisodeClick = onEpisodeClick,
                )
            }
        }
    }
}

@Composable
private fun FallbackNotice(message: String) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacingL, vertical = spacingXS),
    )
}

@Composable
private fun ServerPartitionSection(
    tab: FavoritesTab,
    partition: ServerPartition<SearchResult>,
    favoritesStrings: FavoritesStrings,
    strings: AggregateFavoritesStrings,
    onRetry: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
) {
    val isEpisodeTab = tab == FavoritesTab.Episodes
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacingL),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Start,
        ) {
            YanamixRefreshButton(
                isRefreshing = partition.status == PartitionStatus.Loading,
                onRefresh = onRetry,
                contentDescription = strings.retry,
            )
            Text(
                text = partition.server.name.ifBlank { partition.server.baseUrl },
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        when (val status = partition.status) {
            is PartitionStatus.Degraded -> {
                if (partition.items.isNotEmpty()) {
                    if (isEpisodeTab) {
                        EpisodeRail(partition.items, onEpisodeClick, onMediaClick)
                    } else {
                        PosterRail(partition.items, onMediaClick, onPersonClick)
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = spacingL),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = strings.partitionDegraded(status.error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            PartitionStatus.Loading -> if (partition.items.isNotEmpty()) {
                if (isEpisodeTab) {
                    EpisodeRail(partition.items, onEpisodeClick, onMediaClick)
                } else {
                    PosterRail(partition.items, onMediaClick, onPersonClick)
                }
            }
            PartitionStatus.Success -> if (partition.items.isEmpty()) {
                Text(
                    text = strings.partitionEmpty,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = spacingL),
                )
            } else if (isEpisodeTab) {
                EpisodeRail(
                    items = partition.items,
                    onEpisodeClick = onEpisodeClick,
                    onMediaClick = onMediaClick,
                )
            } else {
                PosterRail(
                    items = partition.items,
                    onMediaClick = onMediaClick,
                    onPersonClick = onPersonClick,
                )
            }
        }
    }
}

/**
 * 收藏海报横向 rail：直接复用媒体库 [LibraryMediaPosterCard] + 视口内优先预加载
 * （ADR-0030 / ADR-0042）。媒体项走库页副标题/角标；演员同组件、无副标题。
 */
@Composable
private fun PosterRail(
    items: List<SearchResult>,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    val railState = rememberLazyListState()
    val loadState = rememberRailImageLoadState(
        items = items,
        state = railState,
        keyOf = { it.stableKey() },
    )

    Box(modifier = Modifier.fillMaxWidth()) {
        YanamixMediaRail(
            state = railState,
            contentPadding = PaddingValues(horizontal = spacingL),
            horizontalArrangement = Arrangement.spacedBy(spacingM),
        ) {
            items(items.size, key = { items[it].stableKey() }) { index ->
                val result = items[index]
                val imageLoadKey = result.stableKey()
                when (result) {
                    is SearchResult.Media -> LibraryMediaPosterCard(
                        media = result.item,
                        onClick = { result.open(onMediaClick, onPersonClick) },
                        loadImage = imageLoadKey in loadState.imageLoadKeys,
                        onImageSuccess = { loadState.markAttempted(index) },
                        onImageError = { loadState.markAttempted(index) },
                    )
                    is SearchResult.Person -> LibraryMediaPosterCard(
                        title = result.person.name,
                        images = result.person.images,
                        onClick = { result.open(onMediaClick, onPersonClick) },
                        loadImage = imageLoadKey in loadState.imageLoadKeys,
                        onImageSuccess = { loadState.markAttempted(index) },
                        onImageError = { loadState.markAttempted(index) },
                    )
                }
            }
        }
        RailImagePreloadLayers(
            itemCount = items.size,
            visibleIndexes = loadState.visibleIndexes,
            attemptedIndexes = loadState.attemptedIndexes,
            preloadImageUrl = { idx -> items[idx].imageUrl(MediaImageKind.Primary) },
            onPreloadAttempted = loadState.markAttempted,
        )
    }
}

/**
 * 收藏「集」横向 rail：集卡改用媒体库继续观看卡样式（16:9 图 + 悬浮进度条 + 两处时长文本 + 高亮缩放，
 * 复用 [ContinueWatchingCard]），但**主副标题内容不变**——仍取集卡自身的
 * [MediaItem.episodeMainTitle]（剧名回退集名）/ [MediaItem.episodeSubtitle]（SxEx · 集标题），
 * 通过对继续观看展示模型 `copy` 覆写 title/subtitle 实现（ADR-0030 / ADR-0042；见 stage-8 v1.139，
 * 取代 v1.138「集卡本体不变」的旧决策）。
 */
@Composable
private fun EpisodeRail(
    items: List<SearchResult>,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
    onMediaClick: (MediaRef) -> Unit,
) {
    val railState = rememberLazyListState()
    val loadState = rememberRailImageLoadState(
        items = items,
        state = railState,
        keyOf = { it.stableKey() },
    )

    Box(modifier = Modifier.fillMaxWidth()) {
        YanamixMediaRail(
            state = railState,
            contentPadding = PaddingValues(horizontal = spacingL),
            horizontalArrangement = Arrangement.spacedBy(spacingM),
        ) {
            items(items.size, key = { items[it].stableKey() }) { index ->
                val result = items[index]
                val imageLoadKey = result.stableKey()
                val item = (result as? SearchResult.Media)?.item
                val episodeRef = item?.ref
                val seriesRef = item?.seriesRef
                // 复用继续观看展示模型的进度 / 图片 / 时长文本逻辑，但覆写标题保持收藏「集」原文案。
                val display = item?.toWatchHistoryCardDisplay()?.copy(
                    title = item.episodeMainTitle(),
                    subtitle = item.episodeSubtitle(),
                )
                YanamixHighlightableCard(
                    onClick = {
                        when {
                            episodeRef != null && seriesRef != null -> onEpisodeClick(seriesRef, episodeRef)
                            episodeRef != null -> onMediaClick(episodeRef)
                        }
                    },
                    enabled = episodeRef != null,
                    contentDescription = result.title(),
                    // 常态透明底板，仅悬停/焦点高亮：与媒体库继续观看卡一致（避免毛玻璃页上常亮选中态）。
                    color = Color.Transparent,
                    contentPadding = PaddingValues(cardHighlightPadding),
                ) {
                    if (item != null && display != null) {
                        ContinueWatchingCard(
                            media = item,
                            display = display,
                            loadImage = imageLoadKey in loadState.imageLoadKeys,
                            onImageSuccess = { loadState.markAttempted(index) },
                            onImageError = { loadState.markAttempted(index) },
                        )
                    }
                }
            }
        }
        RailImagePreloadLayers(
            itemCount = items.size,
            visibleIndexes = loadState.visibleIndexes,
            attemptedIndexes = loadState.attemptedIndexes,
            preloadImageUrl = { idx ->
                (items[idx] as? SearchResult.Media)?.item?.watchHistoryImageUrl()
            },
            onPreloadAttempted = loadState.markAttempted,
        )
    }
}

// region 展示辅助

private fun SearchResult.stableKey(): String = when (this) {
    is SearchResult.Media -> "media:${item.ref.serverId.value}:${item.ref.mediaId.value}"
    is SearchResult.Person -> "person:${person.ref.serverId.value}:${person.ref.personId.value}:${person.name}"
}

private fun SearchResult.title(): String = when (this) {
    is SearchResult.Media -> item.title
    is SearchResult.Person -> person.name
}

private fun SearchResult.imageUrl(kind: MediaImageKind): String? {
    val images = when (this) {
        is SearchResult.Media -> item.images
        is SearchResult.Person -> person.images
    }
    return images.firstOrNull { it.kind == kind }?.url
}

private fun SearchResult.images(): List<MediaImage> = when (this) {
    is SearchResult.Media -> item.images
    is SearchResult.Person -> person.images
}

// 集数角标仅剧集 / 季（电影不需要集数），与单服务器收藏 / 搜索一致。
private fun MediaItem.episodeCountIfSeriesOrSeason(): Int? =
    if (type == MediaType.Series || type == MediaType.Season) episodeCount else null

private fun SearchResult.subtitle(strings: FavoritesStrings): String? = when (this) {
    is SearchResult.Media -> item.yearRangeLabel(strings.language)
    is SearchResult.Person -> null
}

private fun SearchResult.open(
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    when (this) {
        is SearchResult.Media -> onMediaClick(item.ref)
        is SearchResult.Person -> onPersonClick(person.ref)
    }
}

// 与单服务器收藏页的展示辅助保持一致的本地副本（FavoritesRoute.kt 中同名 private 函数），
// 避免为跨文件复用而扩大私有 API 面。

private fun MediaItem.yearRangeLabel(language: AppDisplayLanguage): String? {
    val startYear = productionYear
    val endYear = productionEndYear
    return when {
        startYear != null && endYear != null && endYear != startYear -> "$startYear-$endYear"
        startYear != null && type == MediaType.Series && endYear == null -> "$startYear-${language.ongoingYearLabel()}"
        startYear != null -> startYear.toString()
        endYear != null -> endYear.toString()
        else -> null
    }
}

private fun AppDisplayLanguage.ongoingYearLabel(): String =
    if (this == AppDisplayLanguage.SimplifiedChinese) "至今" else "Present"

// 「集」主标题=剧名（无剧名时回退到集自身标题，避免空标题）。
private fun MediaItem.episodeMainTitle(): String = seriesTitle ?: title

// 「集」副标题=SxEx + 集标题；缺季/集编号时仅显示已有部分，缺则回退到集标题。
private fun MediaItem.episodeSubtitle(): String? {
    val marker = seasonEpisodeMarker()
    return when {
        marker != null -> "$marker · $title"
        else -> title
    }
}

private fun MediaItem.seasonEpisodeMarker(): String? {
    val season = seasonNumber
    val episode = episodeNumber
    if (season == null && episode == null) return null
    val seasonPart = season?.let { "S" + it.toString().padStart(2, '0') } ?: ""
    val episodePart = episode?.let { "E" + it.toString().padStart(2, '0') } ?: ""
    return (seasonPart + episodePart).ifEmpty { null }
}

// endregion

// region 文案（i18n：遵循 AppLanguageSettings.lockedDisplayLanguage，ADR-0042 / AGENTS.md）

private fun aggregateFavoritesStrings(): AggregateFavoritesStrings =
    when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> AggregateFavoritesStrings(
            language = AppDisplayLanguage.SimplifiedChinese,
            noParticipatingServers = "尚无服务器参与聚合。请在服务器管理页的「聚合服务器管理」中标记要参与聚合的服务器。",
            singleServerFallback = "当前仅一台服务器参与聚合，暂以单服务器展示。标记至少两台服务器后即可跨服务器聚合。",
            partitionEmpty = "该服务器无此类收藏",
            retry = "重试",
        )
        else -> AggregateFavoritesStrings(
            language = AppLanguageSettings.lockedDisplayLanguage,
            noParticipatingServers = "No servers participate in aggregation yet. Mark servers in \"Aggregation servers\" on the server management page.",
            singleServerFallback = "Only one server participates in aggregation, showing a single server for now. Mark at least two servers to aggregate across servers.",
            partitionEmpty = "No favorites of this type on this server",
            retry = "Retry",
        )
    }

private data class AggregateFavoritesStrings(
    val language: AppDisplayLanguage,
    val noParticipatingServers: String,
    val singleServerFallback: String,
    val partitionEmpty: String,
    val retry: String,
) {
    private val isChinese: Boolean get() = language == AppDisplayLanguage.SimplifiedChinese

    fun partitionDegraded(error: DomainError): String {
        val reason = when (error) {
            is DomainError.NotFound -> if (isChinese) "未找到内容" else "Not found"
            is DomainError.Unauthorized -> if (isChinese) "未授权，请重新登录" else "Unauthorized"
            is DomainError.PermissionDenied -> if (isChinese) "没有访问权限" else "Permission denied"
            is DomainError.Unsupported -> if (isChinese) "该服务器不支持此操作" else "Unsupported"
            is DomainError.Validation -> if (isChinese) "请求参数有误" else "Invalid request"
            is DomainError.ExternalFailure -> if (isChinese) "网络或服务端异常" else "Network or server error"
            // DomainError 是开放 sealed 层级；其余类型直接暴露领域层 message，不伪造、不吞没（AGENTS.md 错误处理原则）。
            else -> error.message
        }
        return if (isChinese) "此服务器加载失败：$reason" else "Failed to load this server: $reason"
    }
}

// endregion
