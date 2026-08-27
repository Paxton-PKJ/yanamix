package me.paxton.yanamix.feature.aggregatehistory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.aggregation.AggregateContentUseCase
import me.paxton.yanamix.data.aggregation.ServerPartitionUpdate
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.aggregation.replacePartition
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.repository.CachedContentKind
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.component.ContinueWatchingCard
import me.paxton.yanamix.ui.foundation.component.RailImagePreloadLayers
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.YanamixMediaRail
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshButton
import me.paxton.yanamix.ui.foundation.component.YanamixRefreshablePage
import me.paxton.yanamix.ui.foundation.component.rememberRailImageLoadState
import me.paxton.yanamix.ui.foundation.media.toWatchHistoryCardDisplay
import me.paxton.yanamix.ui.foundation.media.toWatchHistoryNavigation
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
import kotlin.time.Duration.Companion.milliseconds

// 进页面时缓存命中的加载态抑制（ADR-0054，沿用 LibraryBrowserScreen 的同名常量与同一数值）：
// Holder `_state` 初值是 Loading 且扇出是协程，于是即便所有分区都命中本地缓存（SQLite，零网络），
// 首帧仍会渲染一次转圈。150ms 内完成的加载不该闪指示器。
// **只延迟视觉指示器**：数据加载、错误语义完全不变，慢加载照常显示转圈。
private val PageEntryLoadingIndicatorDelay = 150.milliseconds

/**
 * 聚合历史页 Route（ADR-0042 §6）：第 6 个顶层目的地，仅展示各「参与聚合」服务器的「继续观看」内容，
 * 按服务器分区。跳转由外部提供：episode 进剧集详情并带 playbackTargetRef，movie 直接进详情。
 */
@Composable
fun AggregateHistoryRoute(
    holder: AggregateHistoryStateHolder,
    onMediaClick: (MediaRef) -> Unit,
    onEpisodeClick: (seriesRef: MediaRef, episodeRef: MediaRef) -> Unit,
) {
    val state by holder.state.collectAsState()
    AggregateHistoryScreen(
        state = state,
        onRetry = holder::retry,
        onPartitionRetry = holder::retryPartition,
        onRefresh = holder::forceRefresh,
        onMediaClick = onMediaClick,
        onEpisodeClick = onEpisodeClick,
    )
}

/**
 * 聚合历史页状态持有者（ADR-0042 §6）。
 *
 * - 内容仅「继续观看」，经 [AggregateContentUseCase.continueWatching] 向各参与聚合服务器扇出，按服务器分区。
 * - 分区数即参与聚合服务器数：0 → 空态提示；1 → 单服务器回退提示（[UiState.Content.singleServerFallback]，
 *   显式暴露、非静默降级）；≥2 → 正常聚合。
 * - 订阅 [DataChangeBus]：任一参与服务器的已看 / 播放进度变更都会改变继续观看列表，命中即标脏，
 *   下次可见（[onVisible]）时重读。收藏变更不影响继续观看，不标脏。
 * - 继续观看自 ADR-0052 起是「缓存 + 永远重新校验」端点，故本页首屏即可由本地快照画出；
 *   后台刷新落库后经 `CachedContentRefreshed(serverId, WatchHistory)` 静默重读该服务器分区
 *   （ADR-0054，零网络、不进 Loading）。
 */
class AggregateHistoryStateHolder(
    private val aggregateContentUseCase: AggregateContentUseCase,
    private val scope: CoroutineScope,
    private val dataChangeBus: DataChangeBus,
    private val currentUserIdForServer: (me.paxton.yanamix.domain.id.ServerId) -> me.paxton.yanamix.domain.id.UserId? = { null },
) {
    private val _state = MutableStateFlow<AggregateHistoryUiState>(AggregateHistoryUiState.Loading)
    val state: StateFlow<AggregateHistoryUiState> = _state.asStateFlow()

    private var dirty = false
    private var loadJob: Job? = null
    private var loadGeneration = 0L
    private val partitionRetryJobs = mutableMapOf<String, Job>()
    private var partitionRetrySequence = 0L
    private val partitionRetryTokens = mutableMapOf<String, Long>()

    // 后台缓存刷新落库后的静默重读（ADR-0054）：每台服务器一个在途 job。
    // 「已在重读中就不再启动」是自然收敛，不是节流阈值、也不设次数上限（ADR-0041 Amendment §4）。
    private val cacheReloadJobs = mutableMapOf<String, Job>()

    init {
        startLoad()
        observeDataChanges()
    }

    fun retry() {
        startLoad()
    }

    /**
     * ADR-0041 §5 / ADR-0043：手动刷新（触控下拉 / 桌面 F5 / TV 菜单键）。无条件向各聚合服务器扇出重读继续观看，
     * 绕过脏标记。已在 Content 态时保留旧分区、只置 `isRefreshing` 叠加态（不闪整页 Loading）；重读失败保留旧数据、
     * 仅清 `isRefreshing`（不以 Error 覆盖整页，ADR-0041 §4.5）。语义独立于 [retry] 与 [onVisible]。
     *
     * **必须走 `ForceRefresh`**（ADR-0054）：继续观看自 ADR-0052 起是缓存端点，`Default` 会立刻回填
     * 同一份本地快照 ⇒ 用户点了刷新却看不出任何变化，等于拿缓存冒充一次刷新成功。
     */
    fun forceRefresh() {
        val current = _state.value
        if (current is AggregateHistoryUiState.Content) {
            if (current.isRefreshing) return
            _state.value = current.copy(isRefreshing = true)
            startLoad(cachePolicy = CachePolicy.ForceRefresh, preserveContent = current)
        } else {
            startLoad(cachePolicy = CachePolicy.ForceRefresh)
        }
    }

    /** 单分区刷新 / 重试：与页级手动刷新同理走 `ForceRefresh`，否则这个按钮什么都刷不到（ADR-0054）。 */
    fun retryPartition(server: ServerProfile) {
        val current = _state.value as? AggregateHistoryUiState.Content ?: return
        val generation = loadGeneration
        val key = server.id.value
        val retryToken = beginPartitionRetry(key)
        replacePartitionIfCurrent(
            generation = generation,
            partition = current.partitions.firstOrNull { it.server.id == server.id }
                ?.copy(status = PartitionStatus.Loading)
                ?: return,
        )
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = retryContentLoad(
                initialFailureCount = 0,
                isRetryableFailure = { it.hasRetryableContentFailure() },
            ) {
                aggregateContentUseCase.continueWatchingPartition(server, CachePolicy.ForceRefresh)
            }
            if (isCurrentPartitionRetry(key, retryToken)) {
                replacePartitionIfCurrent(generation, result)
            }
            finishPartitionRetry(key, retryToken)
        }
        partitionRetryJobs[key] = job
        job.start()
    }

    /**
     * 可见性边界回调（ADR-0041）：从其它页面返回时由 Route 层调用，仅在被标脏时重读。
     *
     * **走 `ForceRefresh`**：脏位的前提是「已知别处改过已看 / 进度」，要的就是服务器真值；
     * 若拿缓存就清脏，「只有成功取得真值才清脏」这条契约就破了（与
     * `LibraryStateHolder.reloadWatchHistory` 同一理由，ADR-0054）。
     */
    fun onVisible() {
        if (!dirty) return
        dirty = false
        startLoad(cachePolicy = CachePolicy.ForceRefresh)
    }

    private fun observeDataChanges() {
        scope.launch {
            dataChangeBus.events.collect { event ->
                // 继续观看列表由已看状态与播放进度决定；收藏变更不影响，故不标脏。
                // 事件不携带 serverId 归属信息以外的类型信息，任一相关事件即整体标脏，下次可见重读。
                when (event) {
                    is DataChangeEvent.WatchedChanged,
                    is DataChangeEvent.PlaybackProgressChanged,
                    is DataChangeEvent.LibraryCategoryPreferenceChanged,
                    -> dirty = true
                    is DataChangeEvent.FavoriteChanged -> Unit
                    // 观看历史自 ADR-0052 起是缓存端点（TTL=0，每次读后都会来一次本事件）。
                    // 收到即以 CacheOnly 静默重读该服务器分区，让「刷新完成后更新页面」这后半句
                    // 对本页也成立（ADR-0054；此前这里是 Unit，注释还写着「实时端点」，已过时）。
                    is DataChangeEvent.CachedContentRefreshed ->
                        if (
                            event.kind == CachedContentKind.WatchHistory &&
                                (event.userId == null || event.userId == currentUserIdForServer(event.serverId))
                        ) {
                            reloadPartitionFromCacheSilently(event.serverId)
                        }
                }
            }
        }
    }

    /**
     * 后台 SWR 刷新落库后的静默重读（ADR-0054 / ADR-0041 Amendment）：以 [CachePolicy.CacheOnly]
     * 重读**该服务器那一个分区**（零网络），只换内容。
     *
     * - **不进 Loading、不置 isRefreshing**：这不是用户发起的操作。
     * - 读不到缓存（`CacheOnly` 未命中）或失败 ⇒ 分区带 `Degraded` 回来，此时**不提交**、保留旧内容，
     *   不把一次静默重读的失败暴露成分区错误（沿用 ADR-0041 §4.5）。
     * - 只在 Content 态生效；Loading/Error/Empty 由既有 [startLoad] 负责。
     */
    private fun reloadPartitionFromCacheSilently(serverId: ServerId) {
        if (_state.value !is AggregateHistoryUiState.Content) return
        val key = serverId.value
        if (cacheReloadJobs[key]?.isActive == true) return
        // 本路径不是新意图、不自增代号，只记下启动时的代号：若期间 forceRefresh/retry 接管，
        // 它拿的是网络新值，本次静默重读的结果就是旧的，不得覆盖（request-ownership.md §3）。
        val generation = loadGeneration
        cacheReloadJobs[key] = scope.launch {
            val server = (_state.value as? AggregateHistoryUiState.Content)
                ?.partitions?.firstOrNull { it.server.id == serverId }?.server ?: return@launch
            val partition = aggregateContentUseCase.continueWatchingPartition(server, CachePolicy.CacheOnly)
            if (partition.status is PartitionStatus.Degraded) return@launch
            replacePartitionIfCurrent(generation, partition)
        }
    }

    private fun startLoad(
        cachePolicy: CachePolicy = CachePolicy.Default,
        preserveContent: AggregateHistoryUiState.Content? = null,
    ) {
        val generation = invalidateActiveRequests()
        if (preserveContent == null) {
            _state.value = AggregateHistoryUiState.Loading
        }
        loadJob = scope.launch {
            aggregateContentUseCase.continueWatching(cachePolicy).collect { result ->
                if (generation != loadGeneration) return@collect
                when (result) {
                    is DomainResult.Failure -> {
                        _state.value = preserveContent?.copy(isRefreshing = false)
                            ?: AggregateHistoryUiState.Error(result.error.message)
                    }
                    is DomainResult.Success -> when (val update = result.value) {
                        is ServerPartitionUpdate.Initialized -> {
                            val snapshot = if (preserveContent == null) {
                                update.value
                            } else {
                                update.value.preserveItemsFrom(preserveContent.partitions)
                            }
                            _state.value = snapshot.toContentState()
                        }
                        is ServerPartitionUpdate.Updated -> handlePartitionUpdate(
                            generation = generation,
                            partition = update.partition,
                        )
                    }
                }
            }
        }
    }

    private fun handlePartitionUpdate(
        generation: Long,
        partition: ServerPartition<MediaItem>,
    ) {
        if (partition.hasRetryableContentFailure()) {
            replacePartitionIfCurrent(generation, partition.copy(status = PartitionStatus.Loading))
            launchAutomaticPartitionRetry(generation, partition.server)
        } else {
            replacePartitionIfCurrent(generation, partition)
        }
    }

    private fun launchAutomaticPartitionRetry(generation: Long, server: ServerProfile) {
        val key = server.id.value
        val retryToken = beginPartitionRetry(key)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = retryContentLoad(
                initialFailureCount = 1,
                isRetryableFailure = { it.hasRetryableContentFailure() },
            ) {
                // 自动重试同样走 ForceRefresh：本分区刚失败过，要的是服务器真值而不是本地快照（ADR-0054）。
                aggregateContentUseCase.continueWatchingPartition(server, CachePolicy.ForceRefresh)
            }
            if (isCurrentPartitionRetry(key, retryToken)) {
                replacePartitionIfCurrent(generation, result)
            }
            finishPartitionRetry(key, retryToken)
        }
        partitionRetryJobs[key] = job
        job.start()
    }

    private fun replacePartitionIfCurrent(
        generation: Long,
        partition: ServerPartition<MediaItem>,
    ) {
        if (generation != loadGeneration) return
        val current = _state.value as? AggregateHistoryUiState.Content ?: return
        val previous = current.partitions.firstOrNull { it.server.id == partition.server.id }
        val retained = if (previous != null && partition.items.isEmpty() &&
            (partition.status is PartitionStatus.Loading || partition.status is PartitionStatus.Degraded)
        ) {
            partition.copy(items = previous.items)
        } else {
            partition
        }
        val snapshot = ServerPartitioned(current.partitions).replacePartition(retained)
        _state.value = snapshot.toContentState()
    }

    private fun invalidateActiveRequests(): Long {
        loadGeneration++
        loadJob?.cancel()
        loadJob = null
        partitionRetryJobs.values.forEach(Job::cancel)
        partitionRetryJobs.clear()
        partitionRetryTokens.clear()
        // 静默重读也一并作废：新意图会带回更新的内容，旧代号的静默结果不得再提交（ADR-0054）。
        cacheReloadJobs.values.forEach(Job::cancel)
        cacheReloadJobs.clear()
        return loadGeneration
    }

    private fun beginPartitionRetry(key: String): Long {
        partitionRetryJobs.remove(key)?.cancel()
        val token = ++partitionRetrySequence
        partitionRetryTokens[key] = token
        return token
    }

    private fun isCurrentPartitionRetry(key: String, token: Long): Boolean =
        partitionRetryTokens[key] == token

    private fun finishPartitionRetry(key: String, token: Long) {
        if (partitionRetryTokens[key] != token) return
        partitionRetryTokens.remove(key)
        partitionRetryJobs.remove(key)
    }

    private fun ServerPartitioned<MediaItem>.toContentState(): AggregateHistoryUiState =
        if (partitions.isEmpty()) {
            AggregateHistoryUiState.Empty
        } else {
            AggregateHistoryUiState.Content(
                partitions = partitions,
                // 参与聚合服务器 < 2 时显式提示「聚合回退单服务器」，不静默假装聚合（ADR-0042 §3）。
                singleServerFallback = partitions.size < 2,
            )
        }
}

private fun <T> ServerPartitioned<T>.preserveItemsFrom(
    previous: List<ServerPartition<T>>,
): ServerPartitioned<T> = copy(
    partitions = partitions.map { partition ->
        val old = previous.firstOrNull { it.server.id == partition.server.id }
        if (old == null) partition else partition.copy(items = old.items)
    },
)

sealed interface AggregateHistoryUiState {
    data object Loading : AggregateHistoryUiState

    /** 无任何服务器参与聚合：空态提示去「聚合服务器管理」标记服务器。 */
    data object Empty : AggregateHistoryUiState

    data class Content(
        val partitions: List<ServerPartition<MediaItem>>,
        val singleServerFallback: Boolean,
        val isRefreshing: Boolean = false,
    ) : AggregateHistoryUiState

    data class Error(val message: String) : AggregateHistoryUiState
}

@Composable
internal fun AggregateHistoryScreen(
    state: AggregateHistoryUiState,
    onRetry: () -> Unit,
    onPartitionRetry: (ServerProfile) -> Unit,
    onRefresh: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
) {
    val strings = aggregateHistoryStrings()
    // 聚合历史页级刷新态：仅 Content 携带 isRefreshing，其余态无内容可刷新叠加，取 false（入口仍可用）。
    val isRefreshing = (state as? AggregateHistoryUiState.Content)?.isRefreshing == true
    Column(modifier = Modifier.fillMaxSize()) {
        // 标题与刷新按钮同行（ADR-0043 v1.1）：刷新走与三端键位、下拉刷新同一的 onRefresh。
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacingL, vertical = spacingM),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = strings.title,
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.weight(1f),
            )
            YanamixRefreshButton(
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
            )
        }
        when (state) {
            AggregateHistoryUiState.Loading -> LoadingState(
                message = strings.loading,
                visibilityDelay = PageEntryLoadingIndicatorDelay,
            )
            is AggregateHistoryUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
            AggregateHistoryUiState.Empty -> EmptyNotice(message = strings.noParticipatingServers)
            is AggregateHistoryUiState.Content -> YanamixRefreshablePage(
                isRefreshing = state.isRefreshing,
                onRefresh = onRefresh,
                // 刷新按钮改由标题行内嵌（ADR-0043 v1.1），抑制默认右上角浮层。
                showOverlayButton = false,
            ) {
                AggregateHistoryContent(
                    content = state,
                    strings = strings,
                    onPartitionRetry = onPartitionRetry,
                    onMediaClick = onMediaClick,
                    onEpisodeClick = onEpisodeClick,
                )
            }
        }
    }
}

@Composable
private fun EmptyNotice(message: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = spacingL),
        )
    }
}

@Composable
private fun AggregateHistoryContent(
    content: AggregateHistoryUiState.Content,
    strings: AggregateHistoryStrings,
    onPartitionRetry: (ServerProfile) -> Unit,
    onMediaClick: (MediaRef) -> Unit,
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
                    strings = strings,
                    onRetry = { onPartitionRetry(partition.server) },
                    onMediaClick = onMediaClick,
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
    partition: ServerPartition<MediaItem>,
    strings: AggregateHistoryStrings,
    onRetry: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
) {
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
                // 分区（媒体库）标题加大：与收藏聚合面统一为 titleLarge（ADR-0042 卡片/标题统一）。
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        when (val status = partition.status) {
            is PartitionStatus.Degraded -> {
                if (partition.items.isNotEmpty()) {
                    ContinueWatchingRail(partition.items, onMediaClick, onEpisodeClick)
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
                ContinueWatchingRail(partition.items, onMediaClick, onEpisodeClick)
            }
            PartitionStatus.Success -> if (partition.items.isEmpty()) {
                Text(
                    text = strings.partitionEmpty,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = spacingL),
                )
            } else {
                ContinueWatchingRail(
                    items = partition.items,
                    onMediaClick = onMediaClick,
                    onEpisodeClick = onEpisodeClick,
                )
            }
        }
    }
}

/**
 * 继续观看横向 rail：套用媒体库继续观看观感——公共 [ContinueWatchingCard] + 高亮卡 + 视口内优先预加载
 * （ADR-0030 / ADR-0042）。点击语义与媒体库一致：单集进剧集详情并带回放目标，其它直接进详情。
 */
@Composable
private fun ContinueWatchingRail(
    items: List<MediaItem>,
    onMediaClick: (MediaRef) -> Unit,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
) {
    val railState = rememberLazyListState()
    val loadState = rememberRailImageLoadState(
        items = items,
        state = railState,
        keyOf = { it.ref.mediaId.value },
    )

    Box(modifier = Modifier.fillMaxWidth()) {
        YanamixMediaRail(
            state = railState,
            contentPadding = PaddingValues(horizontal = spacingL),
            horizontalArrangement = Arrangement.spacedBy(spacingM),
        ) {
            items(items.size, key = { items[it].ref.mediaId.value }) { index ->
                val media = items[index]
                val imageLoadKey = media.ref.mediaId.value
                val display = media.toWatchHistoryCardDisplay()
                val navigation = media.toWatchHistoryNavigation()
                YanamixHighlightableCard(
                    onClick = {
                        val target = navigation.playbackTargetRef
                        if (target != null) onEpisodeClick(navigation.detailsRef, target)
                        else onMediaClick(navigation.detailsRef)
                    },
                    contentDescription = display.title,
                    // 常态透明底板，仅悬停/焦点高亮：与媒体库继续观看卡一致（避免毛玻璃页上常亮选中态）。
                    color = Color.Transparent,
                    contentPadding = PaddingValues(cardHighlightPadding),
                ) {
                    ContinueWatchingCard(
                        media = media,
                        display = display,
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
            preloadImageUrl = { idx -> items[idx].watchHistoryImageUrl() },
            onPreloadAttempted = loadState.markAttempted,
        )
    }
}

// region 文案（i18n：遵循 AppLanguageSettings.lockedDisplayLanguage，ADR-0042 / AGENTS.md）

private fun aggregateHistoryStrings(): AggregateHistoryStrings =
    when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> AggregateHistoryStrings(
            language = AppDisplayLanguage.SimplifiedChinese,
            title = "聚合历史",
            loading = "正在加载继续观看...",
            noParticipatingServers = "尚无服务器参与聚合。请在服务器管理页的「聚合服务器管理」中标记要参与聚合的服务器。",
            singleServerFallback = "当前仅一台服务器参与聚合，暂以单服务器展示。标记至少两台服务器后即可跨服务器聚合。",
            partitionEmpty = "该服务器暂无继续观看内容",
            retry = "重试",
        )
        else -> AggregateHistoryStrings(
            language = AppLanguageSettings.lockedDisplayLanguage,
            title = "Aggregate history",
            loading = "Loading continue watching...",
            noParticipatingServers = "No servers participate in aggregation yet. Mark servers in \"Aggregation servers\" on the server management page.",
            singleServerFallback = "Only one server participates in aggregation, showing a single server for now. Mark at least two servers to aggregate across servers.",
            partitionEmpty = "No continue-watching items on this server",
            retry = "Retry",
        )
    }

private data class AggregateHistoryStrings(
    val language: AppDisplayLanguage,
    val title: String,
    val loading: String,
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
            is DomainError.Unsupported -> if (isChinese) "该服务器不支持此操作" else "Unsupported"
            is DomainError.Validation -> if (isChinese) "请求参数有误" else "Invalid request"
            is DomainError.ExternalFailure -> if (isChinese) "网络或服务端异常" else "Network or server error"
            // DomainError 是开放 sealed 层级（PlaybackError 亦为其子类型）；此处不面向播放错误，
            // 其余类型直接暴露领域层 message，不伪造、不吞没（AGENTS.md 错误处理原则）。
            else -> error.message
        }
        return if (isChinese) "此服务器加载失败：$reason" else "Failed to load this server: $reason"
    }
}

// endregion
