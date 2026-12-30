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
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.aggregate_error_external_failure
import me.paxton.yanamix.ui.strings.aggregate_error_not_found
import me.paxton.yanamix.ui.strings.aggregate_error_permission_denied
import me.paxton.yanamix.ui.strings.aggregate_error_unauthorized
import me.paxton.yanamix.ui.strings.aggregate_error_unsupported
import me.paxton.yanamix.ui.strings.aggregate_error_validation
import me.paxton.yanamix.ui.strings.aggregate_history_loading
import me.paxton.yanamix.ui.strings.aggregate_history_no_participating_servers
import me.paxton.yanamix.ui.strings.aggregate_history_partition_empty
import me.paxton.yanamix.ui.strings.aggregate_history_single_server_fallback
import me.paxton.yanamix.ui.strings.aggregate_history_title
import me.paxton.yanamix.ui.strings.aggregate_partition_degraded
import me.paxton.yanamix.ui.strings.common_retry
import org.jetbrains.compose.resources.stringResource
import me.paxton.yanamix.ui.foundation.component.ContinueWatchingCard
import me.paxton.yanamix.ui.foundation.component.FallbackNotice
import me.paxton.yanamix.ui.foundation.component.RailImagePreloadLayers
import me.paxton.yanamix.ui.foundation.component.ServerPartitionSection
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
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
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
    private val coordinator = AggregatePartitionCoordinator<MediaItem, String>(scope)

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
        coordinator.retryPartition(
            server = server,
            key = server.id.value,
            currentPartitions = { (_state.value as? AggregateHistoryUiState.Content)?.partitions },
            onSnapshot = { snapshot, isRefreshing ->
                _state.value = snapshot.toContentState(isRefreshing)
            },
            fetchPartition = {
                aggregateContentUseCase.continueWatchingPartition(server, CachePolicy.ForceRefresh)
            },
        )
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
        if (preserveContent == null) {
            _state.value = AggregateHistoryUiState.Loading
        }
        coordinator.observeResourceStream(
            cachePolicy = cachePolicy,
            preservePartitions = preserveContent?.partitions,
            retryKey = { it.id.value },
            currentPartitions = { (_state.value as? AggregateHistoryUiState.Content)?.partitions },
            onSnapshot = { snapshot, isRefreshing ->
                _state.value = snapshot.toContentState(isRefreshing)
            },
            onFailure = { error ->
                _state.value = preserveContent?.copy(isRefreshing = false)
                    ?: AggregateHistoryUiState.Error(error.message)
            },
            fetchPartition = { server ->
                aggregateContentUseCase.continueWatchingPartition(server, CachePolicy.ForceRefresh)
            },
            stream = {
                aggregateContentUseCase.observeContinueWatching(cachePolicy)
            },
        )
    }

    private fun ServerPartitioned<MediaItem>.toContentState(isRefreshing: Boolean): AggregateHistoryUiState =
        if (partitions.isEmpty()) {
            AggregateHistoryUiState.Empty
        } else {
            AggregateHistoryUiState.Content(
                partitions = partitions,
                // 参与聚合服务器 < 2 时显式提示「聚合回退单服务器」，不静默假装聚合（ADR-0042 §3）。
                singleServerFallback = partitions.size < 2,
                isRefreshing = isRefreshing,
            )
        }
}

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
                    retryContentDescription = strings.retry,
                    emptyMessage = strings.partitionEmpty,
                    degradedMessage = strings::partitionDegraded,
                    onRetry = { onPartitionRetry(partition.server) },
                ) { items ->
                    ContinueWatchingRail(
                        items = items,
                        onMediaClick = onMediaClick,
                        onEpisodeClick = onEpisodeClick,
                    )
                }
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

// region 文案（Compose Multiplatform string resources）

@Composable
private fun aggregateHistoryStrings(): AggregateHistoryStrings =
    AggregateHistoryStrings(
        title = stringResource(Res.string.aggregate_history_title),
        loading = stringResource(Res.string.aggregate_history_loading),
        noParticipatingServers = stringResource(Res.string.aggregate_history_no_participating_servers),
        singleServerFallback = stringResource(Res.string.aggregate_history_single_server_fallback),
        partitionEmpty = stringResource(Res.string.aggregate_history_partition_empty),
        retry = stringResource(Res.string.common_retry),
        errorNotFound = stringResource(Res.string.aggregate_error_not_found),
        errorUnauthorized = stringResource(Res.string.aggregate_error_unauthorized),
        errorPermissionDenied = stringResource(Res.string.aggregate_error_permission_denied),
        errorUnsupported = stringResource(Res.string.aggregate_error_unsupported),
        errorValidation = stringResource(Res.string.aggregate_error_validation),
        errorExternalFailure = stringResource(Res.string.aggregate_error_external_failure),
        partitionDegradedTemplate = stringResource(Res.string.aggregate_partition_degraded, "__REASON__"),
    )

private data class AggregateHistoryStrings(
    val title: String,
    val loading: String,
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
            // DomainError 是开放 sealed 层级（PlaybackError 亦为其子类型）；此处不面向播放错误，
            // 其余类型直接暴露领域层 message，不伪造、不吞没（AGENTS.md 错误处理原则）。
            else -> error.message
        }
        return partitionDegradedTemplate.replace("__REASON__", reason)
    }
}

// endregion
