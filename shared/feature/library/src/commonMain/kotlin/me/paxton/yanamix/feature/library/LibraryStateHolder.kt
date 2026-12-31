package me.paxton.yanamix.feature.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.isSuperseded
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaSort
import me.paxton.yanamix.domain.media.MediaSortField
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PageRequest
import me.paxton.yanamix.domain.media.SortDirection
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.repository.SessionIdentity
import me.paxton.yanamix.ui.strings.UiText
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.reconcile
import me.paxton.yanamix.ui.strings.AppStrings

// 推荐区页数硬上限（用户明确要求 2026-07-19）：RecommendationPager 一条目 = 一页，页数过多影响浏览体验。
// 同时用作本地合成/出口截断的目标，保证「任何情况下推荐区页数 ≤ 10」。
private const val RecommendationMaxPages: Int = 10

// [RecommendationLibraryAffinityFactor]、[RecommendationDraftEntry] 与推荐纯算法（亲和排序、
// 确定性洗牌、归属判定）已迁至同包 LibraryRecommendationProjection.kt（2026-10-13 行为等价迁移）。

private sealed interface LibraryLoadBranchResult {
    data class Failure(val error: DomainError) : LibraryLoadBranchResult
    data class Loaded(
        val orderedLibraries: List<LibrarySummary>,
        val preference: LibraryCategoryPreference,
        val preferenceChanged: Boolean,
        val sectionResults: List<Pair<LibrarySummary, ObservedRead<List<MediaItem>>>>,
        val libraryFailure: DomainError?,
    ) : LibraryLoadBranchResult
    data object Superseded : LibraryLoadBranchResult
}

private data class ObservedRead<T>(
    val value: T?,
    val failure: DomainError?,
)

class LibraryStateHolder(
    private val mediaRepo: MediaRepository,
    private val categoryPreferenceRepo: LibraryCategoryPreferenceRepository,
    private val serverId: ServerId,
    private val scope: CoroutineScope,
    private val dataChangeBus: DataChangeBus,
    // 可选启动工作负载诊断：默认 null 时全部诊断走原调用路径（不读时钟、不建事件、不新增 Job/IO）。
    // 见 LibraryWorkloadDiagnostics 与 docs/work/61b28a71-ee28-40cb-afe3-91d9f261ec43-library-startup-jank/plan.md Task 1。
    private val diagnostics: LibraryWorkloadDiagnostics? = null,
) {
    private val _state = MutableStateFlow<LibraryUiState>(LibraryUiState.Loading)
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    // 分类管理弹窗数据源（全部分类含未勾选，按偏好顺序）。设为可观察 StateFlow，让弹窗的
    // 勾选 / 排序改动即时反映到弹窗自身 UI，而无需触发页面重组或网络请求（ADR-0035：延迟到退出弹窗才应用）。
    private val _categories = MutableStateFlow<List<LibraryCategoryUi>>(emptyList())
    val categories: StateFlow<List<LibraryCategoryUi>> = _categories.asStateFlow()

    // 最近一次加载得到的对齐分类列表与偏好，供分类管理弹窗的勾选/排序即时更新。
    private var cachedLibraries: List<me.paxton.yanamix.domain.media.LibrarySummary> = emptyList()
    private var cachedPreference: LibraryCategoryPreference = LibraryCategoryPreference.Empty

    // 完整已加载数据集（ADR-0035）：保留「全部分类」（含隐藏）的分区、完整继续观看，
    // 使退出弹窗后的重组纯本地完成（过滤 + 排序），不触发任何网络请求，从而让重排动画连续不闪断。
    private var allSections: List<LibrarySection> = emptyList()
    private var allWatchHistory: List<MediaItem> = emptyList()

    // 推荐区定稿候选池（ADR-0035 推荐侧补述 + 本提案）：每次「真加载」时生成一次并缓存，后续屏蔽切换
    // 不重算、只按可见集合从该池过滤（被屏蔽库条目就地剔除并从池内剩余项补满 10）。
    // 池内条目已按生成顺序排好；由 [buildRecommendationDraft] 产出：有继续观看时按亲和度推算，
    // 无继续观看时按伪随机精选。池中不包含正在继续观看的条目。
    // 每条带 [RecommendationDraftEntry.sourceLibraryId]（分区 browse 归属），过滤时优先用它，
    // 避免 item.libraryId 缺失/非顶层时 isItemVisible 的「无归属保留」把屏蔽库内容漏进推荐区。
    private var recommendationDraft: List<RecommendationDraftEntry> = emptyList()

    // 条目 itemId -> 顶层库 libraryId 归属映射（ADR-0035），在 load 时对「自身 libraryId 不指向已知顶层库」的
    // 条目（剧集按 seriesId、parentId 缺失/指向子文件夹的电影按自身 id）解析一次并缓存，
    // 使按可见性过滤继续观看 / 推荐时同步判定。未解析者不入表 -> 过滤时保留（不误伤）。
    private val itemLibraryById: MutableMap<MediaId, LibraryId> = mutableMapOf()

    // 本服务器全部顶层库 id（含隐藏）。用于判断某条目自身的 libraryId 是否可信：
    // 若在此集合内则直接采信（平库，零请求）；否则（null 或指向非顶层库节点）走祖先链归属解析。
    private var knownLibraryIds: Set<LibraryId> = emptySet()

    // 分类管理弹窗打开时的偏好快照（ADR-0035）：用于退出弹窗时判断是否有净变化。
    // 非空表示弹窗处于打开态；退出时与 cachedPreference 比较，有变化才持久化 + 本地重组，无变化则完全跳过。
    private var preEditPreference: LibraryCategoryPreference? = null

    // ADR-0041：继续观看行的脏标记。收到「观看状态变更 / 播放结束」事件时置位（本页不在栈顶，不立即重读），
    // 待页面下次可见（Route 层调 onVisible）时才重读继续观看，成功后清位；重读失败保留旧数据并保留脏位。
    private var dirtyWatchHistory: Boolean = false

    private var cacheObservationJob: Job? = null

    /**
     * 每个媒体库的分区订阅，按 [LibraryId] 索引，由 [syncSectionSubscriptions] 增量维护。
     *
     * 为什么需要它：这些订阅原先直接建在外层 `collectLatest` 的 lambda 里，导致库清单每发射一次
     * 就整体重建（详见 [syncSectionSubscriptions] 的注释与 `LibrarySubscriptionRebuildTest`）。
     * 把 job 提到 lambda 之外持有，才能做到「身份不变则复用」。
     *
     * 生命周期与 [cacheObservationJob] 一致：这些 job 是它的子协程，故它被取消时它们一并取消；
     * 表本身在 [startLoad] 清空，避免下一代加载把上一代
     * 已取消的 job 当成「已有订阅」。
     */
    private val sectionSubscriptionJobs = mutableMapOf<LibraryId, Job>()

    // request-ownership.md：主加载的请求归属。新意图（初次加载 / forceRefresh / retry）经 [startLoad]
    // 自增 [loadGeneration] 并取消上一个 [loadJob]；[load] 把这一代号透传到每个提交点，旧代的迟到结果
    // 一律丢弃——既不写共享缓存（allSections 等）也不提交状态，杜绝旧请求覆盖新意图（§2/§3/§4）。
    private var loadJob: Job? = null
    private var loadGeneration: Long = 0L
    private var watchHistoryReloadGeneration: Long = 0L
    // 当前已提交内容与内存归属缓存所属的会话标识（由 MediaRepository.currentSessionIdentity 提供，不含凭证）。
    // 同服切换账号后 holder 被复用时，用于隔离上一账号的内容、归属映射与旧订阅。
    private var activeSessionIdentity: String? = null

    init {
        startLoad(CachePolicy.Default)
        observeDataChanges()
    }

    // 诊断默认关闭时直接执行原 block。显式 if/else 而不是 `diagnostics?.measure(...) ?: block()`：
    // 后者在 block 合法返回 null 时会再执行一次，改变业务调用次数。
    private fun <T> measureDiagnostic(phase: String, block: () -> T): T {
        val diagnostics = diagnostics ?: return block()
        return diagnostics.measure(phase, block)
    }

    private suspend fun <T> measureDiagnosticSuspend(phase: String, block: suspend () -> T): T {
        val diagnostics = diagnostics ?: return block()
        return diagnostics.measureSuspend(phase, block)
    }

    private fun diagnosticMarker(phase: String) {
        diagnostics?.marker(phase)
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

    private fun sessionChangedMessage(): String = "Session changed. Please try again."

    private fun sessionChangedUiText(): UiText = UiText.Resource(AppStrings.error_session_changed)

    private fun sessionIdentityReadFailedMessage(): String = "Failed to read current session. Please try again."

    private fun sessionIdentityReadFailedUiText(): UiText = UiText.Resource(AppStrings.error_session_identity_read_failed)

    private fun clearInMemorySessionState() {
        cachedLibraries = emptyList()
        cachedPreference = LibraryCategoryPreference.Empty
        allSections = emptyList()
        allWatchHistory = emptyList()
        recommendationDraft = emptyList()
        itemLibraryById.clear()
        knownLibraryIds = emptySet()
        preEditPreference = null
        _categories.value = emptyList()
        dirtyWatchHistory = false
    }

    private fun handleCurrentGenerationSuperseded(
        generation: Long,
        session: LibraryObservationSession? = null,
    ) {
        if (generation != loadGeneration) return
        if (session != null && !session.job.isActive) return
        cacheObservationJob?.cancel()
        cacheObservationJob = null
        sectionSubscriptionJobs.clear()
        clearInMemorySessionState()
        activeSessionIdentity = null
        _state.value = LibraryUiState.Error(sessionChangedMessage(), sessionChangedUiText())
    }

    /**
     * 启动一次「主加载」（request-ownership.md §2）：自增代号、取消上一个主加载 job，再以新代号启动 [load]。
     * 同步执行（不额外包 launch），使代号自增与 job 取消在调用点即刻生效，符合 §3「取代即刻清旧、不依赖
     * 被取消协程的尾语句」。
     */
    private fun startLoad(
        cachePolicy: CachePolicy,
        preserveOnError: LibraryUiState? = null,
    ) {
        val generation = ++loadGeneration
        // 每代加载开始标记：在 launch 之前记录，包含协程调度前的时间边界。
        diagnosticMarker(LibraryWorkloadPhases.LoadBegin)
        cacheObservationJob?.cancel()
        cacheObservationJob = null
        // 子 job 随 cacheObservationJob 取消，但表必须清空：否则下一代 syncSectionSubscriptions
        // 会把已取消的 job 当成「已有订阅」而跳过新建，那一库将永远收不到数据。
        sectionSubscriptionJobs.clear()
        loadJob?.cancel()
        val session = LibraryObservationSession(scope)
        cacheObservationJob = session.job
        loadJob = scope.launch {
            try {
                load(cachePolicy, generation, preserveOnError, session)
            } finally {
                if (!session.isCommitted) session.job.cancel()
            }
        }
    }

    // ADR-0041：媒体库只关心影响「继续观看」行的变更——显式 mark watched/unwatched 与播放结束。
    // 只置脏、不在此重读（本页多处于离屏），把重读推迟到可见边界，避免离屏页被频繁唤醒发网络请求。
    private fun observeDataChanges() {
        scope.launch {
            dataChangeBus.events.collect { event ->
                when (event) {
                    is DataChangeEvent.WatchedChanged,
                    is DataChangeEvent.PlaybackProgressChanged,
                    -> {
                        if (event.serverId == serverId) dirtyWatchHistory = true
                    }
                    is DataChangeEvent.FavoriteChanged -> Unit // 收藏不影响媒体库任何行
                    is DataChangeEvent.LibraryCategoryPreferenceChanged -> Unit
                    else -> Unit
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
        scope.launch { reloadWatchHistory() }
    }

    private suspend fun reloadWatchHistory() {
        // 与 reloadFromCacheSilently 同理：本路径不是新意图、不自增代号，只记下启动时的代号。
        val generation = loadGeneration
        val reloadGen = ++watchHistoryReloadGeneration
        // 只有已进入 Content 态才做局部重读；Loading/Error/Empty 态由既有 load/retry 负责，不在此干预。
        val current = _state.value
        if (current !is LibraryUiState.Content && current !is LibraryUiState.Partial) return
        val originSession = activeSessionIdentity?.let { SessionIdentityRead.Active(it) } ?: readSessionIdentity()
        if (generation != loadGeneration || reloadGen != watchHistoryReloadGeneration) return
        when (originSession) {
            is SessionIdentityRead.Failed -> {
                setWatchHistoryReloadFailure(generation, reloadGen, originSession.message)
                return
            }
            SessionIdentityRead.LoggedOut -> {
                handleCurrentGenerationSuperseded(generation)
                return
            }
            else -> Unit
        }
        // ForceRefresh 而非 Default：ADR-0052 把 watchHistory 变成「缓存 + TTL=0」端点后，Default 会
        // **先返回本地快照**。而本路径的前提是「已知别处改过观看状态」，要的就是服务器真值——
        // 若拿缓存就清脏（`dirtyWatchHistory = false`），脏标记的契约「只有成功取得真值才清」就破了。
        val result = awaitObserved(mediaRepo.observeWatchHistory(watchHistoryQuery(CachePolicy.ForceRefresh)))
        if (generation != loadGeneration || reloadGen != watchHistoryReloadGeneration) return
        if (result.failure?.isSuperseded == true) {
            handleCurrentGenerationSuperseded(generation)
            return
        }
        when (val check = checkSession(originSession)) {
            SessionCheckResult.Valid -> Unit
            SessionCheckResult.Superseded -> {
                handleCurrentGenerationSuperseded(generation)
                return
            }
            is SessionCheckResult.Failed -> {
                setWatchHistoryReloadFailure(generation, reloadGen, check.message)
                return
            }
        }
        when {
            result.failure == null && result.value != null -> {
                // 归属解析后按可见性过滤，与 load 路径一致；成功才清脏。
                val resolvedAttribution = when (
                    val attribution = measureDiagnosticSuspend(LibraryWorkloadPhases.Attribution) {
                        resolveAttribution(result.value)
                    }
                ) {
                    AttributionResolution.Superseded -> {
                        if (generation == loadGeneration && reloadGen == watchHistoryReloadGeneration) {
                            handleCurrentGenerationSuperseded(generation)
                        }
                        return
                    }
                    is AttributionResolution.Resolved -> attribution.entries
                }
                // 期间被 forceRefresh/retry 或更新的 reloadWatchHistory 接管：主加载/新重读会带回真值并自行提交，
                // 本次不提交也不清脏——脏位由那条路径下次可见时再处理，不静默清脏（ADR-0041）。
                if (generation != loadGeneration || reloadGen != watchHistoryReloadGeneration) return
                when (val check = checkSession(originSession)) {
                    SessionCheckResult.Valid -> Unit
                    SessionCheckResult.Superseded -> {
                        handleCurrentGenerationSuperseded(generation)
                        return
                    }
                    is SessionCheckResult.Failed -> {
                        setWatchHistoryReloadFailure(generation, reloadGen, check.message)
                        return
                    }
                }
                val latestState = _state.value
                if (latestState !is LibraryUiState.Content && latestState !is LibraryUiState.Partial) return
                itemLibraryById.putAll(resolvedAttribution)
                allWatchHistory = result.value
                // 继续观看变化即口味信号变化：重生推荐定稿池（本提案）。
                recommendationDraft = buildRecommendationDraft()
                _state.value = buildContentState().let { rebuilt ->
                    // buildContentState 在无可见分区时返回 Empty；此处刷新继续观看 + 推荐（定稿池已因口味信号重生）。
                    when {
                        latestState is LibraryUiState.Content && rebuilt is LibraryUiState.Content -> latestState.copy(
                            watchHistoryItems = rebuilt.watchHistoryItems,
                            latestItems = rebuilt.latestItems,
                        )
                        latestState is LibraryUiState.Partial && rebuilt is LibraryUiState.Content -> {
                            // ADR-0062 v1.1（缺陷四的对称面）：本次重读**成功**，故该来源的失败已解除，
                            // 必须撤掉它的错误项——否则上一次失败留下的 WatchHistory 错误会永久钉住
                            // 胶囊提示，即使继续观看早已刷新成功。
                            //
                            // 本路径有权这么做，而 reloadFromCacheSilently 没有：这里走的是
                            // `ForceRefresh`（服务器真值，见上方 cachePolicy 说明），那条走 `CacheOnly`
                            // （只读本地快照，无从判断网络是否恢复）。
                            // 分区侧的失败不受影响，只有它们全被撤销后才降回 Content。
                            val remaining = latestState.errors
                                .filterNot { it.source == LibraryLoadFailureSource.WatchHistory }
                            if (remaining.isEmpty()) {
                                LibraryUiState.Content(
                                    latestItems = rebuilt.latestItems,
                                    watchHistoryItems = rebuilt.watchHistoryItems,
                                    sections = latestState.sections,
                                    isRefreshing = latestState.isRefreshing,
                                )
                            } else {
                                latestState.copy(
                                    watchHistoryItems = rebuilt.watchHistoryItems,
                                    latestItems = rebuilt.latestItems,
                                    errors = remaining,
                                )
                            }
                        }
                        else -> latestState
                    }
                }
                dirtyWatchHistory = false
            }
            // 重读失败：保留旧继续观看数据 + 保留脏位，下次可见再试；不伪造成功、不置 Error 覆盖整页（ADR-0041）。
            //
            // ADR-0062 v1.1（缺陷四）：但**必须让失败可见**。原先直接 Unit 会让「已知别处改过观看状态、
            // 重读却失败」变成完全无声——用户看到的继续观看行是旧数据，却没有任何迹象表明它没刷上。
            // 故 Content 升格 Partial 并带上 WatchHistory 失败；已是 Partial 则合并该来源的错误
            // （去重：同来源只保留一条，避免多次重读把提示堆成一串）。
            else -> {
                if (generation != loadGeneration) return
                val latestState = _state.value
                if (latestState !is LibraryUiState.Content && latestState !is LibraryUiState.Partial) return
                val failure = LibraryLoadFailure(
                    source = LibraryLoadFailureSource.WatchHistory,
                    message = result.failure?.message ?: "Watch history did not produce a value.",
                )
                _state.value = when (latestState) {
                    is LibraryUiState.Content -> LibraryUiState.Partial(
                        latestItems = latestState.latestItems,
                        watchHistoryItems = latestState.watchHistoryItems,
                        sections = latestState.sections,
                        errors = listOf(failure),
                        isRefreshing = latestState.isRefreshing,
                    )
                    is LibraryUiState.Partial -> latestState.copy(
                        errors = latestState.errors
                            .filterNot { it.source == LibraryLoadFailureSource.WatchHistory } + failure,
                    )
                }
            }
        }
    }

    private fun setWatchHistoryReloadFailure(generation: Long, reloadGen: Long, message: String) {
        if (generation != loadGeneration || reloadGen != watchHistoryReloadGeneration) return
        val latestState = _state.value
        if (latestState !is LibraryUiState.Content && latestState !is LibraryUiState.Partial) return
        val failure = LibraryLoadFailure(
            source = LibraryLoadFailureSource.WatchHistory,
            message = message,
        )
        _state.value = when (latestState) {
            is LibraryUiState.Content -> LibraryUiState.Partial(
                latestItems = latestState.latestItems,
                watchHistoryItems = latestState.watchHistoryItems,
                sections = latestState.sections,
                errors = listOf(failure),
                isRefreshing = latestState.isRefreshing,
            )
            is LibraryUiState.Partial -> latestState.copy(
                errors = latestState.errors
                    .filterNot { it.source == LibraryLoadFailureSource.WatchHistory } + failure,
            )
        }
    }

    fun retry() {
        forceRefresh()
    }

    /**
     * ADR-0041 §5 / ADR-0043：手动刷新（触控下拉 / 桌面 F5 / TV 菜单键）。绕过缓存与脏标记，
     * 走 `ForceRefresh` 无条件重读。已在 Content 态则保留旧内容、只置 `isRefreshing` 叠加态（不闪整页
     * Loading）；非 Content 态由 [load] 走整页 Loading（无旧内容可保留）。语义独立于 [onVisible]（脏标记重读）。
     * `retry()`（错误态重试）复用同一路径。
     */
    fun forceRefresh() {
        val current = _state.value
        if (current is LibraryUiState.Content || current is LibraryUiState.Partial) {
            if (
                (current is LibraryUiState.Content && current.isRefreshing) ||
                (current is LibraryUiState.Partial && current.isRefreshing)
            ) return
            // 立即置刷新叠加态，再交给 startLoad 取代旧主加载（request-ownership.md §3：
            // 取代方即刻写标志，不依赖被取消协程的尾语句去清旧标志）。
            _state.value = when (current) {
                is LibraryUiState.Content -> current.copy(isRefreshing = true)
                is LibraryUiState.Partial -> current.copy(isRefreshing = true)
            }
            // 内容态手动刷新失败时保留旧内容（ADR-0041 §4.5 / ADR-0043 决策）：把刷新前内容传入 load，
            // 失败分支恢复该内容并清 isRefreshing，而非以 Error 覆盖整页。
            startLoad(CachePolicy.ForceRefresh, preserveOnError = current)
        } else {
            startLoad(CachePolicy.ForceRefresh)
        }
    }

    /**
     * 继续观看的查询。与 [sectionQuery] 同理必须三处共用：`watchHistory` 已是缓存端点（ADR-0052），
     * 参数差一个字就是另一份快照、必然 CacheOnly 未命中。
     */
    private fun watchHistoryQuery(cachePolicy: CachePolicy) = MediaQuery(
        serverId = serverId,
        mediaTypes = setOf(MediaType.Movie, MediaType.Episode),
        cachePolicy = cachePolicy,
    )

    /**
     * 每库 rail 的查询：只要该库**最新 15 条**。抽出来是因为静默重读（[reloadFromCacheSilently]）
     * 必须用与 [load] 完全一致的参数——`browse` 的缓存键把 `recursive` / `sort` / `page.limit` 全编进去，
     * 参数差一个字就是另一份快照、必然 CacheOnly 未命中。
     */
    private fun sectionQuery(libraryId: me.paxton.yanamix.domain.id.LibraryId, cachePolicy: CachePolicy) = MediaQuery(
        serverId = serverId,
        libraryId = libraryId,
        mediaTypes = setOf(MediaType.Movie, MediaType.Series),
        sort = MediaSort(MediaSortField.CreatedAt, SortDirection.Descending),
        page = PageRequest(limit = 15),
        cachePolicy = cachePolicy,
    )

    /**
     * @param generation 本次主加载的代号（见 [startLoad]）。每个提交点都先校验它仍等于 [loadGeneration]，
     *   否则说明已被更新的意图取代：直接返回，既不写共享缓存也不提交状态（request-ownership.md §3）。
     * @param preserveOnError 非空表示本次为「内容态手动刷新」：任一数据源失败时恢复该内容（清 isRefreshing）、
     *   保留旧数据，不以 Error 覆盖整页（ADR-0041 §4.5：失败保留旧数据，不伪造成功、不静默清脏）。
     *   为空则为初次加载 / 错误重试：失败走整页 Error（既有语义）。
     */
    private suspend fun load(
        cachePolicy: CachePolicy,
        generation: Long,
        preserveOnError: LibraryUiState? = null,
        session: LibraryObservationSession,
    ) {
        // 仅当前代可提交。旧代被取代时无需在此清 isRefreshing——取代方 forceRefresh 已即刻重置该标志。
        fun isCurrent(): Boolean = generation == loadGeneration && session.job.isActive
        if (!isCurrent()) return
        fun applyFailureState(
            preserved: LibraryUiState?,
            message: String,
            failures: List<LibraryLoadFailure> = emptyList(),
            messageText: UiText? = null,
        ) {
            if (!isCurrent()) return
            val errors = failures.ifEmpty {
                listOf(LibraryLoadFailure(source = LibraryLoadFailureSource.LibrarySection, message = message))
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
                else -> LibraryUiState.Error(message, messageText)
            }
        }
        val requestSession = readSessionIdentity()
        if (!isCurrent()) return
        when (requestSession) {
            is SessionIdentityRead.Failed -> {
                applyFailureState(preserveOnError, requestSession.message, messageText = sessionIdentityReadFailedUiText())
                return
            }
            SessionIdentityRead.LoggedOut -> {
                clearInMemorySessionState()
                activeSessionIdentity = null
                applyFailureState(null, sessionChangedMessage(), messageText = sessionChangedUiText())
                return
            }
            else -> Unit
        }
        val requestSessionId = (requestSession as? SessionIdentityRead.Active)?.value
        val sessionSwitched = activeSessionIdentity != null &&
            requestSessionId != null &&
            requestSessionId != activeSessionIdentity
        val effectivePreserveOnError = if (sessionSwitched) {
            clearInMemorySessionState()
            activeSessionIdentity = null
            _state.value = LibraryUiState.Loading
            null
        } else {
            preserveOnError
        }
        if (_state.value !is LibraryUiState.Content && _state.value !is LibraryUiState.Partial) {
            _state.value = LibraryUiState.Loading
        }
        // 失败落地：内容态刷新→恢复旧内容（清 isRefreshing）；否则整页 Error。
        fun fail(message: String, failures: List<LibraryLoadFailure> = emptyList()) {
            if (!isCurrent()) return
            // ADR-0062 v1.1（缺陷四）：保留旧内容时必须**带上本次失败**，否则刷新失败后胶囊无任何提示，
            // 用户会以为刷新成功了。ADR-0062 已取代 ADR-0043 的「静默」条款：既然部分失败要提示，
            // 全部失败更该提示。无可归类的具体失败项时兜一条整体失败，不伪造为成功。
            val errors = failures.ifEmpty {
                listOf(LibraryLoadFailure(source = LibraryLoadFailureSource.LibrarySection, message = message))
            }
            _state.value = when (val preserved = effectivePreserveOnError) {
                is LibraryUiState.Content -> LibraryUiState.Partial(
                    latestItems = preserved.latestItems,
                    watchHistoryItems = preserved.watchHistoryItems,
                    sections = preserved.sections,
                    errors = errors,
                    isRefreshing = false,
                )
                is LibraryUiState.Partial -> preserved.copy(errors = errors, isRefreshing = false)
                else -> LibraryUiState.Error(message)
            }
        }

        val (watchHistoryResult, libraryBranchResult) = coroutineScope {
            val watchHistory = async {
                awaitInitial(
                    observeSession(session, mediaRepo.observeWatchHistory(watchHistoryQuery(cachePolicy)), LibraryWorkloadPhases.WatchHistoryObservation) { resource, revalidation ->
                        updateWatchHistory(generation, resource, revalidation)
                    },
                    LibraryWorkloadPhases.WatchHistoryInitial,
                )
            }
            val libraryBranch = async {
                val libsResult = awaitInitial(
                    observeSession(session, mediaRepo.observeLibraries(LibraryQuery(serverId, cachePolicy = cachePolicy)), LibraryWorkloadPhases.LibrariesObservation) { resource, revalidation ->
                        updateLibraries(session, generation, resource, revalidation)
                    },
                    LibraryWorkloadPhases.LibrariesInitial,
                )
                if (!isCurrent() || libsResult.failure?.isSuperseded == true) {
                    return@async LibraryLoadBranchResult.Superseded
                }
                when (val check = checkSession(requestSession)) {
                    SessionCheckResult.Valid -> Unit
                    SessionCheckResult.Superseded -> return@async LibraryLoadBranchResult.Superseded
                    is SessionCheckResult.Failed -> return@async LibraryLoadBranchResult.Failure(
                        DomainError.StorageFailure(check.message),
                    )
                }
                val libraries = libsResult.value
                    ?: return@async LibraryLoadBranchResult.Failure(
                        libsResult.failure ?: DomainError.ExternalFailure("Libraries did not produce a value."),
                    )

                val preferenceResult = categoryPreferenceRepo.get(serverId)
                if (!isCurrent()) {
                    return@async LibraryLoadBranchResult.Superseded
                }
                when (val check = checkSession(requestSession)) {
                    SessionCheckResult.Valid -> Unit
                    SessionCheckResult.Superseded -> return@async LibraryLoadBranchResult.Superseded
                    is SessionCheckResult.Failed -> return@async LibraryLoadBranchResult.Failure(
                        DomainError.StorageFailure(check.message),
                    )
                }
                // 读失败仍以空偏好展示（不阻断页面），但空偏好对任何非空库列表都判 changed：
                // 只有读取成功的偏好才允许回写，否则一次读失败就会覆盖存储里的隐藏与排序。
                val preference = when (preferenceResult) {
                    is DomainResult.Success -> preferenceResult.value
                    is DomainResult.Failure -> LibraryCategoryPreference.Empty
                }
                val reconciled = preference.reconcile(libraries)
                val preferenceReadSucceeded = preferenceResult is DomainResult.Success
                val sectionResults = coroutineScope {
                    reconciled.orderedLibraries.map { lib ->
                        async {
                            val observation = observeSession(session, mediaRepo.observeBrowse(sectionQuery(lib.id, cachePolicy)), LibraryWorkloadPhases.BrowseObservation) { resource, revalidation ->
                                updateSection(generation, lib.id, resource, revalidation)
                            }
                            sectionSubscriptionJobs[lib.id] = observation.job
                            lib to awaitInitial(
                                observation,
                                LibraryWorkloadPhases.BrowseInitial,
                            )
                        }
                    }.map { it.await() }
                }
                if (
                    !isCurrent() ||
                    sectionResults.any { (_, read) -> read.failure?.isSuperseded == true }
                ) {
                    return@async LibraryLoadBranchResult.Superseded
                }
                when (val check = checkSession(requestSession)) {
                    SessionCheckResult.Valid -> Unit
                    SessionCheckResult.Superseded -> return@async LibraryLoadBranchResult.Superseded
                    is SessionCheckResult.Failed -> return@async LibraryLoadBranchResult.Failure(
                        DomainError.StorageFailure(check.message),
                    )
                }
                LibraryLoadBranchResult.Loaded(
                    orderedLibraries = reconciled.orderedLibraries,
                    preference = reconciled.preference,
                    preferenceChanged = preferenceReadSucceeded && reconciled.changed,
                    sectionResults = sectionResults,
                    libraryFailure = libsResult.failure,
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
        when (val check = checkSession(requestSession)) {
            SessionCheckResult.Valid -> Unit
            SessionCheckResult.Superseded -> {
                handleCurrentGenerationSuperseded(generation, session)
                return
            }
            is SessionCheckResult.Failed -> {
                fail(check.message)
                return
            }
        }

        val librarySnapshot = when (libraryBranchResult) {
            is LibraryLoadBranchResult.Failure -> {
                // libraries 端点本身失败：整页无骨架可用。带一条 LibrarySection 归属的失败项，
                // 使内容态刷新时胶囊仍能提示（libraryName 为空——失败的是骨架而非某个具体库）。
                fail(
                    libraryBranchResult.error.message,
                    listOf(
                        LibraryLoadFailure(
                            source = LibraryLoadFailureSource.LibrarySection,
                            message = libraryBranchResult.error.message,
                        ),
                    ),
                )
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
                message = failure.message,
            )
        }
        librarySnapshot.libraryFailure?.let { failure ->
            watchHistoryErrors += LibraryLoadFailure(
                source = LibraryLoadFailureSource.LibrarySection,
                message = failure.message,
            )
        }

        // 对齐后若与存储不一致（剔除失效分类 / 落地新分类默认可见），回写清理后的偏好。
        if (librarySnapshot.preferenceChanged) {
            when (val check = checkSession(requestSession)) {
                SessionCheckResult.Valid -> Unit
                SessionCheckResult.Superseded -> {
                    handleCurrentGenerationSuperseded(generation, session)
                    return
                }
                is SessionCheckResult.Failed -> {
                    fail(check.message)
                    return
                }
            }
            categoryPreferenceRepo.set(serverId, librarySnapshot.preference)
            if (!isCurrent()) return
            when (val check = checkSession(requestSession)) {
                SessionCheckResult.Valid -> Unit
                SessionCheckResult.Superseded -> {
                    handleCurrentGenerationSuperseded(generation, session)
                    return
                }
                is SessionCheckResult.Failed -> {
                    fail(check.message)
                    return
                }
            }
        }
        // 全部顶层库 id（含隐藏），用于归属解析时判断条目自身 libraryId 是否可信（ADR-0035）。
        val resolvedKnownLibraryIds = librarySnapshot.orderedLibraries.mapTo(mutableSetOf()) { it.id }

        // ADR-0035：加载「全部分类」（含隐藏）的分区，构成完整数据集，使退出弹窗后的显隐/排序变化纯本地重组。
        // 单库分区 browse 走缓存（CachingMediaRepository），首次之后为缓存命中；不是每次翻动都请求全部库。
        val sections = mutableListOf<LibrarySection>()
        val sectionErrors = mutableListOf<LibraryLoadFailure>()
        // 上一轮已取得的分区内容，按库 id 索引：失败分区据此保留旧 items（ADR-0062）。
        val previousItemsByLibrary = allSections.associate { it.library.id to it.items }
        librarySnapshot.sectionResults.forEach { (lib, itemsResult) ->
            // 并发读取期间可能被取代：全部子任务仍受 loadJob 结构化取消，迟到结果不得进入归约或提交。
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
                        message = failure.message,
                    )
                    // ADR-0062：失败分区不再被整段丢弃。带上一轮旧 items + Degraded 入列，
                    // 使随后的 `allSections = sections` 不会把本地已有内容抹掉（旧行为下该 rail 会直接消失）。
                    // 本地也没有旧内容时 items 为空，由 UI 渲染等高错误占位；两者的区分即 items.isEmpty()。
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

        // 全部分区都失败**且**本地都没有旧内容时才没有任何可展示内容，沿用整页 Error。
        // 只要有任一分区仍持有内容（本轮成功或保留了旧 items），就继续走内容态——
        // 这同时消除了旧行为的不一致：全部失败会经 fail() 保留旧内容，部分失败却把数据丢了。
        if (sections.isNotEmpty() && sections.all { it.items.isEmpty() }) {
            // 这里必有至少一条错误：分区全空只可能因为全部失败，或本就没有内容（后者上游已返回 Empty）。
            val message = (watchHistoryErrors + sectionErrors).firstOrNull()?.message
            if (message != null) {
                fail(message)
                return
            }
        }

        // 继续观看中「自身 libraryId 不指向已知顶层库」的条目：解析其顶层库归属（ADR-0035），
        // 先本地归属缓存、未命中走祖先链兜底。剧集按 seriesId 解析；parentId 缺失/指向子文件夹的电影按自身 id 解析。
        // 平库条目（libraryId 已是已知顶层库）直接采信，不发请求。
        val resolvedAttribution = if (sections.isEmpty()) emptyMap() else {
            when (
                val attribution = measureDiagnosticSuspend(LibraryWorkloadPhases.Attribution) {
                    resolveAttribution(watchHistoryItems, resolvedKnownLibraryIds)
                }
            ) {
                AttributionResolution.Superseded -> {
                    handleCurrentGenerationSuperseded(generation, session)
                    return
                }
                is AttributionResolution.Resolved -> attribution.entries
            }
        }
        // 归属解析含网络往返，是本次加载最后一个悬挂点：此后才写共享缓存并提交。
        if (!isCurrent()) return
        when (val check = checkSession(requestSession)) {
            SessionCheckResult.Valid -> Unit
            SessionCheckResult.Superseded -> {
                handleCurrentGenerationSuperseded(generation, session)
                return
            }
            is SessionCheckResult.Failed -> {
                fail(check.message)
                return
            }
        }

        // attribution 之后进入无挂起提交区：只有当前代能一次性替换分类快照、归属映射与内容快照，
        // 避免旧代在 attribution 挂起期间提前污染分类弹窗或后续本地重组输入。
        activeSessionIdentity = requestSessionId
        cachedLibraries = librarySnapshot.orderedLibraries
        cachedPreference = librarySnapshot.preference
        knownLibraryIds = resolvedKnownLibraryIds
        _categories.value = buildCategories()
        itemLibraryById.putAll(resolvedAttribution)

        allWatchHistory = watchHistoryItems
        allSections = sections
        // 真加载路径：生成一次推荐定稿池（本提案），后续屏蔽切换只从该池过滤、不重算。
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
        // 原子首内容提交完成：释放同一代 producer 的背压，继续收后续发射。
        diagnosticMarker(LibraryWorkloadPhases.ContentCommit)
        session.commit()
    }

    /**
     * 首次读取：消费同一 Flow 的 `first`，不额外 collect、不 share、不改查询/缓存策略。
     * [phase] 非空时用挂起区间包住整个 `first` 生命周期（正常取到值后结束）；为空表示本路径不测。
     */
    private suspend fun <T> awaitObserved(
        flow: Flow<Resource<T>>,
        phase: String? = null,
    ): ObservedRead<T> {
        val read: suspend () -> ObservedRead<T> = {
            val resource = flow.first { emission ->
                emission.value != null || !emission.isRevalidating || emission.lastFailure != null
            }
            ObservedRead(
                value = resource.value,
                failure = resource.lastFailure,
            )
        }
        return if (phase == null) read() else measureDiagnosticSuspend(phase) { read() }
    }

    private suspend fun <T> awaitInitial(
        observation: LibraryObservationSession.Observation<T>,
        phase: String,
    ): ObservedRead<T> = measureDiagnosticSuspend(phase) {
        val resource = observation.initial.await()
        ObservedRead(resource.value, resource.lastFailure)
    }

    private fun <T> observeSession(
        session: LibraryObservationSession,
        source: Flow<Resource<T>>,
        phase: String,
        initialSnapshot: Boolean = true,
        update: suspend (Resource<T>, Boolean) -> Unit,
    ): LibraryObservationSession.Observation<T> = session.observe(
        source = source,
        initialSnapshot = initialSnapshot,
        collectSource = { collect -> measureDiagnosticSuspend(phase) { collect() } },
        onEmission = { diagnosticMarker(LibraryWorkloadPhases.emission(phase)) },
        update = update,
    )

    private suspend fun updateWatchHistory(
        generation: Long,
        resource: Resource<List<MediaItem>>,
        observedRevalidation: Boolean,
    ) {
        if (generation != loadGeneration) return
        val originSession = activeSessionIdentity?.let(SessionIdentityRead::Active) ?: SessionIdentityRead.Unsupported
        if (resource.lastFailure?.isSuperseded == true) {
            handleCurrentGenerationSuperseded(generation)
            return
        }
        when (val check = checkSession(originSession)) {
            SessionCheckResult.Valid -> Unit
            SessionCheckResult.Superseded -> {
                handleCurrentGenerationSuperseded(generation)
                return
            }
            is SessionCheckResult.Failed -> {
                if (generation == loadGeneration) {
                    setReactiveFailure(LibraryLoadFailure(LibraryLoadFailureSource.WatchHistory, check.message))
                }
                return
            }
        }
        resource.value?.let { value ->
            val resolvedAttribution = when (
                val attribution = measureDiagnosticSuspend(LibraryWorkloadPhases.Attribution) {
                    resolveAttribution(value)
                }
            ) {
                AttributionResolution.Superseded -> {
                    handleCurrentGenerationSuperseded(generation)
                    return
                }
                is AttributionResolution.Resolved -> attribution.entries
            }
            if (generation != loadGeneration || !currentCoroutineContext().isActive) return
            when (val check = checkSession(originSession)) {
                SessionCheckResult.Valid -> Unit
                SessionCheckResult.Superseded -> {
                    handleCurrentGenerationSuperseded(generation)
                    return
                }
                is SessionCheckResult.Failed -> {
                    setReactiveFailure(LibraryLoadFailure(LibraryLoadFailureSource.WatchHistory, check.message))
                    return
                }
            }
            itemLibraryById.putAll(resolvedAttribution)
            allWatchHistory = value
            recommendationDraft = buildRecommendationDraft()
        }
        val failure = resource.lastFailure
        when {
            failure != null -> setReactiveFailure(
                LibraryLoadFailure(LibraryLoadFailureSource.WatchHistory, failure.message),
            )
            observedRevalidation && !resource.isRevalidating ->
                clearReactiveFailure { it.source == LibraryLoadFailureSource.WatchHistory }
            else -> commitReactiveContent()
        }
    }

    private suspend fun updateLibraries(
        session: LibraryObservationSession,
        generation: Long,
        resource: Resource<List<LibrarySummary>>,
        observedRevalidation: Boolean,
    ) {
        if (generation != loadGeneration || !currentCoroutineContext().isActive) return
        val originSession = activeSessionIdentity?.let(SessionIdentityRead::Active) ?: SessionIdentityRead.Unsupported
        if (resource.lastFailure?.isSuperseded == true) {
            handleCurrentGenerationSuperseded(generation, session)
            return
        }
        when (val check = checkSession(originSession)) {
            SessionCheckResult.Valid -> Unit
            SessionCheckResult.Superseded -> {
                handleCurrentGenerationSuperseded(generation, session)
                return
            }
            is SessionCheckResult.Failed -> {
                if (generation == loadGeneration) {
                    setReactiveFailure(LibraryLoadFailure(LibraryLoadFailureSource.LibrarySection, check.message))
                }
                return
            }
        }
        resource.lastFailure?.let { failure ->
            setReactiveFailure(LibraryLoadFailure(LibraryLoadFailureSource.LibrarySection, failure.message))
        }
        val libraries = resource.value ?: return
        if (resource.lastFailure == null && observedRevalidation && !resource.isRevalidating) {
            clearReactiveFailure { it.source == LibraryLoadFailureSource.LibrarySection && it.libraryName == null }
        }
        val preferenceResult = categoryPreferenceRepo.get(serverId)
        if (generation != loadGeneration || !currentCoroutineContext().isActive) return
        when (val check = checkSession(originSession)) {
            SessionCheckResult.Valid -> Unit
            SessionCheckResult.Superseded -> {
                handleCurrentGenerationSuperseded(generation, session)
                return
            }
            is SessionCheckResult.Failed -> {
                setReactiveFailure(LibraryLoadFailure(LibraryLoadFailureSource.LibrarySection, check.message))
                return
            }
        }
        val preference = when (preferenceResult) {
            is DomainResult.Success -> preferenceResult.value
            is DomainResult.Failure -> cachedPreference
        }
        val reconciled = preference.reconcile(libraries)
        // 同 load：读失败时内存里的 cachedPreference 不是存储真值，不得据此回写。
        if (preferenceResult is DomainResult.Success && reconciled.changed) {
            categoryPreferenceRepo.set(serverId, reconciled.preference)
        }
        if (generation != loadGeneration || !currentCoroutineContext().isActive) return
        when (val check = checkSession(originSession)) {
            SessionCheckResult.Valid -> Unit
            SessionCheckResult.Superseded -> {
                handleCurrentGenerationSuperseded(generation, session)
                return
            }
            is SessionCheckResult.Failed -> {
                setReactiveFailure(LibraryLoadFailure(LibraryLoadFailureSource.LibrarySection, check.message))
                return
            }
        }
        cachedLibraries = reconciled.orderedLibraries
        cachedPreference = reconciled.preference
        knownLibraryIds = libraries.mapTo(mutableSetOf()) { it.id }
        _categories.value = buildCategories()
        val existing = allSections.associateBy { it.library.id }
        allSections = reconciled.orderedLibraries.map { library ->
            existing[library.id]?.copy(library = library)
                ?: LibrarySection(library = library, items = emptyList())
        }
        recommendationDraft = buildRecommendationDraft()
        commitReactiveContent()
        // Producers are session children, never children of this finite resource callback.
        syncSectionSubscriptions(session, reconciled.orderedLibraries, generation)
    }

    /**
     * 让 [sectionSubscriptionJobs] 与 [libraries] 的成员身份对齐：多余的取消、缺的新建、已有的原样保留。
     *
     * 只按 [LibraryId] 判断身份。库的显示名等字段变化不影响订阅——`observeBrowse` 的查询只用到 id。
     * 名称变化由外层 lambda 更新进 `allSections`；内层 collector 每次发射时都按 [LibraryId] 从
     * `allSections` 现读当前库元数据，因此复用的旧 job 不会把改名后的分区名/失败项回退成旧名。
     */
    private fun syncSectionSubscriptions(
        session: LibraryObservationSession,
        libraries: List<LibrarySummary>,
        generation: Long,
    ) {
        val wanted = libraries.map { it.id }.toSet()
        val iterator = sectionSubscriptionJobs.iterator()
        while (iterator.hasNext()) {
            val (libraryId, job) = iterator.next()
            if (libraryId !in wanted) {
                job.cancel()
                iterator.remove()
            }
        }
        libraries.forEach { library ->
            if (sectionSubscriptionJobs.containsKey(library.id)) return@forEach
            sectionSubscriptionJobs[library.id] = observeSession(
                session,
                mediaRepo.observeBrowse(sectionQuery(library.id, CachePolicy.Default)),
                LibraryWorkloadPhases.BrowseObservation,
                initialSnapshot = false,
            ) { resource, revalidation ->
                updateSection(generation, library.id, resource, revalidation)
            }.job
        }
    }

    private suspend fun updateSection(
        generation: Long,
        libraryId: LibraryId,
        sectionResource: Resource<List<MediaItem>>,
        observedRevalidation: Boolean,
    ) {
        if (generation != loadGeneration) return
        val originSession = activeSessionIdentity?.let(SessionIdentityRead::Active) ?: SessionIdentityRead.Unsupported
        val value = sectionResource.value
        val failure = sectionResource.lastFailure
        if (failure?.isSuperseded == true) {
            handleCurrentGenerationSuperseded(generation)
            return
        }
        when (val check = checkSession(originSession)) {
            SessionCheckResult.Valid -> Unit
            SessionCheckResult.Superseded -> {
                handleCurrentGenerationSuperseded(generation)
                return
            }
            is SessionCheckResult.Failed -> {
                if (generation == loadGeneration) {
                    val libraryName = allSections.firstOrNull { it.library.id == libraryId }?.library?.name
                    setReactiveFailure(
                        LibraryLoadFailure(
                            source = LibraryLoadFailureSource.LibrarySection,
                            libraryName = libraryName,
                            libraryId = libraryId,
                            message = check.message,
                        ),
                    )
                }
                return
            }
        }
        // 按稳定 LibraryId 读取当前展示元数据，复用的 producer 不得回退改名；已移除库不再提交。
        val currentLibrary = allSections.firstOrNull { it.library.id == libraryId }?.library ?: return
        if (value != null || failure != null) {
            allSections = allSections.map { section ->
                if (section.library.id == currentLibrary.id) {
                    section.copy(
                        items = value ?: section.items,
                        status = failure?.let(SectionStatus::Degraded) ?: SectionStatus.Loaded,
                    )
                } else {
                    section
                }
            }
            recommendationDraft = buildRecommendationDraft()
        }
        when {
            failure != null -> setReactiveFailure(
                LibraryLoadFailure(
                    source = LibraryLoadFailureSource.LibrarySection,
                    libraryName = currentLibrary.name,
                    libraryId = currentLibrary.id,
                    message = failure.message,
                ),
            )
            observedRevalidation && !sectionResource.isRevalidating -> clearReactiveFailure {
                it.source == LibraryLoadFailureSource.LibrarySection && it.libraryId == currentLibrary.id
            }
            else -> commitReactiveContent()
        }
    }

    private fun commitReactiveContent() {
        val current = _state.value
        if (current !is LibraryUiState.Content && current !is LibraryUiState.Partial && current !is LibraryUiState.Empty) return
        val rebuilt = buildContentState()
        _state.value = when {
            current is LibraryUiState.Content && rebuilt is LibraryUiState.Content -> current.copy(
                latestItems = rebuilt.latestItems,
                watchHistoryItems = rebuilt.watchHistoryItems,
                sections = rebuilt.sections,
            )
            current is LibraryUiState.Partial && rebuilt is LibraryUiState.Content -> current.copy(
                latestItems = rebuilt.latestItems,
                watchHistoryItems = rebuilt.watchHistoryItems,
                sections = rebuilt.sections,
            )
            rebuilt is LibraryUiState.Empty -> rebuilt
            current is LibraryUiState.Empty -> rebuilt
            else -> current
        }
    }

    private fun setReactiveFailure(failure: LibraryLoadFailure) {
        commitReactiveContent()
        _state.value = when (val current = _state.value) {
            is LibraryUiState.Content -> LibraryUiState.Partial(
                latestItems = current.latestItems,
                watchHistoryItems = current.watchHistoryItems,
                sections = current.sections,
                errors = listOf(failure),
                isRefreshing = current.isRefreshing,
            )
            is LibraryUiState.Partial -> current.copy(
                // 失败身份判同：同一 source 下，有稳定 libraryId 的按 **id** 判同——库改名不改变
                // 失败身份（改名后 A 再失败须替换同 id 的旧错误，否则 Partial 会留下同 id 两条）；
                // 无 libraryId 的失败（继续观看、库清单骨架）保留原 source + name 语义，避免把不同
                // 无身份来源错误误合并。详见 LibrarySubscriptionRebuildTest 的
                // renamedLibraryReactiveFailureKeepsSingleIdentityAndClearsByLibraryId。
                errors = current.errors.filterNot { existing ->
                    existing.source == failure.source &&
                        existing.libraryId == failure.libraryId &&
                        (failure.libraryId != null || existing.libraryName == failure.libraryName)
                } + failure,
            )
            else -> current
        }
    }

    private fun clearReactiveFailure(predicate: (LibraryLoadFailure) -> Boolean) {
        commitReactiveContent()
        val current = _state.value as? LibraryUiState.Partial ?: return
        val remaining = current.errors.filterNot(predicate)
        _state.value = if (remaining.isEmpty()) {
            LibraryUiState.Content(
                latestItems = current.latestItems,
                watchHistoryItems = current.watchHistoryItems,
                sections = current.sections,
                isRefreshing = current.isRefreshing,
            )
        } else {
            current.copy(errors = remaining)
        }
    }

    /**
     * 由完整数据集 + 当前偏好推导可见视图（ADR-0035）：分区按偏好顺序过滤可见，
     * 继续观看按可见性过滤。纯本地，无网络。
     *
     * 推荐区（本提案）：**不重算**，从 [recommendationDraft] 定稿池中按当前可见库集合过滤——
     * 被屏蔽库的条目就地剔除——并从池内剩余项**按定稿顺序补满 [RecommendationMaxPages]**。
     * 屏蔽切换只走这条路径，不重新推算；真生成/重算只在 [load]/[forceRefresh]/[reloadWatchHistory] 时发生。
     * 可见分区为空时上游返回 Empty（推荐也随之为空，但 UI 渲染空态占位，推荐区仍存在）。
     */
    private fun buildContentState(): LibraryUiState =
        measureDiagnostic(LibraryWorkloadPhases.ContentProjection) {
            val orderIndex = cachedPreference.entries.withIndex()
                .associate { (index, entry) -> entry.libraryId to index }
            val visibleIds = cachedPreference.entries
                .filter { it.visible }
                .mapTo(mutableSetOf()) { it.libraryId }

            val visibleSections = allSections
                .filter { it.library.id in visibleIds }
                .sortedBy { orderIndex[it.library.id] ?: Int.MAX_VALUE }

            if (visibleSections.isEmpty()) {
                LibraryUiState.Empty
            } else {
                // 继续观看按同一归属判定过滤（ADR-0035）：条目自身 libraryId 若是已知顶层库则直接判定；
                // 否则用祖先链解析出的归属（剧集经 seriesId、电影经自身 id）判定；仍无归属者保留（不误伤）。
                val visibleWatchHistory = allWatchHistory.filter { item ->
                    isItemVisible(item, visibleIds)
                }

                // 推荐定稿池按当前可见集合就地过滤 + 补满 10。
                // 过滤权威键是分区 browse 写入的 sourceLibraryId（不是 item.libraryId / 祖先链解析），
                // 保证被屏蔽库分区内即便条目 libraryId 缺失/指向子文件夹也不会漏进推荐区。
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

    /**
     * 生成推荐定稿池（纯算法见 [buildLibraryRecommendationDraft]，本方法只做输入捕获与委派）。
     *
     * **调用时机（2026-10-13 更正）**：本方法**不止真加载调用**——[load]/[forceRefresh]/
     * [reloadWatchHistory] 三条真加载路径，以及 [startCacheObservation] 里 watchHistory、libraries、
     * 分区 browse 三条长期 collector 的**每一次**发射都会调用，结果覆盖到 [recommendationDraft]。
     * 旧注释「只在真加载时调用一次」与源码不符，此处随迁移一并更正（调用时机本身未变）。
     *
     * 本方法自身只做「在 Holder 同步上下文捕获当前字段组成不可变输入 → 交给纯函数」这一步：
     * 不挂起、不新增可变 state、不做全局 memo，纯函数也不回读 Holder 字段。算法、输入字段含义与
     * 屏蔽/信号语义见 [buildLibraryRecommendationDraft] 与 [LibraryRecommendationInput] 的 KDoc；
     * rail 订阅身份与偏好应用边界见 `docs/development/ui/request-ownership.md`。
     */
    private fun buildRecommendationDraft(): List<RecommendationDraftEntry> =
        measureDiagnostic(LibraryWorkloadPhases.Recommendation) {
            buildLibraryRecommendationDraft(
                LibraryRecommendationInput(
                    sections = allSections,
                    watchHistory = allWatchHistory,
                    preference = cachedPreference,
                    knownLibraryIds = knownLibraryIds,
                    attribution = itemLibraryById,
                ),
            )
        }

    /**
     * 条目是否在可见集合内（ADR-0035，继续观看过滤用）：
     * 委托同包纯入口 [isItemVisibleFor]（Holder 字段作输入），使内容投影与推荐投影共用同一套
     * 归属判定（[resolvedLibraryIdFor]），避免两处逻辑分叉；解析不出 -> 保留（不误伤）。
     */
    private fun isItemVisible(item: MediaItem, visibleIds: Set<LibraryId>): Boolean =
        isItemVisibleFor(item, visibleIds, knownLibraryIds, itemLibraryById)

    /**
     * 解析继续观看 / 推荐中「自身 libraryId 不指向已知顶层库」的条目归属（ADR-0035）。
     * 逐个去重解析：命中本地归属缓存则零请求；未命中走数据源祖先链兜底并回写缓存。
     * - 剧集按 seriesId 解析，归属映射键为 seriesId。
     * - 其他条目自身 libraryId 已在 [topLevelLibraryIds] 中者跳过（平库可信）；否则按自身 id 解析，键为自身 id。
     * 解析失败或无归属者不入表 -> 过滤时保留该条目（不误伤）。
     */
    private sealed interface AttributionResolution {
        data object Superseded : AttributionResolution
        data class Resolved(val entries: Map<MediaId, LibraryId>) : AttributionResolution
    }

    private suspend fun resolveAttribution(
        items: List<MediaItem>,
        topLevelLibraryIds: Set<LibraryId> = knownLibraryIds,
    ): AttributionResolution {
        val idsToResolve = linkedSetOf<MediaId>()
        for (item in items) {
            val key = when (item.type) {
                MediaType.Episode -> item.seriesRef?.mediaId ?: continue
                else -> {
                    val own = item.libraryId
                    if (own != null && own in topLevelLibraryIds) continue
                    item.ref.mediaId
                }
            }
            if (itemLibraryById.containsKey(key)) continue
            idsToResolve += key
        }
        if (idsToResolve.isEmpty()) return AttributionResolution.Resolved(emptyMap())
        val batchResult = when (val result = mediaRepo.resolveItemLibraryIds(serverId, idsToResolve)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return if (result.error.isSuperseded) {
                AttributionResolution.Superseded
            } else {
                AttributionResolution.Resolved(emptyMap()) // 解析失败不入表 -> 保留该条目
            }
        }
        val resolved = mutableMapOf<MediaId, LibraryId>()
        for ((key, entry) in batchResult) {
            when (entry) {
                is DomainResult.Success -> entry.value?.let { resolved[key] = it }
                is DomainResult.Failure -> if (entry.error.isSuperseded) return AttributionResolution.Superseded
            }
        }
        return AttributionResolution.Resolved(resolved)
    }

    /**
     * 分类管理弹窗展示用：全部分类（含未勾选），按当前偏好顺序。
     * 基于最近一次加载缓存的分类列表（顺序）与偏好（勾选）构建。
     */
    private fun buildCategories(): List<LibraryCategoryUi> {
        val visibleIds = cachedPreference.entries
            .filter { it.visible }
            .mapTo(mutableSetOf()) { it.libraryId }
        return cachedLibraries.map { lib ->
            LibraryCategoryUi(library = lib, visible = lib.id in visibleIds)
        }
    }

    /** 分类管理弹窗打开：记录偏好快照，用于退出时判断净变化（ADR-0035）。 */
    fun onCategorySheetOpen() {
        preEditPreference = cachedPreference
    }

    /**
     * 分类管理弹窗退出（ADR-0035）：与打开时快照比较，有净变化才持久化偏好 + 本地重组页面（一次）；
     * 无变化则完全跳过（不持久化、不重组、不动画）。
     */
    fun onCategorySheetDismiss() {
        val snapshot = preEditPreference
        preEditPreference = null
        // 无快照（未记录到打开）或偏好未变：跳过。data class 结构相等，条目顺序变化亦视为变化。
        if (snapshot == null || snapshot == cachedPreference) return
        val applied = cachedPreference
        scope.launch {
            categoryPreferenceRepo.set(serverId, applied)
        }
        // 本地重组：由完整数据集按新偏好过滤 + 排序，单次状态切换驱动 LazyColumn 重排动画。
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

    /**
     * 修改单个分类的勾选状态（ADR-0035）：仅更新偏好与弹窗数据源，即时反映到弹窗复选框；
     * 不持久化、不重组页面——延迟到退出弹窗（[onCategorySheetDismiss]）一次性应用。
     */
    fun setCategoryVisible(libraryId: LibraryId, visible: Boolean) {
        val updatedEntries = cachedPreference.entries.map { entry ->
            if (entry.libraryId == libraryId) entry.copy(visible = visible) else entry
        }
        cachedPreference = LibraryCategoryPreference(updatedEntries)
        // 仅勾选变化：保持弹窗列表顺序不动，复选框就地更新。
        _categories.value = buildCategories()
    }

    /**
     * 按新顺序重排分类偏好（ADR-0035）：仅更新偏好、弹窗列表顺序与数据源；
     * 不持久化、不重组页面——延迟到退出弹窗（[onCategorySheetDismiss]）一次性应用。
     */
    fun reorderCategories(orderedIds: List<LibraryId>) {
        val entriesById = cachedPreference.entries.associateBy { it.libraryId }
        val reordered = orderedIds.mapNotNull { entriesById[it] }
        // 保底：把未在 orderedIds 中出现的条目按原顺序追加到末尾，避免顺序上报不全时丢条目。
        val missing = cachedPreference.entries.filter { it.libraryId !in orderedIds }
        cachedPreference = LibraryCategoryPreference(reordered + missing)
        // 同步按新顺序重排缓存的分类列表，使弹窗拖拽结果即时反映。
        val orderIndex = cachedPreference.entries.withIndex()
            .associate { (index, entry) -> entry.libraryId to index }
        cachedLibraries = cachedLibraries.sortedBy { orderIndex[it.id] ?: Int.MAX_VALUE }
        _categories.value = buildCategories()
    }
}
