package me.paxton.yanamix.feature.servermanagement

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.icon.ServerCustomIcon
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
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerLoginRequest
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.AuthenticatedUser
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.domain.server.ServerType
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.LibraryCategoryVisibility

class ServerManagementStateHolderTest {
    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun iconPresentationIsPersistedAndRestored() = runTest {
        val serverRepository = MemoryServerRepository()
        var persistedBackground: Boolean? = null

        fun newHolder(): ServerManagementStateHolder = ServerManagementStateHolder(
            serverRepo = serverRepository,
            mediaRepo = FakeMediaRepository(),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            scope = this,
            readIconPresentation = {
                if (persistedBackground == true) {
                    ServerIconPresentation.Background
                } else {
                    ServerIconPresentation.Leading
                }
            },
            writeIconPresentation = { presentation ->
                persistedBackground = presentation == ServerIconPresentation.Background
            },
        )

        val holder = newHolder()
        advanceUntilIdle()

        assertEquals(
            ServerIconPresentation.Leading,
            assertIs<ServerManagementUiState.Content>(holder.state.value).iconPresentation,
        )

        holder.setIconPresentation(ServerIconPresentation.Background)
        advanceUntilIdle()

        val restoredHolder = newHolder()
        advanceUntilIdle()

        assertEquals(
            ServerIconPresentation.Background,
            assertIs<ServerManagementUiState.Content>(restoredHolder.state.value).iconPresentation,
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun reorderServersUpdatesUiAndPersistsOrder() = runTest {
        val first = server("s1", "第一台")
        val second = server("s2", "第二台")
        val third = server("s3", "第三台")
        val serverRepository = MemoryServerRepository(listOf(first, second, third))
        val holder = ServerManagementStateHolder(
            serverRepo = serverRepository,
            mediaRepo = FakeMediaRepository(),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
        )
        advanceUntilIdle()

        holder.reorderServers(listOf(third.id, first.id, second.id))
        advanceUntilIdle()

        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertEquals(listOf(third.id, first.id, second.id), content.servers.map { it.id })
        assertEquals(listOf(third.id, first.id, second.id), serverRepository.persistedOrder)
    }

    private fun server(id: String, name: String): ServerProfile = ServerProfile(
        id = ServerId(id),
        name = name,
        baseUrl = "https://$id.example.test",
        type = ServerType.Emby,
    )

    private class MemoryServerRepository(
        initialServers: List<ServerProfile> = emptyList(),
    ) : ServerRepository {
        private var storedServers = initialServers
        var persistedOrder: List<ServerId> = initialServers.map { it.id }
            private set

        override suspend fun servers(): DomainResult<List<ServerProfile>> = DomainResult.Success(storedServers)

        override suspend fun server(id: ServerId): DomainResult<ServerProfile> = unsupported()

        override suspend fun activeServer(): DomainResult<ServerProfile?> = unsupported()

        override suspend fun activateServer(serverId: ServerId): DomainResult<Unit> = unsupported()

        override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> = unsupported()

        override suspend fun testConnection(serverUrl: String): DomainResult<Unit> = unsupported()

        override suspend fun login(request: ServerLoginRequest): DomainResult<AuthenticatedUser> = unsupported()

        override suspend fun logout(serverId: ServerId): DomainResult<Unit> = unsupported()

        override suspend fun deleteServer(serverId: ServerId): DomainResult<Unit> = unsupported()

        override suspend fun reorderServers(serverIds: List<ServerId>): DomainResult<Unit> {
            val serversById = storedServers.associateBy { it.id }
            storedServers = serverIds.map { id -> serversById.getValue(id) }
            persistedOrder = serverIds
            return DomainResult.Success(Unit)
        }

        override suspend fun updateServerCustomIcon(
            serverId: ServerId,
            icon: ServerCustomIcon?,
        ): DomainResult<Unit> = unsupported()

        override suspend fun updateServerParticipatesInAggregation(
            serverId: ServerId,
            participates: Boolean,
        ): DomainResult<Unit> = unsupported()

        private fun unsupported(): Nothing = error("not needed for this test")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun openCategoryManagerReadyListsAllCategoriesInPreferenceOrder() = runTest {
        val target = server("s1", "第一台")
        val libraries = listOf(
            librarySummary("lib-a", "电影"),
            librarySummary("lib-b", "剧集"),
            librarySummary("lib-c", "音乐"),
        )
        // 已保存偏好：把 lib-c 排到最前且隐藏，lib-a 隐藏，lib-b 可见。
        val preferenceRepo = MemoryCategoryPreferenceRepository(
            mapOf(
                target.id to LibraryCategoryPreference(
                    listOf(
                        LibraryCategoryVisibility(LibraryId("lib-c"), visible = false),
                        LibraryCategoryVisibility(LibraryId("lib-a"), visible = false),
                        LibraryCategoryVisibility(LibraryId("lib-b"), visible = true),
                    ),
                ),
            ),
        )
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(listOf(target)),
            mediaRepo = FakeMediaRepository(librariesByServer = mapOf(target.id to libraries)),
            categoryPreferenceRepo = preferenceRepo,
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
        )
        advanceUntilIdle()

        holder.openCategoryManager(target)
        advanceUntilIdle()

        val manager = assertIs<ServerManagementUiState.Content>(holder.state.value).categoryManager
        assertEquals(target.id, manager?.serverId)
        val ready = assertIs<ServerCategoryManagerPhase.Ready>(manager?.phase)
        // 顺序沿用偏好：c, a, b；勾选沿用偏好：c/a 隐藏、b 可见。
        assertEquals(
            listOf("lib-c", "lib-a", "lib-b"),
            ready.categories.map { it.library.id.value },
        )
        assertEquals(
            listOf(false, false, true),
            ready.categories.map { it.visible },
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun openCategoryManagerExposesRealErrorWhenLibrariesFail() = runTest {
        val target = server("s1", "第一台")
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(listOf(target)),
            mediaRepo = FakeMediaRepository(
                librariesError = DomainError.ExternalFailure("未登录，无法读取媒体库"),
            ),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
        )
        advanceUntilIdle()

        holder.openCategoryManager(target)
        advanceUntilIdle()

        val manager = assertIs<ServerManagementUiState.Content>(holder.state.value).categoryManager
        val error = assertIs<ServerCategoryManagerPhase.Error>(manager?.phase)
        assertTrue(error.message.contains("未登录"), "应暴露真实错误信息，实际：${error.message}")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun setCategoryVisibleUpdatesUiImmediatelyAndPersists() = runTest {
        val target = server("s1", "第一台")
        val libraries = listOf(
            librarySummary("lib-a", "电影"),
            librarySummary("lib-b", "剧集"),
        )
        val preferenceRepo = MemoryCategoryPreferenceRepository(
            mapOf(target.id to LibraryCategoryPreference(emptyList())),
        )
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(listOf(target)),
            mediaRepo = FakeMediaRepository(librariesByServer = mapOf(target.id to libraries)),
            categoryPreferenceRepo = preferenceRepo,
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
        )
        advanceUntilIdle()
        holder.openCategoryManager(target)
        advanceUntilIdle()

        holder.setCategoryVisible(LibraryId("lib-a"), visible = false)
        advanceUntilIdle()

        val ready = assertIs<ServerCategoryManagerPhase.Ready>(
            assertIs<ServerManagementUiState.Content>(holder.state.value).categoryManager?.phase,
        )
        assertEquals(
            mapOf("lib-a" to false, "lib-b" to true),
            ready.categories.associate { it.library.id.value to it.visible },
        )
        // 已持久化到偏好仓库。
        val persisted = assertIs<DomainResult.Success<LibraryCategoryPreference>>(
            preferenceRepo.get(target.id),
        ).value
        assertEquals(false, persisted.isVisible(LibraryId("lib-a")))
        assertEquals(true, persisted.isVisible(LibraryId("lib-b")))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun reorderCategoriesReordersAndPersists() = runTest {
        val target = server("s1", "第一台")
        val libraries = listOf(
            librarySummary("lib-a", "电影"),
            librarySummary("lib-b", "剧集"),
            librarySummary("lib-c", "音乐"),
        )
        val preferenceRepo = MemoryCategoryPreferenceRepository(
            mapOf(target.id to LibraryCategoryPreference(emptyList())),
        )
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(listOf(target)),
            mediaRepo = FakeMediaRepository(librariesByServer = mapOf(target.id to libraries)),
            categoryPreferenceRepo = preferenceRepo,
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
        )
        advanceUntilIdle()
        holder.openCategoryManager(target)
        advanceUntilIdle()

        holder.reorderCategories(listOf(LibraryId("lib-c"), LibraryId("lib-a"), LibraryId("lib-b")))
        advanceUntilIdle()

        val ready = assertIs<ServerCategoryManagerPhase.Ready>(
            assertIs<ServerManagementUiState.Content>(holder.state.value).categoryManager?.phase,
        )
        assertEquals(
            listOf("lib-c", "lib-a", "lib-b"),
            ready.categories.map { it.library.id.value },
        )
        val persisted = assertIs<DomainResult.Success<LibraryCategoryPreference>>(
            preferenceRepo.get(target.id),
        ).value
        assertEquals(
            listOf("lib-c", "lib-a", "lib-b"),
            persisted.entries.map { it.libraryId.value },
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun closeCategoryManagerClearsSubState() = runTest {
        val target = server("s1", "第一台")
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(listOf(target)),
            mediaRepo = FakeMediaRepository(
                librariesByServer = mapOf(target.id to listOf(librarySummary("lib-a", "电影"))),
            ),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
        )
        advanceUntilIdle()
        holder.openCategoryManager(target)
        advanceUntilIdle()

        holder.closeCategoryManager()

        assertEquals(
            null,
            assertIs<ServerManagementUiState.Content>(holder.state.value).categoryManager,
        )
    }

    private fun librarySummary(id: String, name: String): LibrarySummary = LibrarySummary(
        id = LibraryId(id),
        serverId = ServerId("s1"),
        name = name,
    )

    /** 仅实现分类管理链路需要的 [MediaRepository.libraries]，其余操作不参与本测试。 */
    private class FakeMediaRepository(
        private val librariesByServer: Map<ServerId, List<LibrarySummary>> = emptyMap(),
        private val librariesError: DomainError? = null,
    ) : MediaRepository {
        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            librariesError?.let { DomainResult.Failure(it) }
                ?: DomainResult.Success(librariesByServer[query.serverId].orEmpty())

        override suspend fun latest(query: MediaQuery): DomainResult<List<MediaItem>> = unsupported()

        override suspend fun browse(query: MediaQuery): DomainResult<List<MediaItem>> = unsupported()

        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = unsupported()

        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = unsupported()

        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = unsupported()

        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = unsupported()

        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = unsupported()

        private fun unsupported(): Nothing = error("not needed for this test")
    }

    /** 内存版分类偏好仓库，用于验证持久化写入。 */
    private class MemoryCategoryPreferenceRepository(
        initial: Map<ServerId, LibraryCategoryPreference> = emptyMap(),
    ) : LibraryCategoryPreferenceRepository {
        private val store = initial.toMutableMap()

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
}
