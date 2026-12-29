package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference

/**
 * 用受控 Repository 钉住探针在真实 Holder 路径上的接缝：
 * 首份读取等待与同代 producer 区间、Resource 真发射标记、推荐/投影调用次数、owner 取消时观察区间结束，
 * 以及默认关闭时零时钟读取。无图形、无真实网络。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryStateHolderDiagnosticsTest {
    private val serverId = ServerId("server-1")

    @Test
    fun nullDiagnosticsKeepsProductionLoadPath() = runTest {
        val ownerScope = TestScope(StandardTestDispatcher(testScheduler))
        val libA = lib("lib-a", "电影")
        val repo = DiagnosticsRepository(libraries = listOf(libA))

        try {
            val holder = LibraryStateHolder(
                mediaRepo = repo,
                categoryPreferenceRepo = MemoryPrefRepo(),
                serverId = serverId,
                scope = ownerScope,
                dataChangeBus = NoopBus(),
                diagnostics = null,
            )
            ownerScope.advanceUntilIdle()
            repo.watchHistory.value = resource(emptyList(), loadedAt = 2_000L)
            repo.sections.getValue(libA.id).value = resource(emptyList(), loadedAt = 2_000L)
            ownerScope.advanceUntilIdle()

            assertTrue(holder.state.value is LibraryUiState.Content)
        } finally {
            ownerScope.coroutineContext[Job]?.cancel()
            ownerScope.advanceUntilIdle()
        }
    }

    @Test
    fun enabledRecordsInitialReadsRealEmissionsRecommendationWorkAndOwnerCancellation() = runTest {
        val ownerScope = TestScope(StandardTestDispatcher(testScheduler))
        val libA = lib("lib-a", "电影")
        val libB = lib("lib-b", "剧集")
        val repo = DiagnosticsRepository(libraries = listOf(libA, libB))
        val recorded = mutableListOf<Triple<String, Long, Long>>()
        var now = 0L
        val diagnostics = LibraryWorkloadDiagnostics(
            clock = { now += 1; now },
            sink = { phase, start, end -> recorded += Triple(phase, start, end) },
        )

        try {
            LibraryStateHolder(
                mediaRepo = repo,
                categoryPreferenceRepo = MemoryPrefRepo(),
                serverId = serverId,
                scope = ownerScope,
                dataChangeBus = NoopBus(),
                diagnostics = diagnostics,
            )
            ownerScope.advanceUntilIdle()

            assertEquals(1, recorded.count { it.first == LibraryWorkloadPhases.LoadBegin })
            assertEquals(1, recorded.count { it.first == LibraryWorkloadPhases.WatchHistoryInitial })
            assertEquals(1, recorded.count { it.first == LibraryWorkloadPhases.LibrariesInitial })
            assertEquals(
                2,
                recorded.count { it.first == LibraryWorkloadPhases.BrowseInitial },
                "两库各一次首读，同一阶段名不携带 LibraryId",
            )
            assertEquals(1, recorded.count { it.first == LibraryWorkloadPhases.ContentCommit })

            // 查询形态与生产一致：继续观看 Movie/Episode；分区 browse Movie/Series。
            assertTrue(repo.watchHistoryQueries.isNotEmpty())
            repo.watchHistoryQueries.forEach {
                assertEquals(setOf(MediaType.Movie, MediaType.Episode), it.mediaTypes)
            }
            assertTrue(repo.browseQueries.isNotEmpty())
            repo.browseQueries.forEach {
                assertEquals(setOf(MediaType.Movie, MediaType.Series), it.mediaTypes)
            }
            assertEquals(setOf(libA.id, libB.id), repo.browseQueries.mapNotNull { it.libraryId }.toSet())

            // 长期观察尚未结束：只有取消/结束才写 observation 区间。
            assertEquals(0, recorded.count { it.first == LibraryWorkloadPhases.WatchHistoryObservation })
            assertEquals(0, recorded.count { it.first == LibraryWorkloadPhases.LibrariesObservation })
            assertEquals(0, recorded.count { it.first == LibraryWorkloadPhases.BrowseObservation })

            // 每个 producer 的首份 Resource 只有一次真实发射，不在提交后重新回放。
            assertEquals(1, emissionCount(recorded, LibraryWorkloadPhases.WatchHistoryObservation))
            assertEquals(1, emissionCount(recorded, LibraryWorkloadPhases.LibrariesObservation))
            assertEquals(2, emissionCount(recorded, LibraryWorkloadPhases.BrowseObservation))

            // 首次原子提交各归约一次；首份 Resource 不作为稳定态更新重复加工。
            assertEquals(1, recorded.count { it.first == LibraryWorkloadPhases.Recommendation })
            assertEquals(1, recorded.count { it.first == LibraryWorkloadPhases.ContentProjection })
            assertEquals(1, recorded.count { it.first == LibraryWorkloadPhases.Attribution })

            // 真实再发射（不同 lastLoadedAt，避免 StateFlow 相等值合流）：每库 browse 恰好一次推荐与投影。
            val recommendationsBefore = recorded.count { it.first == LibraryWorkloadPhases.Recommendation }
            val projectionsBefore = recorded.count { it.first == LibraryWorkloadPhases.ContentProjection }
            repo.sections.getValue(libA.id).value = resource(emptyList(), loadedAt = 2_000L)
            ownerScope.advanceUntilIdle()
            assertEquals(1, emissionCount(recorded, LibraryWorkloadPhases.BrowseObservation) - 2)
            assertEquals(recommendationsBefore + 1, recorded.count { it.first == LibraryWorkloadPhases.Recommendation })
            assertEquals(projectionsBefore + 1, recorded.count { it.first == LibraryWorkloadPhases.ContentProjection })

            // 继续观看真实再发射：推荐 +1、归属解析 +1。
            val recommendationsBeforeWatch = recorded.count { it.first == LibraryWorkloadPhases.Recommendation }
            val attributionsBefore = recorded.count { it.first == LibraryWorkloadPhases.Attribution }
            repo.watchHistory.value = resource(emptyList(), loadedAt = 3_000L)
            ownerScope.advanceUntilIdle()
            assertEquals(2, emissionCount(recorded, LibraryWorkloadPhases.WatchHistoryObservation))
            assertEquals(recommendationsBeforeWatch + 1, recorded.count { it.first == LibraryWorkloadPhases.Recommendation })
            assertEquals(attributionsBefore + 1, recorded.count { it.first == LibraryWorkloadPhases.Attribution })

            // owner 结束：所有长期观察以 finally 结束并记录区间，数量与观察入口一致。
            ownerScope.coroutineContext[Job]?.cancel()
            ownerScope.advanceUntilIdle()

            val watchObservation = recorded.single { it.first == LibraryWorkloadPhases.WatchHistoryObservation }
            val librariesObservation = recorded.single { it.first == LibraryWorkloadPhases.LibrariesObservation }
            val browseObservations = recorded.filter { it.first == LibraryWorkloadPhases.BrowseObservation }
            assertEquals(2, browseObservations.size, "每库一个长期观察区间")
            listOf(watchObservation, librariesObservation).plus(browseObservations).forEach { span ->
                assertTrue(span.third >= span.second, "观察区间结束时刻不得早于开始：$span")
            }
        } finally {
            ownerScope.coroutineContext[Job]?.cancel()
            ownerScope.advanceUntilIdle()
        }
    }

    private fun emissionCount(
        recorded: List<Triple<String, Long, Long>>,
        observationPhase: String,
    ): Int = recorded.count { it.first == LibraryWorkloadPhases.emission(observationPhase) }

    private fun lib(id: String, name: String) = LibrarySummary(
        id = LibraryId(id),
        serverId = serverId,
        name = name,
    )

    private fun <T> resource(value: T, loadedAt: Long): Resource<T> = Resource(
        value = value,
        origin = Resource.Origin.Cache,
        lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(loadedAt),
        isRevalidating = false,
        lastFailure = null,
    )

    private inner class DiagnosticsRepository(
        libraries: List<LibrarySummary>,
    ) : MediaRepository {
        val libraries = MutableStateFlow(resource(libraries, loadedAt = 1_000L))
        val watchHistory = MutableStateFlow(resource(emptyList<MediaItem>(), loadedAt = 1_000L))
        val sections: MutableMap<LibraryId, MutableStateFlow<Resource<List<MediaItem>>>> =
            libraries.associate { it.id to MutableStateFlow(resource(emptyList<MediaItem>(), loadedAt = 1_000L)) }
                .toMutableMap()
        val watchHistoryQueries = mutableListOf<MediaQuery>()
        val browseQueries = mutableListOf<MediaQuery>()

        override fun observeLibraries(query: LibraryQuery): Flow<Resource<List<LibrarySummary>>> = libraries

        override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> {
            watchHistoryQueries += query
            return watchHistory
        }

        override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> {
            browseQueries += query
            return sections.getValue(requireNotNull(query.libraryId))
        }

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            DomainResult.Success(libraries.value.value.orEmpty())

        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = error("not used")

        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = error("not used")

        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = error("not used")

        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = error("not used")

        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = error("not used")
    }

    private class MemoryPrefRepo : LibraryCategoryPreferenceRepository {
        private val store = mutableMapOf<ServerId, LibraryCategoryPreference>()

        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
            DomainResult.Success(store[serverId] ?: LibraryCategoryPreference.Empty)

        override suspend fun set(
            serverId: ServerId,
            preference: LibraryCategoryPreference,
        ): DomainResult<Unit> {
            store[serverId] = preference
            return DomainResult.Success(Unit)
        }
    }

    private class NoopBus : DataChangeBus {
        private val _events = MutableSharedFlow<DataChangeEvent>(extraBufferCapacity = 64)
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }
}
