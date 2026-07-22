package me.paxton.yanamix.feature.librarybrowser

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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

    init {
        scope.launch { selectTab(LibraryBrowserTab.All, CachePolicy.Default) }
    }

    fun selectTab(tab: LibraryBrowserTab) {
        scope.launch { selectTab(tab, CachePolicy.Default) }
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
        val tab = (_state.value as? LibraryBrowserUiState.Content)?.content?.selectedTab ?: LibraryBrowserTab.All
        scope.launch { selectTab(tab, CachePolicy.ForceRefresh) }
    }

    /**
     * 手动刷新（ADR-0043）。进库为缓存端点，无条件以 [CachePolicy.ForceRefresh] 重读当前选中页签。
     */
    fun forceRefresh() {
        val current = (_state.value as? LibraryBrowserUiState.Content)?.content
        if (current == null) {
            scope.launch { selectTab(LibraryBrowserTab.All, CachePolicy.ForceRefresh) }
            return
        }
        scope.launch { refreshTab(current.selectedTab, current) }
    }

    private suspend fun refreshTab(tab: LibraryBrowserTab, preserve: LibraryBrowserContent) {
        _state.value = LibraryBrowserUiState.Content(preserve.copy(isRefreshing = true))
        val result: DomainResult<LibraryBrowserContent> = when (tab) {
            LibraryBrowserTab.All -> when (val r = loadAllItems(CachePolicy.ForceRefresh)) {
                is DomainResult.Success -> {
                    cacheSeriesAttribution(r.value)
                    DomainResult.Success(preserve.copy(allItems = r.value))
                }
                is DomainResult.Failure -> r
            }
            LibraryBrowserTab.ContinueWatching -> when (val r = loadContinueWatching(CachePolicy.ForceRefresh)) {
                is DomainResult.Success -> DomainResult.Success(preserve.copy(continueWatching = r.value))
                is DomainResult.Failure -> r
            }
            LibraryBrowserTab.Favorites -> when (val r = loadFavorites(CachePolicy.ForceRefresh)) {
                is DomainResult.Success -> DomainResult.Success(preserve.copy(favorites = r.value))
                is DomainResult.Failure -> r
            }
            LibraryBrowserTab.Genres -> when (
                val r = mediaRepo.genres(GenreQuery(serverId, libraryId, CachePolicy.ForceRefresh))
            ) {
                is DomainResult.Success -> DomainResult.Success(preserve.copy(genres = r.value))
                is DomainResult.Failure -> r
            }
            LibraryBrowserTab.Tags -> when (
                val r = mediaRepo.tags(TagQuery(serverId, libraryId, CachePolicy.ForceRefresh))
            ) {
                is DomainResult.Success -> DomainResult.Success(preserve.copy(tags = r.value))
                is DomainResult.Failure -> r
            }
            LibraryBrowserTab.BoxSets -> when (val r = loadBoxSets(CachePolicy.ForceRefresh)) {
                is DomainResult.Success -> DomainResult.Success(preserve.copy(boxSets = r.value))
                is DomainResult.Failure -> r
            }
            LibraryBrowserTab.Folders -> when (val r = loadFolders(CachePolicy.ForceRefresh)) {
                is DomainResult.Success -> DomainResult.Success(preserve.copy(folders = r.value))
                is DomainResult.Failure -> r
            }
        }
        _state.value = when (result) {
            is DomainResult.Success -> LibraryBrowserUiState.Content(result.value.copy(isRefreshing = false))
            is DomainResult.Failure -> LibraryBrowserUiState.Content(preserve.copy(isRefreshing = false))
        }
    }

    private suspend fun selectTab(tab: LibraryBrowserTab, cachePolicy: CachePolicy) {
        val current = (_state.value as? LibraryBrowserUiState.Content)?.content
            ?: LibraryBrowserContent(libraryName = libraryName, selectedTab = tab)
        val next = current.copy(selectedTab = tab, loadingTab = tab)
        _state.value = LibraryBrowserUiState.Content(next)

        when (tab) {
            LibraryBrowserTab.All -> loadTabCached(
                next = next,
                cachePolicy = cachePolicy,
                cached = { it.allItems },
                afterLoad = { cacheSeriesAttribution(it) },
                mapSuccess = { items -> next.copy(allItems = items, loadingTab = null) },
            )
            LibraryBrowserTab.ContinueWatching -> loadTabCached(
                next = next,
                cachePolicy = cachePolicy,
                cached = { it.continueWatching },
                mapSuccess = { items -> next.copy(continueWatching = items, loadingTab = null) },
            )
            LibraryBrowserTab.Favorites -> loadTabCached(
                next = next,
                cachePolicy = cachePolicy,
                cached = { it.favorites },
                mapSuccess = { items -> next.copy(favorites = items, loadingTab = null) },
            )
            LibraryBrowserTab.Genres -> {
                if (next.genres != null && cachePolicy != CachePolicy.ForceRefresh) {
                    _state.value = LibraryBrowserUiState.Content(next.copy(loadingTab = null))
                    return
                }
                _state.value = when (val result = mediaRepo.genres(GenreQuery(serverId, libraryId, cachePolicy))) {
                    is DomainResult.Success -> LibraryBrowserUiState.Content(
                        next.copy(genres = result.value, loadingTab = null),
                    )
                    is DomainResult.Failure -> LibraryBrowserUiState.Error(result.error.message)
                }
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
            LibraryBrowserTab.BoxSets -> loadTabCached(
                next = next,
                cachePolicy = cachePolicy,
                cached = { it.boxSets },
                mapSuccess = { items -> next.copy(boxSets = items, loadingTab = null) },
            )
            LibraryBrowserTab.Folders -> loadTabCached(
                next = next,
                cachePolicy = cachePolicy,
                cached = { it.folders },
                mapSuccess = { items -> next.copy(folders = items, loadingTab = null) },
            )
        }
    }

    private suspend fun loadTabCached(
        next: LibraryBrowserContent,
        cachePolicy: CachePolicy,
        cached: (LibraryBrowserContent) -> List<MediaItem>?,
        afterLoad: suspend (List<MediaItem>) -> Unit = {},
        mapSuccess: (List<MediaItem>) -> LibraryBrowserContent,
    ) {
        if (cached(next) != null && cachePolicy != CachePolicy.ForceRefresh) {
            _state.value = LibraryBrowserUiState.Content(next.copy(loadingTab = null))
            return
        }
        val result = when (next.selectedTab) {
            LibraryBrowserTab.All -> loadAllItems(cachePolicy)
            LibraryBrowserTab.ContinueWatching -> loadContinueWatching(cachePolicy)
            LibraryBrowserTab.Favorites -> loadFavorites(cachePolicy)
            LibraryBrowserTab.BoxSets -> loadBoxSets(cachePolicy)
            LibraryBrowserTab.Folders -> loadFolders(cachePolicy)
            else -> error("loadTabCached only for item lists")
        }
        _state.value = when (result) {
            is DomainResult.Success -> {
                afterLoad(result.value)
                LibraryBrowserUiState.Content(mapSuccess(result.value))
            }
            is DomainResult.Failure -> LibraryBrowserUiState.Error(result.error.message)
        }
    }

    private suspend fun cacheSeriesAttribution(items: List<MediaItem>) {
        val entries = items
            .filter { it.type == MediaType.Series }
            .associate { it.ref.mediaId to libraryId }
        if (entries.isEmpty()) return
        mediaRepo.cacheItemLibraryAttribution(serverId, entries)
    }

    private suspend fun loadAllItems(cachePolicy: CachePolicy): DomainResult<List<MediaItem>> =
        mediaRepo.browse(
            MediaQuery(
                serverId = serverId,
                libraryId = libraryId,
                recursive = true,
                mediaTypes = mediaCardTypes,
                cachePolicy = cachePolicy,
            ),
        )

    private suspend fun loadContinueWatching(cachePolicy: CachePolicy): DomainResult<List<MediaItem>> =
        mediaRepo.watchHistory(
            MediaQuery(
                serverId = serverId,
                libraryId = libraryId,
                recursive = true,
                mediaTypes = mediaCardTypes,
                cachePolicy = cachePolicy,
            ),
        )

    private suspend fun loadFavorites(cachePolicy: CachePolicy): DomainResult<List<MediaItem>> =
        when (
            val result = mediaRepo.favorites(
                MediaQuery(
                    serverId = serverId,
                    libraryId = libraryId,
                    recursive = true,
                    mediaTypes = mediaCardTypes,
                    cachePolicy = cachePolicy,
                ),
            )
        ) {
            is DomainResult.Success -> DomainResult.Success(
                result.value.mapNotNull { (it as? SearchResult.Media)?.item },
            )
            is DomainResult.Failure -> result
        }

    private suspend fun loadBoxSets(cachePolicy: CachePolicy): DomainResult<List<MediaItem>> =
        mediaRepo.browse(
            MediaQuery(
                serverId = serverId,
                libraryId = libraryId,
                recursive = true,
                mediaTypes = setOf(MediaType.Collection),
                cachePolicy = cachePolicy,
            ),
        )

    private suspend fun loadFolders(cachePolicy: CachePolicy): DomainResult<List<MediaItem>> =
        when (
            val result = mediaRepo.browse(
                MediaQuery(
                    serverId = serverId,
                    libraryId = libraryId,
                    recursive = false,
                    cachePolicy = cachePolicy,
                ),
            )
        ) {
            is DomainResult.Success -> DomainResult.Success(
                result.value.filter { item -> item.type == MediaType.Folder },
            )
            is DomainResult.Failure -> result
        }
}

internal val mediaCardTypes = setOf(MediaType.Movie, MediaType.Series)

/** 全部 / 收藏本地筛选：复用 foundation [applyMediaItemFilter]。 */
internal fun List<MediaItem>.applyBrowserFilter(filter: MediaItemFilterState): List<MediaItem> =
    applyMediaItemFilter(filter)
