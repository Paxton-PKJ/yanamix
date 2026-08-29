package me.paxton.yanamix.feature.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.error.DomainResult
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
import me.paxton.yanamix.domain.repository.CachedContentKind
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.reconcile

// 推荐区页数硬上限（用户明确要求 2026-07-19）：RecommendationPager 一条目 = 一页，页数过多影响浏览体验。
// 同时用作本地合成/出口截断的目标，保证「任何情况下推荐区页数 ≤ 10」。
private const val RecommendationMaxPages: Int = 10

// 本地合成亲和度打分中「库亲和」相对「题材命中」的权重系数（纯排序权重，非硬阈值）。
// <1：题材相似优先于同库，库亲和作次要加成。可调；此默认值使同题材内容优先浮出、同库内容其次。
private const val RecommendationLibraryAffinityFactor: Double = 0.5

/**
 * 推荐定稿池条目：保留分区 browse 时的顶层库归属（[sourceLibraryId]）。
 *
 * 真实 Emby 条目的 `MediaItem.libraryId` 可能缺失或指向子文件夹（非顶层库），
 * 若仅靠 [LibraryStateHolder.resolvedLibraryId] 判定可见性，无归属时会「保留不误伤」
 * 而把被屏蔽库分区里的内容漏进推荐区。分区 browse 的 [LibrarySection.library] 才是权威来源。
 */
private data class RecommendationDraftEntry(
    val item: MediaItem,
    val sourceLibraryId: LibraryId,
)

private sealed interface LibraryLoadBranchResult {
    data class Failure(val message: String) : LibraryLoadBranchResult
    data object Empty : LibraryLoadBranchResult
    data class Loaded(
        val orderedLibraries: List<LibrarySummary>,
        val preference: LibraryCategoryPreference,
        val preferenceChanged: Boolean,
        val sectionResults: List<Pair<LibrarySummary, DomainResult<List<MediaItem>>>>,
    ) : LibraryLoadBranchResult
    data object Superseded : LibraryLoadBranchResult
}

class LibraryStateHolder(
    private val mediaRepo: MediaRepository,
    private val categoryPreferenceRepo: LibraryCategoryPreferenceRepository,
    private val serverId: ServerId,
    private val scope: CoroutineScope,
    private val dataChangeBus: DataChangeBus,
    private val currentUserId: me.paxton.yanamix.domain.id.UserId? = null,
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

    // 后台 SWR 刷新落库后的静默重读任务。用它做「已在重读中就不重复启动」的收敛。
    private var cacheReloadJob: Job? = null

    // request-ownership.md：主加载的请求归属。新意图（初次加载 / forceRefresh / retry）经 [startLoad]
    // 自增 [loadGeneration] 并取消上一个 [loadJob]；[load] 把这一代号透传到每个提交点，旧代的迟到结果
    // 一律丢弃——既不写共享缓存（allSections 等）也不提交状态，杜绝旧请求覆盖新意图（§2/§3/§4）。
    private var loadJob: Job? = null
    private var loadGeneration: Long = 0L

    init {
        startLoad(CachePolicy.Default)
        observeDataChanges()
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
        loadJob?.cancel()
        loadJob = scope.launch { load(cachePolicy, generation, preserveOnError) }
    }

    // ADR-0041：媒体库只关心影响「继续观看」行的变更——显式 mark watched/unwatched 与播放结束。
    // 只置脏、不在此重读（本页多处于离屏），把重读推迟到可见边界，避免离屏页被频繁唤醒发网络请求。
    //
    // 「缺陷：缓存已刷新」是例外，它必须就地处理而非等可见边界：这条路径**零网络**
    // （CacheOnly 读本地快照，且已离开主线程，见 ADR-0051），而它要解决的正是
    // 「陈旧数据显示出来后一直不更新」——推迟到下次可见就完全失去意义了。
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
                    is DataChangeEvent.CachedContentRefreshed -> {
                        if (event.serverId != serverId) return@collect
                        if (event.userId != null && event.userId != currentUserId) return@collect
                        // 本页读四类缓存端点：libraries（分区骨架）、browse（每库 rail）、
                        // latest（推荐）、watchHistory（继续观看，ADR-0052）。题材与本页无关。
                        if (event.kind == CachedContentKind.Genres) return@collect
                        // 一次 load() 会发 N 条 browse，它们各自刷新完都会来一个事件。
                        // 「已在重读中就不再启动」是自然收敛，不是节流阈值、也不设次数上限。
                        if (cacheReloadJob?.isActive == true) return@collect
                        cacheReloadJob = scope.launch { reloadFromCacheSilently() }
                    }
                }
            }
        }
    }

    /**
     * 后台 SWR 刷新落库后的静默重读：以 [CachePolicy.CacheOnly] 重读每库 rail 与继续观看（零网络），只换内容。
     * **不进 Loading、不置 isRefreshing**——这不是用户发起的操作，不该出现进度指示，
     * 更不能把已显示的媒体库换回转圈。
     *
     * 三处刻意的收窄：
     * 1. **rail 与继续观看在同一次里读回、一起提交**。ADR-0052 起 `watchHistory` 也是缓存端点，
     *    故 `CacheOnly` 读它同样零网络。继续观看是推荐定稿池的输入
     *    （`继续观看 → 推荐 → hero → coverSeed → 场景主题`），整链必须用同一份快照算定——
     *    拿旧继续观看配新 rail 去重算会让推荐轮播跳变、进而触发 480ms 全色板动画（缺陷 B-2 一族）。
     *    故继续观看未命中时保留旧值但**不重算定稿池**（只换 rail 内容），命中时才整链重算。
     * 2. **不重读 `libraries`、不重跑 `reconcile`**：后者在 `changed` 时会**回写偏好**
     *    （`categoryPreferenceRepo.set`），静默路径上不该带写副作用；且分区骨架极少变化。
     * 3. **逐库独立替换**（ADR-0062 v1.1，缺陷三）：某库 CacheOnly 未命中就保留该库现有 section
     *    （连同其 status），命中的库正常换新。原先「任一库未命中就整次放弃」反而是缺陷来源，
     *    理由见函数体内注释。
     *
     * 读失败（含 CacheOnly 未命中）保留旧内容、不覆盖为 Error，沿用 ADR-0041 §4.5 的重读失败语义。
     * 且**不清除 `errors`**：本路径只读本地快照，无权宣布网络失败已解除（见提交处）。
     */
    private suspend fun reloadFromCacheSilently() {
        // 本路径不是新意图、不自增代号，只记下启动时的代号：若期间 forceRefresh/retry 接管，
        // 它拿的是网络新值，本次静默重读的结果就是旧的，不得覆盖（request-ownership.md §3）。
        val generation = loadGeneration
        if (_state.value !is LibraryUiState.Content && _state.value !is LibraryUiState.Partial) return
        // ADR-0062 v1.1（缺陷三）：逐库独立替换，不再「任一库未命中就整次放弃」。
        // 原先整体 return 的理由是避免「某几个 rail 换新、其余留旧」的错位；但 ADR-0062 让失败分区
        // 带着旧 items + Degraded 留在 allSections 后，未命中缓存的库往往正是刚失败的那个——
        // 于是其它库落库触发的这次静默重读会稳定命中 return，本地有新内容的库也一起不更新。
        // 那正是「刷新失败之后某些本地内容直接不加载」。逐库替换不会错位：未命中的库保持原样，不被清空。
        val existingByLibrary = allSections.associateBy { it.library.id }
        val sections = cachedLibraries.map { lib ->
            val result = mediaRepo.browse(sectionQuery(lib.id, CachePolicy.CacheOnly))
            when (val items = (result as? DomainResult.Success)?.value) {
                // 未命中：保留该库现有 section（连同其 status），不清空、不降级。
                // 首次加载途中理论上不会走到（本路径要求已是 Content/Partial），兜底给空 section。
                null -> existingByLibrary[lib.id] ?: LibrarySection(library = lib, items = emptyList())
                // 命中：换新内容并把 status 归位 Loaded——该库此刻本地确有可信快照。
                // 胶囊提示是否消失由 errors 单独决定（见提交处），不因 status 归位而被静默清掉。
                else -> LibrarySection(library = lib, items = items, status = SectionStatus.Loaded)
            }
        }
        // 继续观看也已是缓存端点（ADR-0052），故一并 CacheOnly 读回，让整条依赖链
        // （继续观看 → 推荐定稿池 → hero → coverSeed → 场景主题）**用同一份快照一次算定**。
        // 这正是 ADR-0052 选「整链同时可得」而不是「分片渲染」的理由：分两次算会让推荐轮播跳变、
        // 进而触发 480ms 全色板动画（缺陷 B-2 一族）。
        // 继续观看未命中时保留旧值（不再整次放弃），但**不重算推荐定稿池**——
        // ADR-0052 要求「继续观看 → 推荐 → hero → coverSeed → 场景主题」整链用同一份快照算定，
        // 拿旧继续观看配新 rail 去重算会让推荐轮播跳变、触发 480ms 全色板动画。
        val historyRead = (mediaRepo.watchHistory(watchHistoryQuery(CachePolicy.CacheOnly)) as? DomainResult.Success)
            ?.value
        val history = historyRead ?: allWatchHistory
        // 归属解析：与 load / reloadWatchHistory 两条既有路径一致，否则新出现的条目会被错误过滤。
        // 绝大多数条目命中本地 ItemLibraryAttribution 表；仅「新出现且自身 libraryId 不指向已知顶层库」
        // 的条目会走祖先链，那一小部分不是零网络——这是为了过滤正确性接受的代价。
        val resolvedAttribution = resolveAttribution(history)
        // 期间用户可能已离开 Content（切服务器 / 重登会重建 holder，那是新实例，不走这里）。
        if (_state.value !is LibraryUiState.Content && _state.value !is LibraryUiState.Partial) return
        if (generation != loadGeneration) return
        itemLibraryById.putAll(resolvedAttribution)
        allSections = sections
        allWatchHistory = history
        // 只有继续观看这一侧确实读到了新快照，才重生推荐定稿池——保证整链同一份快照（ADR-0052）。
        // 未命中时沿用旧继续观看 + 旧定稿池，只换 rail 内容，推荐轮播因此不跳变。
        if (historyRead != null) {
            recommendationDraft = buildRecommendationDraft()
        }
        // buildContentState 在无可见分区时返回 Empty；静默路径不把已显示的页面降级成空态。
        val rebuilt = buildContentState()
        _state.value = when (val current = _state.value) {
            // ADR-0062 v1.1（缺陷四）：静默重读**不清除 errors**。
            // 原先 rebuilt 为 Content 时会走 `else -> rebuilt`，把 Partial 直接替换成 Content，
            // 胶囊提示随之消失——但这次读到的只是**本地快照**，不代表网络已恢复。
            // 失败是否解除只由「下一次真加载成功」决定，不能被一次零网络的缓存重读宣布解决。
            is LibraryUiState.Partial -> when (rebuilt) {
                is LibraryUiState.Content -> current.copy(
                    latestItems = rebuilt.latestItems,
                    watchHistoryItems = rebuilt.watchHistoryItems,
                    sections = rebuilt.sections,
                )
                // 重建落到 Empty（可见分区为空）等非内容态：保持现状，静默路径不降级已显示的页面。
                else -> current
            }
            else -> rebuilt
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
        // 只有已进入 Content 态才做局部重读；Loading/Error/Empty 态由既有 load/retry 负责，不在此干预。
        val current = _state.value
        if (current !is LibraryUiState.Content && current !is LibraryUiState.Partial) return
        // ForceRefresh 而非 Default：ADR-0052 把 watchHistory 变成「缓存 + TTL=0」端点后，Default 会
        // **先返回本地快照**。而本路径的前提是「已知别处改过观看状态」，要的就是服务器真值——
        // 若拿缓存就清脏（`dirtyWatchHistory = false`），脏标记的契约「只有成功取得真值才清」就破了。
        val result = mediaRepo.watchHistory(watchHistoryQuery(CachePolicy.ForceRefresh))
        when (result) {
            is DomainResult.Success -> {
                // 归属解析后按可见性过滤，与 load 路径一致；成功才清脏。
                val resolvedAttribution = resolveAttribution(result.value)
                // 期间被 forceRefresh/retry 接管：主加载会带回同样的服务器真值并自行提交，
                // 本次不提交也不清脏——脏位由那条路径下次可见时再处理，不静默清脏（ADR-0041）。
                if (generation != loadGeneration) return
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
            is DomainResult.Failure -> {
                if (generation != loadGeneration) return
                val latestState = _state.value
                if (latestState !is LibraryUiState.Content && latestState !is LibraryUiState.Partial) return
                val failure = LibraryLoadFailure(
                    source = LibraryLoadFailureSource.WatchHistory,
                    message = result.error.message,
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
    ) {
        // 仅当前代可提交。旧代被取代时无需在此清 isRefreshing——取代方 forceRefresh 已即刻重置该标志。
        fun isCurrent(): Boolean = generation == loadGeneration
        if (!isCurrent()) return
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
            _state.value = when (val preserved = preserveOnError) {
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
            val watchHistory = async { mediaRepo.watchHistory(watchHistoryQuery(cachePolicy)) }
            val libraryBranch = async {
                val libsResult = mediaRepo.libraries(LibraryQuery(serverId, cachePolicy = cachePolicy))
                if (!isCurrent()) return@async LibraryLoadBranchResult.Superseded
                val libraries = when (libsResult) {
                    is DomainResult.Success -> libsResult.value
                    is DomainResult.Failure -> return@async LibraryLoadBranchResult.Failure(libsResult.error.message)
                }
                if (libraries.isEmpty()) return@async LibraryLoadBranchResult.Empty

                val preferenceResult = categoryPreferenceRepo.get(serverId)
                if (!isCurrent()) return@async LibraryLoadBranchResult.Superseded
                val preference = when (preferenceResult) {
                    is DomainResult.Success -> preferenceResult.value
                    is DomainResult.Failure -> LibraryCategoryPreference.Empty
                }
                val reconciled = preference.reconcile(libraries)
                val sectionResults = coroutineScope {
                    reconciled.orderedLibraries.map { lib ->
                        async { lib to mediaRepo.browse(sectionQuery(lib.id, cachePolicy)) }
                    }.map { it.await() }
                }
                if (!isCurrent()) return@async LibraryLoadBranchResult.Superseded
                LibraryLoadBranchResult.Loaded(
                    orderedLibraries = reconciled.orderedLibraries,
                    preference = reconciled.preference,
                    preferenceChanged = reconciled.changed,
                    sectionResults = sectionResults,
                )
            }
            watchHistory.await() to libraryBranch.await()
        }

        if (!isCurrent() || libraryBranchResult is LibraryLoadBranchResult.Superseded) return

        val librarySnapshot = when (libraryBranchResult) {
            is LibraryLoadBranchResult.Failure -> {
                // libraries 端点本身失败：整页无骨架可用。带一条 LibrarySection 归属的失败项，
                // 使内容态刷新时胶囊仍能提示（libraryName 为空——失败的是骨架而非某个具体库）。
                fail(
                    libraryBranchResult.message,
                    listOf(
                        LibraryLoadFailure(
                            source = LibraryLoadFailureSource.LibrarySection,
                            message = libraryBranchResult.message,
                        ),
                    ),
                )
                return
            }
            LibraryLoadBranchResult.Empty -> {
                _state.value = LibraryUiState.Empty
                return
            }
            is LibraryLoadBranchResult.Loaded -> libraryBranchResult
            LibraryLoadBranchResult.Superseded -> return
        }

        val watchHistoryErrors = mutableListOf<LibraryLoadFailure>()
        if (!isCurrent()) return
        val watchHistoryItems = when (watchHistoryResult) {
            is DomainResult.Success -> watchHistoryResult.value
            is DomainResult.Failure -> {
                // 观看历史与媒体库分区是独立数据源。历史失败不应丢掉随后成功取得的 rail；
                // 只有最终没有任何可展示分区时才落到整页 Error。
                watchHistoryErrors += LibraryLoadFailure(
                    source = LibraryLoadFailureSource.WatchHistory,
                    message = watchHistoryResult.error.message,
                )
                emptyList()
            }
        }

        // 对齐后若与存储不一致（剔除失效分类 / 落地新分类默认可见），回写清理后的偏好。
        if (librarySnapshot.preferenceChanged) {
            categoryPreferenceRepo.set(serverId, librarySnapshot.preference)
            if (!isCurrent()) return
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
            when (itemsResult) {
                is DomainResult.Success ->
                    sections += LibrarySection(library = lib, items = itemsResult.value)
                is DomainResult.Failure -> {
                    sectionErrors += LibraryLoadFailure(
                        source = LibraryLoadFailureSource.LibrarySection,
                        libraryName = lib.name,
                        message = itemsResult.error.message,
                    )
                    // ADR-0062：失败分区不再被整段丢弃。带上一轮旧 items + Degraded 入列，
                    // 使随后的 `allSections = sections` 不会把本地已有内容抹掉（旧行为下该 rail 会直接消失）。
                    // 本地也没有旧内容时 items 为空，由 UI 渲染等高错误占位；两者的区分即 items.isEmpty()。
                    sections += LibrarySection(
                        library = lib,
                        items = previousItemsByLibrary[lib.id].orEmpty(),
                        status = SectionStatus.Degraded(itemsResult.error),
                    )
                }
            }
        }

        // 全部分区都失败**且**本地都没有旧内容时才没有任何可展示内容，沿用整页 Error。
        // 只要有任一分区仍持有内容（本轮成功或保留了旧 items），就继续走内容态——
        // 这同时消除了旧行为的不一致：全部失败会经 fail() 保留旧内容，部分失败却把数据丢了。
        if (sections.all { it.items.isEmpty() }) {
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
        val resolvedAttribution = resolveAttribution(watchHistoryItems, resolvedKnownLibraryIds)
        // 归属解析含网络往返，是本次加载最后一个悬挂点：此后才写共享缓存并提交。
        if (!isCurrent()) return

        // attribution 之后进入无挂起提交区：只有当前代能一次性替换分类快照、归属映射与内容快照，
        // 避免旧代在 attribution 挂起期间提前污染分类弹窗或后续本地重组输入。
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
    private fun buildContentState(): LibraryUiState {
        val orderIndex = cachedPreference.entries.withIndex()
            .associate { (index, entry) -> entry.libraryId to index }
        val visibleIds = cachedPreference.entries
            .filter { it.visible }
            .mapTo(mutableSetOf()) { it.libraryId }

        val visibleSections = allSections
            .filter { it.library.id in visibleIds }
            .sortedBy { orderIndex[it.library.id] ?: Int.MAX_VALUE }

        if (visibleSections.isEmpty()) {
            return LibraryUiState.Empty
        }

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

        return LibraryUiState.Content(
            latestItems = recommendations,
            watchHistoryItems = visibleWatchHistory,
            sections = visibleSections,
        )
    }

    /**
     * 生成推荐定稿池（本提案 / Stage Change Proposal「推荐由继续观看推算 + 无记录时随机精选」）。
     * **只在「真加载」时调用一次**（[load]/[forceRefresh]/[reloadWatchHistory]），结果缓存到 [recommendationDraft]；
     * 此后的屏蔽切换只走 [buildContentState] 的「从池过滤 + 补满 10」路径，**不重算、不重抽**。
     *
     * 候选来源：**全部分区**（含被屏蔽库）的全部条目（已 Movie/Series、CreatedAt 降序），按 ref 去重、剔除正在继续观看项。
     * 此处**刻意包含被屏蔽库的条目**——屏蔽库触发的是「过滤剔除」而非「重算」：
     * 屏蔽某库后 [buildContentState] 按 [RecommendationDraftEntry.sourceLibraryId] 立刻剔除该库条目并从池内其他可见项补满 10；
     * 下次「真加载」该库时才按当前可见集合重生本池。
     *
     * 继续观看信号：**仅使用当前未被屏蔽库的继续观看**（用户要求「存在观看记录时不含被本地屏蔽内容」）。
     *
     * 排列策略：
     * - **有有效继续观看**：**完全由继续观看推算**。按近期衰减 `w=1/(1+i)` 累积题材权重 `genreWeight`
     *   与库亲和权重 `libraryWeight`，候选按亲和度 `score = Σ命中题材权重 + RecommendationLibraryAffinityFactor×归属库权重` 排序。
     *   **聚焦候选优先**——继续观看所属媒体库分类中、命中任一在看 `genres`/`tags` 的条目按亲和度排序在前，
     *   其后接其他候选按亲和度排序继续补齐（聚焦项不重复入选），无需端点打底。
     * - **无有效继续观看**：从候选池中**伪随机精选**。伪随机为**确定性**——以 `ref.mediaId.value` 稳定哈希为种子的 Fisher-Yates
     *   洗牌，保证同一候选集合在多次加载间结果稳定（避免每次可见就变序列），且可单测复现；不依赖 `Math.random` 等不可控随机源。
     *
     * 返回**完整定稿池**（不截断）；由调用方 [buildContentState] 按可见集合过滤后 `take(RecommendationMaxPages)`。
     * 候选数本就不足时有多少给多少（极端场景，不重复填充、不伪造）。
     */
    private fun buildRecommendationDraft(): List<RecommendationDraftEntry> {
        val visibleIds = cachedPreference.entries
            .filter { it.visible }
            .mapTo(mutableSetOf()) { it.libraryId }

        // 口味信号只采信当前可见库的继续观看（屏蔽库内的在看不参与推算）。
        val effectiveWatchHistory = allWatchHistory.filter { isItemVisible(it, visibleIds) }

        // 排除已在继续观看中的条目（按 ref / 剧集按 seriesRef），避免推荐区与继续观看行重复。
        // 这里用完整 allWatchHistory：即使在看项属于被屏蔽库，也不应出现在推荐区造成重复感。
        val watchingRefs: Set<MediaId> = allWatchHistory.mapNotNullTo(mutableSetOf()) { item ->
            when (item.type) {
                MediaType.Episode -> item.seriesRef?.mediaId
                else -> item.ref.mediaId
            }
        }
        // 全量候选：全部分区全部条目（含被屏蔽库；已 Movie/Series、CreatedAt 降序），按 ref 去重、剔除正在继续观看项。
        // sourceLibraryId = 分区顶层库 id，是后续屏蔽过滤的权威键。
        val candidates = buildList {
            val seen = mutableSetOf<MediaId>()
            for (section in allSections) {
                val sourceLibraryId = section.library.id
                for (item in section.items) {
                    val id = item.ref.mediaId
                    if (id in watchingRefs) continue
                    if (seen.add(id)) {
                        add(RecommendationDraftEntry(item = item, sourceLibraryId = sourceLibraryId))
                    }
                }
            }
        }
        if (candidates.isEmpty()) return emptyList()

        if (effectiveWatchHistory.isEmpty()) {
            // 无有效继续观看 → 伪随机精选（确定性洗牌，见 KDoc）。
            return pseudoRandomDraft(candidates)
        }

        // 有有效继续观看 → 完全由继续观看推算：亲和度排序，聚焦候选优先。
        // 题材权重 + 库亲和权重，按列表顺序近期衰减（越近期权重越大）。
        val genreWeight = mutableMapOf<String, Double>()
        val libraryWeight = mutableMapOf<LibraryId, Double>()
        effectiveWatchHistory.forEachIndexed { index, item ->
            val w = 1.0 / (1.0 + index) // 近期衰减权重（排序权重，非硬阈值），越靠前越近期、权重越大
            for (genre in item.genres) {
                genreWeight[genre] = (genreWeight[genre] ?: 0.0) + w
            }
            resolvedLibraryId(item)?.let { libId ->
                libraryWeight[libId] = (libraryWeight[libId] ?: 0.0) + w
            }
        }
        // 聚焦候选 = 继续观看所属媒体库分类条目中、命中任一在看 genres/tags 者。
        // 库判定用 sourceLibraryId（分区权威），不用 item.libraryId。
        val watchingLibs = effectiveWatchHistory.mapNotNullTo(mutableSetOf()) { resolvedLibraryId(it) }
        val watchingSignals = effectiveWatchHistory.flatMapTo(mutableSetOf()) { it.genres + it.tags }
        val hasSignal = genreWeight.isNotEmpty() || libraryWeight.isNotEmpty()
        if (!hasSignal) {
            // 有继续观看但无题材且归属未解析（无口味信号）→ 退化为亲和度全量排序（等价于按 communityRating/原序兜底）。
            return rankByAffinity(candidates, genreWeight, libraryWeight)
        }
        val focused = candidates.filter { entry ->
            entry.sourceLibraryId in watchingLibs &&
                ((entry.item.genres + entry.item.tags).any { it in watchingSignals })
        }
        if (focused.isEmpty()) return rankByAffinity(candidates, genreWeight, libraryWeight)
        val focusedRank = rankByAffinity(focused, genreWeight, libraryWeight)
        val focusedIds = focusedRank.mapTo(mutableSetOf()) { it.item.ref.mediaId }
        val remaining = candidates.filter { it.item.ref.mediaId !in focusedIds }
        return focusedRank + rankByAffinity(remaining, genreWeight, libraryWeight)
    }

    /**
     * 确定性伪随机洗牌生成定稿池（无继续观看时使用）。以 `MediaId.value` 的稳定 String hashCode 为种子，
     * 对候选集做 Fisher-Yates 洗牌：同一候选集合结果在多次加载间稳定（不每次可见就变）且可单测复现；
     * 不依赖 `Math.random` / 平台时间等不可控、不可复现的随机源。
     */
    private fun pseudoRandomDraft(candidates: List<RecommendationDraftEntry>): List<RecommendationDraftEntry> {
        if (candidates.size <= 1) return candidates
        val list = candidates.toMutableList()
        // 种子由候选集各 MediaId 值聚合而成，保证「同一集合 → 同一序列」，而集合变化时序列也随之改变。
        var seed = 0L
        for (entry in list) {
            seed = seed * 31L + entry.item.ref.mediaId.value.hashCode()
        }
        for (i in list.lastIndex downTo 1) {
            // xorshift 风格从 seed 推进，避免引入平台随机；i+1 保证取模后落到 [0, i]。
            seed = seed xor (seed shl 13)
            seed = seed xor (seed.ushr(7))
            seed = seed xor (seed shl 17)
            val j = (seed and Long.MAX_VALUE).toInt().let { pos ->
                if (pos < 0) 0 else pos % (i + 1)
            }
            list[i] = list[j].also { list[j] = list[i] }
        }
        return list
    }

    /**
     * 亲和度打分排序：score = Σ 命中题材权重 + 库亲和系数 × 归属库权重。
     * 排序 score 降序 → communityRating 降序 → 保持候选原序（分区 CreatedAt 降序）稳定兜底。
     * 库亲和用 [RecommendationDraftEntry.sourceLibraryId]（分区权威），不用 item.libraryId。
     */
    private fun rankByAffinity(
        candidates: List<RecommendationDraftEntry>,
        genreWeight: Map<String, Double>,
        libraryWeight: Map<LibraryId, Double>,
    ): List<RecommendationDraftEntry> {
        fun score(entry: RecommendationDraftEntry): Double {
            val genreScore = entry.item.genres.sumOf { genreWeight[it] ?: 0.0 }
            val libScore = libraryWeight[entry.sourceLibraryId] ?: 0.0
            return genreScore + RecommendationLibraryAffinityFactor * libScore
        }
        // withIndex 保序：score / rating 相等时按候选原序（分区已 CreatedAt 降序）稳定排列。
        return candidates.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<RecommendationDraftEntry>> { score(it.value) }
                    .thenByDescending { it.value.item.communityRating ?: Double.NEGATIVE_INFINITY }
                    .thenBy { it.index },
            )
            .map { it.value }
    }

    /**
     * 条目是否在可见集合内（ADR-0035，推荐与继续观看共用）：
     * 经 [resolvedLibraryId] 取得顶层库归属；解析不出（无 seriesRef / 未命中归属）-> 保留（不误伤）。
     */
    private fun isItemVisible(item: MediaItem, visibleIds: Set<LibraryId>): Boolean {
        val libraryId = resolvedLibraryId(item) ?: return true
        return libraryId in visibleIds
    }

    /**
     * 解析条目所属顶层库 id（ADR-0035）：
     * - 剧集：经 seriesId -> 顶层库归属映射（[itemLibraryById]）判定；无 seriesRef 或未解析 -> null。
     * - 其他（电影/剧集顶层项）：自身 libraryId 若是已知顶层库则直接采信；否则查归属映射；仍无 -> null。
     */
    private fun resolvedLibraryId(item: MediaItem): LibraryId? =
        when (item.type) {
            MediaType.Episode -> {
                val seriesId = item.seriesRef?.mediaId ?: return null
                itemLibraryById[seriesId]
            }
            else -> {
                val own = item.libraryId
                if (own != null && own in knownLibraryIds) own else itemLibraryById[item.ref.mediaId]
            }
        }

    /**
     * 解析继续观看 / 推荐中「自身 libraryId 不指向已知顶层库」的条目归属（ADR-0035）。
     * 逐个去重解析：命中本地归属缓存则零请求；未命中走数据源祖先链兜底并回写缓存。
     * - 剧集按 seriesId 解析，归属映射键为 seriesId。
     * - 其他条目自身 libraryId 已在 [topLevelLibraryIds] 中者跳过（平库可信）；否则按自身 id 解析，键为自身 id。
     * 解析失败或无归属者不入表 -> 过滤时保留该条目（不误伤）。
     */
    private suspend fun resolveAttribution(
        items: List<MediaItem>,
        topLevelLibraryIds: Set<LibraryId> = knownLibraryIds,
    ): Map<MediaId, LibraryId> {
        val resolved = mutableMapOf<MediaId, LibraryId>()
        for (item in items) {
            val (refToResolve, key) = when (item.type) {
                MediaType.Episode -> {
                    val seriesRef = item.seriesRef ?: continue
                    seriesRef to seriesRef.mediaId
                }
                else -> {
                    val own = item.libraryId
                    if (own != null && own in topLevelLibraryIds) continue
                    item.ref to item.ref.mediaId
                }
            }
            if (itemLibraryById.containsKey(key) || resolved.containsKey(key)) continue
            when (val result = mediaRepo.resolveItemLibraryId(refToResolve)) {
                is DomainResult.Success -> result.value?.let { resolved[key] = it }
                is DomainResult.Failure -> Unit // 解析失败不入表 -> 保留该条目
            }
        }
        return resolved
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
