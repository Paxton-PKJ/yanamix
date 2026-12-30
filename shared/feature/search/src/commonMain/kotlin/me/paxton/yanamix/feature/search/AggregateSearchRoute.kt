package me.paxton.yanamix.feature.search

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
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import me.paxton.yanamix.data.aggregation.AggregateContentUseCase
import me.paxton.yanamix.data.retry.AggregatePartitionCoordinator
import me.paxton.yanamix.domain.aggregation.ServerPartition
import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.ui.strings.Res
import me.paxton.yanamix.ui.strings.aggregate_error_external_failure
import me.paxton.yanamix.ui.strings.aggregate_error_not_found
import me.paxton.yanamix.ui.strings.aggregate_error_permission_denied
import me.paxton.yanamix.ui.strings.aggregate_error_unauthorized
import me.paxton.yanamix.ui.strings.aggregate_error_unsupported
import me.paxton.yanamix.ui.strings.aggregate_error_validation
import me.paxton.yanamix.ui.strings.aggregate_history_no_participating_servers
import me.paxton.yanamix.ui.strings.aggregate_history_single_server_fallback
import me.paxton.yanamix.ui.strings.aggregate_partition_degraded
import me.paxton.yanamix.ui.strings.aggregate_search_idle
import me.paxton.yanamix.ui.strings.aggregate_search_partition_empty
import me.paxton.yanamix.ui.strings.common_retry
import org.jetbrains.compose.resources.stringResource
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.ui.foundation.component.FallbackNotice
import me.paxton.yanamix.ui.foundation.component.LibraryMediaPosterCard
import me.paxton.yanamix.ui.foundation.component.RailImagePreloadLayers
import me.paxton.yanamix.ui.foundation.component.ServerPartitionSection
import me.paxton.yanamix.ui.foundation.component.YanamixMediaRail
import me.paxton.yanamix.ui.foundation.component.rememberRailImageLoadState
import me.paxton.yanamix.ui.foundation.media.imageUrl
import me.paxton.yanamix.ui.foundation.media.images
import me.paxton.yanamix.ui.foundation.media.open
import me.paxton.yanamix.ui.foundation.media.stableKey
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM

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

    private val coordinator = AggregatePartitionCoordinator<SearchResult, String>(scope)

    fun updateQuery(query: String) {
        val current = _state.value
        if (query != current.query) coordinator.invalidateActiveRequests()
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
        coordinator.retryPartition(
            server = server,
            key = server.id.value,
            isCurrent = { _state.value.query == current.query && _state.value.options == current.options },
            currentPartitions = { (_state.value as? AggregateSearchUiState.Content)?.partitions },
            onSnapshot = { snapshot, _ ->
                _state.value = snapshot.toContentState(current.query, current.options)
            },
            fetchPartition = {
                aggregateContentUseCase.searchPartition(
                    server = server,
                    keyword = current.query,
                    mediaTypes = current.options.mediaTypes,
                    includePeople = current.options.includeActors,
                )
            },
        )
    }

    private fun startLoad(
        query: String,
        options: SearchOptions,
        preserveContent: AggregateSearchUiState.Content? = null,
    ) {
        if (preserveContent == null) {
            _state.value = AggregateSearchUiState.Loading(query = query, options = options)
        }
        coordinator.observePartitionStream(
            preservePartitions = preserveContent?.partitions,
            isCurrent = { _state.value.query == query && _state.value.options == options },
            retryKey = { it.id.value },
            currentPartitions = { (_state.value as? AggregateSearchUiState.Content)?.partitions },
            onSnapshot = { snapshot, _ ->
                _state.value = snapshot.toContentState(query, options)
            },
            onFailure = { error ->
                _state.value = preserveContent?.copy(isRefreshing = false)
                    ?: AggregateSearchUiState.Error(query, options, error.message)
            },
            fetchPartition = { server ->
                aggregateContentUseCase.searchPartition(
                    server = server,
                    keyword = query,
                    mediaTypes = options.mediaTypes,
                    includePeople = options.includeActors,
                )
            },
            stream = {
                aggregateContentUseCase.search(
                    keyword = query,
                    mediaTypes = options.mediaTypes,
                    includePeople = options.includeActors,
                )
            },
        )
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
internal fun AggregateSearchScreen(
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
                    retryContentDescription = strings.retry,
                    emptyMessage = strings.partitionEmpty,
                    degradedMessage = strings::partitionDegraded,
                    onRetry = { onPartitionRetry(partition.server) },
                ) { items ->
                    SearchResultRail(
                        items = items,
                        searchStrings = searchStrings,
                        onMediaClick = onMediaClick,
                        onPersonClick = onPersonClick,
                    )
                }
            }
        }
    }
}

/**
 * 搜索结果横向 rail：直接复用媒体库 [LibraryMediaPosterCard] + 视口内优先预加载
 * （ADR-0030 / ADR-0042）。媒体项走库页副标题/角标；演员同组件、副标题为演员标签。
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
                        subtitle = searchStrings.actorResult,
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
            preloadImageUrl = { idx ->
                val result = items[idx]
                result.imageUrl(MediaImageKind.Primary) ?: result.images().firstOrNull()?.url
            },
            onPreloadAttempted = loadState.markAttempted,
        )
    }
}

// region 文案（Compose Multiplatform string resources）

@Composable
private fun aggregateSearchStrings(): AggregateSearchStrings =
    AggregateSearchStrings(
        idle = stringResource(Res.string.aggregate_search_idle),
        noParticipatingServers = stringResource(Res.string.aggregate_history_no_participating_servers),
        singleServerFallback = stringResource(Res.string.aggregate_history_single_server_fallback),
        partitionEmpty = stringResource(Res.string.aggregate_search_partition_empty),
        retry = stringResource(Res.string.common_retry),
        errorNotFound = stringResource(Res.string.aggregate_error_not_found),
        errorUnauthorized = stringResource(Res.string.aggregate_error_unauthorized),
        errorPermissionDenied = stringResource(Res.string.aggregate_error_permission_denied),
        errorUnsupported = stringResource(Res.string.aggregate_error_unsupported),
        errorValidation = stringResource(Res.string.aggregate_error_validation),
        errorExternalFailure = stringResource(Res.string.aggregate_error_external_failure),
        partitionDegradedTemplate = stringResource(Res.string.aggregate_partition_degraded, "__REASON__"),
    )

private data class AggregateSearchStrings(
    val idle: String,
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
