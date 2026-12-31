package me.paxton.yanamix.feature.search

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.isSuperseded
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.MediaImage
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.SessionIdentity
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.ui.strings.asString
import me.paxton.yanamix.domain.settings.reconcile
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.ui.foundation.component.LibraryMediaPosterCard
import me.paxton.yanamix.ui.foundation.component.LibraryMediaPosterCardMinCellWidth
import me.paxton.yanamix.ui.foundation.component.MediaPosterBadges
import me.paxton.yanamix.ui.foundation.component.MediaPosterImage
import me.paxton.yanamix.ui.foundation.component.YanamixActionSurface
import me.paxton.yanamix.ui.foundation.component.YanamixHighlightableCard
import me.paxton.yanamix.ui.foundation.component.LocalCardHighlighted
import me.paxton.yanamix.ui.foundation.component.YanamixButton
import me.paxton.yanamix.ui.foundation.component.YanamixCheckboxRow
import me.paxton.yanamix.ui.foundation.component.YanamixDialog
import me.paxton.yanamix.ui.foundation.component.YanamixDialogActions
import me.paxton.yanamix.ui.foundation.component.YanamixIconButton
import me.paxton.yanamix.ui.foundation.component.YanamixList
import me.paxton.yanamix.ui.foundation.component.YanamixMediaGrid
import me.paxton.yanamix.ui.foundation.component.YanamixModalSheet
import me.paxton.yanamix.ui.foundation.component.YanamixSelectionRow
import me.paxton.yanamix.ui.foundation.component.YanamixTextButton
import me.paxton.yanamix.ui.foundation.component.YanamixTextField
import me.paxton.yanamix.ui.foundation.image.AsyncMediaImage
import me.paxton.yanamix.ui.foundation.media.episodeCountIfSeries
import me.paxton.yanamix.ui.foundation.media.imageUrl
import me.paxton.yanamix.ui.foundation.media.images
import me.paxton.yanamix.ui.foundation.media.open
import me.paxton.yanamix.ui.foundation.media.stableKey
import me.paxton.yanamix.ui.foundation.media.title
import me.paxton.yanamix.ui.foundation.media.yearRangeLabel
import me.paxton.yanamix.ui.foundation.state.ErrorState
import me.paxton.yanamix.ui.foundation.state.LoadingState
import me.paxton.yanamix.ui.adaptive.LocalWindowSizeClass
import me.paxton.yanamix.ui.adaptive.WindowSizeClass
import me.paxton.yanamix.ui.foundation.theme.cardTitleFontWeight
import me.paxton.yanamix.ui.foundation.theme.cornerRadiusM
import me.paxton.yanamix.ui.foundation.theme.focusHighlight
import me.paxton.yanamix.ui.foundation.theme.spacingL
import me.paxton.yanamix.ui.foundation.theme.spacingM
import me.paxton.yanamix.ui.foundation.theme.spacingS
import me.paxton.yanamix.ui.foundation.theme.cardHighlightPadding
import me.paxton.yanamix.ui.foundation.theme.spacingXS
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.strings.AppPlurals
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.LocalAppDisplayLanguage
import me.paxton.yanamix.ui.strings.appStringResource
import me.paxton.yanamix.ui.strings.resolveAppPluralString
import me.paxton.yanamix.ui.strings.resolveAppString

@Composable
fun SearchRoute(
    holder: SearchStateHolder,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    val state by holder.state.collectAsState()

    SearchScreen(
        state = state,
        onQueryChange = holder::updateQuery,
        onSearch = holder::search,
        onRetry = holder::retry,
        onSuggestionClick = holder::selectSuggestion,
        onOptionChange = holder::updateOption,
        onFilterChange = holder::updateFilter,
        onSortChange = holder::updateSort,
        onDisplayStyleChange = holder::updateDisplayStyle,
        onResetResultPreferences = holder::resetResultPreferences,
        onMediaClick = onMediaClick,
        onPersonClick = onPersonClick,
    )
}

class SearchStateHolder(
    private val mediaRepo: MediaRepository,
    private val categoryPreferenceRepo: LibraryCategoryPreferenceRepository,
    private val serverId: ServerId,
    private val scope: CoroutineScope,
    private val readSetting: suspend (String) -> String? = { null },
    private val writeSetting: suspend (String, String?) -> Unit = { _, _ -> },
) {
    private val _state = MutableStateFlow<SearchUiState>(SearchUiState.Idle())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()
    private var activeSearchJob: Job? = null
    private var activeFilterOptionsJob: Job? = null
    private var activeSearchRequestId: Long = 0L
    private var activeFilterOptionsRequestId: Long = 0L
    private var activeSuggestionsJob: Job? = null
    private var activeSuggestionsRequestId: Long = 0L
    private var activeSessionIdentity: String? = null
    private var activeSuggestionsSessionIdentity: String? = null

    init {
        scope.launch {
            val displayStyle = readSetting(searchDisplayStyleKey)
                ?.let(SearchDisplayStyle::fromStorageValue)
                ?: SearchDisplayStyle.List
            _state.value = _state.value.withDisplayStyle(displayStyle)
        }
        startLoadSuggestions()
    }

    fun updateQuery(query: String) {
        val current = _state.value
        if (query.isBlank()) {
            cancelActiveSearch()
        }
        _state.value = if (query.isBlank()) {
            SearchUiState.Idle(
                query = query,
                options = current.options,
                displayStyle = current.displayStyle,
                suggestions = current.suggestions,
            )
        } else {
            current.withQuery(query)
        }
        if (query.isBlank() && current.query.isNotBlank()) {
            startLoadSuggestions()
        }
    }

    fun updateOption(option: SearchScopeOption, checked: Boolean) {
        val current = _state.value
        val nextOptions = current.options.withOption(option, checked) ?: return
        _state.value = current.withOptions(nextOptions)
        if (current.query.isNotBlank()) {
            startSearch(current.query, nextOptions)
        }
    }

    fun search() {
        val current = _state.value
        if (current.query.isBlank()) {
            cancelActiveSearch()
            _state.value = SearchUiState.Idle(
                query = current.query,
                options = current.options,
                displayStyle = current.displayStyle,
                suggestions = current.suggestions,
            )
            startLoadSuggestions()
            return
        }
        startSearch(current.query, current.options)
    }

    fun retry() {
        if (_state.value.query.isBlank()) {
            startLoadSuggestions()
        } else {
            search()
        }
    }

    /**
     * 手动刷新（ADR-0043）。搜索为实时端点：
     * - Content 态（已有结果）无条件重跑当前关键词，置 [SearchUiState.Content.isRefreshing]，
     *   重读期间保留当前结果不闪 Loading；失败保留旧结果仅清 isRefreshing（沿用 ADR-0041 §4.5，
     *   不覆盖 Error、不伪造成功）。
     * - 其它态（Idle/Loading/Empty/Error）退化为 [retry]：有关键词则重跑，无关键词则重取建议。
     */
    fun forceRefresh() {
        val current = _state.value
        if (current is SearchUiState.Content) {
            _state.value = current.copy(isRefreshing = true)
            startSearch(current.query, current.options, preserveOnError = current)
        } else {
            retry()
        }
    }

    fun selectSuggestion(suggestion: String) {
        val options = _state.value.options
        _state.value = _state.value.withQuery(suggestion)
        startSearch(suggestion, options)
    }

    fun updateFilter(filter: SearchFilterState) {
        _state.value = when (val current = _state.value) {
            is SearchUiState.Content -> current.copy(filter = filter)
            else -> current
        }
    }

    fun updateSort(option: SearchSortOption, direction: SearchSortDirection) {
        _state.value = when (val current = _state.value) {
            is SearchUiState.Content -> current.copy(sortOption = option, sortDirection = direction)
            else -> current
        }
    }

    fun updateDisplayStyle(displayStyle: SearchDisplayStyle) {
        _state.value = _state.value.withDisplayStyle(displayStyle)
        scope.launch { writeSetting(searchDisplayStyleKey, displayStyle.storageValue) }
    }

    fun resetResultPreferences() {
        val displayStyle = SearchDisplayStyle.List
        _state.value = when (val current = _state.value) {
            is SearchUiState.Content -> current.copy(
                filter = SearchFilterState(),
                sortOption = SearchSortOption.Relevance,
                sortDirection = SearchSortDirection.Ascending,
                displayStyle = displayStyle,
            )
            else -> current.withDisplayStyle(displayStyle)
        }
        scope.launch { writeSetting(searchDisplayStyleKey, displayStyle.storageValue) }
    }

    private fun cancelActiveFilterOptions() {
        activeFilterOptionsRequestId += 1L
        activeFilterOptionsJob?.cancel()
        activeFilterOptionsJob = null
    }

    private fun cancelActiveSearch(cancelFilterOptions: Boolean = true) {
        activeSearchRequestId += 1L
        activeSearchJob?.cancel()
        activeSearchJob = null
        if (cancelFilterOptions) {
            cancelActiveFilterOptions()
        }
    }

    private fun launchFilterOptionsLoad(
        suggestionsRequestIdAtStart: Long,
        query: String,
        options: SearchOptions,
        originSession: SessionIdentityRead,
        preserveOnError: SearchUiState.Content?,
    ) {
        cancelActiveFilterOptions()
        val filterRequestId = activeFilterOptionsRequestId
        activeFilterOptionsJob = scope.launch {
            val resolution = loadFilterOptions(options, originSession)
            if (activeFilterOptionsRequestId != filterRequestId) return@launch
            when (resolution) {
                FilterOptionsResolution.Superseded -> {
                    handleSupersededSearch(activeSearchRequestId, suggestionsRequestIdAtStart)
                }
                is FilterOptionsResolution.SessionReadFailed -> {
                    handleSearchSessionReadFailure(
                        requestId = activeSearchRequestId,
                        query = query,
                        options = options,
                        preserveOnError = preserveOnError,
                        message = resolution.message,
                    )
                }
                is FilterOptionsResolution.Loaded -> {
                    when (val check = checkSession(originSession)) {
                        SessionCheckResult.Valid -> Unit
                        SessionCheckResult.Superseded -> {
                            handleSupersededSearch(activeSearchRequestId, suggestionsRequestIdAtStart)
                            return@launch
                        }
                        is SessionCheckResult.Failed -> {
                            handleSearchSessionReadFailure(
                                requestId = activeSearchRequestId,
                                query = query,
                                options = options,
                                preserveOnError = preserveOnError,
                                message = check.message,
                            )
                            return@launch
                        }
                    }
                    if (activeFilterOptionsRequestId != filterRequestId) return@launch
                    val current = _state.value
                    if (current is SearchUiState.Content) {
                        _state.value = current.copy(filterOptions = resolution.state)
                    }
                }
            }
        }
    }

    private fun startSearch(
        query: String,
        options: SearchOptions,
        preserveOnError: SearchUiState.Content? = null,
    ) {
        // forceRefresh 保留正在加载的筛选选项任务，直到新结果就绪后再替换，
        // 避免刷新失败恢复旧 Content 时筛选选项永久卡在 Loading。
        cancelActiveSearch(cancelFilterOptions = preserveOnError == null)
        val requestId = activeSearchRequestId
        activeSearchJob = scope.launch {
            load(
                requestId = requestId,
                query = query,
                options = options,
                preserveOnError = preserveOnError,
            )
        }
    }

    private fun startLoadSuggestions() {
        activeSuggestionsRequestId += 1L
        activeSuggestionsJob?.cancel()
        val requestId = activeSuggestionsRequestId
        activeSuggestionsJob = scope.launch {
            loadSuggestions(requestId)
        }
    }

    private sealed interface SessionIdentityRead {
        data class Active(val value: String) : SessionIdentityRead
        data object LoggedOut : SessionIdentityRead
        data object Unsupported : SessionIdentityRead
        data class Failed(val message: String) : SessionIdentityRead
    }

    private sealed interface SessionCheckResult {
        data object Valid : SessionCheckResult
        data object Superseded : SessionCheckResult
        data class Failed(val message: String) : SessionCheckResult
    }

    private suspend fun readSessionIdentity(): SessionIdentityRead = try {
        when (val result = mediaRepo.currentSessionIdentity(serverId)) {
            is DomainResult.Success -> when (val identity = result.value) {
                is SessionIdentity.Active -> SessionIdentityRead.Active(identity.value)
                SessionIdentity.LoggedOut -> SessionIdentityRead.LoggedOut
            }
            is DomainResult.Failure -> when (result.error) {
                is DomainError.Unsupported -> SessionIdentityRead.Unsupported
                else -> SessionIdentityRead.Failed(sessionIdentityReadFailedMessage())
            }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Throwable) {
        SessionIdentityRead.Failed(sessionIdentityReadFailedMessage())
    }

    private suspend fun checkSession(originSession: SessionIdentityRead): SessionCheckResult {
        if (originSession is SessionIdentityRead.Unsupported) return SessionCheckResult.Valid
        return when (val current = readSessionIdentity()) {
            is SessionIdentityRead.Failed -> SessionCheckResult.Failed(current.message)
            is SessionIdentityRead.Unsupported -> SessionCheckResult.Valid
            else -> if (current == originSession) SessionCheckResult.Valid else SessionCheckResult.Superseded
        }
    }

    private fun handleSupersededSearch(requestId: Long, suggestionsRequestIdAtStart: Long) {
        if (activeSearchRequestId != requestId) return
        cancelActiveFilterOptions()
        activeSessionIdentity = null
        val current = _state.value
        val nextSuggestions = if (activeSuggestionsRequestId == suggestionsRequestIdAtStart) {
            activeSuggestionsSessionIdentity = null
            SearchSuggestionUiState.Error(sessionChangedMessage(), sessionChangedUiText())
        } else {
            current.suggestions
        }
        _state.value = SearchUiState.Error(
            query = current.query,
            options = current.options,
            displayStyle = current.displayStyle,
            suggestions = nextSuggestions,
            message = sessionChangedMessage(),
            messageText = sessionChangedUiText(),
        )
    }

    private fun handleSearchSessionReadFailure(
        requestId: Long,
        query: String,
        options: SearchOptions,
        preserveOnError: SearchUiState.Content?,
        message: String,
    ) {
        if (activeSearchRequestId != requestId) return
        val current = _state.value
        _state.value = when {
            preserveOnError != null && current is SearchUiState.Content ->
                current.copy(isRefreshing = false)
            preserveOnError != null ->
                preserveOnError.copy(isRefreshing = false)
            else -> SearchUiState.Error(
                query = query,
                options = options,
                displayStyle = current.displayStyle,
                suggestions = current.suggestions,
                message = message,
                messageText = sessionIdentityReadFailedUiText(),
            )
        }
    }

    private fun handleSupersededSuggestions(requestId: Long) {
        if (activeSuggestionsRequestId != requestId) return
        activeSuggestionsSessionIdentity = null
        _state.value = _state.value.withSuggestions(
            SearchSuggestionUiState.Error(sessionChangedMessage(), sessionChangedUiText()),
        )
    }

    private fun sessionChangedMessage(): String = "Session changed. Please refresh to retry."

    private fun sessionChangedUiText(): UiText = UiText.Resource(AppStrings.error_session_changed_refresh)

    private fun sessionIdentityReadFailedMessage(): String = "Failed to read current session. Please try again."

    private fun sessionIdentityReadFailedUiText(): UiText = UiText.Resource(AppStrings.error_session_identity_read_failed)

    /**
     * @param preserveOnError 手动刷新（forceRefresh）传入当前 Content：重跑期间不闪 Loading（由 isRefreshing
     *   覆盖层表达），失败保留旧结果仅清 isRefreshing（ADR-0041 §4.5），而非覆盖为整页 Error。
     */
    private suspend fun load(
        requestId: Long,
        query: String,
        options: SearchOptions,
        preserveOnError: SearchUiState.Content? = null,
    ) {
        val suggestionsRequestIdAtStart = activeSuggestionsRequestId
        val originSession = readSessionIdentity()
        if (activeSearchRequestId != requestId) return
        when (originSession) {
            is SessionIdentityRead.Failed -> {
                handleSearchSessionReadFailure(
                    requestId = requestId,
                    query = query,
                    options = options,
                    preserveOnError = preserveOnError,
                    message = originSession.message,
                )
                return
            }
            SessionIdentityRead.LoggedOut -> {
                handleSupersededSearch(requestId, suggestionsRequestIdAtStart)
                return
            }
            is SessionIdentityRead.Active,
            SessionIdentityRead.Unsupported,
            -> Unit
        }
        val originId = (originSession as? SessionIdentityRead.Active)?.value
        val sessionChangedFromPrevious =
            activeSessionIdentity != null && originId != activeSessionIdentity
        val suggestionsSessionChanged =
            activeSuggestionsSessionIdentity != null && originId != activeSuggestionsSessionIdentity
        val effectivePreserveOnError = if (sessionChangedFromPrevious) null else preserveOnError
        if (sessionChangedFromPrevious) {
            cancelActiveFilterOptions()
            activeSessionIdentity = null
        }
        if (suggestionsSessionChanged) {
            activeSuggestionsSessionIdentity = null
            activeSuggestionsRequestId += 1L
            activeSuggestionsJob?.cancel()
            activeSuggestionsJob = null
        }
        val sanitizedSuggestions = when {
            suggestionsSessionChanged -> SearchSuggestionUiState.Loading
            sessionChangedFromPrevious && activeSuggestionsRequestId == suggestionsRequestIdAtStart -> {
                activeSuggestionsSessionIdentity = null
                SearchSuggestionUiState.Error(sessionChangedMessage())
            }
            else -> _state.value.suggestions
        }
        if (effectivePreserveOnError == null) {
            _state.value = SearchUiState.Loading(
                query = query,
                options = options,
                displayStyle = _state.value.displayStyle,
                suggestions = sanitizedSuggestions,
            )
        } else if (suggestionsSessionChanged) {
            _state.value = _state.value.withSuggestions(sanitizedSuggestions)
        }
        val mediaTypes = buildSet {
            if (options.includeMovies) add(MediaType.Movie)
            if (options.includeSeries) add(MediaType.Series)
        }
        when (
            val result = mediaRepo.searchResults(
                SearchQuery(
                    serverId = serverId,
                    keyword = query,
                    mediaTypes = mediaTypes,
                    includePeople = options.includeActors,
                ),
            )
        ) {
            is DomainResult.Success -> {
                if (activeSearchRequestId != requestId) return
                when (val check = checkSession(originSession)) {
                    SessionCheckResult.Valid -> Unit
                    SessionCheckResult.Superseded -> {
                        handleSupersededSearch(requestId, suggestionsRequestIdAtStart)
                        return
                    }
                    is SessionCheckResult.Failed -> {
                        handleSearchSessionReadFailure(requestId, query, options, effectivePreserveOnError, check.message)
                        return
                    }
                }
                val visibleResults = when (val filtered = filterByVisibleCategories(result.value, originSession)) {
                    VisibleFilterResult.Superseded -> {
                        handleSupersededSearch(requestId, suggestionsRequestIdAtStart)
                        return
                    }
                    is VisibleFilterResult.SessionReadFailed -> {
                        handleSearchSessionReadFailure(requestId, query, options, effectivePreserveOnError, filtered.message)
                        return
                    }
                    is VisibleFilterResult.Filtered -> filtered.items
                }
                if (activeSearchRequestId != requestId) return
                when (val check = checkSession(originSession)) {
                    SessionCheckResult.Valid -> Unit
                    SessionCheckResult.Superseded -> {
                        handleSupersededSearch(requestId, suggestionsRequestIdAtStart)
                        return
                    }
                    is SessionCheckResult.Failed -> {
                        handleSearchSessionReadFailure(requestId, query, options, effectivePreserveOnError, check.message)
                        return
                    }
                }
                if (visibleResults.isEmpty()) {
                    cancelActiveFilterOptions()
                    activeSessionIdentity = originId
                    _state.value = SearchUiState.Empty(
                        query = query,
                        options = options,
                        displayStyle = _state.value.displayStyle,
                        suggestions = _state.value.suggestions,
                    )
                } else {
                    cancelActiveFilterOptions()
                    activeSessionIdentity = originId
                    _state.value = SearchUiState.Content(
                        query = query,
                        options = options,
                        rawResults = visibleResults,
                        filterOptions = SearchFilterOptionsUiState.Loading,
                        displayStyle = _state.value.displayStyle,
                        suggestions = _state.value.suggestions,
                    )
                    launchFilterOptionsLoad(
                        suggestionsRequestIdAtStart = suggestionsRequestIdAtStart,
                        query = query,
                        options = options,
                        originSession = originSession,
                        preserveOnError = effectivePreserveOnError,
                    )
                }
            }
            // 失败保留旧结果仅清 isRefreshing（ADR-0041 §4.5），首次搜索 / retry 则进整页 Error。
            // 会话失效（isSuperseded）在仍为当前请求时安全结束旧加载并清旧账号内容，有新请求接管时静默退出。
            is DomainResult.Failure -> {
                if (activeSearchRequestId != requestId) return
                if (result.error.isSuperseded) {
                    handleSupersededSearch(requestId, suggestionsRequestIdAtStart)
                    return
                }
                when (val check = checkSession(originSession)) {
                    SessionCheckResult.Valid -> Unit
                    SessionCheckResult.Superseded -> {
                        handleSupersededSearch(requestId, suggestionsRequestIdAtStart)
                        return
                    }
                    is SessionCheckResult.Failed -> {
                        handleSearchSessionReadFailure(requestId, query, options, effectivePreserveOnError, check.message)
                        return
                    }
                }
                val current = _state.value
                _state.value = when {
                    effectivePreserveOnError != null && current is SearchUiState.Content ->
                        current.copy(isRefreshing = false)
                    effectivePreserveOnError != null ->
                        effectivePreserveOnError.copy(isRefreshing = false)
                    else -> SearchUiState.Error(
                        query = query,
                        options = options,
                        displayStyle = current.displayStyle,
                        suggestions = current.suggestions,
                        message = result.error.message,
                    )
                }
            }
        }
    }

    private sealed interface FilterOptionsResolution {
        data object Superseded : FilterOptionsResolution
        data class SessionReadFailed(val message: String) : FilterOptionsResolution
        data class Loaded(val state: SearchFilterOptionsUiState) : FilterOptionsResolution
    }

    private suspend fun loadFilterOptions(
        options: SearchOptions,
        originSession: SessionIdentityRead,
    ): FilterOptionsResolution {
        val result = mediaRepo.searchFilterOptions(SearchFilterOptionsQuery(serverId))
        when (val check = checkSession(originSession)) {
            SessionCheckResult.Valid -> Unit
            SessionCheckResult.Superseded -> return FilterOptionsResolution.Superseded
            is SessionCheckResult.Failed -> return FilterOptionsResolution.SessionReadFailed(check.message)
        }
        return when (result) {
            is DomainResult.Success -> FilterOptionsResolution.Loaded(
                SearchFilterOptionsUiState.Content(result.value.toAvailableSearchFilters(options)),
            )
            is DomainResult.Failure -> if (result.error.isSuperseded) {
                FilterOptionsResolution.Superseded
            } else {
                FilterOptionsResolution.Loaded(SearchFilterOptionsUiState.Error(result.error.message))
            }
        }
    }

    /**
     * 按本服务器「可见分类」偏好过滤搜索结果（ADR-0034 + ADR-0035 顶层库归属）。
     *
     * 规则：
     * - 人物结果永不因分类隐藏而被过滤。
     * - 媒体结果按**顶层库**归属判定：自身 libraryId 若在已知顶层库集合内则直接采信，
     *   否则走 [MediaRepository.resolveItemLibraryId]（缓存 + 祖先链）；解析到已隐藏库则剔除。
     * - 仍无法解析归属者保留（不误伤）。
     * - 偏好读取失败、库列表失败、或无任何隐藏分类时，不做过滤。
     */
    private suspend fun filterByVisibleCategories(
        results: List<SearchResult>,
        originSession: SessionIdentityRead,
    ): VisibleFilterResult<SearchResult> {
        val hiddenContext = when (val context = loadHiddenLibraryContext()) {
            HiddenLibraryContextResolution.SkipFiltering -> {
                return when (val check = checkSession(originSession)) {
                    SessionCheckResult.Valid -> VisibleFilterResult.Filtered(results)
                    SessionCheckResult.Superseded -> VisibleFilterResult.Superseded
                    is SessionCheckResult.Failed -> VisibleFilterResult.SessionReadFailed(check.message)
                }
            }
            HiddenLibraryContextResolution.Superseded -> return VisibleFilterResult.Superseded
            is HiddenLibraryContextResolution.Ready -> context
        }
        when (val check = checkSession(originSession)) {
            SessionCheckResult.Valid -> Unit
            SessionCheckResult.Superseded -> return VisibleFilterResult.Superseded
            is SessionCheckResult.Failed -> return VisibleFilterResult.SessionReadFailed(check.message)
        }
        if (hiddenContext.hiddenIds.isEmpty()) return VisibleFilterResult.Filtered(results)
        val unresolvedIds = linkedSetOf<MediaId>()
        for (result in results) {
            val media = (result as? SearchResult.Media)?.item ?: continue
            unresolvedMediaId(media, hiddenContext.knownLibraryIds)?.let { unresolvedIds += it }
        }
        val resolvedById = when (val batch = resolveBatch(unresolvedIds)) {
            BatchAttributionResolution.Superseded -> return VisibleFilterResult.Superseded
            is BatchAttributionResolution.Resolved -> batch.entries
        }
        when (val check = checkSession(originSession)) {
            SessionCheckResult.Valid -> Unit
            SessionCheckResult.Superseded -> return VisibleFilterResult.Superseded
            is SessionCheckResult.Failed -> return VisibleFilterResult.SessionReadFailed(check.message)
        }
        return VisibleFilterResult.Filtered(
            results.filter { result ->
                val media = (result as? SearchResult.Media)?.item ?: return@filter true
                val resolved = resolvedTopLevelLibraryId(media, hiddenContext.knownLibraryIds, resolvedById)
                resolved == null || resolved !in hiddenContext.hiddenIds
            },
        )
    }

    private suspend fun loadSuggestions(requestId: Long) {
        val originSession = readSessionIdentity()
        if (activeSuggestionsRequestId != requestId) return
        when (originSession) {
            is SessionIdentityRead.Failed -> {
                _state.value = _state.value.withSuggestions(
                    SearchSuggestionUiState.Error(originSession.message),
                )
                return
            }
            SessionIdentityRead.LoggedOut -> {
                handleSupersededSuggestions(requestId)
                return
            }
            is SessionIdentityRead.Active,
            SessionIdentityRead.Unsupported,
            -> Unit
        }
        val originId = (originSession as? SessionIdentityRead.Active)?.value
        if (activeSuggestionsSessionIdentity != null && originId != activeSuggestionsSessionIdentity) {
            activeSuggestionsSessionIdentity = null
        }
        _state.value = _state.value.withSuggestions(SearchSuggestionUiState.Loading)
        when (val result = mediaRepo.searchSuggestions(SearchSuggestionQuery(serverId))) {
            is DomainResult.Success -> {
                if (activeSuggestionsRequestId != requestId) return
                when (val check = checkSession(originSession)) {
                    SessionCheckResult.Valid -> Unit
                    SessionCheckResult.Superseded -> {
                        handleSupersededSuggestions(requestId)
                        return
                    }
                    is SessionCheckResult.Failed -> {
                        _state.value = _state.value.withSuggestions(SearchSuggestionUiState.Error(check.message))
                        return
                    }
                }
                val visibleSuggestions = when (val filtered = filterSuggestionsByVisibleCategories(result.value, originSession)) {
                    VisibleFilterResult.Superseded -> {
                        handleSupersededSuggestions(requestId)
                        return
                    }
                    is VisibleFilterResult.SessionReadFailed -> {
                        _state.value = _state.value.withSuggestions(SearchSuggestionUiState.Error(filtered.message))
                        return
                    }
                    is VisibleFilterResult.Filtered -> filtered.items
                }
                if (activeSuggestionsRequestId != requestId) return
                when (val check = checkSession(originSession)) {
                    SessionCheckResult.Valid -> Unit
                    SessionCheckResult.Superseded -> {
                        handleSupersededSuggestions(requestId)
                        return
                    }
                    is SessionCheckResult.Failed -> {
                        _state.value = _state.value.withSuggestions(SearchSuggestionUiState.Error(check.message))
                        return
                    }
                }
                activeSuggestionsSessionIdentity = originId
                val texts = visibleSuggestions
                    .map { it.text }
                    .distinct()
                _state.value = _state.value.withSuggestions(
                    SearchSuggestionUiState.Content(texts),
                )
            }
            is DomainResult.Failure -> {
                if (activeSuggestionsRequestId != requestId) return
                if (result.error.isSuperseded) {
                    handleSupersededSuggestions(requestId)
                    return
                }
                when (val check = checkSession(originSession)) {
                    SessionCheckResult.Valid -> Unit
                    SessionCheckResult.Superseded -> {
                        handleSupersededSuggestions(requestId)
                        return
                    }
                    is SessionCheckResult.Failed -> {
                        _state.value = _state.value.withSuggestions(SearchSuggestionUiState.Error(check.message))
                        return
                    }
                }
                _state.value = _state.value.withSuggestions(
                    SearchSuggestionUiState.Error(result.error.message),
                )
            }
        }
    }

    /**
     * 搜索建议同样套用可见分类过滤（ADR-0034）。
     * 有顶层库 id 直接判；否则按 mediaId 批量走 resolveItemLibraryIds；仍无归属则保留。
     */
    private suspend fun filterSuggestionsByVisibleCategories(
        suggestions: List<SearchSuggestion>,
        originSession: SessionIdentityRead,
    ): VisibleFilterResult<SearchSuggestion> {
        val hiddenContext = when (val context = loadHiddenLibraryContext()) {
            HiddenLibraryContextResolution.SkipFiltering -> {
                return when (val check = checkSession(originSession)) {
                    SessionCheckResult.Valid -> VisibleFilterResult.Filtered(suggestions)
                    SessionCheckResult.Superseded -> VisibleFilterResult.Superseded
                    is SessionCheckResult.Failed -> VisibleFilterResult.SessionReadFailed(check.message)
                }
            }
            HiddenLibraryContextResolution.Superseded -> return VisibleFilterResult.Superseded
            is HiddenLibraryContextResolution.Ready -> context
        }
        when (val check = checkSession(originSession)) {
            SessionCheckResult.Valid -> Unit
            SessionCheckResult.Superseded -> return VisibleFilterResult.Superseded
            is SessionCheckResult.Failed -> return VisibleFilterResult.SessionReadFailed(check.message)
        }
        if (hiddenContext.hiddenIds.isEmpty()) return VisibleFilterResult.Filtered(suggestions)
        val unresolvedIds = linkedSetOf<MediaId>()
        for (suggestion in suggestions) {
            unresolvedSuggestionMediaId(suggestion, hiddenContext.knownLibraryIds)?.let { unresolvedIds += it }
        }
        val resolvedById = when (val batch = resolveBatch(unresolvedIds)) {
            BatchAttributionResolution.Superseded -> return VisibleFilterResult.Superseded
            is BatchAttributionResolution.Resolved -> batch.entries
        }
        when (val check = checkSession(originSession)) {
            SessionCheckResult.Valid -> Unit
            SessionCheckResult.Superseded -> return VisibleFilterResult.Superseded
            is SessionCheckResult.Failed -> return VisibleFilterResult.SessionReadFailed(check.message)
        }
        return VisibleFilterResult.Filtered(
            suggestions.filter { suggestion ->
                val resolved = resolvedSuggestionLibraryId(suggestion, hiddenContext.knownLibraryIds, resolvedById)
                resolved == null || resolved !in hiddenContext.hiddenIds
            },
        )
    }

    private sealed interface HiddenLibraryContextResolution {
        data object SkipFiltering : HiddenLibraryContextResolution
        data object Superseded : HiddenLibraryContextResolution
        data class Ready(
            val hiddenIds: Set<LibraryId>,
            val knownLibraryIds: Set<LibraryId>,
        ) : HiddenLibraryContextResolution
    }

    private sealed interface BatchAttributionResolution {
        data object Superseded : BatchAttributionResolution
        data class Resolved(val entries: Map<MediaId, DomainResult<LibraryId?>>) : BatchAttributionResolution
    }

    private sealed interface VisibleFilterResult<out T> {
        data object Superseded : VisibleFilterResult<Nothing>
        data class SessionReadFailed(val message: String) : VisibleFilterResult<Nothing>
        data class Filtered<T>(val items: List<T>) : VisibleFilterResult<T>
    }

    private suspend fun loadHiddenLibraryContext(): HiddenLibraryContextResolution {
        val preference = when (val result = categoryPreferenceRepo.get(serverId)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return if (result.error.isSuperseded) {
                HiddenLibraryContextResolution.Superseded
            } else {
                HiddenLibraryContextResolution.SkipFiltering
            }
        }
        val libraries = when (val result = mediaRepo.libraries(LibraryQuery(serverId))) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return if (result.error.isSuperseded) {
                HiddenLibraryContextResolution.Superseded
            } else {
                HiddenLibraryContextResolution.SkipFiltering
            }
        }
        val reconciled = preference.reconcile(libraries)
        val hiddenIds = reconciled.preference.entries
            .filterNot { it.visible }
            .mapTo(mutableSetOf()) { it.libraryId }
        val knownLibraryIds = libraries.mapTo(mutableSetOf()) { it.id }
        return HiddenLibraryContextResolution.Ready(
            hiddenIds = hiddenIds,
            knownLibraryIds = knownLibraryIds,
        )
    }

    private suspend fun resolveBatch(
        unresolvedIds: Set<MediaId>,
    ): BatchAttributionResolution {
        if (unresolvedIds.isEmpty()) return BatchAttributionResolution.Resolved(emptyMap())
        val batch = when (val result = mediaRepo.resolveItemLibraryIds(serverId, unresolvedIds)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return if (result.error.isSuperseded) {
                BatchAttributionResolution.Superseded
            } else {
                BatchAttributionResolution.Resolved(emptyMap())
            }
        }
        if (batch.values.any { it is DomainResult.Failure && it.error.isSuperseded }) {
            return BatchAttributionResolution.Superseded
        }
        return BatchAttributionResolution.Resolved(batch)
    }

    private fun unresolvedMediaId(
        item: MediaItem,
        knownLibraryIds: Set<LibraryId>,
    ): MediaId? {
        val own = item.libraryId
        if (own != null && own in knownLibraryIds) return null
        return when (item.type) {
            MediaType.Episode -> item.seriesRef?.mediaId
            else -> item.ref.mediaId
        }
    }

    private fun resolvedTopLevelLibraryId(
        item: MediaItem,
        knownLibraryIds: Set<LibraryId>,
        resolvedById: Map<MediaId, DomainResult<LibraryId?>>,
    ): LibraryId? {
        val own = item.libraryId
        if (own != null && own in knownLibraryIds) return own
        val idToResolve = when (item.type) {
            MediaType.Episode -> item.seriesRef?.mediaId ?: return null
            else -> item.ref.mediaId
        }
        return when (val result = resolvedById[idToResolve]) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure, null -> null
        }
    }

    private fun unresolvedSuggestionMediaId(
        suggestion: SearchSuggestion,
        knownLibraryIds: Set<LibraryId>,
    ): MediaId? {
        val own = suggestion.libraryId
        if (own != null && own in knownLibraryIds) return null
        return suggestion.mediaId
    }

    private fun resolvedSuggestionLibraryId(
        suggestion: SearchSuggestion,
        knownLibraryIds: Set<LibraryId>,
        resolvedById: Map<MediaId, DomainResult<LibraryId?>>,
    ): LibraryId? {
        val own = suggestion.libraryId
        if (own != null && own in knownLibraryIds) return own
        val mediaId = suggestion.mediaId ?: return null
        return when (val result = resolvedById[mediaId]) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure, null -> null
        }
    }

    private companion object {
        const val searchDisplayStyleKey = "search.results.displayStyle"
    }
}

sealed interface SearchUiState {
    val query: String
    val options: SearchOptions
    val displayStyle: SearchDisplayStyle
    val suggestions: SearchSuggestionUiState

    data class Idle(
        override val query: String = "",
        override val options: SearchOptions = SearchOptions(),
        override val displayStyle: SearchDisplayStyle = SearchDisplayStyle.List,
        override val suggestions: SearchSuggestionUiState = SearchSuggestionUiState.Loading,
    ) : SearchUiState

    data class Loading(
        override val query: String,
        override val options: SearchOptions,
        override val displayStyle: SearchDisplayStyle,
        override val suggestions: SearchSuggestionUiState,
    ) : SearchUiState

    data class Content(
        override val query: String,
        override val options: SearchOptions,
        val rawResults: List<SearchResult>,
        val filterOptions: SearchFilterOptionsUiState = SearchFilterOptionsUiState.Loading,
        val filter: SearchFilterState = SearchFilterState(),
        val sortOption: SearchSortOption = SearchSortOption.Relevance,
        val sortDirection: SearchSortDirection = SearchSortDirection.Ascending,
        override val displayStyle: SearchDisplayStyle = SearchDisplayStyle.List,
        override val suggestions: SearchSuggestionUiState = SearchSuggestionUiState.Loading,
        val isRefreshing: Boolean = false,
    ) : SearchUiState

    data class Empty(
        override val query: String,
        override val options: SearchOptions,
        override val displayStyle: SearchDisplayStyle,
        override val suggestions: SearchSuggestionUiState,
    ) : SearchUiState

    data class Error(
        override val query: String,
        override val options: SearchOptions,
        override val displayStyle: SearchDisplayStyle,
        override val suggestions: SearchSuggestionUiState,
        val message: String,
        val messageText: UiText? = null,
    ) : SearchUiState
}

sealed interface SearchSuggestionUiState {
    data object Loading : SearchSuggestionUiState
    data class Content(val suggestions: List<String>) : SearchSuggestionUiState
    data class Error(
        val message: String,
        val messageText: UiText? = null,
    ) : SearchSuggestionUiState
}

sealed interface SearchFilterOptionsUiState {
    data object Loading : SearchFilterOptionsUiState
    data class Content(val options: AvailableSearchFilters) : SearchFilterOptionsUiState
    data class Error(val message: String) : SearchFilterOptionsUiState
}

data class SearchOptions(
    val includeMovies: Boolean = true,
    val includeSeries: Boolean = true,
    val includeActors: Boolean = false,
) {
    fun withOption(option: SearchScopeOption, checked: Boolean): SearchOptions? {
        val next = when (option) {
            SearchScopeOption.Movies -> copy(includeMovies = checked)
            SearchScopeOption.Series -> copy(includeSeries = checked)
            SearchScopeOption.Actors -> copy(includeActors = checked)
        }
        return next.takeIf { it.includeMovies || it.includeSeries || it.includeActors }
    }
}

enum class SearchScopeOption { Movies, Series, Actors }

data class SearchFilterState(
    val selectedTypes: Set<SearchResultType> = SearchResultType.values().toSet(),
    val selectedGenres: Set<String> = emptySet(),
    val selectedTags: Set<String> = emptySet(),
    val selectedYears: Set<Int> = emptySet(),
    val selectedYearDecades: Set<Int> = emptySet(),
    val selectedRatings: Set<String> = emptySet(),
    val playback: SearchPlaybackFilter = SearchPlaybackFilter.All,
    val favoriteOnly: Boolean = false,
)

enum class SearchResultType { Movie, Series, Actor }

enum class SearchPlaybackFilter { All, Unwatched, InProgress, Watched }

enum class SearchSortOption { Relevance, Title, Year, Playback }

enum class SearchSortDirection { Ascending, Descending }

enum class SearchDisplayStyle(val storageValue: String) {
    List("list"),
    PosterGrid("poster_grid"),
    BackdropCards("backdrop_cards"),
    BannerCards("banner_cards");

    companion object {
        fun fromStorageValue(value: String): SearchDisplayStyle? = values().firstOrNull { it.storageValue == value }
    }
}

@Composable
private fun SearchScreen(
    state: SearchUiState,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onRetry: () -> Unit,
    onSuggestionClick: (String) -> Unit,
    onOptionChange: (SearchScopeOption, Boolean) -> Unit,
    onFilterChange: (SearchFilterState) -> Unit,
    onSortChange: (SearchSortOption, SearchSortDirection) -> Unit,
    onDisplayStyleChange: (SearchDisplayStyle) -> Unit,
    onResetResultPreferences: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    val strings = searchStrings()
    Column(modifier = Modifier.fillMaxSize()) {
        SearchHeader(
            query = state.query,
            options = state.options,
            strings = strings,
            onQueryChange = onQueryChange,
            onSearch = onSearch,
            onOptionChange = onOptionChange,
        )

        when (state) {
            is SearchUiState.Idle -> SearchIdle(
                suggestions = state.suggestions,
                strings = strings,
                onSuggestionClick = onSuggestionClick,
                onRetry = onRetry,
            )
            is SearchUiState.Loading -> LoadingState(message = strings.loading)
            is SearchUiState.Content -> SearchResults(
                state = state,
                strings = strings,
                onFilterChange = onFilterChange,
                onSortChange = onSortChange,
                onDisplayStyleChange = onDisplayStyleChange,
                onResetResultPreferences = onResetResultPreferences,
                onMediaClick = onMediaClick,
                onPersonClick = onPersonClick,
            )
            is SearchUiState.Empty -> SearchEmpty(query = state.query, strings = strings)
            is SearchUiState.Error -> ErrorState(message = state.messageText?.asString() ?: state.message, onRetry = onRetry)
        }
    }
}

// internal：聚合搜索页（AggregateSearchRoute）复用同一搜索头（关键词输入 + 电影/剧集/演员范围切换），
// 避免与单服务器搜索分叉出两套输入区（ADR-0042 §4）。
@Composable
internal fun SearchHeader(
    query: String,
    options: SearchOptions,
    strings: SearchStrings,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onOptionChange: (SearchScopeOption, Boolean) -> Unit,
) {
    Column(
        modifier = Modifier.padding(horizontal = spacingL, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        Text(
            text = strings.title,
            style = MaterialTheme.typography.headlineMedium,
        )
        YanamixTextField(
            value = query,
            onValueChange = onQueryChange,
            label = strings.keyword,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = { onSearch() },
                onDone = { onSearch() },
            ),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(spacingS),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            SearchScopeButton(
                title = strings.movies,
                selected = options.includeMovies,
                onClick = { onOptionChange(SearchScopeOption.Movies, !options.includeMovies) },
            )
            SearchScopeButton(
                title = strings.series,
                selected = options.includeSeries,
                onClick = { onOptionChange(SearchScopeOption.Series, !options.includeSeries) },
            )
            SearchScopeButton(
                title = strings.actors,
                selected = options.includeActors,
                onClick = { onOptionChange(SearchScopeOption.Actors, !options.includeActors) },
            )
        }
    }
}

@Composable
private fun SearchScopeButton(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isUnselectedHover = isHovered && !selected

    YanamixActionSurface(
        onClick = onClick,
        contentDescription = title,
        shape = RoundedCornerShape(100.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else if (isUnselectedHover) {
            MaterialTheme.colorScheme.focusHighlight
        } else {
            MaterialTheme.colorScheme.surface
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        border = if (selected || isUnselectedHover) {
            null
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        },
        contentPadding = PaddingValues(horizontal = spacingL, vertical = spacingS),
        interactionSource = interactionSource,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun SearchIdle(
    suggestions: SearchSuggestionUiState,
    strings: SearchStrings,
    onSuggestionClick: (String) -> Unit,
    onRetry: () -> Unit,
) {
    when (suggestions) {
        SearchSuggestionUiState.Loading -> LoadingState(message = strings.loadingSuggestions)
        is SearchSuggestionUiState.Error -> ErrorState(message = suggestions.messageText?.asString() ?: suggestions.message, onRetry = onRetry)
        is SearchSuggestionUiState.Content -> {
            if (suggestions.suggestions.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = strings.idle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                SearchSuggestionGrid(
                    suggestions = suggestions.suggestions,
                    onSuggestionClick = onSuggestionClick,
                )
            }
        }
    }
}

@Composable
private fun SearchSuggestionGrid(
    suggestions: List<String>,
    onSuggestionClick: (String) -> Unit,
) {
    val windowSizeClass = LocalWindowSizeClass.current

    // settledSizeClass: 窗口拖动期间保持旧值，拖动停止后才更新，
    // 使尺寸（padding/fontSize/spacing）在拖动期间保持旧值，停止后一次性动画过渡。
    var settledSizeClass by remember { mutableStateOf(windowSizeClass) }

    val chipTextStyle = when (settledSizeClass) {
        WindowSizeClass.Compact -> MaterialTheme.typography.bodyLarge
        WindowSizeClass.Medium -> MaterialTheme.typography.titleSmall
        WindowSizeClass.Expanded -> MaterialTheme.typography.titleMedium
    }
    val targetFontSp = chipTextStyle.fontSize.value
    val animatedFontSp by animateFloatAsState(targetValue = targetFontSp, label = "chipFontSize")
    val animatedTextStyle = chipTextStyle.copy(fontSize = animatedFontSp.sp)

    val targetPadHorizontal = when (settledSizeClass) {
        WindowSizeClass.Compact -> spacingM
        WindowSizeClass.Medium -> spacingL
        WindowSizeClass.Expanded -> 24.dp
    }
    val targetPadVertical = when (settledSizeClass) {
        WindowSizeClass.Compact -> spacingS
        WindowSizeClass.Medium -> spacingM
        WindowSizeClass.Expanded -> spacingM
    }
    val animatedPadHorizontal by animateDpAsState(targetValue = targetPadHorizontal, label = "chipPadH")
    val animatedPadVertical by animateDpAsState(targetValue = targetPadVertical, label = "chipPadV")
    val animatedContentPadding = PaddingValues(
        horizontal = animatedPadHorizontal,
        vertical = animatedPadVertical,
    )

    val targetSpacing = when (settledSizeClass) {
        WindowSizeClass.Compact -> spacingS
        WindowSizeClass.Medium -> spacingS
        WindowSizeClass.Expanded -> spacingM
    }
    val animatedSpacing by animateDpAsState(targetValue = targetSpacing, label = "chipSpacing")

    // 位置动画进度：0f = 旧位置，1f = 新位置。
    // 窗口拖动期间冻结为 0f（渲染旧位置），拖动停止后 animateTo(1f) 滑到新位置。
    val placementProgress = remember { Animatable(1f) }

    // 缓存上一次布局的气泡位置（key=suggestion 文本），用于动画起点。
    val oldPositions = remember { mutableMapOf<String, IntOffset>() }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = spacingL, vertical = spacingM),
    ) {
        val currentWidth = maxWidth

        // settledWidth: Layout 实际使用的布局宽度。拖动期间保持旧值，
        // 拖动停止 150ms 后才更新为新宽度。
        // 这样拖动期间 Layout 始终用旧宽度计算位置，气泡自然冻结在旧位置，
        // 无需 widthChanged 标志或 snapTo 抢帧——因为布局宽度根本没变，newPositions 不会变。
        // 150ms 是 UI debounce 阈值：短到用户感知不到延迟，长到能跳过拖动过程中的连续帧。
        var settledWidth by remember { mutableStateOf(currentWidth) }

        LaunchedEffect(currentWidth) {
            placementProgress.snapTo(0f)
            kotlinx.coroutines.delay(150)
            settledWidth = currentWidth
            settledSizeClass = windowSizeClass
            placementProgress.animateTo(1f, spring())
        }

        AnimatedFlowSuggestionLayout(
            suggestions = suggestions,
            availableWidth = settledWidth,
            spacing = animatedSpacing,
            animatedTextStyle = animatedTextStyle,
            animatedContentPadding = animatedContentPadding,
            placementProgress = placementProgress.value,
            oldPositions = oldPositions,
            onSuggestionClick = onSuggestionClick,
        )
    }
}

@Composable
private fun AnimatedFlowSuggestionLayout(
    suggestions: List<String>,
    availableWidth: androidx.compose.ui.unit.Dp,
    spacing: androidx.compose.ui.unit.Dp,
    animatedTextStyle: androidx.compose.ui.text.TextStyle,
    animatedContentPadding: PaddingValues,
    placementProgress: Float,
    oldPositions: MutableMap<String, IntOffset>,
    onSuggestionClick: (String) -> Unit,
) {
    val content = @Composable {
        suggestions.forEach { suggestion ->
            YanamixActionSurface(
                onClick = { onSuggestionClick(suggestion) },
                contentDescription = suggestion,
                shape = RoundedCornerShape(100.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                contentPadding = animatedContentPadding,
            ) {
                Text(
                    text = suggestion,
                    style = animatedTextStyle,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }

    androidx.compose.ui.layout.Layout(
        content = content,
        modifier = Modifier.fillMaxWidth(),
    ) { measurables, constraints ->
        // widthPx: flow 布局计算用的宽度（settledWidth，拖动期间为旧值）。
        // containerWidthPx: layout() 上报给父布局的宽度（fillMaxWidth 约束值）。
        // 两者在拖动期间可能不同——containerWidthPx 跟随实时容器宽度，widthPx 保持旧值，
        // 使气泡位置在拖动期间冻结，停止后随 settledWidth 更新一次性动画过渡。
        val widthPx = availableWidth.roundToPx()
        val containerWidthPx = if (constraints.maxWidth == Constraints.Infinity) widthPx else constraints.maxWidth
        val spacingPx = spacing.roundToPx()
        val placeables = measurables.map {
            it.measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
        }

        // 计算 flow 布局目标位置（居中对齐每行）
        data class ItemPlacement(val x: Int, val y: Int)
        val newPositions = mutableListOf<ItemPlacement>()
        var currentX = 0
        var currentY = 0
        var rowStartIndex = 0
        var rowWidth = 0

        for (i in placeables.indices) {
            val w = placeables[i].width
            if (currentX > 0 && currentX + w > widthPx) {
                // 居中当前行
                val offset = ((widthPx - rowWidth) / 2).coerceAtLeast(0)
                for (j in rowStartIndex until i) {
                    val old = newPositions[j]
                    newPositions[j] = old.copy(x = old.x + offset)
                }
                currentX = 0
                currentY += placeables[i].height + spacingPx
                rowStartIndex = i
                rowWidth = 0
            }
            newPositions.add(ItemPlacement(currentX, currentY))
            currentX += w + spacingPx
            rowWidth += w + if (i > rowStartIndex) spacingPx else 0
        }
        // 居中最后一行
        if (rowStartIndex < placeables.size) {
            val offset = ((widthPx - rowWidth) / 2).coerceAtLeast(0)
            for (j in rowStartIndex until placeables.size) {
                val old = newPositions[j]
                newPositions[j] = old.copy(x = old.x + offset)
            }
        }

        val totalHeight = if (placeables.isEmpty()) {
            0
        } else {
            currentY + placeables.last().height
        }

        // 记录新位置到缓存（供下次动画起点用）
        if (placementProgress >= 1f) {
            suggestions.forEachIndexed { i, suggestion ->
                oldPositions[suggestion] = IntOffset(newPositions[i].x, newPositions[i].y)
            }
        }

        layout(containerWidthPx, totalHeight) {
            val progress = placementProgress
            suggestions.forEachIndexed { i, suggestion ->
                val new = newPositions[i]
                val old = oldPositions[suggestion] ?: IntOffset(new.x, new.y)
                val interpolatedX = (old.x + (new.x - old.x) * progress).roundToInt()
                val interpolatedY = (old.y + (new.y - old.y) * progress).roundToInt()
                placeables[i].place(interpolatedX, interpolatedY)
            }
        }
    }
}

@Composable
private fun SearchEmpty(query: String, strings: SearchStrings) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = strings.empty(query),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchResults(
    state: SearchUiState.Content,
    strings: SearchStrings,
    onFilterChange: (SearchFilterState) -> Unit,
    onSortChange: (SearchSortOption, SearchSortDirection) -> Unit,
    onDisplayStyleChange: (SearchDisplayStyle) -> Unit,
    onResetResultPreferences: () -> Unit,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    var openSheet by remember { mutableStateOf<SearchSheet?>(null) }
    val displayResults = applySearchResultView(
        results = state.rawResults,
        filter = state.filter,
        sortOption = state.sortOption,
        sortDirection = state.sortDirection,
    )
    Column(modifier = Modifier.fillMaxSize()) {
        SearchResultToolbar(
            strings = strings,
            resultCount = displayResults.size,
            onFilterClick = { openSheet = SearchSheet.Filter },
            onSortClick = { openSheet = SearchSheet.Sort },
            onDisplayClick = { openSheet = SearchSheet.Display },
        )
        if (displayResults.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = strings.filteredEmpty,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            SearchResultList(
                results = displayResults,
                displayStyle = state.displayStyle,
                strings = strings,
                onMediaClick = onMediaClick,
                onPersonClick = onPersonClick,
            )
        }
    }

    when (openSheet) {
        SearchSheet.Filter -> YanamixModalSheet(onDismissRequest = { openSheet = null }) {
            FilterSheet(
                filter = state.filter,
                options = state.filterOptions,
                strings = strings,
                onApply = onFilterChange,
                onConfirm = { openSheet = null },
            )
        }
        SearchSheet.Sort -> YanamixModalSheet(onDismissRequest = { openSheet = null }) {
            SortSheet(
                sortOption = state.sortOption,
                sortDirection = state.sortDirection,
                strings = strings,
                onSortChange = onSortChange,
            )
        }
        SearchSheet.Display -> YanamixModalSheet(onDismissRequest = { openSheet = null }) {
            DisplaySheet(
                displayStyle = state.displayStyle,
                strings = strings,
                onDisplayStyleChange = onDisplayStyleChange,
            )
        }
        null -> Unit
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchResultToolbar(
    strings: SearchStrings,
    resultCount: Int,
    onFilterClick: () -> Unit,
    onSortClick: () -> Unit,
    onDisplayClick: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = spacingL, vertical = spacingS),
        horizontalArrangement = Arrangement.spacedBy(spacingS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = strings.resultCount(resultCount),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        YanamixIconButton(onClick = onFilterClick, contentDescription = strings.filter) {
            Icon(Icons.Filled.FilterList, contentDescription = null)
        }
        YanamixIconButton(onClick = onSortClick, contentDescription = strings.sort) {
            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null)
        }
        YanamixIconButton(onClick = onDisplayClick, contentDescription = strings.display) {
            Icon(Icons.Filled.ViewAgenda, contentDescription = null)
        }
    }
}

@Composable
private fun SearchResultList(
    results: List<SearchResult>,
    displayStyle: SearchDisplayStyle,
    strings: SearchStrings,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    when (displayStyle) {
        SearchDisplayStyle.List -> YanamixList(verticalArrangement = Arrangement.spacedBy(spacingS)) {
            items(results.size, key = { results[it].stableKey() }) { index ->
                SearchResultRow(result = results[index], strings = strings, onMediaClick = onMediaClick, onPersonClick = onPersonClick)
            }
        }
        // 海报网格：直接复用媒体库 [LibraryMediaPosterCard]。
        SearchDisplayStyle.PosterGrid -> YanamixMediaGrid(
            minCellWidth = LibraryMediaPosterCardMinCellWidth,
            modifier = Modifier.fillMaxSize(),
        ) {
            items(results, key = { it.stableKey() }) { result ->
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    SearchLibraryPosterCard(
                        result = result,
                        strings = strings,
                        onMediaClick = onMediaClick,
                        onPersonClick = onPersonClick,
                    )
                }
            }
        }
        SearchDisplayStyle.BackdropCards -> YanamixMediaGrid(minCellWidth = 280.dp, modifier = Modifier.fillMaxSize()) {
            items(results, key = { it.stableKey() }) { result ->
                SearchLandscapeCard(
                    result = result,
                    displayStyle = displayStyle,
                    strings = strings,
                    onMediaClick = onMediaClick,
                    onPersonClick = onPersonClick,
                )
            }
        }
        SearchDisplayStyle.BannerCards -> YanamixMediaGrid(minCellWidth = 360.dp, modifier = Modifier.fillMaxSize()) {
            items(results, key = { it.stableKey() }) { result ->
                SearchLandscapeCard(
                    result = result,
                    displayStyle = displayStyle,
                    strings = strings,
                    onMediaClick = onMediaClick,
                    onPersonClick = onPersonClick,
                )
            }
        }
    }
}

@Composable
private fun SearchResultRow(
    result: SearchResult,
    strings: SearchStrings,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    YanamixHighlightableCard(
        onClick = { result.open(onMediaClick, onPersonClick) },
        modifier = Modifier.fillMaxWidth(),
        contentDescription = result.title(),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(cardHighlightPadding),
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "rowImageScale",
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // List 样式同样渲染角标：集数仅剧集（电影不传），评分有即显示；Person 无 item 故两值均 null。
            val mediaItem = (result as? SearchResult.Media)?.item
            // 只要图不要题注：标题/副标题由右侧列承载，用 MediaPoster 会让同一标题在行内重复出现。
            MediaPosterImage(
                images = result.images(),
                contentDescription = result.title(),
                imageScale = imageScale,
                episodeCount = mediaItem?.episodeCountIfSeries(),
                communityRating = mediaItem?.communityRating,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = result.title(),
                    style = MaterialTheme.typography.titleMedium,
                    // 卡片主标题统一加重字重，与下方 bodySmall 低强调副标题拉开层级（见 cardTitleFontWeight）。
                    fontWeight = cardTitleFontWeight,
                )
                Text(
                    text = result.subtitle(strings),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 搜索海报格：媒体项走 [LibraryMediaPosterCard]；演员同组件，副标题为演员标签。 */
@Composable
private fun SearchLibraryPosterCard(
    result: SearchResult,
    strings: SearchStrings,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    when (result) {
        is SearchResult.Media -> LibraryMediaPosterCard(
            media = result.item,
            onClick = { result.open(onMediaClick, onPersonClick) },
        )
        is SearchResult.Person -> LibraryMediaPosterCard(
            title = result.person.name,
            images = result.person.images,
            subtitle = strings.actorResult,
            onClick = { result.open(onMediaClick, onPersonClick) },
        )
    }
}

@Composable
private fun SearchLandscapeCard(
    result: SearchResult,
    displayStyle: SearchDisplayStyle,
    strings: SearchStrings,
    onMediaClick: (MediaRef) -> Unit,
    onPersonClick: (PersonRef) -> Unit,
) {
    val aspectRatio = if (displayStyle == SearchDisplayStyle.BannerCards) 4f else 16f / 9f
    val imageUrl = when (displayStyle) {
        SearchDisplayStyle.BannerCards -> result.imageUrl(MediaImageKind.Banner)
        else -> result.imageUrl(MediaImageKind.Backdrop)
            ?: result.imageUrl(MediaImageKind.Thumbnail)
            ?: result.imageUrl(MediaImageKind.Primary)
    }
    YanamixHighlightableCard(
        onClick = { result.open(onMediaClick, onPersonClick) },
        modifier = Modifier.fillMaxWidth(),
        contentDescription = result.title(),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(cardHighlightPadding),
    ) {
        val isHighlighted = LocalCardHighlighted.current
        val imageScale by animateFloatAsState(
            targetValue = if (isHighlighted) 1.06f else 1f,
            animationSpec = spring(),
            label = "landscapeImageScale",
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspectRatio)
                    .graphicsLayer {
                        scaleX = imageScale
                        scaleY = imageScale
                        shape = RoundedCornerShape(cornerRadiusM)
                        clip = true
                        // 离屏合成只在缩放态挂，见 MediaPoster 同处说明与 ADR-0030 v1.13。
                        compositingStrategy = if (imageScale != 1f) {
                            CompositingStrategy.Offscreen
                        } else {
                            CompositingStrategy.Auto
                        }
                    }
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (imageUrl != null) {
                    AsyncMediaImage(
                        url = imageUrl,
                        contentDescription = result.title(),
                        modifier = Modifier.matchParentSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                // 四种样式（含横幅 BannerCards）统一加角标：集数仅剧集，评分有即显示。
                posterBadges(result)
            }
            SearchResultCaption(result = result, strings = strings)
        }
    }
}

@Composable
private fun SearchResultCaption(
    result: SearchResult,
    strings: SearchStrings,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(top = spacingXS),
    ) {
        Text(
            text = result.title(),
            style = MaterialTheme.typography.titleSmall,
            // 卡片主标题统一加重字重：横版 / 横幅卡与海报格切换显示样式时字重不应跳变（见 cardTitleFontWeight）。
            fontWeight = cardTitleFontWeight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = result.subtitle(strings),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun FilterSheet(
    filter: SearchFilterState,
    options: SearchFilterOptionsUiState,
    strings: SearchStrings,
    onApply: (SearchFilterState) -> Unit,
    onConfirm: () -> Unit,
) {
    var draftFilter by remember(filter) { mutableStateOf(filter) }
    var activePicker by remember { mutableStateOf<SearchFilterPicker?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = spacingL),
        verticalArrangement = Arrangement.spacedBy(spacingS),
    ) {
        FilterSheetHeader(
            strings = strings,
            onReset = { draftFilter = SearchFilterState() },
            onConfirm = {
                onApply(draftFilter)
                onConfirm()
            },
        )
        PlaybackStatusField(
            playback = draftFilter.playback,
            strings = strings,
            onPlaybackChange = { playback -> draftFilter = draftFilter.copy(playback = playback) },
        )
        FavoriteOnlyRow(
            checked = draftFilter.favoriteOnly,
            strings = strings,
            onCheckedChange = { checked -> draftFilter = draftFilter.copy(favoriteOnly = checked) },
        )
        when (options) {
            SearchFilterOptionsUiState.Loading -> Text(
                text = strings.loadingFilterOptions,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = spacingL, vertical = spacingM),
            )
            is SearchFilterOptionsUiState.Error -> Text(
                text = options.message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = spacingL, vertical = spacingM),
            )
            is SearchFilterOptionsUiState.Content -> {
                val available = options.options
                FilterPickerRow(
                    title = strings.type,
                    selectedLabels = available.genres.filter { it in draftFilter.selectedGenres },
                    onClick = { activePicker = SearchFilterPicker.Type },
                )
                FilterPickerRow(
                    title = strings.tags,
                    selectedLabels = available.tags.filter { it in draftFilter.selectedTags },
                    onClick = { activePicker = SearchFilterPicker.Tags },
                )
                FilterPickerRow(
                    title = strings.years,
                    selectedLabels = available.yearDecades
                        .filter { it in draftFilter.selectedYearDecades }
                        .map { strings.decadeLabel(it) } +
                        available.years
                            .filter { it in draftFilter.selectedYears }
                            .map { it.toString() },
                    onClick = { activePicker = SearchFilterPicker.Years },
                )
                FilterPickerRow(
                    title = strings.officialRating,
                    selectedLabels = available.ratings.filter { it in draftFilter.selectedRatings },
                    onClick = { activePicker = SearchFilterPicker.Ratings },
                )
                when (activePicker) {
                    SearchFilterPicker.Type -> FilterMultiSelectDialog(
                        title = strings.type,
                        items = available.genres,
                        selectedItems = draftFilter.selectedGenres,
                        itemLabel = { it },
                        strings = strings,
                        onSelectionChange = { selected -> draftFilter = draftFilter.copy(selectedGenres = selected) },
                        onDismiss = { activePicker = null },
                    )
                    SearchFilterPicker.Tags -> FilterMultiSelectDialog(
                        title = strings.tags,
                        items = available.tags,
                        selectedItems = draftFilter.selectedTags,
                        itemLabel = { it },
                        strings = strings,
                        onSelectionChange = { selected -> draftFilter = draftFilter.copy(selectedTags = selected) },
                        onDismiss = { activePicker = null },
                    )
                    SearchFilterPicker.Years -> YearFilterMultiSelectDialog(
                        title = strings.years,
                        decades = available.yearDecades,
                        years = available.years,
                        selectedDecades = draftFilter.selectedYearDecades,
                        selectedYears = draftFilter.selectedYears,
                        strings = strings,
                        onDecadeSelectionChange = { selected ->
                            draftFilter = draftFilter.copy(selectedYearDecades = selected)
                        },
                        onYearSelectionChange = { selected ->
                            draftFilter = draftFilter.copy(selectedYears = selected)
                        },
                        onDismiss = { activePicker = null },
                    )
                    SearchFilterPicker.Ratings -> FilterMultiSelectDialog(
                        title = strings.officialRating,
                        items = available.ratings,
                        selectedItems = draftFilter.selectedRatings,
                        itemLabel = { it },
                        strings = strings,
                        onSelectionChange = { selected -> draftFilter = draftFilter.copy(selectedRatings = selected) },
                        onDismiss = { activePicker = null },
                    )
                    null -> Unit
                }
            }
        }
    }
}

@Composable
private fun FilterSheetHeader(
    strings: SearchStrings,
    onReset: () -> Unit,
    onConfirm: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = spacingL, vertical = spacingS),
        horizontalArrangement = Arrangement.spacedBy(spacingS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = strings.filter,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f),
        )
        YanamixTextButton(text = strings.resetDefaults, onClick = onReset)
        YanamixButton(text = strings.confirm, onClick = onConfirm)
    }
}

@Composable
private fun PlaybackStatusField(
    playback: SearchPlaybackFilter,
    strings: SearchStrings,
    onPlaybackChange: (SearchPlaybackFilter) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = Modifier.fillMaxWidth().padding(horizontal = spacingL)) {
        Column(verticalArrangement = Arrangement.spacedBy(spacingXS)) {
            Text(
                text = strings.playbackStatus,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            YanamixActionSurface(
                onClick = { expanded = true },
                modifier = Modifier.fillMaxWidth(),
                contentDescription = strings.playbackStatus,
                shape = RoundedCornerShape(cornerRadiusM),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                color = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                contentPadding = PaddingValues(horizontal = spacingM, vertical = spacingM),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = strings.playbackFieldValue(playback),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(imageVector = Icons.Filled.ArrowDropDown, contentDescription = null)
                }
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            SearchPlaybackFilter.values().forEach { item ->
                DropdownMenuItem(
                    text = { Text(strings.playbackFieldValue(item)) },
                    onClick = {
                        onPlaybackChange(item)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun FavoriteOnlyRow(
    checked: Boolean,
    strings: SearchStrings,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = spacingL, vertical = spacingS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = strings.favoriteOnly,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterPickerRow(
    title: String,
    selectedLabels: List<String>,
    onClick: () -> Unit,
) {
    YanamixActionSurface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        contentDescription = title,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentPadding = PaddingValues(horizontal = spacingL, vertical = spacingM),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(spacingS)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Filled.Add,
                    contentDescription = null,
                )
            }
            if (selectedLabels.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacingS),
                    verticalArrangement = Arrangement.spacedBy(spacingS),
                ) {
                    selectedLabels.forEach { label ->
                        SelectedFilterChip(label)
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectedFilterChip(label: String) {
    Box(
        modifier = Modifier
            .background(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(100.dp),
            )
            .padding(horizontal = spacingM, vertical = spacingXS),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun YearFilterMultiSelectDialog(
    title: String,
    decades: List<Int>,
    years: List<Int>,
    selectedDecades: Set<Int>,
    selectedYears: Set<Int>,
    strings: SearchStrings,
    onDecadeSelectionChange: (Set<Int>) -> Unit,
    onYearSelectionChange: (Set<Int>) -> Unit,
    onDismiss: () -> Unit,
) {
    YanamixDialog(
        title = title,
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(primaryText = strings.confirm, onPrimaryClick = onDismiss)
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            SheetSectionTitle(strings.decades)
            decades.forEach { decade ->
                YanamixCheckboxRow(
                    title = strings.decadeLabel(decade),
                    checked = decade in selectedDecades,
                    onCheckedChange = { checked -> onDecadeSelectionChange(selectedDecades.toggle(decade, checked)) },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }
            SheetSectionTitle(strings.years)
            years.forEach { year ->
                YanamixCheckboxRow(
                    title = year.toString(),
                    checked = year in selectedYears,
                    onCheckedChange = { checked -> onYearSelectionChange(selectedYears.toggle(year, checked)) },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }
        }
    }
}

@Composable
private fun <T> FilterMultiSelectDialog(
    title: String,
    items: List<T>,
    selectedItems: Set<T>,
    itemLabel: (T) -> String,
    strings: SearchStrings,
    onSelectionChange: (Set<T>) -> Unit,
    onDismiss: () -> Unit,
) {
    YanamixDialog(
        title = title,
        onDismissRequest = onDismiss,
        confirmButton = {
            YanamixDialogActions(primaryText = strings.confirm, onPrimaryClick = onDismiss)
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(spacingXS),
        ) {
            items.forEach { item ->
                YanamixCheckboxRow(
                    title = itemLabel(item),
                    checked = item in selectedItems,
                    onCheckedChange = { checked -> onSelectionChange(selectedItems.toggle(item, checked)) },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                )
            }
        }
    }
}

@Composable
private fun SortSheet(
    sortOption: SearchSortOption,
    sortDirection: SearchSortDirection,
    strings: SearchStrings,
    onSortChange: (SearchSortOption, SearchSortDirection) -> Unit,
) {
    SheetContent(title = strings.sort) {
        SearchSortOption.values().forEach { option ->
            YanamixSelectionRow(
                title = strings.sortLabel(option),
                selected = option == sortOption,
                onClick = { onSortChange(option, sortDirection) },
            )
        }
        SheetSectionTitle(strings.sortDirection)
        SearchSortDirection.values().forEach { direction ->
            YanamixSelectionRow(
                title = strings.directionLabel(direction),
                selected = direction == sortDirection,
                enabled = sortOption != SearchSortOption.Relevance && sortOption != SearchSortOption.Playback,
                onClick = { onSortChange(sortOption, direction) },
            )
        }
        Spacer(modifier = Modifier.height(spacingL))
    }
}

@Composable
private fun DisplaySheet(
    displayStyle: SearchDisplayStyle,
    strings: SearchStrings,
    onDisplayStyleChange: (SearchDisplayStyle) -> Unit,
) {
    SheetContent(title = strings.display) {
        SearchDisplayStyle.values().forEach { style ->
            YanamixSelectionRow(
                title = strings.displayStyleLabel(style),
                selected = style == displayStyle,
                onClick = { onDisplayStyleChange(style) },
            )
        }
        Spacer(modifier = Modifier.height(spacingL))
    }
}

@Composable
private fun SheetContent(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(spacingXS)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS),
        )
        content()
    }
}

@Composable
private fun SheetSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(horizontal = spacingL, vertical = spacingS),
    )
}

private enum class SearchSheet { Filter, Sort, Display }

private enum class SearchFilterPicker { Type, Tags, Years, Ratings }

data class AvailableSearchFilters(
    val types: List<SearchResultType>,
    val genres: List<String>,
    val tags: List<String>,
    val years: List<Int>,
    val yearDecades: List<Int>,
    val ratings: List<String>,
)

internal fun List<SearchResult>.availableFilters(): AvailableSearchFilters {
    val years = mapNotNull { (it as? SearchResult.Media)?.item?.productionYear }
        .distinct()
        .sortedDescending()
    return AvailableSearchFilters(
        types = map { it.resultType() }.distinct(),
        genres = mapNotNull { (it as? SearchResult.Media)?.item }
            .flatMap { it.genres }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted(),
        tags = mapNotNull { (it as? SearchResult.Media)?.item }
            .flatMap { it.tags }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted(),
        years = years,
        yearDecades = years.toYearDecades(),
        ratings = mapNotNull { (it as? SearchResult.Media)?.item?.contentRating?.takeIf { rating -> rating.isNotBlank() } }
            .distinct()
            .sorted(),
    )
}

internal fun SearchFilterOptions.toAvailableSearchFilters(options: SearchOptions): AvailableSearchFilters {
    val years = years.distinct().sortedDescending()
    return AvailableSearchFilters(
        types = mediaTypes.mapNotNull { type ->
            when (type) {
                MediaType.Movie -> SearchResultType.Movie
                MediaType.Series -> SearchResultType.Series
                else -> null
            }
        }.let { types -> if (options.includeActors) types + SearchResultType.Actor else types }.distinct(),
        genres = genres.filter { it.isNotBlank() }.distinct().sorted(),
        tags = tags.filter { it.isNotBlank() }.distinct().sorted(),
        years = years,
        yearDecades = years.toYearDecades(),
        ratings = officialRatings.filter { it.isNotBlank() }.distinct().sorted(),
    )
}

internal fun applySearchResultView(
    results: List<SearchResult>,
    filter: SearchFilterState,
    sortOption: SearchSortOption,
    sortDirection: SearchSortDirection,
): List<SearchResult> {
    val filtered = results.filter { result ->
        val media = (result as? SearchResult.Media)?.item
        result.resultType() in filter.selectedTypes &&
            (filter.selectedGenres.isEmpty() || media?.genres.orEmpty().any { it in filter.selectedGenres }) &&
            (filter.selectedTags.isEmpty() || media?.tags.orEmpty().any { it in filter.selectedTags }) &&
            media.matchesYearFilter(filter) &&
            (filter.selectedRatings.isEmpty() || media?.contentRating in filter.selectedRatings) &&
            (!filter.favoriteOnly || media?.isFavorite == true) &&
            result.matchesPlayback(filter.playback)
    }
    return when (sortOption) {
        SearchSortOption.Relevance -> filtered
        SearchSortOption.Title -> filtered.sortedWith(directionComparator(sortDirection) { it.title().lowercase() })
        SearchSortOption.Year -> filtered.sortedWith(directionComparator(sortDirection) { (it as? SearchResult.Media)?.item?.productionYear ?: 0 })
        SearchSortOption.Playback -> filtered.sortedBy { result ->
            when ((result as? SearchResult.Media)?.item?.watchedState?.status) {
                WatchStatus.InProgress -> 0
                WatchStatus.Unwatched, null -> 1
                WatchStatus.Watched -> 2
            }
        }
    }
}

private fun <T : Comparable<T>> directionComparator(
    direction: SearchSortDirection,
    selector: (SearchResult) -> T,
): Comparator<SearchResult> = Comparator { left, right ->
    val result = selector(left).compareTo(selector(right))
    if (direction == SearchSortDirection.Ascending) result else -result
}

private fun SearchResult.matchesPlayback(filter: SearchPlaybackFilter): Boolean {
    if (filter == SearchPlaybackFilter.All) return true
    val status = (this as? SearchResult.Media)?.item?.watchedState?.status ?: WatchStatus.Unwatched
    return when (filter) {
        SearchPlaybackFilter.All -> true
        SearchPlaybackFilter.Unwatched -> status == WatchStatus.Unwatched
        SearchPlaybackFilter.InProgress -> status == WatchStatus.InProgress
        SearchPlaybackFilter.Watched -> status == WatchStatus.Watched
    }
}

private fun MediaItem?.matchesYearFilter(filter: SearchFilterState): Boolean {
    if (filter.selectedYears.isEmpty() && filter.selectedYearDecades.isEmpty()) return true
    val year = this?.productionYear ?: return false
    return year in filter.selectedYears || year.toYearDecade() in filter.selectedYearDecades
}

private fun Iterable<Int>.toYearDecades(): List<Int> = map { it.toYearDecade() }
    .distinct()
    .sortedDescending()

private fun Int.toYearDecade(): Int = (this / 10) * 10

private fun <T> Set<T>.toggle(value: T, checked: Boolean): Set<T> =
    if (checked) this + value else this - value

private fun SearchResult.resultType(): SearchResultType = when (this) {
    is SearchResult.Media -> when (item.type) {
        MediaType.Movie -> SearchResultType.Movie
        MediaType.Series -> SearchResultType.Series
        else -> SearchResultType.Movie
    }
    is SearchResult.Person -> SearchResultType.Actor
}

private fun SearchResult.subtitle(strings: SearchStrings): String = when (this) {
    is SearchResult.Media -> {
        val typeName = strings.mediaTypeLabel(item.type)
        val yearLabel = item.searchYearRangeLabel(strings.ongoingPresent)
        yearLabel?.let { "$typeName · $it" } ?: typeName
    }
    is SearchResult.Person -> strings.actorResult
}

internal fun MediaItem.searchYearRangeLabel(ongoingPresent: String): String? =
    yearRangeLabel(ongoingPresent)

// 海报角标：集数仅剧集（电影不传），评分有即显示。Person 无角标。
@Composable
private fun BoxScope.posterBadges(result: SearchResult) {
    val item = (result as? SearchResult.Media)?.item ?: return
    MediaPosterBadges(
        episodeCount = item.episodeCountIfSeries(),
        communityRating = item.communityRating,
    )
}

private fun SearchUiState.withQuery(query: String): SearchUiState = when (this) {
    is SearchUiState.Content -> copy(query = query)
    is SearchUiState.Empty -> copy(query = query)
    is SearchUiState.Error -> copy(query = query)
    is SearchUiState.Loading -> copy(query = query)
    is SearchUiState.Idle -> copy(query = query)
}

private fun SearchUiState.withOptions(options: SearchOptions): SearchUiState = when (this) {
    is SearchUiState.Content -> copy(options = options)
    is SearchUiState.Empty -> copy(options = options)
    is SearchUiState.Error -> copy(options = options)
    is SearchUiState.Loading -> copy(options = options)
    is SearchUiState.Idle -> copy(options = options)
}

private fun SearchUiState.withDisplayStyle(displayStyle: SearchDisplayStyle): SearchUiState = when (this) {
    is SearchUiState.Content -> copy(displayStyle = displayStyle)
    is SearchUiState.Empty -> copy(displayStyle = displayStyle)
    is SearchUiState.Error -> copy(displayStyle = displayStyle)
    is SearchUiState.Loading -> copy(displayStyle = displayStyle)
    is SearchUiState.Idle -> copy(displayStyle = displayStyle)
}

private fun SearchUiState.withSuggestions(suggestions: SearchSuggestionUiState): SearchUiState = when (this) {
    is SearchUiState.Content -> copy(suggestions = suggestions)
    is SearchUiState.Empty -> copy(suggestions = suggestions)
    is SearchUiState.Error -> copy(suggestions = suggestions)
    is SearchUiState.Loading -> copy(suggestions = suggestions)
    is SearchUiState.Idle -> copy(suggestions = suggestions)
}

@Composable
internal fun searchStrings(): SearchStrings = resolveSearchStrings(LocalAppDisplayLanguage.current)

internal fun resolveSearchStrings(language: AppDisplayLanguage): SearchStrings {
    return SearchStrings(
        title = resolveAppString(language, AppStrings.search_title),
        keyword = resolveAppString(language, AppStrings.search_keyword),
        loading = resolveAppString(language, AppStrings.search_loading),
        loadingSuggestions = resolveAppString(language, AppStrings.search_loading_suggestions),
        idle = resolveAppString(language, AppStrings.search_idle),
        filter = resolveAppString(language, AppStrings.common_filter),
        sort = resolveAppString(language, AppStrings.common_sort),
        display = resolveAppString(language, AppStrings.common_display_style),
        confirm = resolveAppString(language, AppStrings.filter_confirm),
        movies = resolveAppString(language, AppStrings.common_media_movies),
        series = resolveAppString(language, AppStrings.common_media_series),
        actors = resolveAppString(language, AppStrings.common_media_actors),
        type = resolveAppString(language, AppStrings.common_filter_type),
        tags = resolveAppString(language, AppStrings.common_filter_tags),
        years = resolveAppString(language, AppStrings.common_filter_years),
        decades = resolveAppString(language, AppStrings.common_filter_decades),
        officialRating = resolveAppString(language, AppStrings.common_filter_official_rating),
        playbackStatus = resolveAppString(language, AppStrings.common_filter_playback_status),
        favoriteOnly = resolveAppString(language, AppStrings.search_favorite_only),
        resetDefaults = resolveAppString(language, AppStrings.common_reset_defaults),
        sortDirection = resolveAppString(language, AppStrings.common_sort_direction),
        filteredEmpty = resolveAppString(language, AppStrings.search_filtered_empty),
        loadingFilterOptions = resolveAppString(language, AppStrings.search_loading_filter_options),
        actorResult = resolveAppString(language, AppStrings.common_media_actors),
        ongoingPresent = resolveAppString(language, AppStrings.common_ongoing_present),
        empty = { query -> resolveAppString(language, AppStrings.search_empty_for_query, query) },
        resultCount = { count -> resolveAppPluralString(language, AppPlurals.search_result_count, count, count) },
        episodeCount = { count -> resolveAppPluralString(language, AppPlurals.common_episode_count, count, count) },
        playbackAll = resolveAppString(language, AppStrings.common_all),
        playbackUnwatched = resolveAppString(language, AppStrings.common_unwatched),
        playbackInProgress = resolveAppString(language, AppStrings.common_in_progress),
        playbackWatched = resolveAppString(language, AppStrings.common_watched),
        playbackAny = resolveAppString(language, AppStrings.common_any),
        sortRelevance = resolveAppString(language, AppStrings.search_sort_relevance),
        sortTitle = resolveAppString(language, AppStrings.search_sort_title),
        sortYear = resolveAppString(language, AppStrings.common_filter_years),
        sortPlayback = resolveAppString(language, AppStrings.common_filter_playback_status),
        sortAscending = resolveAppString(language, AppStrings.common_sort_ascending),
        sortDescending = resolveAppString(language, AppStrings.common_sort_descending),
        styleList = resolveAppString(language, AppStrings.common_style_list),
        stylePosterGrid = resolveAppString(language, AppStrings.common_style_poster_grid),
        styleBackdropCards = resolveAppString(language, AppStrings.common_style_backdrop_cards),
        styleBannerCards = resolveAppString(language, AppStrings.common_style_banner_cards),
    )
}

internal data class SearchStrings(
    val title: String,
    val keyword: String,
    val loading: String,
    val loadingSuggestions: String,
    val idle: String,
    val filter: String,
    val sort: String,
    val display: String,
    val confirm: String,
    val movies: String,
    val series: String,
    val actors: String,
    val type: String,
    val tags: String,
    val years: String,
    val decades: String,
    val officialRating: String,
    val playbackStatus: String,
    val favoriteOnly: String,
    val resetDefaults: String,
    val sortDirection: String,
    val filteredEmpty: String,
    val loadingFilterOptions: String,
    val actorResult: String,
    val ongoingPresent: String,
    val empty: (String) -> String,
    val resultCount: (Int) -> String,
    val episodeCount: (Int) -> String,
    val playbackAll: String,
    val playbackUnwatched: String,
    val playbackInProgress: String,
    val playbackWatched: String,
    val playbackAny: String,
    val sortRelevance: String,
    val sortTitle: String,
    val sortYear: String,
    val sortPlayback: String,
    val sortAscending: String,
    val sortDescending: String,
    val styleList: String,
    val stylePosterGrid: String,
    val styleBackdropCards: String,
    val styleBannerCards: String,
) {
    fun resultTypeLabel(type: SearchResultType): String = when (type) {
        SearchResultType.Movie -> movies
        SearchResultType.Series -> series
        SearchResultType.Actor -> actors
    }

    fun mediaTypeLabel(type: MediaType): String = when (type) {
        MediaType.Movie -> movies
        MediaType.Series -> series
        else -> type.name
    }

    fun playbackLabel(filter: SearchPlaybackFilter): String = when (filter) {
        SearchPlaybackFilter.All -> playbackAll
        SearchPlaybackFilter.Unwatched -> playbackUnwatched
        SearchPlaybackFilter.InProgress -> playbackInProgress
        SearchPlaybackFilter.Watched -> playbackWatched
    }

    fun playbackFieldValue(filter: SearchPlaybackFilter): String = when (filter) {
        SearchPlaybackFilter.All -> playbackAny
        else -> playbackLabel(filter)
    }

    fun sortLabel(option: SearchSortOption): String = when (option) {
        SearchSortOption.Relevance -> sortRelevance
        SearchSortOption.Title -> sortTitle
        SearchSortOption.Year -> sortYear
        SearchSortOption.Playback -> sortPlayback
    }

    fun directionLabel(direction: SearchSortDirection): String = when (direction) {
        SearchSortDirection.Ascending -> sortAscending
        SearchSortDirection.Descending -> sortDescending
    }

    fun displayStyleLabel(style: SearchDisplayStyle): String = when (style) {
        SearchDisplayStyle.List -> styleList
        SearchDisplayStyle.PosterGrid -> stylePosterGrid
        SearchDisplayStyle.BackdropCards -> styleBackdropCards
        SearchDisplayStyle.BannerCards -> styleBannerCards
    }

    fun decadeLabel(decade: Int): String = "${decade}s"
}
