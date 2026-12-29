package me.paxton.yanamix.feature.librarybrowser

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.Tag
import me.paxton.yanamix.domain.media.TagQuery
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterState
import me.paxton.yanamix.ui.foundation.component.applyMediaItemFilter

class LibraryBrowserStateHolder(
    private val mediaRepo: MediaRepository,
    private val serverId: ServerId,
    private val libraryId: LibraryId,
    private val libraryName: String,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<LibraryBrowserUiState>(LibraryBrowserUiState.Loading)
    val state: StateFlow<LibraryBrowserUiState> = _state.asStateFlow()

    private var itemObservationJob: Job? = null
    private var genreObservationJob: Job? = null
    private var loadJob: Job? = null
    private var activeTab: LibraryBrowserTab = LibraryBrowserTab.All

    init {
        startTabLoad(LibraryBrowserTab.All, CachePolicy.Default)
    }

    fun selectTab(tab: LibraryBrowserTab) {
        startTabLoad(tab, CachePolicy.Default)
    }

    fun updateDisplayStyle(style: MediaCardDisplayStyle) {
        val current = (_state.value as? LibraryBrowserUiState.Content)?.content ?: return
        _state.value = LibraryBrowserUiState.Content(current.copy(displayStyle = style))
    }

    fun updateFilter(filter: MediaItemFilterState) {
        val current = (_state.value as? LibraryBrowserUiState.Content)?.content ?: return
        _state.value = LibraryBrowserUiState.Content(current.copy(filter = filter))
    }

    fun retry() {
        startTabLoad(activeTab, CachePolicy.ForceRefresh)
    }

    /**
     * 手动刷新（ADR-0043）。进库为缓存端点，无条件以 [CachePolicy.ForceRefresh] 重读当前选中页签。
     */
    fun forceRefresh() {
        val current = (_state.value as? LibraryBrowserUiState.Content)?.content
        if (current == null) {
            startTabLoad(activeTab, CachePolicy.ForceRefresh)
            return
        }
        loadJob?.cancel()
        loadJob = scope.launch { refreshTab(current.selectedTab, current) }
    }

    private fun startTabLoad(tab: LibraryBrowserTab, cachePolicy: CachePolicy) {
        activeTab = tab
        itemObservationJob?.cancel()
        itemObservationJob = null
        loadJob?.cancel()
        loadJob = scope.launch { selectTab(tab, cachePolicy) }
    }

    private suspend fun refreshTab(tab: LibraryBrowserTab, preserve: LibraryBrowserContent) {
        _state.value = LibraryBrowserUiState.Content(preserve.copy(isRefreshing = true))
        if (tab == LibraryBrowserTab.Genres) {
            observeGenres(
                base = preserve.copy(isRefreshing = true),
                cachePolicy = CachePolicy.ForceRefresh,
                userRefresh = true,
            )
            return
        }
        if (tab != LibraryBrowserTab.Tags) {
            observeItemTab(
                tab = tab,
                base = preserve.copy(isRefreshing = true),
                cachePolicy = CachePolicy.ForceRefresh,
                userRefresh = true,
            )
            return
        }
        val result: DomainResult<LibraryBrowserContent> = when (
            val r = mediaRepo.tags(TagQuery(serverId, libraryId, CachePolicy.ForceRefresh))
        ) {
            is DomainResult.Success -> DomainResult.Success(preserve.copy(tags = r.value))
            is DomainResult.Failure -> r
        }
        _state.value = when (result) {
            is DomainResult.Success -> LibraryBrowserUiState.Content(result.value.copy(isRefreshing = false))
            is DomainResult.Failure -> LibraryBrowserUiState.Content(preserve.copy(isRefreshing = false))
        }
    }

    private suspend fun selectTab(tab: LibraryBrowserTab, cachePolicy: CachePolicy) {
        if (tab != LibraryBrowserTab.Genres) {
            genreObservationJob?.cancel()
            genreObservationJob = null
        }
        val current = (_state.value as? LibraryBrowserUiState.Content)?.content
            ?: LibraryBrowserContent(libraryName = libraryName, selectedTab = tab)
        val next = current.copy(
            selectedTab = tab,
            isRefreshing = false,
            loadingTab = if (
                tab == LibraryBrowserTab.Genres && current.genres != null && cachePolicy != CachePolicy.ForceRefresh
            ) {
                null
            } else {
                tab
            },
        )
        _state.value = LibraryBrowserUiState.Content(next)

        when (tab) {
            LibraryBrowserTab.All,
            LibraryBrowserTab.ContinueWatching,
            LibraryBrowserTab.Favorites,
            LibraryBrowserTab.BoxSets,
            LibraryBrowserTab.Folders,
            -> observeItemTab(tab, next, cachePolicy, userRefresh = false)
            LibraryBrowserTab.Genres -> {
                observeGenres(next, cachePolicy, userRefresh = false)
            }
            LibraryBrowserTab.Tags -> {
                if (next.tags != null && cachePolicy != CachePolicy.ForceRefresh) {
                    _state.value = LibraryBrowserUiState.Content(next.copy(loadingTab = null))
                    return
                }
                _state.value = when (val result = mediaRepo.tags(TagQuery(serverId, libraryId, cachePolicy))) {
                    is DomainResult.Success -> LibraryBrowserUiState.Content(
                        next.copy(tags = result.value, loadingTab = null),
                    )
                    is DomainResult.Failure -> LibraryBrowserUiState.Error(result.error.message)
                }
            }
        }
    }

    private fun observeItemTab(
        tab: LibraryBrowserTab,
        base: LibraryBrowserContent,
        cachePolicy: CachePolicy,
        userRefresh: Boolean,
    ) {
        itemObservationJob?.cancel()
        if (userRefresh) {
            _state.value = LibraryBrowserUiState.Content(base)
        }
        itemObservationJob = scope.launch {
            var refreshIntentActive = userRefresh
            observeItemResources(tab, cachePolicy).collect { resource ->
                if (activeTab != tab) return@collect
                val latest = (_state.value as? LibraryBrowserUiState.Content)?.content ?: base
                val value = resource.value
                val failure = resource.lastFailure
                _state.value = when {
                    value != null -> {
                        if (tab == LibraryBrowserTab.All) cacheSeriesAttribution(value)
                        if (activeTab != tab) return@collect
                        LibraryBrowserUiState.Content(
                            latest.withTabItems(tab, value).copy(
                                loadingTab = null,
                                isRefreshing = refreshIntentActive && resource.isRevalidating,
                            ),
                        )
                    }
                    failure != null -> if (latest.tabItems(tab) == null) {
                        LibraryBrowserUiState.Error(failure.message)
                    } else {
                        LibraryBrowserUiState.Content(latest.copy(loadingTab = null, isRefreshing = false))
                    }
                    resource.lastLoadedAt != null -> LibraryBrowserUiState.Content(
                        latest.withTabItems(tab, emptyList()).copy(loadingTab = null, isRefreshing = false),
                    )
                    else -> LibraryBrowserUiState.Content(
                        latest.copy(
                            loadingTab = tab,
                            isRefreshing = refreshIntentActive && resource.isRevalidating,
                        ),
                    )
                }
                if (!resource.isRevalidating || failure != null) {
                    refreshIntentActive = false
                }
            }
        }
    }

    private fun observeItemResources(
        tab: LibraryBrowserTab,
        cachePolicy: CachePolicy,
    ): Flow<Resource<List<MediaItem>>> = when (tab) {
        LibraryBrowserTab.All -> mediaRepo.observeBrowse(allItemsQuery(cachePolicy))
        LibraryBrowserTab.ContinueWatching -> mediaRepo.observeWatchHistory(continueWatchingQuery(cachePolicy))
        LibraryBrowserTab.Favorites -> mediaRepo.observeFavorites(favoritesQuery(cachePolicy))
            .mapResourceValue { results ->
                results.map { result ->
                    (result as? SearchResult.Media)?.item
                        ?: throw IllegalArgumentException("Favorites media path returned a non-media result.")
                }
            }
        LibraryBrowserTab.BoxSets -> mediaRepo.observeBrowse(boxSetsQuery(cachePolicy))
        LibraryBrowserTab.Folders -> mediaRepo.observeBrowse(foldersQuery(cachePolicy))
            .mapResourceValue { items -> items.filter { it.type == MediaType.Folder } }
        LibraryBrowserTab.Genres, LibraryBrowserTab.Tags -> error("$tab does not use item resources")
    }

    private fun observeGenres(
        base: LibraryBrowserContent,
        cachePolicy: CachePolicy,
        userRefresh: Boolean,
    ) {
        genreObservationJob?.cancel()
        if (userRefresh) {
            _state.value = LibraryBrowserUiState.Content(base)
        }
        genreObservationJob = scope.launch {
            mediaRepo.observeGenres(GenreQuery(serverId, libraryId, cachePolicy)).collect { resource ->
                if (activeTab != LibraryBrowserTab.Genres) return@collect
                val latest = (_state.value as? LibraryBrowserUiState.Content)?.content ?: base
                val value = resource.value
                val failure = resource.lastFailure
                _state.value = when {
                    value != null -> LibraryBrowserUiState.Content(
                        latest.copy(
                            genres = value,
                            loadingTab = null,
                            isRefreshing = userRefresh && resource.isRevalidating,
                        ),
                    )
                    failure != null -> if (latest.genres == null) {
                        LibraryBrowserUiState.Error(failure.message)
                    } else {
                        LibraryBrowserUiState.Content(
                            latest.copy(loadingTab = null, isRefreshing = false),
                        )
                    }
                    resource.lastLoadedAt != null -> LibraryBrowserUiState.Content(
                        latest.copy(
                            genres = emptyList(),
                            loadingTab = null,
                            isRefreshing = false,
                        ),
                    )
                    else -> LibraryBrowserUiState.Content(
                        latest.copy(
                            loadingTab = LibraryBrowserTab.Genres,
                            isRefreshing = userRefresh && resource.isRevalidating,
                        ),
                    )
                }
            }
        }
    }

    private suspend fun cacheSeriesAttribution(items: List<MediaItem>) {
        val entries = items
            .filter { it.type == MediaType.Series }
            .associate { it.ref.mediaId to libraryId }
        if (entries.isEmpty()) return
        mediaRepo.cacheItemLibraryAttribution(serverId, entries)
    }

    private fun allItemsQuery(cachePolicy: CachePolicy) = MediaQuery(
        serverId = serverId,
        libraryId = libraryId,
        recursive = true,
        mediaTypes = mediaCardTypes,
        cachePolicy = cachePolicy,
    )

    private fun continueWatchingQuery(cachePolicy: CachePolicy) = allItemsQuery(cachePolicy)

    private fun favoritesQuery(cachePolicy: CachePolicy) = allItemsQuery(cachePolicy)

    private fun boxSetsQuery(cachePolicy: CachePolicy) = MediaQuery(
        serverId = serverId,
        libraryId = libraryId,
        recursive = true,
        mediaTypes = setOf(MediaType.Collection),
        cachePolicy = cachePolicy,
    )

    private fun foldersQuery(cachePolicy: CachePolicy) = MediaQuery(
        serverId = serverId,
        libraryId = libraryId,
        recursive = false,
        cachePolicy = cachePolicy,
    )
}

internal val mediaCardTypes = setOf(MediaType.Movie, MediaType.Series)

private fun LibraryBrowserContent.tabItems(tab: LibraryBrowserTab): List<MediaItem>? = when (tab) {
    LibraryBrowserTab.All -> allItems
    LibraryBrowserTab.ContinueWatching -> continueWatching
    LibraryBrowserTab.Favorites -> favorites
    LibraryBrowserTab.BoxSets -> boxSets
    LibraryBrowserTab.Folders -> folders
    LibraryBrowserTab.Genres, LibraryBrowserTab.Tags -> null
}

private fun LibraryBrowserContent.withTabItems(
    tab: LibraryBrowserTab,
    items: List<MediaItem>,
): LibraryBrowserContent = when (tab) {
    LibraryBrowserTab.All -> copy(allItems = items)
    LibraryBrowserTab.ContinueWatching -> copy(continueWatching = items)
    LibraryBrowserTab.Favorites -> copy(favorites = items)
    LibraryBrowserTab.BoxSets -> copy(boxSets = items)
    LibraryBrowserTab.Folders -> copy(folders = items)
    LibraryBrowserTab.Genres, LibraryBrowserTab.Tags -> error("$tab does not use item content")
}

internal fun <T, R> Flow<Resource<T>>.mapResourceValue(transform: (T) -> R): Flow<Resource<R>> =
    map { resource ->
        val value = resource.value
        if (value == null) {
            Resource(
                value = null,
                origin = resource.origin,
                lastLoadedAt = resource.lastLoadedAt,
                isRevalidating = resource.isRevalidating,
                lastFailure = resource.lastFailure,
            )
        } else {
            try {
                Resource(
                    value = transform(value),
                    origin = resource.origin,
                    lastLoadedAt = resource.lastLoadedAt,
                    isRevalidating = resource.isRevalidating,
                    lastFailure = resource.lastFailure,
                )
            } catch (error: IllegalArgumentException) {
                Resource(
                    value = null,
                    origin = Resource.Origin.None,
                    lastLoadedAt = null,
                    isRevalidating = false,
                    lastFailure = DomainError.Validation(error.message ?: "Invalid cached list payload."),
                )
            }
        }
    }

/** 全部 / 收藏本地筛选：复用 foundation [applyMediaItemFilter]。 */
internal fun List<MediaItem>.applyBrowserFilter(filter: MediaItemFilterState): List<MediaItem> =
    applyMediaItemFilter(filter)
