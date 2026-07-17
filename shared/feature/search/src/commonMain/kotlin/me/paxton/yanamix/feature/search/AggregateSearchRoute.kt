package me.paxton.yanamix.feature.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.component.MediaPoster
import me.paxton.yanamix.ui.foundation.component.RailImagePreloadLayers
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.YanamixMediaRail
import me.paxton.yanamix.ui.foundation.component.rememberRailImageLoadState
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.retry.retryContentLoad
import me.paxton.yanamix.ui.foundation.retry.hasRetryableContentFailure
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.posterWidth
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.spacingXS

/**
 * 聚合搜索页 Route（ADR-0042 §4）：聚合模式开启时替代单服务器 [SearchRoute]，同一关键词向各「参与聚合」
 * 服务器扇出，结果按服务器分区呈现，**不去重、不判同**（判同只在详情页，见 FindSameMediaAcrossServersUseCase）。
 *
 * 复用单服务器搜索的搜索头（[SearchHeader] + 关键词输入 + 电影 / 剧集 / 演员范围按钮 + 文案 [searchStrings]），
 * 仅结果区替换为按服务器分区的横向卡片轨。
 */
@Composable
fun AggregateSearchRoute(
    holder: AggregateSearchStateHolder,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    val state by holder.state.collectAsState()
    AggregateSearchScreen(
        state = state,
        onQueryChange = holder::updateQuery,
        onSearch = holder::search,
        onRetry = holder::retry,
        onPartitionRetry = holder::retryPartition,
        onOptionChange = holder::updateOption,
        onMediaClick = onMediaClick,
        onPersonClick = onPersonClick,
    )
}

/**
 * 聚合搜索状态持有者（ADR-0042 §4）。
 *
 * - 关键词 + 搜索范围（电影 / 剧集 / 演员）复用单服务器搜索的 [SearchOptions] / [SearchScopeOption]。
 * - 提交搜索时经 [AggregateContentUseCase.search] 向各参与聚合服务器扇出，按服务器分区返回。
 * - 分区数即参与聚合服务器数：0 → 空态提示去「聚合服务器管理」标记服务器；1 → 单服务器回退提示
 *   （[UiState.Content.singleServerFallback]，显式暴露、非静默降级，ADR-0042 §3）；≥2 → 正常聚合。
 * - 不去重、不跨服务器判同；单台服务器失败在其分区以 [PartitionStatus.Degraded] 显式暴露，不牵连其它分区。
 *
 * 与单服务器搜索的差异（记入 docs/stage-follow-ups.md）：聚合搜索**不套用**本服务器「可见分类」偏好过滤
 * （ADR-0034）——ADR-0042 §4 明确聚合搜索为原样扇出，可见分类过滤是单服务器媒体库视图概念，是否下沉到
 * 聚合链路留待后续阶段评估，本阶段不擅自扩展。
 */
class AggregateSearchStateHolder(
    private val aggregateContentUseCase: AggregateContentUseCase,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<AggregateSearchUiState>(AggregateSearchUiState.Idle())
    val state: StateFlow<AggregateSearchUiState> = _state.asStateFlow()

    private var loadJob: Job? = null
    private var loadGeneration = 0L
    private val partitionRetryJobs = mutableMapOf<String, Job>()
    private var partitionRetrySequence = 0L
    private val partitionRetryTokens = mutableMapOf<String, Long>()

    fun updateQuery(query: String) {
        val current = _state.value
        if (query != current.query) invalidateActiveRequests()
        _state.value = if (query.isBlank()) {
            AggregateSearchUiState.Idle(query = query, options = current.options)
        } else {
            current.withQuery(query)
        }
    }

    fun updateOption(option: SearchScopeOption, checked: Boolean) {
        val current = _state.value
        val nextOptions = current.options.withOption(option, checked) ?: return
        _state.value = current.withOptions(nextOptions)
        if (current.query.isNotBlank()) {
            startLoad(current.query, nextOptions)
        }
    }

    fun search() {
        val current = _state.value
        if (current.query.isBlank()) {
            _state.value = AggregateSearchUiState.Idle(query = current.query, options = current.options)
            return
        }
        startLoad(current.query, current.options)
    }

    fun retry() {
        val current = _state.value
        if (current.query.isBlank()) {
            _state.value = AggregateSearchUiState.Idle(query = current.query, options = current.options)
        } else {
            startLoad(current.query, current.options)
        }
    }

    /**
     * 手动刷新（ADR-0043）。聚合搜索为实时端点：
     * - Content 态（已有结果）无条件重跑当前关键词，置 [AggregateSearchUiState.Content.isRefreshing]，
     *   重读期间保留当前分区结果不闪 Loading；失败保留旧结果仅清 isRefreshing（沿用 ADR-0041 §4.5，
     *   不覆盖 Error、不伪造成功）。
     * - 其它态（Idle/Loading/Empty/Error）退化为 [retry]。
     */
    fun forceRefresh() {
        val current = _state.value
        if (current is AggregateSearchUiState.Content) {
            if (current.isRefreshing) return
            _state.value = current.copy(isRefreshing = true)
            startLoad(current.query, current.options, preserveContent = current)
        } else {
            retry()
        }
    }

    fun retryPartition(server: ServerProfile) {
        val current = _state.value as? AggregateSearchUiState.Content ?: return
        val generation = loadGeneration
        val key = server.id.value
        val retryToken = beginPartitionRetry(key)
        replacePartitionIfCurrent(
            generation = generation,
            query = current.query,
            options = current.options,
            partition = current.partitions.firstOrNull { it.server.id == server.id }
                ?.copy(status = PartitionStatus.Loading)
                ?: return,
        )
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = retryContentLoad(
                initialFailureCount = 0,
                isRetryableFailure = { it.hasRetryableContentFailure() },
            ) {
                aggregateContentUseCase.searchPartition(
                    server = server,
                    keyword = current.query,
                    mediaTypes = current.options.mediaTypes,
                    includePeople = current.options.includeActors,
                )
            }
            if (isCurrentPartitionRetry(key, retryToken)) {
                replacePartitionIfCurrent(generation, current.query, current.options, result)
            }
            finishPartitionRetry(key, retryToken)
        }
        partitionRetryJobs[key] = job
        job.start()
    }

    private fun startLoad(
        query: String,
        options: SearchOptions,
        preserveContent: AggregateSearchUiState.Content? = null,
    ) {
        val generation = invalidateActiveRequests()
        if (preserveContent == null) {
            _state.value = AggregateSearchUiState.Loading(query = query, options = options)
        }
        loadJob = scope.launch {
            aggregateContentUseCase.search(
                keyword = query,
                mediaTypes = options.mediaTypes,
                includePeople = options.includeActors,
            ).collect { result ->
                if (!isCurrentRequest(generation, query, options)) return@collect
                when (result) {
                    is DomainResult.Failure -> {
                        _state.value = preserveContent?.copy(isRefreshing = false)
                            ?: AggregateSearchUiState.Error(query, options, result.error.message)
                    }
                    is DomainResult.Success -> when (val update = result.value) {
                        is ServerPartitionUpdate.Initialized -> {
                            val snapshot = if (preserveContent == null) {
                                update.value
                            } else {
                                update.value.preserveItemsFrom(preserveContent.partitions)
                            }
                            _state.value = snapshot.toContentState(query, options)
                        }
                        is ServerPartitionUpdate.Updated -> handlePartitionUpdate(
                            generation = generation,
                            query = query,
                            options = options,
                            partition = update.partition,
                        )
                    }
                }
            }
        }
    }

    private fun handlePartitionUpdate(
        generation: Long,
        query: String,
        options: SearchOptions,
        partition: ServerPartition<SearchResult>,
    ) {
        if (partition.hasRetryableContentFailure()) {
            replacePartitionIfCurrent(generation, query, options, partition.copy(status = PartitionStatus.Loading))
            launchAutomaticPartitionRetry(generation, query, options, partition.server)
        } else {
            replacePartitionIfCurrent(generation, query, options, partition)
        }
    }

    private fun launchAutomaticPartitionRetry(
        generation: Long,
        query: String,
        options: SearchOptions,
        server: ServerProfile,
    ) {
        val key = server.id.value
        val retryToken = beginPartitionRetry(key)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val result = retryContentLoad(
                initialFailureCount = 1,
                isRetryableFailure = { it.hasRetryableContentFailure() },
            ) {
                aggregateContentUseCase.searchPartition(server, query, options.mediaTypes, options.includeActors)
            }
            if (isCurrentPartitionRetry(key, retryToken)) {
                replacePartitionIfCurrent(generation, query, options, result)
            }
            finishPartitionRetry(key, retryToken)
        }
        partitionRetryJobs[key] = job
        job.start()
    }

    private fun replacePartitionIfCurrent(
        generation: Long,
        query: String,
        options: SearchOptions,
        partition: ServerPartition<SearchResult>,
    ) {
        if (!isCurrentRequest(generation, query, options)) return
        val current = _state.value as? AggregateSearchUiState.Content ?: return
        val snapshot = ServerPartitioned(current.partitions).replacePartition(partition)
        _state.value = snapshot.toContentState(query, options)
    }

    private fun isCurrentRequest(generation: Long, query: String, options: SearchOptions): Boolean =
        generation == loadGeneration && _state.value.query == query && _state.value.options == options

    private fun invalidateActiveRequests(): Long {
        loadGeneration++
        loadJob?.cancel()
        loadJob = null
        partitionRetryJobs.values.forEach(Job::cancel)
        partitionRetryJobs.clear()
        partitionRetryTokens.clear()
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

    private fun ServerPartitioned<SearchResult>.toContentState(
        query: String,
        options: SearchOptions,
    ): AggregateSearchUiState =
        if (partitions.isEmpty()) {
            AggregateSearchUiState.Empty(query = query, options = options)
        } else {
            AggregateSearchUiState.Content(
                query = query,
                options = options,
                partitions = partitions,
                // 参与聚合服务器 < 2 时显式提示「聚合回退单服务器」，不静默假装聚合（ADR-0042 §3）。
                singleServerFallback = partitions.size < 2,
            )
        }
}

private val SearchOptions.mediaTypes: Set<MediaType>
    get() = buildSet {
        if (includeMovies) add(MediaType.Movie)
        if (includeSeries) add(MediaType.Series)
    }

private fun <T> ServerPartitioned<T>.preserveItemsFrom(
    previous: List<ServerPartition<T>>,
): ServerPartitioned<T> = copy(
    partitions = partitions.map { partition ->
        val old = previous.firstOrNull { it.server.id == partition.server.id }
        if (old == null) partition else partition.copy(items = old.items)
    },
)

sealed interface AggregateSearchUiState {
    val query: String
    val options: SearchOptions

    data class Idle(
        override val query: String = "",
        override val options: SearchOptions = SearchOptions(),
    ) : AggregateSearchUiState

    data class Loading(
        override val query: String,
        override val options: SearchOptions,
    ) : AggregateSearchUiState

    /** 无任何服务器参与聚合：空态提示去「聚合服务器管理」标记服务器。 */
    data class Empty(
        override val query: String,
        override val options: SearchOptions,
    ) : AggregateSearchUiState

    data class Content(
        override val query: String,
        override val options: SearchOptions,
        val partitions: List<ServerPartition<SearchResult>>,
        val singleServerFallback: Boolean,
        val isRefreshing: Boolean = false,
    ) : AggregateSearchUiState

    data class Error(
        override val query: String,
        override val options: SearchOptions,
        val message: String,
    ) : AggregateSearchUiState
}

private fun AggregateSearchUiState.withQuery(query: String): AggregateSearchUiState = when (this) {
    is AggregateSearchUiState.Idle -> copy(query = query)
    is AggregateSearchUiState.Loading -> copy(query = query)
    is AggregateSearchUiState.Empty -> copy(query = query)
    is AggregateSearchUiState.Content -> copy(query = query)
    is AggregateSearchUiState.Error -> copy(query = query)
}

private fun AggregateSearchUiState.withOptions(options: SearchOptions): AggregateSearchUiState = when (this) {
    is AggregateSearchUiState.Idle -> copy(options = options)
    is AggregateSearchUiState.Loading -> copy(options = options)
    is AggregateSearchUiState.Empty -> copy(options = options)
    is AggregateSearchUiState.Content -> copy(options = options)
    is AggregateSearchUiState.Error -> copy(options = options)
}

@Composable
private fun AggregateSearchScreen(
    state: AggregateSearchUiState,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onRetry: () -> Unit,
    onPartitionRetry: (ServerProfile) -> Unit,
    onOptionChange: (SearchScopeOption, Boolean) -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    val searchStrings = searchStrings()
    val strings = aggregateSearchStrings()
    Column(modifier = Modifier.fillMaxSize()) {
        SearchHeader(
            query = state.query,
            options = state.options,
            strings = searchStrings,
            onQueryChange = onQueryChange,
            onSearch = onSearch,
            onOptionChange = onOptionChange,
        )
        when (state) {
            is AggregateSearchUiState.Idle -> CenteredNotice(message = strings.idle)
            is AggregateSearchUiState.Loading -> LoadingState(message = searchStrings.loading)
            is AggregateSearchUiState.Empty -> CenteredNotice(message = strings.noParticipatingServers)
            is AggregateSearchUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
            is AggregateSearchUiState.Content -> AggregateSearchContent(
                content = state,
                searchStrings = searchStrings,
                strings = strings,
                onPartitionRetry = onPartitionRetry,
                onMediaClick = onMediaClick,
                onPersonClick = onPersonClick,
            )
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
private fun AggregateSearchContent(
    content: AggregateSearchUiState.Content,
    searchStrings: SearchStrings,
    strings: AggregateSearchStrings,
    onPartitionRetry: (ServerProfile) -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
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
                    searchStrings = searchStrings,
                    strings = strings,
                    onRetry = { onPartitionRetry(partition.server) },
                    onMediaClick = onMediaClick,
                    onPersonClick = onPersonClick,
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
    partition: ServerPartition<SearchResult>,
    searchStrings: SearchStrings,
    strings: AggregateSearchStrings,
    onRetry: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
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
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (partition.status == PartitionStatus.Loading) {
                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        }
        when (val status = partition.status) {
            is PartitionStatus.Degraded -> {
                if (partition.items.isNotEmpty()) {
                    SearchResultRail(partition.items, searchStrings, onMediaClick, onPersonClick)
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
                    TextButton(onClick = onRetry) { Text(strings.retry) }
                }
            }
            PartitionStatus.Loading -> if (partition.items.isNotEmpty()) {
                SearchResultRail(partition.items, searchStrings, onMediaClick, onPersonClick)
            }
            PartitionStatus.Success -> if (partition.items.isEmpty()) {
                Text(
                    text = strings.partitionEmpty,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = spacingL),
                )
            } else {
                SearchResultRail(
                    items = partition.items,
                    searchStrings = searchStrings,
                    onMediaClick = onMediaClick,
                    onPersonClick = onPersonClick,
                )
            }
        }
    }
}

/**
 * 搜索结果横向 rail：套用媒体库媒体卡观感——公共 [MediaPoster] + 高亮卡 + 视口内优先预加载
 * （ADR-0030 / ADR-0042）。媒体项带集数 / 评分角标；演员项降级为无角标海报。
 */
@Composable
private fun SearchResultRail(
    items: List<SearchResult>,
    searchStrings: SearchStrings,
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
                YanamixHighlightableCard(
                    onClick = { result.open(onMediaClick, onPersonClick) },
                    contentDescription = result.cardTitle(),
                    color = MaterialTheme.colorScheme.surface,
                    contentPadding = PaddingValues(cardHighlightPadding),
                ) {
                    val media = (result as? SearchResult.Media)?.item
                    MediaPoster(
                        images = result.cardImages(),
                        title = result.cardTitle(),
                        subtitle = result.cardSubtitle(searchStrings),
                        width = posterWidth,
                        loadImage = imageLoadKey in loadState.imageLoadKeys,
                        // 集数角标仅剧集 / 季；评分角标有评分即显示；演员项两者皆空 → 无角标。
                        episodeCount = media?.episodeCountIfSeriesOrSeason(),
                        communityRating = media?.communityRating,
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
            preloadImageUrl = { idx -> items[idx].primaryImageUrl() },
            onPreloadAttempted = loadState.markAttempted,
        )
    }
}

// region 展示辅助

private fun SearchResult.stableKey(): String = when (this) {
    is SearchResult.Media -> "media:${item.ref.serverId.value}:${item.ref.mediaId.value}"
    is SearchResult.Person -> "person:${person.ref.serverId.value}:${person.ref.personId.value}:${person.name}"
}

private fun SearchResult.cardTitle(): String = when (this) {
    is SearchResult.Media -> item.title
    is SearchResult.Person -> person.name
}

private fun SearchResult.cardSubtitle(strings: SearchStrings): String = when (this) {
    is SearchResult.Media -> {
        val typeName = strings.mediaTypeLabel(item.type)
        val yearLabel = item.searchYearRangeLabel(strings.language)
        yearLabel?.let { "$typeName · $it" } ?: typeName
    }
    is SearchResult.Person -> strings.actorResult
}

private fun SearchResult.cardImages(): List<MediaImage> = when (this) {
    is SearchResult.Media -> item.images
    is SearchResult.Person -> person.images
}

private fun SearchResult.primaryImageUrl(): String? {
    val images = cardImages()
    return images.firstOrNull { it.kind == me.paxton.yanamix.domain.media.MediaImageKind.Primary }?.url
        ?: images.firstOrNull()?.url
}

// 集数角标仅剧集 / 季（电影不需要集数），与单服务器收藏 / 搜索一致。
private fun MediaItem.episodeCountIfSeriesOrSeason(): Int? =
    if (type == MediaType.Series || type == MediaType.Season) episodeCount else null

private fun SearchResult.open(onMediaClick: (MediaRef) -> Unit, onPersonClick: (PersonRef) -> Unit) {
    when (this) {
        is SearchResult.Media -> onMediaClick(item.ref)
        is SearchResult.Person -> onPersonClick(person.ref)
    }
}

// endregion

// region 文案（i18n：遵循 AppLanguageSettings.lockedDisplayLanguage，ADR-0042 / AGENTS.md）

private fun aggregateSearchStrings(): AggregateSearchStrings =
    when (AppLanguageSettings.lockedDisplayLanguage) {
        AppDisplayLanguage.SimplifiedChinese -> AggregateSearchStrings(
            language = AppDisplayLanguage.SimplifiedChinese,
            idle = "输入关键词后跨已标记聚合的服务器搜索",
            noParticipatingServers = "尚无服务器参与聚合。请在服务器管理页的「聚合服务器管理」中标记要参与聚合的服务器。",
            singleServerFallback = "当前仅一台服务器参与聚合，暂以单服务器展示。标记至少两台服务器后即可跨服务器聚合。",
            partitionEmpty = "该服务器无匹配结果",
            retry = "重试",
        )
        else -> AggregateSearchStrings(
            language = AppLanguageSettings.lockedDisplayLanguage,
            idle = "Enter a keyword to search across servers marked for aggregation",
            noParticipatingServers = "No servers participate in aggregation yet. Mark servers in \"Aggregation servers\" on the server management page.",
            singleServerFallback = "Only one server participates in aggregation, showing a single server for now. Mark at least two servers to aggregate across servers.",
            partitionEmpty = "No matching results on this server",
            retry = "Retry",
        )
    }

private data class AggregateSearchStrings(
    val language: AppDisplayLanguage,
    val idle: String,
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
            // DomainError 是开放 sealed 层级；其余类型直接暴露领域层 message，不伪造、不吞没（AGENTS.md 错误处理原则）。
            else -> error.message
        }
        return if (isChinese) "此服务器加载失败：$reason" else "Failed to load this server: $reason"
    }
}

// endregion
