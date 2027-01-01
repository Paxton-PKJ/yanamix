package me.paxton.yanamix.feature.search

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
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.SessionIdentity
import me.paxton.yanamix.domain.settings.reconcile
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterState
import me.paxton.yanamix.ui.foundation.component.MediaPlaybackFilter
import me.paxton.yanamix.ui.foundation.component.matchesMediaItemFilter
import me.paxton.yanamix.ui.foundation.component.toMediaItemFilterOptions
import me.paxton.yanamix.ui.foundation.component.toYearDecades
import me.paxton.yanamix.ui.foundation.media.title
import me.paxton.yanamix.ui.strings.AppStrings
import me.paxton.yanamix.ui.strings.UiText

class SearchStateHolder(
    private val mediaRepo: MediaRepository,
    private val categoryPreferenceRepo: LibraryCategoryPreferenceRepository,
    private val serverId: ServerId,
    private val scope: CoroutineScope,
    private val readSetting: suspend (String) -> String? = { null },
    private val writeSetting: suspend (String, String?) -> Unit = { _, _ -> },
    private val onSettingsReadFailure: (operation: String, error: Throwable) -> Unit = { _, _ -> },
    private val onSettingsWriteFailure: (operation: String, error: Throwable) -> Unit = { _, _ -> },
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
            val displayStyle = try {
                readSetting(searchDisplayStyleKey)
                    ?.let(MediaCardDisplayStyle::fromStorageValue)
                    ?: MediaCardDisplayStyle.List
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                onSettingsReadFailure("readSearchDisplayStyle", error)
                return@launch
            }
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

    fun updateDisplayStyle(displayStyle: MediaCardDisplayStyle) {
        _state.value = _state.value.withDisplayStyle(displayStyle)
        launchSettingsWrite("writeSearchDisplayStyle") {
            writeSetting(searchDisplayStyleKey, displayStyle.storageValue)
        }
    }

    fun resetResultPreferences() {
        val displayStyle = MediaCardDisplayStyle.List
        _state.value = when (val current = _state.value) {
            is SearchUiState.Content -> current.copy(
                filter = SearchFilterState(),
                sortOption = SearchSortOption.Relevance,
                sortDirection = SearchSortDirection.Ascending,
                displayStyle = displayStyle,
            )
            else -> current.withDisplayStyle(displayStyle)
        }
        launchSettingsWrite("resetSearchResultPreferences") {
            writeSetting(searchDisplayStyleKey, displayStyle.storageValue)
        }
    }

    private fun launchSettingsWrite(operation: String, write: suspend () -> Unit) {
        scope.launch {
            try {
                write()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                onSettingsWriteFailure(operation, error)
            }
        }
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

internal fun List<SearchResult>.availableFilters(): AvailableSearchFilters {
    val mediaOptions = mapNotNull { (it as? SearchResult.Media)?.item }.toMediaItemFilterOptions()
    return AvailableSearchFilters(
        types = map { it.resultType() }.distinct(),
        genres = mediaOptions.genres,
        tags = mediaOptions.tags,
        years = mediaOptions.years,
        yearDecades = mediaOptions.yearDecades,
        ratings = mediaOptions.ratings,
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
    val mediaFilter = filter.toMediaItemFilterState()
    val filtered = results.filter { result ->
        if (result.resultType() !in filter.selectedTypes) return@filter false
        when (result) {
            is SearchResult.Media ->
                (!filter.favoriteOnly || result.item.isFavorite) &&
                    result.item.matchesMediaItemFilter(mediaFilter)
            is SearchResult.Person ->
                !filter.favoriteOnly && mediaFilter.matchesPersonResult()
        }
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

private fun MediaItemFilterState.matchesPersonResult(): Boolean =
    selectedGenres.isEmpty() &&
        selectedTags.isEmpty() &&
        selectedYears.isEmpty() &&
        selectedYearDecades.isEmpty() &&
        selectedRatings.isEmpty() &&
        (playback == MediaPlaybackFilter.All || playback == MediaPlaybackFilter.Unwatched)

private fun <T : Comparable<T>> directionComparator(
    direction: SearchSortDirection,
    selector: (SearchResult) -> T,
): Comparator<SearchResult> = Comparator { left, right ->
    val result = selector(left).compareTo(selector(right))
    if (direction == SearchSortDirection.Ascending) result else -result
}

private fun SearchResult.resultType(): SearchResultType = when (this) {
    is SearchResult.Media -> when (item.type) {
        MediaType.Movie -> SearchResultType.Movie
        MediaType.Series -> SearchResultType.Series
        else -> SearchResultType.Movie
    }
    is SearchResult.Person -> SearchResultType.Actor
}
