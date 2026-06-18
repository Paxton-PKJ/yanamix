package me.paxton.yanamix.feature.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.ui.foundation.component.MediaPoster
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixList
import me.paxton.yanamix.ui.foundation.component.YanamixTextField
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingS

@Composable
fun SearchRoute(
    holder: SearchStateHolder,
    onMediaClick: (MediaRef) -> Unit,
) {
    val state by holder.state.collectAsState()

    SearchScreen(
        state = state,
        onQueryChange = holder::updateQuery,
        onSearch = holder::search,
        onRetry = holder::retry,
        onMediaClick = onMediaClick,
    )
}

class SearchStateHolder(
    private val mediaRepo: MediaRepository,
    private val serverId: ServerId,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<SearchUiState>(SearchUiState.Idle())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    fun updateQuery(query: String) {
        _state.value = when (val current = _state.value) {
            is SearchUiState.Content -> current.copy(query = query)
            is SearchUiState.Empty -> SearchUiState.Empty(query)
            is SearchUiState.Error -> current.copy(query = query)
            is SearchUiState.Loading -> current.copy(query = query)
            is SearchUiState.Idle -> SearchUiState.Idle(query)
        }
    }

    fun search() {
        val query = _state.value.query
        if (query.isBlank()) {
            _state.value = SearchUiState.Idle(query)
            return
        }
        scope.launch { load(query) }
    }

    fun retry() {
        val query = _state.value.query
        if (query.isBlank()) {
            _state.value = SearchUiState.Idle(query)
            return
        }
        scope.launch { load(query) }
    }

    private suspend fun load(query: String) {
        _state.value = SearchUiState.Loading(query)
        when (
            val result = mediaRepo.search(
                SearchQuery(
                    serverId = serverId,
                    keyword = query,
                    mediaTypes = setOf(MediaType.Movie, MediaType.Series),
                ),
            )
        ) {
            is DomainResult.Success -> {
                _state.value = if (result.value.isEmpty()) {
                    SearchUiState.Empty(query)
                } else {
                    SearchUiState.Content(query = query, results = result.value)
                }
            }
            is DomainResult.Failure -> _state.value = SearchUiState.Error(query = query, message = result.error.message)
        }
    }
}

sealed interface SearchUiState {
    val query: String

    data class Idle(override val query: String = "") : SearchUiState
    data class Loading(override val query: String) : SearchUiState
    data class Content(override val query: String, val results: List<MediaItem>) : SearchUiState
    data class Empty(override val query: String) : SearchUiState
    data class Error(override val query: String, val message: String) : SearchUiState
}

@Composable
private fun SearchScreen(
    state: SearchUiState,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onRetry: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        SearchHeader(
            query = state.query,
            onQueryChange = onQueryChange,
            onSearch = onSearch,
        )

        when (state) {
            is SearchUiState.Idle -> SearchIdle()
            is SearchUiState.Loading -> LoadingState(message = "正在搜索…")
            is SearchUiState.Content -> SearchResults(
                results = state.results,
                onMediaClick = onMediaClick,
            )
            is SearchUiState.Empty -> SearchEmpty(query = state.query)
            is SearchUiState.Error -> ErrorState(message = state.message, onRetry = onRetry)
        }
    }
}

@Composable
private fun SearchHeader(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
) {
    Column(modifier = Modifier.padding(horizontal = spacingL, vertical = 12.dp)) {
        Text(
            text = "搜索",
            style = MaterialTheme.typography.headlineMedium,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(spacingS),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        ) {
            YanamixTextField(
                value = query,
                onValueChange = onQueryChange,
                label = "关键词",
                modifier = Modifier.weight(1f),
            )
            YanamixButton(
                text = "搜索",
                onClick = onSearch,
            )
        }
    }
}

@Composable
private fun SearchIdle() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = "输入关键词后搜索当前服务器",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SearchEmpty(query: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = "没有找到与“$query”相关的内容",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SearchResults(
    results: List<MediaItem>,
    onMediaClick: (MediaRef) -> Unit,
) {
    YanamixList(
        verticalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        items(results.size, key = { results[it].ref.mediaId.value }) { index ->
            SearchResultRow(media = results[index], onMediaClick = onMediaClick)
        }
    }
}

@Composable
private fun SearchResultRow(
    media: MediaItem,
    onMediaClick: (MediaRef) -> Unit,
) {
    YanamixActionSurface(
        onClick = { onMediaClick(media.ref) },
        modifier = Modifier.fillMaxWidth(),
        contentDescription = media.title,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(spacingS),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MediaPoster(
                images = media.images,
                title = media.title,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = media.title,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = buildList {
                        add(media.type.name)
                        media.productionYear?.let { add(it.toString()) }
                    }.joinToString(" / "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
