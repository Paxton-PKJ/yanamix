package me.paxton.yanamix.data.aggregation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.aggregation.MatchConfidence
import me.paxton.yanamix.domain.aggregation.PartitionStatus
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.repository.ServerLoginRequest
import me.paxton.yanamix.domain.server.AuthenticatedUser
import me.paxton.yanamix.domain.server.ServerProfile

class RealFindSameMediaAcrossServersUseCaseTest {
    @Test
    fun initializesAllParticipantsAndCurrentServerBeforeRemoteMatchesComplete() = runTest {
        val current = server("current", participates = false)
        val first = server("first")
        val second = server("second")
        val detail = detail(current, externalIds = mapOf(ExternalIdSource.TMDB to "123"))
        val useCase = useCase(
            servers = listOf(first, current, second),
            repository = MatchRepository(
                externalResults = mapOf(
                    first.id to DomainResult.Success(listOf(item(first, "copy-1"))),
                    second.id to DomainResult.Success(emptyList()),
                ),
                searchResults = mapOf(second.id to DomainResult.Success(emptyList())),
            ),
        )

        val events = useCase.findSameMedia(detail).toList()

        val initialized = assertIs<DomainResult.Success<ServerPartitionUpdate<me.paxton.yanamix.domain.aggregation.MediaMatch>>>(events[0]).value
        val skeleton = assertIs<ServerPartitionUpdate.Initialized<me.paxton.yanamix.domain.aggregation.MediaMatch>>(initialized).value
        assertEquals(listOf(first.id, current.id, second.id), skeleton.partitions.map { it.server.id })
        assertIs<PartitionStatus.Loading>(skeleton.partitions[0].status)
        assertEquals(PartitionStatus.Success, skeleton.partitions[1].status)
        assertTrue(skeleton.partitions[1].items.single().isCurrentServer)
        assertIs<PartitionStatus.Loading>(skeleton.partitions[2].status)
    }

    @Test
    fun successfulNoMatchIsSuccessWithEmptyItems() = runTest {
        val current = server("current")
        val other = server("other")
        val detail = detail(current, externalIds = mapOf(ExternalIdSource.TMDB to "123"))
        val repository = MatchRepository(
            externalResults = mapOf(other.id to DomainResult.Success(emptyList())),
            searchResults = mapOf(other.id to DomainResult.Success(emptyList())),
        )

        val partition = useCase(listOf(current, other), repository)
            .findSameMediaPartition(detail, other)

        assertEquals(PartitionStatus.Success, partition.status)
        assertEquals(emptyList(), partition.items)
        assertEquals(1, repository.searchCalls[other.id])
    }

    @Test
    fun strongExternalFailureRemainsDegradedAndDoesNotPretendWeakNoMatch() = runTest {
        val current = server("current")
        val other = server("other")
        val detail = detail(current, externalIds = mapOf(ExternalIdSource.TMDB to "123"))
        val repository = MatchRepository(
            externalResults = mapOf(
                other.id to DomainResult.Failure(DomainError.ExternalFailure("offline")),
            ),
        )

        val partition = useCase(listOf(current, other), repository)
            .findSameMediaPartition(detail, other)

        assertIs<PartitionStatus.Degraded>(partition.status)
        assertEquals(emptyList(), partition.items)
        assertEquals(null, repository.searchCalls[other.id])
    }

    @Test
    fun unsupportedStrongLookupFallsBackToWeakDeterministicMatch() = runTest {
        val current = server("current")
        val other = server("other")
        val detail = detail(current, externalIds = mapOf(ExternalIdSource.TMDB to "123"))
        val weak = item(other, "weak", title = "  Example   Series ")
        val repository = MatchRepository(
            externalResults = mapOf(
                other.id to DomainResult.Failure(DomainError.Unsupported("provider ids")),
            ),
            searchResults = mapOf(other.id to DomainResult.Success(listOf(weak))),
        )

        val partition = useCase(listOf(current, other), repository)
            .findSameMediaPartition(detail, other)

        assertEquals(PartitionStatus.Success, partition.status)
        assertEquals(MatchConfidence.Weak, partition.items.single().confidence)
    }

    private fun useCase(
        servers: List<ServerProfile>,
        repository: MatchRepository,
    ) = RealFindSameMediaAcrossServersUseCase(
        mediaRepository = repository,
        serverRepository = FixedServerRepository(servers),
    )

    private fun server(value: String, participates: Boolean = true) = ServerProfile(
        id = ServerId(value),
        name = value,
        baseUrl = "https://$value.example.test",
        participatesInAggregation = participates,
    )

    private fun detail(
        server: ServerProfile,
        externalIds: Map<ExternalIdSource, String>,
    ) = MediaDetail(
        ref = MediaRef(server.id, MediaId("series")),
        title = "Example Series",
        type = MediaType.Series,
        productionYear = 2024,
        externalIds = externalIds,
    )

    private fun item(
        server: ServerProfile,
        id: String,
        title: String = "Example Series",
    ) = MediaItem(
        ref = MediaRef(server.id, MediaId(id)),
        title = title,
        type = MediaType.Series,
        productionYear = 2024,
    )

    private class FixedServerRepository(
        private val servers: List<ServerProfile>,
    ) : ServerRepository {
        override suspend fun servers(): DomainResult<List<ServerProfile>> = DomainResult.Success(servers)
        override suspend fun server(id: ServerId): DomainResult<ServerProfile> = error("not used")
        override suspend fun activeServer(): DomainResult<ServerProfile?> = error("not used")
        override suspend fun sidebarServers(): DomainResult<List<ServerProfile>> = error("not used")
        override suspend fun updateServerPinnedToSidebar(serverId: ServerId, pinned: Boolean): DomainResult<Unit> = error("not used")
        override suspend fun reorderSidebarServers(serverIds: List<ServerId>): DomainResult<Unit> = error("not used")
        override suspend fun activateServer(serverId: ServerId): DomainResult<Unit> = error("not used")
        override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> = error("not used")
        override suspend fun testConnection(serverUrl: String): DomainResult<Unit> = error("not used")
        override suspend fun login(request: ServerLoginRequest): DomainResult<AuthenticatedUser> = error("not used")
        override suspend fun logout(serverId: ServerId): DomainResult<Unit> = error("not used")
        override suspend fun deleteServer(serverId: ServerId): DomainResult<Unit> = error("not used")
        override suspend fun reorderServers(serverIds: List<ServerId>): DomainResult<Unit> = error("not used")
        override suspend fun updateServerCustomIcon(serverId: ServerId, icon: ServerCustomIcon?): DomainResult<Unit> = error("not used")
        override suspend fun updateServerCustomTags(serverId: ServerId, tags: List<String>): DomainResult<Unit> = error("not used")
        override suspend fun updateServerParticipatesInAggregation(serverId: ServerId, participates: Boolean): DomainResult<Unit> = error("not used")
    }

    private class MatchRepository(
        private val externalResults: Map<ServerId, DomainResult<List<MediaItem>>> = emptyMap(),
        private val searchResults: Map<ServerId, DomainResult<List<MediaItem>>> = emptyMap(),
    ) : MediaRepository {
        val searchCalls = mutableMapOf<ServerId, Int>()

        override suspend fun findByExternalIds(
            serverId: ServerId,
            externalIds: Map<ExternalIdSource, String>,
            mediaTypes: Set<MediaType>,
        ): DomainResult<List<MediaItem>> = externalResults.getValue(serverId)

        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> {
            searchCalls[query.serverId] = (searchCalls[query.serverId] ?: 0) + 1
            return searchResults.getValue(query.serverId)
        }

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = error("not used")
        override suspend fun latest(query: MediaQuery): DomainResult<List<MediaItem>> = error("not used")
        override suspend fun browse(query: MediaQuery): DomainResult<List<MediaItem>> = error("not used")
        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = error("not used")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = error("current detail must be reused")
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = error("not used")
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = error("not used")
    }
}
