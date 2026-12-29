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
import me.paxton.yanamix.data.aggregation.ServerResourceUpdate
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.aggregation.replacePartition
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.Resource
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
 * - 继续观看自 ADR-0052 起是「缓存 + 永远重新校验」端点，故本页首屏即可由本地快照画出。
 *   **每台服务器各自持有一条长期数据库订阅**（ADR-0066 §2 / P2d）：后台刷新落库后由该服务器的
 *   订阅直接发出新值，不再需要一条粗粒度缓存事件把整页叫醒、再回头点查。
 */
class AggregateHistoryStateHolder(
    private val aggregateContentUseCase: AggregateContentUseCase,
    private val scope: CoroutineScope,
    private val dataChangeBus: DataChangeBus,
) {
    private val _state = MutableStateFlow<AggregateHistoryUiState>(AggregateHistoryUiState.Loading)
    val state: StateFlow<AggregateHistoryUiState> = _state.asStateFlow()

    private var dirty = false
    private var loadJob: Job? = null
    private var loadGeneration = 0L
    private val partitionRetryJobs = mutableMapOf<String, Job>()
    private var partitionRetrySequence = 0L
    private val partitionRetryTokens = mutableMapOf<String, Long>()

    // 手动刷新的页级 isRefreshing 归属（ADR-0043）：它表示「用户那次刷新还没拿到答复」，
    // 与数据层的 Resource.isRevalidating 是两个轴，不得合并（ADR-0066 §2）。
    //
    // 为什么要按服务器记账而不是「首次发射即清」：迁移前 forceRefresh 走一次 suspend 扇出，
    // 第一条结果本身就是网络答复；响应式路径的第一条发射来自本地缓存、几乎与订阅同时到达，
    // 沿用旧写法会让刷新指示器一闪而过。故记下本代号下还有哪些服务器在重新校验，
    // 全部到达终态才清。这不是超时或次数限制：清除完全由各分区自己的终态驱动。
    private val revalidatingServers = mutableSetOf<String>()
    private var userRefreshActive = false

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
                }
            }
        }
    }

    private fun startLoad(
        cachePolicy: CachePolicy = CachePolicy.Default,
        preserveContent: AggregateHistoryUiState.Content? = null,
    ) {
        val generation = invalidateActiveRequests()
        userRefreshActive = preserveContent != null
        if (preserveContent == null) {
            _state.value = AggregateHistoryUiState.Loading
        }
        loadJob = scope.launch {
            aggregateContentUseCase.observeContinueWatching(cachePolicy).collect { result ->
                if (generation != loadGeneration) return@collect
                when (result) {
                    is DomainResult.Failure -> {
                        userRefreshActive = false
                        _state.value = preserveContent?.copy(isRefreshing = false)
                            ?: AggregateHistoryUiState.Error(result.error.message)
                    }
                    is DomainResult.Success -> when (val update = result.value) {
                        is ServerResourceUpdate.Initialized -> {
                            // 骨架先按「本地还没读到」建立：每台服务器一个 Loading 分区。
                            // 手动刷新时沿用旧内容，避免刷新过程中已在屏幕上的内容消失。
                            revalidatingServers += update.servers.map { it.id.value }
                            val skeleton = ServerPartitioned(
                                update.servers.map { server ->
                                    ServerPartition(
                                        server = server,
                                        items = emptyList<MediaItem>(),
                                        status = PartitionStatus.Loading,
                                    )
                                },
                            )
                            val snapshot = if (preserveContent == null) {
                                skeleton
                            } else {
                                skeleton.preserveItemsFrom(preserveContent.partitions)
                            }
                            _state.value = snapshot.toContentState()
                        }
                        is ServerResourceUpdate.Updated -> handlePartitionUpdate(
                            generation = generation,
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
        cachePolicy: CachePolicy,
        server: ServerProfile,
        resource: Resource<List<MediaItem>>,
    ) {
        if (!resource.isRevalidating) revalidatingServers -= server.id.value
        val partition = resource.toPartition(server)
        if (shouldAutoRetry(partition, resource, cachePolicy, server)) {
            replacePartitionIfCurrent(generation, partition.copy(status = PartitionStatus.Loading))
            launchAutomaticPartitionRetry(generation, server)
        } else {
            replacePartitionIfCurrent(generation, partition)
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
     * 同一服务器已有重试链在跑时不再另起一条——这是自然收敛，不是次数上限。
     */
    private fun shouldAutoRetry(
        partition: ServerPartition<MediaItem>,
        resource: Resource<List<MediaItem>>,
        cachePolicy: CachePolicy,
        server: ServerProfile,
    ): Boolean {
        if (!partition.hasRetryableContentFailure()) return false
        if (resource.isRevalidating) return false
        if (partitionRetryTokens.containsKey(server.id.value)) return false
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
        // 新意图会重建全部订阅，旧代号的重新校验记账一并作废，否则上一次的残留会让刷新指示器不落。
        revalidatingServers.clear()
        userRefreshActive = false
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
                isRefreshing = isUserRefreshStillPending(),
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
            is DomainError.PermissionDenied -> if (isChinese) "没有访问权限" else "Permission denied"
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
