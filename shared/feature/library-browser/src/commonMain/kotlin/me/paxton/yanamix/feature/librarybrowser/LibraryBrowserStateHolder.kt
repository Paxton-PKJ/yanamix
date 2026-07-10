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
import me.paxton.yanamix.domain.repository.MediaRepository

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

    fun retry() {
        val tab = (_state.value as? LibraryBrowserUiState.Content)?.content?.selectedTab ?: LibraryBrowserTab.All
        scope.launch { selectTab(tab, CachePolicy.ForceRefresh) }
    }

    /**
     * 手动刷新（ADR-0043）。进库为缓存端点，无条件以 [CachePolicy.ForceRefresh] 重读当前选中页签。
     * Content 态下置 [LibraryBrowserContent.isRefreshing]，重读期间保留当前内容不闪 Loading/tab spinner；
     * 失败保留旧内容仅清 isRefreshing（沿用 ADR-0041 §4.5，不覆盖 Error、不伪造成功）。
     * 非 Content 态退化为整页 [retry] 等价加载。
     */
    fun forceRefresh() {
        val current = (_state.value as? LibraryBrowserUiState.Content)?.content
        if (current == null) {
            scope.launch { selectTab(LibraryBrowserTab.All, CachePolicy.ForceRefresh) }
            return
        }
        scope.launch { refreshTab(current.selectedTab, current) }
    }

    /**
     * 刷新指定页签并在失败时保留 [preserve] 旧内容。与 [selectTab] 不同：不使用 tab spinner（loadingTab），
     * 而是以 [LibraryBrowserContent.isRefreshing] 覆盖层表达刷新态，且失败不进整页 Error。
     */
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
            LibraryBrowserTab.Genres -> when (
                val r = mediaRepo.genres(GenreQuery(serverId, libraryId, CachePolicy.ForceRefresh))
            ) {
                is DomainResult.Success -> DomainResult.Success(preserve.copy(genres = r.value))
                is DomainResult.Failure -> r
            }
            LibraryBrowserTab.Folders -> when (val r = loadFolders(CachePolicy.ForceRefresh)) {
                is DomainResult.Success -> DomainResult.Success(preserve.copy(folders = r.value))
                is DomainResult.Failure -> r
            }
        }
        _state.value = when (result) {
            is DomainResult.Success -> LibraryBrowserUiState.Content(result.value.copy(isRefreshing = false))
            // 失败保留旧内容仅清 isRefreshing（ADR-0041 §4.5），不覆盖为整页 Error。
            is DomainResult.Failure -> LibraryBrowserUiState.Content(preserve.copy(isRefreshing = false))
        }
    }

    private suspend fun selectTab(tab: LibraryBrowserTab, cachePolicy: CachePolicy) {
        val current = (_state.value as? LibraryBrowserUiState.Content)?.content
            ?: LibraryBrowserContent(libraryName = libraryName, selectedTab = tab)
        val next = current.copy(selectedTab = tab, loadingTab = tab)
        _state.value = LibraryBrowserUiState.Content(next)

        when (tab) {
            LibraryBrowserTab.All -> {
                if (next.allItems != null && cachePolicy != CachePolicy.ForceRefresh) {
                    _state.value = LibraryBrowserUiState.Content(next.copy(loadingTab = null))
                    return
                }
                val result = loadAllItems(cachePolicy)
                _state.value = when (result) {
                    is DomainResult.Success -> {
                        // 归属缓存主要来源（ADR-0035）：进库「全部」列表包含整库 Series，
                        // 借此把 seriesId -> 当前顶层库 libraryId 批量写入，作为剧集「继续观看」按可见性过滤的主依据。
                        // 该列表完整、不受「最新 15 条」限制，属 browse 的副产品，不产生额外请求。
                        cacheSeriesAttribution(result.value)
                        LibraryBrowserUiState.Content(
                            next.copy(allItems = result.value, loadingTab = null),
                        )
                    }
                    is DomainResult.Failure -> LibraryBrowserUiState.Error(result.error.message)
                }
            }
            LibraryBrowserTab.Genres -> {
                if (next.genres != null && cachePolicy != CachePolicy.ForceRefresh) {
                    _state.value = LibraryBrowserUiState.Content(next.copy(loadingTab = null))
                    return
                }
                val result = mediaRepo.genres(GenreQuery(serverId, libraryId, cachePolicy))
                _state.value = when (result) {
                    is DomainResult.Success -> LibraryBrowserUiState.Content(
                        next.copy(genres = result.value, loadingTab = null),
                    )
                    is DomainResult.Failure -> LibraryBrowserUiState.Error(result.error.message)
                }
            }
            LibraryBrowserTab.Folders -> {
                if (next.folders != null && cachePolicy != CachePolicy.ForceRefresh) {
                    _state.value = LibraryBrowserUiState.Content(next.copy(loadingTab = null))
                    return
                }
                val result = loadFolders(cachePolicy)
                _state.value = when (result) {
                    is DomainResult.Success -> LibraryBrowserUiState.Content(
                        next.copy(folders = result.value, loadingTab = null),
                    )
                    is DomainResult.Failure -> LibraryBrowserUiState.Error(result.error.message)
                }
            }
        }
    }

    private suspend fun cacheSeriesAttribution(items: List<MediaItem>) {
        // 只取 Series，其 ref.mediaId 即 seriesId，归属库为当前 browse 的 libraryId。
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
