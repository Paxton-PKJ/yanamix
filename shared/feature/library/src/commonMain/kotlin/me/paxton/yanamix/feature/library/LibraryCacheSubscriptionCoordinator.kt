package me.paxton.yanamix.feature.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.isSuperseded
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.reconcile
import me.paxton.yanamix.ui.strings.UiText

internal data class LibraryObservedRead<T>(
    val value: T?,
    val failure: DomainError?,
)

internal sealed interface LibraryLoadBranchResult {
    data class Failure(val error: DomainError) : LibraryLoadBranchResult
    data class SessionReadFailed(val messageText: UiText) : LibraryLoadBranchResult
    data class Loaded(
        val orderedLibraries: List<LibrarySummary>,
        val preference: LibraryCategoryPreference,
        val preferenceChanged: Boolean,
        val sectionResults: List<Pair<LibrarySummary, LibraryObservedRead<List<MediaItem>>>>,
        val libraryFailure: DomainError?,
    ) : LibraryLoadBranchResult
    data object Superseded : LibraryLoadBranchResult
}

/**
 * 媒体库缓存订阅与响应式更新协调器。
 *
 * 负责管理：
 * - 单代观测会话（[LibraryObservationSession]）与按 [LibraryId] 增量维护的分区订阅表
 * - 首次观测读取（[awaitInitial] / [awaitObserved]）与诊断打点
 * - watchHistory / libraries / section 长期观测流后续发射的响应式写回、失败合并与撤销
 */
internal class LibraryCacheSubscriptionCoordinator(
    private val mediaRepo: MediaRepository,
    private val categoryPreferenceRepo: LibraryCategoryPreferenceRepository,
    private val serverId: ServerId,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<LibraryUiState>,
    private val sessionGuard: LibrarySessionGuard,
    private val attributionResolver: LibraryAttributionResolver,
    private val categoryEditor: LibraryCategoryEditor,
    private val diagnostics: LibraryWorkloadDiagnostics?,
    private val isCurrentGeneration: (Long) -> Boolean,
    private val currentLoadGeneration: () -> Long,
    private val onGenerationSuperseded: (Long, LibraryObservationSession?) -> Unit,
    private val getAllSections: () -> List<LibrarySection>,
    private val setAllSections: (List<LibrarySection>) -> Unit,
    private val setAllWatchHistory: (List<MediaItem>) -> Unit,
    private val onWatchHistoryReloaded: () -> Unit,
    private val rebuildRecommendationDraft: () -> Unit,
    private val buildContentState: () -> LibraryUiState,
    private val watchHistoryQuery: (CachePolicy) -> MediaQuery,
    private val sectionQuery: (LibraryId, CachePolicy) -> MediaQuery,
) {
    private var cacheObservationJob: Job? = null
    private var watchHistoryReloadGeneration: Long = 0L

    /**
     * 每个媒体库的分区订阅，按 [LibraryId] 索引，由 [syncSectionSubscriptions] 增量维护。
     *
     * 生命周期与 [cacheObservationJob] 一致：这些 job 是它的子协程，故它被取消时它们一并取消；
     * 表本身在 [beginSession] / [cancelAll] 清空，避免下一代加载把上一代已取消的 job 当成「已有订阅」。
     */
    private val sectionSubscriptionJobs = mutableMapOf<LibraryId, Job>()

    fun beginSession(): LibraryObservationSession {
        cancelAll()
        val session = LibraryObservationSession(scope)
        cacheObservationJob = session.job
        return session
    }

    fun cancelAll() {
        cacheObservationJob?.cancel()
        cacheObservationJob = null
        sectionSubscriptionJobs.clear()
    }

    fun registerSectionJob(libraryId: LibraryId, job: Job) {
        sectionSubscriptionJobs[libraryId] = job
    }

    private suspend fun <T> measureDiagnosticSuspend(phase: String, block: suspend () -> T): T {
        val diag = diagnostics ?: return block()
        return diag.measureSuspend(phase, block)
    }

    private fun diagnosticMarker(phase: String) {
        diagnostics?.marker(phase)
    }

    /**
     * 首次读取：消费同一 Flow 的 `first`，不额外 collect、不 share、不改查询/缓存策略。
     * [phase] 非空时用挂起区间包住整个 `first` 生命周期（正常取到值后结束）；为空表示本路径不测。
     */
    suspend fun <T> awaitObserved(
        flow: Flow<Resource<T>>,
        phase: String? = null,
    ): LibraryObservedRead<T> {
        val read: suspend () -> LibraryObservedRead<T> = {
            val resource = flow.first { emission ->
                emission.value != null || !emission.isRevalidating || emission.lastFailure != null
            }
            LibraryObservedRead(
                value = resource.value,
                failure = resource.lastFailure,
            )
        }
        return if (phase == null) read() else measureDiagnosticSuspend(phase) { read() }
    }

    suspend fun <T> awaitInitial(
        observation: LibraryObservationSession.Observation<T>,
        phase: String,
    ): LibraryObservedRead<T> = measureDiagnosticSuspend(phase) {
        val resource = observation.initial.await()
        LibraryObservedRead(resource.value, resource.lastFailure)
    }

    fun <T> observeSession(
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

    suspend fun loadLibraryBranch(
        cachePolicy: CachePolicy,
        generation: Long,
        session: LibraryObservationSession,
        requestSession: LibrarySessionIdentityRead,
        isCurrent: () -> Boolean,
    ): LibraryLoadBranchResult {
        val libsResult = awaitInitial(
            observeSession(
                session,
                mediaRepo.observeLibraries(LibraryQuery(serverId, cachePolicy = cachePolicy)),
                LibraryWorkloadPhases.LibrariesObservation,
            ) { resource, revalidation ->
                updateLibraries(session, generation, resource, revalidation)
            },
            LibraryWorkloadPhases.LibrariesInitial,
        )
        if (!isCurrent() || libsResult.failure?.isSuperseded == true) {
            return LibraryLoadBranchResult.Superseded
        }
        when (val check = sessionGuard.checkSession(requestSession)) {
            LibrarySessionCheckResult.Valid -> Unit
            LibrarySessionCheckResult.Superseded -> return LibraryLoadBranchResult.Superseded
            is LibrarySessionCheckResult.Failed -> return LibraryLoadBranchResult.SessionReadFailed(
                check.messageText,
            )
        }
        val libraries = libsResult.value
            ?: return LibraryLoadBranchResult.Failure(
                libsResult.failure ?: DomainError.ExternalFailure("Libraries did not produce a value."),
            )

        val preferenceResult = categoryPreferenceRepo.get(serverId)
        if (!isCurrent()) {
            return LibraryLoadBranchResult.Superseded
        }
        when (val check = sessionGuard.checkSession(requestSession)) {
            LibrarySessionCheckResult.Valid -> Unit
            LibrarySessionCheckResult.Superseded -> return LibraryLoadBranchResult.Superseded
            is LibrarySessionCheckResult.Failed -> return LibraryLoadBranchResult.SessionReadFailed(
                check.messageText,
            )
        }
        val preference = when (preferenceResult) {
            is DomainResult.Success -> preferenceResult.value
            is DomainResult.Failure -> LibraryCategoryPreference.Empty
        }
        val reconciled = preference.reconcile(libraries)
        val preferenceReadSucceeded = preferenceResult is DomainResult.Success
        val sectionResults = coroutineScope {
            reconciled.orderedLibraries.map { lib ->
                async {
                    val observation = observeSession(
                        session,
                        mediaRepo.observeBrowse(sectionQuery(lib.id, cachePolicy)),
                        LibraryWorkloadPhases.BrowseObservation,
                    ) { resource, revalidation ->
                        updateSection(generation, lib.id, resource, revalidation)
                    }
                    registerSectionJob(lib.id, observation.job)
                    lib to awaitInitial(observation, LibraryWorkloadPhases.BrowseInitial)
                }
            }.map { it.await() }
        }
        if (
            !isCurrent() ||
            sectionResults.any { (_, read) -> read.failure?.isSuperseded == true }
        ) {
            return LibraryLoadBranchResult.Superseded
        }
        when (val check = sessionGuard.checkSession(requestSession)) {
            LibrarySessionCheckResult.Valid -> Unit
            LibrarySessionCheckResult.Superseded -> return LibraryLoadBranchResult.Superseded
            is LibrarySessionCheckResult.Failed -> return LibraryLoadBranchResult.SessionReadFailed(
                check.messageText,
            )
        }
        return LibraryLoadBranchResult.Loaded(
            orderedLibraries = reconciled.orderedLibraries,
            preference = reconciled.preference,
            preferenceChanged = preferenceReadSucceeded && reconciled.changed,
            sectionResults = sectionResults,
            libraryFailure = libsResult.failure,
        )
    }

    suspend fun reloadWatchHistory() {
        val generation = currentLoadGeneration()
        val reloadGen = ++watchHistoryReloadGeneration
        val current = state.value
        if (current !is LibraryUiState.Content && current !is LibraryUiState.Partial) return
        val originSession = sessionGuard.currentOriginSession()
        if (!isCurrentGeneration(generation) || reloadGen != watchHistoryReloadGeneration) return
        when (originSession) {
            is LibrarySessionIdentityRead.Failed -> {
                setWatchHistoryReloadFailure(generation, reloadGen, originSession.messageText)
                return
            }
            LibrarySessionIdentityRead.LoggedOut -> {
                onGenerationSuperseded(generation, null)
                return
            }
            else -> Unit
        }
        val result = awaitObserved(
            mediaRepo.observeWatchHistory(watchHistoryQuery(CachePolicy.ForceRefresh)),
        )
        if (!isCurrentGeneration(generation) || reloadGen != watchHistoryReloadGeneration) return
        if (result.failure?.isSuperseded == true) {
            onGenerationSuperseded(generation, null)
            return
        }
        when (val check = sessionGuard.checkSession(originSession)) {
            LibrarySessionCheckResult.Valid -> Unit
            LibrarySessionCheckResult.Superseded -> {
                onGenerationSuperseded(generation, null)
                return
            }
            is LibrarySessionCheckResult.Failed -> {
                setWatchHistoryReloadFailure(generation, reloadGen, check.messageText)
                return
            }
        }
        if (result.failure == null && result.value != null) {
            val resolvedAttribution = when (
                val attribution = measureDiagnosticSuspend(LibraryWorkloadPhases.Attribution) {
                    attributionResolver.resolve(result.value)
                }
            ) {
                LibraryAttributionResolution.Superseded -> {
                    if (isCurrentGeneration(generation) && reloadGen == watchHistoryReloadGeneration) {
                        onGenerationSuperseded(generation, null)
                    }
                    return
                }
                is LibraryAttributionResolution.Resolved -> attribution.entries
            }
            if (!isCurrentGeneration(generation) || reloadGen != watchHistoryReloadGeneration) return
            when (val check = sessionGuard.checkSession(originSession)) {
                LibrarySessionCheckResult.Valid -> Unit
                LibrarySessionCheckResult.Superseded -> {
                    onGenerationSuperseded(generation, null)
                    return
                }
                is LibrarySessionCheckResult.Failed -> {
                    setWatchHistoryReloadFailure(generation, reloadGen, check.messageText)
                    return
                }
            }
            val latestState = state.value
            if (latestState !is LibraryUiState.Content && latestState !is LibraryUiState.Partial) return
            attributionResolver.commitResolved(resolvedAttribution)
            setAllWatchHistory(result.value)
            rebuildRecommendationDraft()
            state.value = applyWatchHistorySuccess(latestState, buildContentState())
            onWatchHistoryReloaded()
        } else {
            if (!isCurrentGeneration(generation)) return
            val latestState = state.value
            if (latestState !is LibraryUiState.Content && latestState !is LibraryUiState.Partial) return
            val failure = LibraryLoadFailure(
                source = LibraryLoadFailureSource.WatchHistory,
                error = result.failure ?: DomainError.ExternalFailure("Watch history did not produce a value."),
            )
            state.value = mergeWatchHistoryFailure(latestState, failure)
        }
    }

    private fun applyWatchHistorySuccess(
        latestState: LibraryUiState,
        rebuilt: LibraryUiState,
    ): LibraryUiState = when {
        latestState is LibraryUiState.Content && rebuilt is LibraryUiState.Content -> latestState.copy(
            watchHistoryItems = rebuilt.watchHistoryItems,
            latestItems = rebuilt.latestItems,
        )
        latestState is LibraryUiState.Partial && rebuilt is LibraryUiState.Content -> {
            val remaining = latestState.errors.filterNot { it.source == LibraryLoadFailureSource.WatchHistory }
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

    private fun setWatchHistoryReloadFailure(generation: Long, reloadGen: Long, messageText: me.paxton.yanamix.ui.strings.UiText) {
        if (!isCurrentGeneration(generation) || reloadGen != watchHistoryReloadGeneration) return
        val latestState = state.value
        if (latestState !is LibraryUiState.Content && latestState !is LibraryUiState.Partial) return
        val failure = LibraryLoadFailure(
            source = LibraryLoadFailureSource.WatchHistory,
            messageText = messageText,
        )
        state.value = mergeWatchHistoryFailure(latestState, failure)
    }

    private fun mergeWatchHistoryFailure(
        latestState: LibraryUiState,
        failure: LibraryLoadFailure,
    ): LibraryUiState = when (latestState) {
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
        else -> latestState
    }

    suspend fun updateWatchHistory(
        generation: Long,
        resource: Resource<List<MediaItem>>,
        observedRevalidation: Boolean,
    ) {
        if (!isCurrentGeneration(generation)) return
        val originSession = sessionGuard.committedOriginSession()
        if (resource.lastFailure?.isSuperseded == true) {
            onGenerationSuperseded(generation, null)
            return
        }
        when (val check = sessionGuard.checkSession(originSession)) {
            LibrarySessionCheckResult.Valid -> Unit
            LibrarySessionCheckResult.Superseded -> {
                onGenerationSuperseded(generation, null)
                return
            }
            is LibrarySessionCheckResult.Failed -> {
                if (isCurrentGeneration(generation)) {
                    setReactiveFailure(LibraryLoadFailure(LibraryLoadFailureSource.WatchHistory, messageText = check.messageText))
                }
                return
            }
        }
        resource.value?.let { value ->
            val resolvedAttribution = when (
                val attribution = measureDiagnosticSuspend(LibraryWorkloadPhases.Attribution) {
                    attributionResolver.resolve(value)
                }
            ) {
                LibraryAttributionResolution.Superseded -> {
                    onGenerationSuperseded(generation, null)
                    return
                }
                is LibraryAttributionResolution.Resolved -> attribution.entries
            }
            if (!isCurrentGeneration(generation) || !currentCoroutineContext().isActive) return
            when (val check = sessionGuard.checkSession(originSession)) {
                LibrarySessionCheckResult.Valid -> Unit
                LibrarySessionCheckResult.Superseded -> {
                    onGenerationSuperseded(generation, null)
                    return
                }
                is LibrarySessionCheckResult.Failed -> {
                    setReactiveFailure(LibraryLoadFailure(LibraryLoadFailureSource.WatchHistory, messageText = check.messageText))
                    return
                }
            }
            attributionResolver.commitResolved(resolvedAttribution)
            setAllWatchHistory(value)
            rebuildRecommendationDraft()
        }
        val failure = resource.lastFailure
        when {
            failure != null -> setReactiveFailure(
                LibraryLoadFailure(LibraryLoadFailureSource.WatchHistory, error = failure),
            )
            observedRevalidation && !resource.isRevalidating ->
                clearReactiveFailure { it.source == LibraryLoadFailureSource.WatchHistory }
            else -> commitReactiveContent()
        }
    }

    suspend fun updateLibraries(
        session: LibraryObservationSession,
        generation: Long,
        resource: Resource<List<LibrarySummary>>,
        observedRevalidation: Boolean,
    ) {
        if (!isCurrentGeneration(generation) || !currentCoroutineContext().isActive) return
        val originSession = sessionGuard.committedOriginSession()
        if (resource.lastFailure?.isSuperseded == true) {
            onGenerationSuperseded(generation, session)
            return
        }
        when (val check = sessionGuard.checkSession(originSession)) {
            LibrarySessionCheckResult.Valid -> Unit
            LibrarySessionCheckResult.Superseded -> {
                onGenerationSuperseded(generation, session)
                return
            }
            is LibrarySessionCheckResult.Failed -> {
                if (isCurrentGeneration(generation)) {
                    setReactiveFailure(LibraryLoadFailure(LibraryLoadFailureSource.LibrarySection, messageText = check.messageText))
                }
                return
            }
        }
        resource.lastFailure?.let { failure ->
            setReactiveFailure(LibraryLoadFailure(LibraryLoadFailureSource.LibrarySection, error = failure))
        }
        val libraries = resource.value ?: return
        if (resource.lastFailure == null && observedRevalidation && !resource.isRevalidating) {
            clearReactiveFailure { it.source == LibraryLoadFailureSource.LibrarySection && it.libraryName == null }
        }
        val preferenceResult = categoryPreferenceRepo.get(serverId)
        if (!isCurrentGeneration(generation) || !currentCoroutineContext().isActive) return
        when (val check = sessionGuard.checkSession(originSession)) {
            LibrarySessionCheckResult.Valid -> Unit
            LibrarySessionCheckResult.Superseded -> {
                onGenerationSuperseded(generation, session)
                return
            }
            is LibrarySessionCheckResult.Failed -> {
                setReactiveFailure(LibraryLoadFailure(LibraryLoadFailureSource.LibrarySection, messageText = check.messageText))
                return
            }
        }
        val preference = when (preferenceResult) {
            is DomainResult.Success -> preferenceResult.value
            is DomainResult.Failure -> categoryEditor.cachedPreference
        }
        val reconciled = preference.reconcile(libraries)
        // 同 load：读失败时内存里的 cachedPreference 不是存储真值，不得据此回写。
        if (preferenceResult is DomainResult.Success && reconciled.changed) {
            categoryPreferenceRepo.set(serverId, reconciled.preference)
        }
        if (!isCurrentGeneration(generation) || !currentCoroutineContext().isActive) return
        when (val check = sessionGuard.checkSession(originSession)) {
            LibrarySessionCheckResult.Valid -> Unit
            LibrarySessionCheckResult.Superseded -> {
                onGenerationSuperseded(generation, session)
                return
            }
            is LibrarySessionCheckResult.Failed -> {
                setReactiveFailure(LibraryLoadFailure(LibraryLoadFailureSource.LibrarySection, messageText = check.messageText))
                return
            }
        }
        categoryEditor.syncLoaded(reconciled.orderedLibraries, reconciled.preference)
        attributionResolver.knownLibraryIds = libraries.mapTo(mutableSetOf()) { it.id }
        val existing = getAllSections().associateBy { it.library.id }
        setAllSections(
            reconciled.orderedLibraries.map { library ->
                existing[library.id]?.copy(library = library)
                    ?: LibrarySection(library = library, items = emptyList())
            },
        )
        rebuildRecommendationDraft()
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
    fun syncSectionSubscriptions(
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

    suspend fun updateSection(
        generation: Long,
        libraryId: LibraryId,
        sectionResource: Resource<List<MediaItem>>,
        observedRevalidation: Boolean,
    ) {
        if (!isCurrentGeneration(generation)) return
        val originSession = sessionGuard.committedOriginSession()
        val value = sectionResource.value
        val failure = sectionResource.lastFailure
        if (failure?.isSuperseded == true) {
            onGenerationSuperseded(generation, null)
            return
        }
        when (val check = sessionGuard.checkSession(originSession)) {
            LibrarySessionCheckResult.Valid -> Unit
            LibrarySessionCheckResult.Superseded -> {
                onGenerationSuperseded(generation, null)
                return
            }
            is LibrarySessionCheckResult.Failed -> {
                if (isCurrentGeneration(generation)) {
                    val libraryName = getAllSections().firstOrNull { it.library.id == libraryId }?.library?.name
                    setReactiveFailure(
                        LibraryLoadFailure(
                            source = LibraryLoadFailureSource.LibrarySection,
                            libraryName = libraryName,
                            libraryId = libraryId,
                            messageText = check.messageText,
                        ),
                    )
                }
                return
            }
        }
        // 按稳定 LibraryId 读取当前展示元数据，复用的 producer 不得回退改名；已移除库不再提交。
        val currentSections = getAllSections()
        val currentLibrary = currentSections.firstOrNull { it.library.id == libraryId }?.library ?: return
        if (value != null || failure != null) {
            setAllSections(
                currentSections.map { section ->
                    if (section.library.id == currentLibrary.id) {
                        section.copy(
                            items = value ?: section.items,
                            status = failure?.let(SectionStatus::Degraded) ?: SectionStatus.Loaded,
                        )
                    } else {
                        section
                    }
                },
            )
            rebuildRecommendationDraft()
        }
        when {
            failure != null -> setReactiveFailure(
                LibraryLoadFailure(
                    source = LibraryLoadFailureSource.LibrarySection,
                    libraryName = currentLibrary.name,
                    libraryId = currentLibrary.id,
                    error = failure,
                ),
            )
            observedRevalidation && !sectionResource.isRevalidating -> clearReactiveFailure {
                it.source == LibraryLoadFailureSource.LibrarySection && it.libraryId == currentLibrary.id
            }
            else -> commitReactiveContent()
        }
    }

    private fun commitReactiveContent() {
        val current = state.value
        if (current !is LibraryUiState.Content && current !is LibraryUiState.Partial && current !is LibraryUiState.Empty) return
        val rebuilt = buildContentState()
        state.value = when {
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
        state.value = when (val current = state.value) {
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
        val current = state.value as? LibraryUiState.Partial ?: return
        val remaining = current.errors.filterNot(predicate)
        state.value = if (remaining.isEmpty()) {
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
}
