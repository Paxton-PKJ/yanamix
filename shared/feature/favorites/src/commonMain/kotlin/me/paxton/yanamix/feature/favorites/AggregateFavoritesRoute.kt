package me.paxton.yanamix.feature.favorites

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.aggregation.AggregateContentUseCase
import me.paxton.yanamix.data.retry.AggregatePartitionCoordinator
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.aggregate_error_external_failure
import me.paxton.yanamix.ui.strings.aggregate_error_not_found
import me.paxton.yanamix.ui.strings.aggregate_error_permission_denied
import me.paxton.yanamix.ui.strings.aggregate_error_unauthorized
import me.paxton.yanamix.ui.strings.aggregate_error_unsupported
import me.paxton.yanamix.ui.strings.aggregate_error_validation
import me.paxton.yanamix.ui.strings.aggregate_favorites_partition_empty
import me.paxton.yanamix.ui.strings.aggregate_history_no_participating_servers
import me.paxton.yanamix.ui.strings.aggregate_history_single_server_fallback
import me.paxton.yanamix.ui.strings.aggregate_partition_degraded
import me.paxton.yanamix.ui.strings.common_retry
import org.jetbrains.compose.resources.stringResource
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.component.ContinueWatchingCard
import me.paxton.yanamix.ui.foundation.component.FallbackNotice
import me.paxton.yanamix.ui.foundation.component.LibraryMediaPosterCard
import me.paxton.yanamix.ui.foundation.component.RailImagePreloadLayers
import me.paxton.yanamix.ui.foundation.component.ServerPartitionSection
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.YanamixMediaRail
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshablePage
import me.paxton.yanamix.ui.foundation.component.rememberRailImageLoadState
import me.paxton.yanamix.ui.foundation.media.episodeMainTitle
import me.paxton.yanamix.ui.foundation.media.episodeSubtitle
import me.paxton.yanamix.ui.foundation.media.imageUrl
import me.paxton.yanamix.ui.foundation.media.open
import me.paxton.yanamix.ui.foundation.media.stableKey
import me.paxton.yanamix.ui.foundation.media.title
import me.paxton.yanamix.ui.foundation.media.toWatchHistoryCardDisplay
import me.paxton.yanamix.ui.foundation.media.watchHistoryImageUrl
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM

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
    private val coordinator = AggregatePartitionCoordinator<SearchResult, PartitionRetryKey>(scope)

    init {
        startLoad(_state.value.selectedTab)
        observeDataChanges()
    }

    fun selectTab(tab: FavoritesTab) {
        if (tab == _state.value.selectedTab) return
        coordinator.invalidateActiveRequests()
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
        coordinator.retryPartition(
            server = server,
            key = PartitionRetryKey(tab, server.id.value),
            isCurrent = { _state.value.selectedTab == tab },
            currentPartitions = { (_state.value.tabStates[tab] as? AggregateFavoritesTabState.Content)?.partitions },
            onSnapshot = { snapshot, isRefreshing ->
                _state.value = _state.value
                    .withTabState(tab, snapshot.toTabState())
                    .copy(isRefreshing = isRefreshing)
            },
            fetchPartition = {
                aggregateContentUseCase.favoritesPartition(
                    server,
                    tab.mediaTypes,
                    tab.favoritePeople,
                    CachePolicy.ForceRefresh,
                )
            },
        )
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
        if (preserveContent == null) {
            _state.value = _state.value.withTabState(tab, AggregateFavoritesTabState.Loading)
        }
        coordinator.observeResourceStream(
            cachePolicy = cachePolicy,
            preservePartitions = preserveContent?.partitions,
            isCurrent = { _state.value.selectedTab == tab },
            retryKey = { PartitionRetryKey(tab, it.id.value) },
            currentPartitions = { (_state.value.tabStates[tab] as? AggregateFavoritesTabState.Content)?.partitions },
            onSnapshot = { snapshot, isRefreshing ->
                _state.value = _state.value
                    .withTabState(tab, snapshot.toTabState())
                    .copy(isRefreshing = isRefreshing)
            },
            onFailure = { error ->
                _state.value = if (preserveContent == null) {
                    _state.value.withTabState(tab, AggregateFavoritesTabState.Error(error.message))
                } else {
                    _state.value.withTabState(tab, preserveContent).copy(isRefreshing = false)
                }
            },
            fetchPartition = { server ->
                aggregateContentUseCase.favoritesPartition(
                    server,
                    tab.mediaTypes,
                    tab.favoritePeople,
                    CachePolicy.ForceRefresh,
                )
            },
            stream = {
                aggregateContentUseCase.observeFavorites(
                    mediaTypes = tab.mediaTypes,
                    favoritePeople = tab.favoritePeople,
                    cachePolicy = cachePolicy,
                )
            },
        )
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
                    partition = partition,
                    retryContentDescription = strings.retry,
                    emptyMessage = strings.partitionEmpty,
                    degradedMessage = strings::partitionDegraded,
                    onRetry = { onPartitionRetry(partition.server) },
                ) { items ->
                    if (tab == FavoritesTab.Episodes) {
                        EpisodeRail(items, onEpisodeClick, onMediaClick)
                    } else {
                        PosterRail(items, onMediaClick, onPersonClick)
                    }
                }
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

// region 文案（Compose Multiplatform string resources）

@Composable
private fun aggregateFavoritesStrings(): AggregateFavoritesStrings =
    AggregateFavoritesStrings(
        noParticipatingServers = stringResource(Res.string.aggregate_history_no_participating_servers),
        singleServerFallback = stringResource(Res.string.aggregate_history_single_server_fallback),
        partitionEmpty = stringResource(Res.string.aggregate_favorites_partition_empty),
        retry = stringResource(Res.string.common_retry),
        errorNotFound = stringResource(Res.string.aggregate_error_not_found),
        errorUnauthorized = stringResource(Res.string.aggregate_error_unauthorized),
        errorPermissionDenied = stringResource(Res.string.aggregate_error_permission_denied),
        errorUnsupported = stringResource(Res.string.aggregate_error_unsupported),
        errorValidation = stringResource(Res.string.aggregate_error_validation),
        errorExternalFailure = stringResource(Res.string.aggregate_error_external_failure),
        partitionDegradedTemplate = stringResource(Res.string.aggregate_partition_degraded, "__REASON__"),
    )

private data class AggregateFavoritesStrings(
    val noParticipatingServers: String,
    val singleServerFallback: String,
    val partitionEmpty: String,
    val retry: String,
    val errorNotFound: String,
    val errorUnauthorized: String,
    val errorPermissionDenied: String,
    val errorUnsupported: String,
    val errorValidation: String,
    val errorExternalFailure: String,
    val partitionDegradedTemplate: String,
) {
    fun partitionDegraded(error: DomainError): String {
        val reason = when (error) {
            is DomainError.NotFound -> errorNotFound
            is DomainError.Unauthorized -> errorUnauthorized
            is DomainError.PermissionDenied -> errorPermissionDenied
            is DomainError.Unsupported -> errorUnsupported
            is DomainError.Validation -> errorValidation
            is DomainError.ExternalFailure -> errorExternalFailure
            else -> error.message
        }
        return partitionDegradedTemplate.replace("__REASON__", reason)
    }
}

// endregion
