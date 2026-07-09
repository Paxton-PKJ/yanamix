package me.paxton.yanamix.feature.aggregatehistory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.data.aggregation.AggregateContentUseCase
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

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
 */
class AggregateHistoryStateHolder(
    private val aggregateContentUseCase: AggregateContentUseCase,
    private val scope: CoroutineScope,
    private val dataChangeBus: DataChangeBus,
) {
    private val _state = MutableStateFlow<AggregateHistoryUiState>(AggregateHistoryUiState.Loading)
    val state: StateFlow<AggregateHistoryUiState> = _state.asStateFlow()

    private var dirty = false

    init {
        scope.launch { load() }
        observeDataChanges()
    }

    fun retry() {
        scope.launch { load() }
    }

    /** 可见性边界回调（ADR-0041）：从其它页面返回时由 Route 层调用，仅在被标脏时静默重读。 */
    fun onVisible() {
        if (!dirty) return
        dirty = false
        scope.launch { load() }
    }

    private fun observeDataChanges() {
        scope.launch {
            dataChangeBus.events.collect { event ->
                // 继续观看列表由已看状态与播放进度决定；收藏变更不影响，故不标脏。
                // 事件不携带 serverId 归属信息以外的类型信息，任一相关事件即整体标脏，下次可见重读。
                when (event) {
                    is DataChangeEvent.WatchedChanged,
                    is DataChangeEvent.PlaybackProgressChanged,
                    -> dirty = true
                    is DataChangeEvent.FavoriteChanged -> Unit
                }
            }
        }
    }

    private suspend fun load() {
        _state.value = AggregateHistoryUiState.Loading
        _state.value = when (val result = aggregateContentUseCase.continueWatching()) {
            is DomainResult.Success -> result.value.toContentState()
            is DomainResult.Failure -> AggregateHistoryUiState.Error(result.error.message)
        }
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

sealed interface AggregateHistoryUiState {
    data object Loading : AggregateHistoryUiState

    /** 无任何服务器参与聚合：空态提示去「聚合服务器管理」标记服务器。 */
    data object Empty : AggregateHistoryUiState

    data class Content(
        val partitions: List<ServerPartition<MediaItem>>,
        val singleServerFallback: Boolean,
    ) : AggregateHistoryUiState

    data class Error(val message: String) : AggregateHistoryUiState
}

@Composable
private fun AggregateHistoryScreen(
    state: AggregateHistoryUiState,
    onRetry: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
) {
    val strings = aggregateHistoryStrings()
    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            text = strings.title,
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = spacingL, vertical = spacingM),
        )
        when (state) {
            AggregateHistoryUiState.Loading -> LoadingState(message = strings.loading)
            is AggregateHistoryUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
            AggregateHistoryUiState.Empty -> EmptyNotice(message = strings.noParticipatingServers)
            is AggregateHistoryUiState.Content -> AggregateHistoryContent(
                content = state,
                strings = strings,
                onMediaClick = onMediaClick,
                onEpisodeClick = onEpisodeClick,
            )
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

// 继续观看卡片固定 16:9 横版；一台服务器一横排水平网格（单行），与媒体库首页继续观看观感一致。
private val historyCardWidth = 260.dp
private val historyRowHeight = 190.dp

@Composable
private fun ServerPartitionSection(
    partition: ServerPartition<MediaItem>,
    strings: AggregateHistoryStrings,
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
            horizontalArrangement = Arrangement.spacedBy(spacingS),
        ) {
            Text(
                text = partition.server.name.ifBlank { partition.server.baseUrl },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        when (val status = partition.status) {
            // 分区降级：显式暴露该服务器失败原因，不牵连其它分区、不伪造空态（ADR-0042 §8）。
            is PartitionStatus.Degraded -> Text(
                text = strings.partitionDegraded(status.error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = spacingL),
            )
            PartitionStatus.Loading -> LoadingState(message = null)
            PartitionStatus.Success -> if (partition.items.isEmpty()) {
                Text(
                    text = strings.partitionEmpty,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = spacingL),
                )
            } else {
                LazyHorizontalGrid(
                    rows = GridCells.Fixed(1),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(historyRowHeight),
                    contentPadding = PaddingValues(horizontal = spacingL),
                    horizontalArrangement = Arrangement.spacedBy(spacingM),
                ) {
                    items(partition.items, key = { it.ref.mediaId.value }) { item ->
                        ContinueWatchingCard(
                            item = item,
                            onMediaClick = onMediaClick,
                            onEpisodeClick = onEpisodeClick,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ContinueWatchingCard(
    item: MediaItem,
    onMediaClick: (MediaRef) -> Unit,
    onEpisodeClick: (MediaRef, MediaRef) -> Unit,
) {
    val nav = item.toNavigation()
    Column(
        modifier = Modifier
            .width(historyCardWidth)
            .clickable {
                val target = nav.playbackTargetRef
                if (target != null) onEpisodeClick(nav.detailsRef, target) else onMediaClick(nav.detailsRef)
            },
        verticalArrangement = Arrangement.spacedBy(spacingXS),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(cornerRadiusM))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            val url = item.imageUrl(MediaImageKind.Primary)
                ?: item.imageUrl(MediaImageKind.Thumbnail)
                ?: item.imageUrl(MediaImageKind.Backdrop)
            if (url != null) {
                AsyncMediaImage(
                    url = url,
                    contentDescription = item.cardTitle(),
                    modifier = Modifier.matchParentSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Text(
            text = item.cardTitle(),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        item.cardSubtitle()?.let { subtitle ->
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

// region 展示辅助

private data class HistoryNavigation(val detailsRef: MediaRef, val playbackTargetRef: MediaRef?)

private fun MediaItem.toNavigation(): HistoryNavigation {
    val series = seriesRef
    return if (type == MediaType.Episode && series != null) {
        HistoryNavigation(detailsRef = series, playbackTargetRef = ref)
    } else {
        HistoryNavigation(detailsRef = ref, playbackTargetRef = null)
    }
}

private fun MediaItem.imageUrl(kind: MediaImageKind): String? =
    images.firstOrNull { it.kind == kind }?.url

private fun MediaItem.cardTitle(): String =
    if (type == MediaType.Episode) seriesTitle?.takeIf { it.isNotBlank() } ?: title else title

private fun MediaItem.cardSubtitle(): String? {
    if (type != MediaType.Episode) return null
    val season = seasonNumber?.let { "S${it.toString().padStart(2, '0')}" }
    val episode = episodeNumber?.let { "E${it.toString().padStart(2, '0')}" }
    val numberLabel = listOfNotNull(season, episode).joinToString(" · ").takeIf { it.isNotBlank() }
    val episodeTitle = title.takeIf { it.isNotBlank() }
    return when {
        numberLabel != null && episodeTitle != null -> "$numberLabel $episodeTitle"
        numberLabel != null -> numberLabel
        else -> episodeTitle
    }
}

// endregion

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
        )
        else -> AggregateHistoryStrings(
            language = AppLanguageSettings.lockedDisplayLanguage,
            title = "Aggregate history",
            loading = "Loading continue watching...",
            noParticipatingServers = "No servers participate in aggregation yet. Mark servers in \"Aggregation servers\" on the server management page.",
            singleServerFallback = "Only one server participates in aggregation, showing a single server for now. Mark at least two servers to aggregate across servers.",
            partitionEmpty = "No continue-watching items on this server",
        )
    }

private data class AggregateHistoryStrings(
    val language: AppDisplayLanguage,
    val title: String,
    val loading: String,
    val noParticipatingServers: String,
    val singleServerFallback: String,
    val partitionEmpty: String,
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
