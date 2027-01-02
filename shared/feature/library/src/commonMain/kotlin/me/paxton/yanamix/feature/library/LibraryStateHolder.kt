package me.paxton.yanamix.feature.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.isSuperseded
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaSort
import me.paxton.yanamix.domain.media.MediaSortField
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PageRequest
import me.paxton.yanamix.domain.media.SortDirection
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.ui.strings.UiText

// 推荐区页数硬上限（用户明确要求 2026-07-19）：RecommendationPager 一条目 = 一页，页数过多影响浏览体验。
// 同时用作本地合成/出口截断的目标，保证「任何情况下推荐区页数 ≤ 10」。
private const val RecommendationMaxPages: Int = 10

class LibraryStateHolder(
    private val mediaRepo: MediaRepository,
    private val categoryPreferenceRepo: LibraryCategoryPreferenceRepository,
    private val serverId: ServerId,
    private val scope: CoroutineScope,
    private val dataChangeBus: DataChangeBus,
    // 可选启动工作负载诊断：默认 null 时全部诊断走原调用路径（不读时钟、不建事件、不新增 Job/IO）。
    private val diagnostics: LibraryWorkloadDiagnostics? = null,
) {
    private val _state = MutableStateFlow<LibraryUiState>(LibraryUiState.Loading)
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    private val sessionGuard = LibrarySessionGuard(mediaRepo = mediaRepo, serverId = serverId)
    private val attributionResolver = LibraryAttributionResolver(mediaRepo = mediaRepo, serverId = serverId)
    private val categoryEditor = LibraryCategoryEditor(
        categoryPreferenceRepo = categoryPreferenceRepo,
        serverId = serverId,
        scope = scope,
    )
    private val subscriptionCoordinator = LibraryCacheSubscriptionCoordinator(
        mediaRepo = mediaRepo,
        categoryPreferenceRepo = categoryPreferenceRepo,
        serverId = serverId,
        scope = scope,
        state = _state,
        sessionGuard = sessionGuard,
        attributionResolver = attributionResolver,
        categoryEditor = categoryEditor,
        diagnostics = diagnostics,
        isCurrentGeneration = { generation -> generation == loadGeneration },
        currentLoadGeneration = { loadGeneration },
        onGenerationSuperseded = ::handleCurrentGenerationSuperseded,
        getAllSections = { allSections },
        setAllSections = { allSections = it },
        setAllWatchHistory = { allWatchHistory = it },
        onWatchHistoryReloaded = { dirtyWatchHistory = false },
        rebuildRecommendationDraft = { recommendationDraft = buildRecommendationDraft() },
        buildContentState = ::buildContentState,
        watchHistoryQuery = ::watchHistoryQuery,
        sectionQuery = ::sectionQuery,
    )

    val categories: StateFlow<List<LibraryCategoryUi>> = categoryEditor.categories

    // 完整已加载数据集（ADR-0035）：保留「全部分类」（含隐藏）的分区与完整继续观看，
    // 使退出弹窗后的重组纯本地完成（过滤 + 排序），不触发任何网络请求。
    private var allSections: List<LibrarySection> = emptyList()
    private var allWatchHistory: List<MediaItem> = emptyList()
    private var recommendationDraft: List<RecommendationDraftEntry> = emptyList()

    // ADR-0041：继续观看行的脏标记。收到「观看状态变更 / 播放结束」事件时置位，
    // 待页面下次可见（Route 层调 onVisible）时才重读继续观看，成功后清位；重读失败保留旧数据并保留脏位。
    private var dirtyWatchHistory: Boolean = false

    // request-ownership.md：主加载的请求归属。新意图（初次加载 / forceRefresh / retry）经 [startLoad]
    // 自增 [loadGeneration] 并取消上一个 [loadJob]；旧代迟到结果一律丢弃。
    private var loadJob: Job? = null
    private var loadGeneration: Long = 0L

    init {
        startLoad(CachePolicy.Default)
        observeDataChanges()
    }

    private fun <T> measureDiagnostic(phase: String, block: () -> T): T {
        val diag = diagnostics ?: return block()
        return diag.measure(phase, block)
    }

    private suspend fun <T> measureDiagnosticSuspend(phase: String, block: suspend () -> T): T {
        val diag = diagnostics ?: return block()
        return diag.measureSuspend(phase, block)
    }

    private fun diagnosticMarker(phase: String) {
        diagnostics?.marker(phase)
    }

    private fun clearInMemorySessionState() {
        categoryEditor.clear()
        attributionResolver.clear()
        allSections = emptyList()
        allWatchHistory = emptyList()
        recommendationDraft = emptyList()
        dirtyWatchHistory = false
    }

    private fun handleCurrentGenerationSuperseded(
        generation: Long,
        session: LibraryObservationSession? = null,
    ) {
        if (generation != loadGeneration) return
        if (session != null && !session.job.isActive) return
        subscriptionCoordinator.cancelAll()
        clearInMemorySessionState()
        sessionGuard.clear()
        _state.value = LibraryUiState.Error(
            messageText = sessionGuard.sessionChangedUiText(),
        )
    }

    private suspend fun ensureSessionValid(
        originSession: LibrarySessionIdentityRead,
        generation: Long,
        session: LibraryObservationSession? = null,
        onFailed: (UiText) -> Unit,
    ): Boolean = when (val check = sessionGuard.checkSession(originSession)) {
        LibrarySessionCheckResult.Valid -> true
        LibrarySessionCheckResult.Superseded -> {
            handleCurrentGenerationSuperseded(generation, session)
            false
        }
        is LibrarySessionCheckResult.Failed -> {
            onFailed(check.messageText)
            false
        }
    }

    private fun startLoad(
        cachePolicy: CachePolicy,
        preserveOnError: LibraryUiState? = null,
    ) {
        val generation = ++loadGeneration
        diagnosticMarker(LibraryWorkloadPhases.LoadBegin)
        val session = subscriptionCoordinator.beginSession()
        loadJob?.cancel()
        loadJob = scope.launch {
            try {
                load(cachePolicy, generation, preserveOnError, session)
            } finally {
                if (!session.isCommitted) session.job.cancel()
            }
        }
    }

    private fun observeDataChanges() {
        scope.launch {
            dataChangeBus.events.collect { event ->
                when (event) {
                    is DataChangeEvent.WatchedChanged,
                    is DataChangeEvent.PlaybackProgressChanged,
                    -> {
                        if (event.serverId == serverId) dirtyWatchHistory = true
                    }
                    is DataChangeEvent.FavoriteChanged,
                    is DataChangeEvent.LibraryCategoryPreferenceChanged,
                    -> Unit
                }
            }
        }
    }

    /**
     * ADR-0041：页面进入可见（标签变为活动 / 顶层 route 回到本页）时由 Route 层调用。
     * 仅当继续观看被标脏时重读观看历史（实时端点）；未标脏不发请求。重读失败保留旧数据 + 保留脏位。
     */
    fun onVisible() {
        if (!dirtyWatchHistory) return
        scope.launch { subscriptionCoordinator.reloadWatchHistory() }
    }

    fun retry() {
        forceRefresh()
    }

    /**
     * ADR-0041 §5 / ADR-0043：手动刷新（触控下拉 / 桌面 F5 / TV 菜单键）。绕过缓存与脏标记，
     * 走 `ForceRefresh` 无条件重读。
     */
    fun forceRefresh() {
        val current = _state.value
        if (current is LibraryUiState.Content || current is LibraryUiState.Partial) {
            if (
                (current is LibraryUiState.Content && current.isRefreshing) ||
                (current is LibraryUiState.Partial && current.isRefreshing)
            ) return
            _state.value = when (current) {
                is LibraryUiState.Content -> current.copy(isRefreshing = true)
                is LibraryUiState.Partial -> current.copy(isRefreshing = true)
            }
            startLoad(CachePolicy.ForceRefresh, preserveOnError = current)
        } else {
            startLoad(CachePolicy.ForceRefresh)
        }
    }

    private fun watchHistoryQuery(cachePolicy: CachePolicy) = MediaQuery(
        serverId = serverId,
        mediaTypes = setOf(MediaType.Movie, MediaType.Episode),
        cachePolicy = cachePolicy,
    )

    private fun sectionQuery(libraryId: LibraryId, cachePolicy: CachePolicy) = MediaQuery(
        serverId = serverId,
        libraryId = libraryId,
        mediaTypes = setOf(MediaType.Movie, MediaType.Series),
        sort = MediaSort(MediaSortField.CreatedAt, SortDirection.Descending),
        page = PageRequest(limit = 15),
        cachePolicy = cachePolicy,
    )

    private suspend fun load(
        cachePolicy: CachePolicy,
        generation: Long,
        preserveOnError: LibraryUiState? = null,
        session: LibraryObservationSession,
    ) {
        fun isCurrent(): Boolean = generation == loadGeneration && session.job.isActive
        if (!isCurrent()) return
        fun applyFailureState(
            preserved: LibraryUiState?,
            error: DomainError? = null,
            failures: List<LibraryLoadFailure> = emptyList(),
            messageText: UiText? = null,
        ) {
            if (!isCurrent()) return
            val errors = failures.ifEmpty {
                listOf(
                    LibraryLoadFailure(
                        source = LibraryLoadFailureSource.LibrarySection,
                        error = error,
                        messageText = messageText,
                    ),
                )
            }
            _state.value = when (preserved) {
                is LibraryUiState.Content -> LibraryUiState.Partial(
                    latestItems = preserved.latestItems,
                    watchHistoryItems = preserved.watchHistoryItems,
                    sections = preserved.sections,
                    errors = errors,
                    isRefreshing = false,
                )
                is LibraryUiState.Partial -> preserved.copy(errors = errors, isRefreshing = false)
                else -> LibraryUiState.Error(error = error, messageText = messageText)
            }
        }
        val requestSession = sessionGuard.readSessionIdentity()
        if (!isCurrent()) return
        when (requestSession) {
            is LibrarySessionIdentityRead.Failed -> {
                applyFailureState(
                    preserved = preserveOnError,
                    messageText = requestSession.messageText,
                )
                return
            }
            LibrarySessionIdentityRead.LoggedOut -> {
                clearInMemorySessionState()
                sessionGuard.clear()
                applyFailureState(
                    preserved = null,
                    messageText = sessionGuard.sessionChangedUiText(),
                )
                return
            }
            else -> Unit
        }
        val requestSessionId = (requestSession as? LibrarySessionIdentityRead.Active)?.value
        val effectivePreserveOnError = if (sessionGuard.isSessionSwitched(requestSessionId)) {
            clearInMemorySessionState()
            sessionGuard.clear()
            _state.value = LibraryUiState.Loading
            null
        } else {
            preserveOnError
        }
        if (_state.value !is LibraryUiState.Content && _state.value !is LibraryUiState.Partial) {
            _state.value = LibraryUiState.Loading
        }
        fun fail(error: DomainError, failures: List<LibraryLoadFailure> = emptyList()) {
            applyFailureState(effectivePreserveOnError, error = error, failures = failures)
        }
        fun failMessage(messageText: UiText) {
            applyFailureState(effectivePreserveOnError, messageText = messageText)
        }

        val (watchHistoryResult, libraryBranchResult) = coroutineScope {
            val watchHistory = async {
                subscriptionCoordinator.awaitInitial(
                    subscriptionCoordinator.observeSession(
                        session,
                        mediaRepo.observeWatchHistory(watchHistoryQuery(cachePolicy)),
                        LibraryWorkloadPhases.WatchHistoryObservation,
                    ) { resource, revalidation ->
                        subscriptionCoordinator.updateWatchHistory(generation, resource, revalidation)
                    },
                    LibraryWorkloadPhases.WatchHistoryInitial,
                )
            }
            val libraryBranch = async {
                subscriptionCoordinator.loadLibraryBranch(
                    cachePolicy = cachePolicy,
                    generation = generation,
                    session = session,
                    requestSession = requestSession,
                    isCurrent = ::isCurrent,
                )
            }
            watchHistory.await() to libraryBranch.await()
        }

        if (!isCurrent()) return
        if (
            libraryBranchResult is LibraryLoadBranchResult.Superseded ||
            watchHistoryResult.failure?.isSuperseded == true
        ) {
            handleCurrentGenerationSuperseded(generation, session)
            return
        }
        if (!ensureSessionValid(requestSession, generation, session, ::failMessage)) return

        val librarySnapshot = when (libraryBranchResult) {
            is LibraryLoadBranchResult.Failure -> {
                fail(
                    libraryBranchResult.error,
                    listOf(
                        LibraryLoadFailure(
                            source = LibraryLoadFailureSource.LibrarySection,
                            error = libraryBranchResult.error,
                        ),
                    ),
                )
                return
            }
            is LibraryLoadBranchResult.SessionReadFailed -> {
                failMessage(libraryBranchResult.messageText)
                return
            }
            is LibraryLoadBranchResult.Loaded -> libraryBranchResult
            LibraryLoadBranchResult.Superseded -> return
        }

        val watchHistoryErrors = mutableListOf<LibraryLoadFailure>()
        if (!isCurrent()) return
        val watchHistoryItems = watchHistoryResult.value.orEmpty()
        watchHistoryResult.failure?.let { failure ->
            watchHistoryErrors += LibraryLoadFailure(
                source = LibraryLoadFailureSource.WatchHistory,
                error = failure,
            )
        }
        librarySnapshot.libraryFailure?.let { failure ->
            watchHistoryErrors += LibraryLoadFailure(
                source = LibraryLoadFailureSource.LibrarySection,
                error = failure,
            )
        }

        if (librarySnapshot.preferenceChanged) {
            if (!ensureSessionValid(requestSession, generation, session, ::failMessage)) return
            categoryPreferenceRepo.set(serverId, librarySnapshot.preference)
            if (!isCurrent()) return
            if (!ensureSessionValid(requestSession, generation, session, ::failMessage)) return
        }
        val resolvedKnownLibraryIds = librarySnapshot.orderedLibraries.mapTo(mutableSetOf()) { it.id }

        val sections = mutableListOf<LibrarySection>()
        val sectionErrors = mutableListOf<LibraryLoadFailure>()
        val previousItemsByLibrary = allSections.associate { it.library.id to it.items }
        librarySnapshot.sectionResults.forEach { (lib, itemsResult) ->
            if (!isCurrent()) return
            val items = itemsResult.value
            val failure = itemsResult.failure
            when {
                items != null && failure == null ->
                    sections += LibrarySection(library = lib, items = items)
                failure != null -> {
                    sectionErrors += LibraryLoadFailure(
                        source = LibraryLoadFailureSource.LibrarySection,
                        libraryName = lib.name,
                        libraryId = lib.id,
                        error = failure,
                    )
                    sections += LibrarySection(
                        library = lib,
                        items = items ?: previousItemsByLibrary[lib.id].orEmpty(),
                        status = SectionStatus.Degraded(failure),
                    )
                }
                else -> sections += LibrarySection(
                    library = lib,
                    items = previousItemsByLibrary[lib.id].orEmpty(),
                )
            }
        }

        if (sections.isNotEmpty() && sections.all { it.items.isEmpty() }) {
            val firstFailure = (watchHistoryErrors + sectionErrors).firstOrNull()
            if (firstFailure != null) {
                if (firstFailure.error != null) {
                    fail(firstFailure.error)
                } else if (firstFailure.messageText != null) {
                    failMessage(firstFailure.messageText)
                }
                return
            }
        }

        val resolvedAttribution = if (sections.isEmpty()) emptyMap() else {
            when (
                val attribution = measureDiagnosticSuspend(LibraryWorkloadPhases.Attribution) {
                    attributionResolver.resolve(watchHistoryItems, resolvedKnownLibraryIds)
                }
            ) {
                LibraryAttributionResolution.Superseded -> {
                    handleCurrentGenerationSuperseded(generation, session)
                    return
                }
                is LibraryAttributionResolution.Resolved -> attribution.entries
            }
        }
        if (!isCurrent()) return
        if (!ensureSessionValid(requestSession, generation, session, ::failMessage)) return

        sessionGuard.activeSessionIdentity = requestSessionId
        categoryEditor.syncLoaded(librarySnapshot.orderedLibraries, librarySnapshot.preference)
        attributionResolver.knownLibraryIds = resolvedKnownLibraryIds
        attributionResolver.commitResolved(resolvedAttribution)

        allWatchHistory = watchHistoryItems
        allSections = sections
        recommendationDraft = buildRecommendationDraft()

        _state.value = buildContentState().let { state ->
            val errors = watchHistoryErrors + sectionErrors
            if (errors.isEmpty()) state
            else when (state) {
                is LibraryUiState.Content -> LibraryUiState.Partial(
                    latestItems = state.latestItems,
                    watchHistoryItems = state.watchHistoryItems,
                    sections = state.sections,
                    errors = errors,
                )
                else -> state
            }
        }
        diagnosticMarker(LibraryWorkloadPhases.ContentCommit)
        session.commit()
    }

    private fun buildContentState(): LibraryUiState =
        measureDiagnostic(LibraryWorkloadPhases.ContentProjection) {
            val preference = categoryEditor.cachedPreference
            val orderIndex = preference.entries.withIndex()
                .associate { (index, entry) -> entry.libraryId to index }
            val visibleIds = preference.entries
                .filter { it.visible }
                .mapTo(mutableSetOf()) { it.libraryId }

            val visibleSections = allSections
                .filter { it.library.id in visibleIds }
                .sortedBy { orderIndex[it.library.id] ?: Int.MAX_VALUE }

            if (visibleSections.isEmpty()) {
                LibraryUiState.Empty
            } else {
                val visibleWatchHistory = allWatchHistory.filter { item ->
                    attributionResolver.isItemVisible(item, visibleIds)
                }
                val recommendations = recommendationDraft
                    .filter { it.sourceLibraryId in visibleIds }
                    .take(RecommendationMaxPages)
                    .map { it.item }

                LibraryUiState.Content(
                    latestItems = recommendations,
                    watchHistoryItems = visibleWatchHistory,
                    sections = visibleSections,
                )
            }
        }

    private fun buildRecommendationDraft(): List<RecommendationDraftEntry> =
        measureDiagnostic(LibraryWorkloadPhases.Recommendation) {
            buildLibraryRecommendationDraft(
                LibraryRecommendationInput(
                    sections = allSections,
                    watchHistory = allWatchHistory,
                    preference = categoryEditor.cachedPreference,
                    knownLibraryIds = attributionResolver.knownLibraryIds,
                    attribution = attributionResolver.attributionMap,
                ),
            )
        }

    /** 分类管理弹窗打开：记录偏好快照，用于退出时判断净变化（ADR-0035）。 */
    fun onCategorySheetOpen() {
        categoryEditor.onSheetOpen()
    }

    /**
     * 分类管理弹窗退出（ADR-0035）：与打开时快照比较，有净变化才持久化偏好 + 本地重组页面（一次）；
     * 无变化则完全跳过（不持久化、不重组、不动画）。
     */
    fun onCategorySheetDismiss() {
        categoryEditor.onSheetDismiss {
            _state.value = when (val current = _state.value) {
                is LibraryUiState.Partial -> (buildContentState() as? LibraryUiState.Content)?.let {
                    current.copy(
                        latestItems = it.latestItems,
                        watchHistoryItems = it.watchHistoryItems,
                        sections = it.sections,
                    )
                } ?: current
                else -> buildContentState()
            }
        }
    }

    /**
     * 修改单个分类的勾选状态（ADR-0035）：仅更新偏好与弹窗数据源，即时反映到弹窗复选框；
     * 不持久化、不重组页面——延迟到退出弹窗（[onCategorySheetDismiss]）一次性应用。
     */
    fun setCategoryVisible(libraryId: LibraryId, visible: Boolean) {
        categoryEditor.setVisible(libraryId, visible)
    }

    /**
     * 按新顺序重排分类偏好（ADR-0035）：仅更新偏好、弹窗列表顺序与数据源；
     * 不持久化、不重组页面——延迟到退出弹窗（[onCategorySheetDismiss]）一次性应用。
     */
    fun reorderCategories(orderedIds: List<LibraryId>) {
        categoryEditor.reorder(orderedIds)
    }
}
