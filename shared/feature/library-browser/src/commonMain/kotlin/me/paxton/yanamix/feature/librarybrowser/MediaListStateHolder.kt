package me.paxton.yanamix.feature.librarybrowser

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaListFilter
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle
import me.paxton.yanamix.ui.foundation.component.MediaItemFilterState

class MediaListStateHolder(
    private val mediaRepo: MediaRepository,
    private val serverId: ServerId,
    /** 可空：详情流派链在无库归属时按流派名全范围过滤（不传 ParentId）。 */
    private val libraryId: LibraryId?,
    private val title: String,
    private val filter: MediaListFilter,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow<MediaListUiState>(MediaListUiState.Loading)
    val state: StateFlow<MediaListUiState> = _state.asStateFlow()

    private var loadJob: Job? = null
    private var loadGeneration: Long = 0L

    init {
        startLoad(CachePolicy.Default)
    }

    fun retry() {
        startLoad(CachePolicy.ForceRefresh)
    }

    /** 展示样式切换（与库浏览 [LibraryBrowserStateHolder.updateDisplayStyle] 同构）。 */
    fun updateDisplayStyle(style: MediaCardDisplayStyle) {
        val current = _state.value as? MediaListUiState.Content ?: return
        _state.value = current.copy(displayStyle = style)
    }

    /** 本地筛选更新（与库浏览 [LibraryBrowserStateHolder.updateFilter] 同构）。 */
    fun updateFilter(filter: MediaItemFilterState) {
        val current = _state.value as? MediaListUiState.Content ?: return
        _state.value = current.copy(filter = filter)
    }

    /**
     * 手动刷新（ADR-0043）。分类/文件夹列表为缓存端点，无条件以 [CachePolicy.ForceRefresh] 重读。
     * Content 态下置 [MediaListUiState.Content.isRefreshing]，重读期间保留当前内容不闪 Loading；
     * 失败保留旧内容仅清 isRefreshing（沿用 ADR-0041 §4.5，不覆盖 Error、不伪造成功）。
     * 非 Content 态退化为整页 [load]。
     */
    fun forceRefresh() {
        val current = _state.value
        if (current is MediaListUiState.Content) {
            if (current.isRefreshing) return
            _state.value = current.copy(isRefreshing = true)
        }
        startLoad(CachePolicy.ForceRefresh, userRefresh = current is MediaListUiState.Content)
    }

    /** 本页的查询构造。 */
    private fun buildQuery(cachePolicy: CachePolicy): MediaQuery = when (filter) {
        is MediaListFilter.Genre -> {
            val ref = filter.genreRef
            // 详情页以名称构造 GenreRef 时 genreId.value == name（占位 Id），勿传 GenreIds 以免空结果。
            val idIsNamePlaceholder = ref.genreId.value == ref.name
            MediaQuery(
                serverId = serverId,
                libraryId = libraryId,
                genreId = if (idIsNamePlaceholder) null else ref.genreId,
                genreName = ref.name,
                recursive = true,
                mediaTypes = mediaCardTypes,
                cachePolicy = cachePolicy,
            )
        }
        is MediaListFilter.Tag -> MediaQuery(
            serverId = serverId,
            libraryId = libraryId,
            tagId = filter.tagRef.tagId,
            recursive = true,
            mediaTypes = mediaCardTypes,
            cachePolicy = cachePolicy,
        )
        is MediaListFilter.Folder -> MediaQuery(
            serverId = serverId,
            libraryId = LibraryId(filter.folderRef.mediaId.value),
            recursive = true,
            mediaTypes = mediaCardTypes,
            cachePolicy = cachePolicy,
        )
    }

    private fun startLoad(cachePolicy: CachePolicy, userRefresh: Boolean = false) {
        val generation = ++loadGeneration
        loadJob?.cancel()
        if (!userRefresh && _state.value !is MediaListUiState.Content) {
            _state.value = MediaListUiState.Loading
        }
        loadJob = scope.launch {
            var refreshIntentActive = userRefresh
            mediaRepo.observeBrowse(buildQuery(cachePolicy)).collect { resource ->
                if (generation != loadGeneration) return@collect
                applyResource(resource, refreshIntentActive)
                if (!resource.isRevalidating || resource.lastFailure != null) {
                    refreshIntentActive = false
                }
            }
        }
    }

    private fun applyResource(resource: Resource<List<MediaItem>>, userRefresh: Boolean) {
        val current = _state.value as? MediaListUiState.Content
        val value = resource.value
        val failure = resource.lastFailure
        when {
            value != null -> {
                _state.value = MediaListUiState.Content(
                    title = title,
                    items = value,
                    isRefreshing = userRefresh && resource.isRevalidating,
                    displayStyle = current?.displayStyle ?: MediaCardDisplayStyle.PosterGrid,
                    filter = current?.filter ?: MediaItemFilterState(),
                )
            }
            failure != null -> {
                _state.value = current?.copy(isRefreshing = false)
                    ?: MediaListUiState.Error(failure.message)
            }
            resource.lastLoadedAt != null -> {
                _state.value = MediaListUiState.Content(
                    title = title,
                    items = emptyList(),
                    isRefreshing = false,
                    displayStyle = current?.displayStyle ?: MediaCardDisplayStyle.PosterGrid,
                    filter = current?.filter ?: MediaItemFilterState(),
                )
            }
            current != null -> {
                _state.value = current.copy(isRefreshing = userRefresh && resource.isRevalidating)
            }
            else -> _state.value = MediaListUiState.Loading
        }
    }
}

