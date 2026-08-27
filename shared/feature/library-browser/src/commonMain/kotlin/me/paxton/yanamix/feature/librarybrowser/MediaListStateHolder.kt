package me.paxton.yanamix.feature.librarybrowser

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.MediaListFilter
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.repository.CachedContentKind
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.MediaRepository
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
    private val dataChangeBus: DataChangeBus,
    private val currentUserId: me.paxton.yanamix.domain.id.UserId? = null,
) {
    private val _state = MutableStateFlow<MediaListUiState>(MediaListUiState.Loading)
    val state: StateFlow<MediaListUiState> = _state.asStateFlow()

    // 后台 SWR 刷新落库后的静默重读任务。用它做「已在重读中就不重复启动」的收敛。
    private var cacheReloadJob: Job? = null

    init {
        scope.launch { load(CachePolicy.Default) }
        observeCacheRefresh()
    }

    /**
     * 订阅「缓存已刷新」（ADR-0041 机制 + 本轮 cache-first 提案 Decision 3）。
     *
     * 本页数据来自 `browse`（缓存端点）。命中陈旧缓存时仓储会立刻返回旧快照并在后台回源，
     * 而后台刷新的结果此前**没有任何回传通道**——于是 SWR 的后半句「刷新完成后更新页面」对用户
     * 不可见。收到事件即以 [CachePolicy.CacheOnly] 静默重读（零网络，且已离开主线程），只换内容。
     */
    private fun observeCacheRefresh() {
        scope.launch {
            dataChangeBus.events.collect { event ->
                if (event !is DataChangeEvent.CachedContentRefreshed) return@collect
                if (event.serverId != serverId || event.kind != CachedContentKind.Browse) return@collect
                if (event.userId != null && event.userId != currentUserId) return@collect
                // 一次加载可能触发同类多条查询各自的后台刷新，于是会来多个事件。
                // 「已在重读中就不再启动」是自然收敛，不是节流阈值、也不设次数上限。
                if (cacheReloadJob?.isActive == true) return@collect
                cacheReloadJob = scope.launch { reloadFromCacheSilently() }
            }
        }
    }

    /**
     * 静默重读：不进 Loading、不置 isRefreshing（这不是用户发起的操作，不该出现进度指示）。
     * 只在已有 Content 时才做——没有内容时首次 [load] 还在跑，让它自己完成。
     * 读失败（含 CacheOnly 未命中）保留旧内容、不覆盖为 Error，沿用 ADR-0041 §4.5 的重读失败语义。
     */
    private suspend fun reloadFromCacheSilently() {
        val current = _state.value as? MediaListUiState.Content ?: return
        val result = mediaRepo.browse(buildQuery(CachePolicy.CacheOnly))
        if (result is DomainResult.Success) {
            _state.value = current.copy(items = result.value)
        }
    }

    fun retry() {
        scope.launch { load(CachePolicy.ForceRefresh) }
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
        scope.launch {
            val current = _state.value
            if (current is MediaListUiState.Content) {
                _state.value = current.copy(isRefreshing = true)
                load(CachePolicy.ForceRefresh, preserveOnError = current)
            } else {
                load(CachePolicy.ForceRefresh)
            }
        }
    }

    /** 本页的查询构造。抽出来是因为静默重读（[reloadFromCacheSilently]）要用同一条查询、只换 cachePolicy。 */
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

    private suspend fun load(cachePolicy: CachePolicy, preserveOnError: MediaListUiState.Content? = null) {
        if (preserveOnError == null) _state.value = MediaListUiState.Loading
        _state.value = when (val result = mediaRepo.browse(buildQuery(cachePolicy))) {
            is DomainResult.Success -> {
                // 保留用户已选的展示样式与筛选（刷新/重试不重置本地视图偏好）。
                val prior = _state.value as? MediaListUiState.Content
                MediaListUiState.Content(
                    title = title,
                    items = result.value,
                    displayStyle = prior?.displayStyle ?: MediaCardDisplayStyle.PosterGrid,
                    filter = prior?.filter ?: MediaItemFilterState(),
                )
            }
            // 失败保留旧内容仅清 isRefreshing（ADR-0041 §4.5），首次加载 / retry 则进整页 Error。
            is DomainResult.Failure ->
                preserveOnError?.copy(isRefreshing = false)
                    ?: MediaListUiState.Error(result.error.message)
        }
    }
}

