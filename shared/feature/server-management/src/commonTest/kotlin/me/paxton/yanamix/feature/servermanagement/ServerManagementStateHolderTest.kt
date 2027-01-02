package me.paxton.yanamix.feature.servermanagement

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.ServerStorageRollbackFailure
import me.paxton.yanamix.domain.error.ServerStorageRollbackTarget
import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.server.AuthSessionRef
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaCollectionCounts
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
import me.paxton.yanamix.domain.server.UserProfile
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.LibraryCategoryVisibility
import me.paxton.yanamix.ui.foundation.i18n.OperationalErrorCode
import me.paxton.yanamix.ui.foundation.i18n.presentOperationalError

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
            cacheStore = MemoryServerCardDetailsCacheStore(),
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
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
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
    fun displayModeIsPersistedAndRestored() = runTest {
        val serverRepository = MemoryServerRepository()
        var persistedMode: ServerDisplayMode = ServerDisplayMode.List

        fun newHolder(): ServerManagementStateHolder = ServerManagementStateHolder(
            serverRepo = serverRepository,
            mediaRepo = FakeMediaRepository(),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = MemoryServerCardDetailsCacheStore(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
            readDisplayMode = { persistedMode },
            writeDisplayMode = { mode -> persistedMode = mode },
        )

        val holder = newHolder()
        advanceUntilIdle()

        assertEquals(
            ServerDisplayMode.List,
            assertIs<ServerManagementUiState.Content>(holder.state.value).displayMode,
        )

        holder.setDisplayMode(ServerDisplayMode.Grid)
        advanceUntilIdle()

        assertEquals(ServerDisplayMode.Grid, persistedMode)
        assertEquals(
            ServerDisplayMode.Grid,
            assertIs<ServerManagementUiState.Content>(holder.state.value).displayMode,
        )

        val restoredHolder = newHolder()
        advanceUntilIdle()

        assertEquals(
            ServerDisplayMode.Grid,
            assertIs<ServerManagementUiState.Content>(restoredHolder.state.value).displayMode,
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
            cacheStore = MemoryServerCardDetailsCacheStore(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
        )
        advanceUntilIdle()

        holder.reorderServers(listOf(third.id, first.id, second.id))
        advanceUntilIdle()

        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertEquals(listOf(third.id, first.id, second.id), content.servers.map { it.id })
        assertEquals(listOf(third.id, first.id, second.id), serverRepository.persistedOrder)
    }


    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun pinUpdateOptimisticallyUpdatesAndPersists() = runTest {
        val target = server("s1", "第一台")
        val repository = MemoryServerRepository(listOf(target))
        val holder = newHolder(repository)
        advanceUntilIdle()
        var updated = false

        holder.updateServerPinnedToSidebar(target, pinned = true) { updated = true }

        val optimistic = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertTrue(optimistic.servers.single().pinnedToSidebar)
        assertTrue(target.id in optimistic.sidebarPinUpdatesInProgress)

        advanceUntilIdle()

        val saved = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertTrue(saved.servers.single().pinnedToSidebar)
        assertTrue(saved.sidebarPinUpdatesInProgress.isEmpty())
        assertEquals(listOf(target.id to true), repository.pinUpdates)
        assertTrue(updated)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun pinUpdateFailureRollsBackAndShowsRealError() = runTest {
        val target = server("s1", "第一台")
        val repository = MemoryServerRepository(
            initialServers = listOf(target),
            pinUpdateResult = DomainResult.Failure(DomainError.ExternalFailure("写入失败", "磁盘不可用")),
        )
        val holder = newHolder(repository)
        advanceUntilIdle()
        var updated = false

        holder.updateServerPinnedToSidebar(target, pinned = true) { updated = true }
        advanceUntilIdle()

        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertFalse(content.servers.single().pinnedToSidebar)
        assertTrue(content.sidebarPinUpdatesInProgress.isEmpty())
        val message = requireNotNull(content.dialogMessage)
        assertEquals(ServerManagementDialogMessageType.Error, message.type)
        assertTrue(message.text.contains("侧边栏钉选设置保存失败"))
        assertTrue(message.text.contains("网络或服务端异常"))
        assertFalse(updated)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun logoutCallbackRunsOnlyAfterSuccess() = runTest {
        val target = server("s1", "第一台").copy(loggedIn = true, pinnedToSidebar = true)
        val successRepository = MemoryServerRepository(listOf(target))
        val successHolder = newHolder(successRepository)
        advanceUntilIdle()
        var successCalls = 0

        successHolder.logout(target) { successCalls += 1 }
        advanceUntilIdle()

        assertEquals(1, successCalls)
        assertTrue(assertIs<ServerManagementUiState.Content>(successHolder.state.value).servers.single().pinnedToSidebar)

        val failureRepository = MemoryServerRepository(
            initialServers = listOf(target),
            logoutResult = DomainResult.Failure(
                DomainError.ExternalFailure(
                    message = "Failed to clear local Emby session.",
                    cause = "IOException: C:\\Users\\alice\\AppData\\Local\\Yanamix\\tokens.db?sig=secret-sig; rollback: token rollback failed: IOException; server rollback failed: IOException",
                    code = DomainErrorCode.ServerLogoutLocalClearFailed(
                        primaryErrorType = "IOException",
                        rollbackFailures = listOf(
                            ServerStorageRollbackFailure(
                                target = ServerStorageRollbackTarget.Token,
                                errorType = "IOException",
                            ),
                            ServerStorageRollbackFailure(
                                target = ServerStorageRollbackTarget.ServerRecord,
                                errorType = "IOException",
                            ),
                        ),
                    ),
                ),
            ),
        )
        val failureHolder = newHolder(failureRepository)
        advanceUntilIdle()
        var failureCalls = 0

        failureHolder.logout(target) { failureCalls += 1 }
        advanceUntilIdle()

        assertEquals(0, failureCalls)
        val failureMessage = assertIs<ServerManagementUiState.Content>(failureHolder.state.value).message.orEmpty()
        assertTrue(failureMessage.contains("退出登录失败"))
        assertTrue(failureMessage.contains("回滚失败"))
        assertTrue(failureMessage.contains("令牌回滚失败"))
        assertTrue(failureMessage.contains("服务器记录回滚失败"))
        assertFalse(failureMessage.contains("IOException"))
        assertFalse(failureMessage.contains("tokens.db"))
        assertFalse(failureMessage.contains("sig=secret-sig"))
        assertFalse(failureMessage.contains("Failed to clear local Emby session"))
        assertFalse(failureMessage.contains("rollback failed"))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun deleteCallbackRunsOnlyAfterSuccess() = runTest {
        val target = server("s1", "第一台").copy(pinnedToSidebar = true)
        val userId = UserId("user-s1")
        val successRepository = MemoryServerRepository(listOf(target))
        val successCacheStore = MemoryServerCardDetailsCacheStore()
        successCacheStore.write(ServerCardDetailsCache(serverId = target.id.value, userId = userId.value, cachedAt = 1L))
        val successHolder = newHolder(successRepository, successCacheStore)
        advanceUntilIdle()
        var deleted: ServerProfile? = null

        successHolder.deleteServer(target) { deleted = it }
        advanceUntilIdle()

        assertEquals(target, deleted)
        assertTrue(assertIs<ServerManagementUiState.Content>(successHolder.state.value).servers.isEmpty())
        assertEquals(null, successCacheStore.read(target.id, userId))

        val failureRepository = MemoryServerRepository(
            initialServers = listOf(target),
            deleteResult = DomainResult.Failure(DomainError.ExternalFailure("删除失败")),
        )
        val failureCacheStore = MemoryServerCardDetailsCacheStore()
        failureCacheStore.write(ServerCardDetailsCache(serverId = target.id.value, userId = userId.value, cachedAt = 1L))
        val failureHolder = newHolder(failureRepository, failureCacheStore)
        advanceUntilIdle()
        var failureCalls = 0

        failureHolder.deleteServer(target) { failureCalls += 1 }
        advanceUntilIdle()

        assertEquals(0, failureCalls)
        val failed = assertIs<ServerManagementUiState.Content>(failureHolder.state.value)
        assertEquals(listOf(target), failed.servers)
        assertTrue(failed.message.orEmpty().contains("网络或服务端异常"))
        assertNotNull(failureCacheStore.read(target.id, userId))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun cacheDeleteFailureKeepsServerDeletionSuccessAndShowsLocalizedContext() = runTest {
        val target = server("s1", "第一台")
        val repository = MemoryServerRepository(listOf(target))
        val cacheStore = MemoryServerCardDetailsCacheStore(
            deleteFailure = IllegalStateException("disk write failed /secret/cache.db"),
        )
        val loggedWrites = mutableListOf<Pair<String, Throwable>>()
        val holder = ServerManagementStateHolder(
            serverRepo = repository,
            mediaRepo = FakeMediaRepository(),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = cacheStore,
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
            onSanitizedWriteFailureLog = { action, error -> loggedWrites += action to error },
        )
        advanceUntilIdle()
        var deleted: ServerProfile? = null

        holder.deleteServer(target) { deleted = it }
        advanceUntilIdle()

        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertTrue(content.servers.isEmpty())
        assertEquals(target, deleted)
        assertEquals(
            presentOperationalError(OperationalErrorCode.ServerCardCacheDeleteFailed),
            content.message,
        )
        assertFalse(content.message.orEmpty().contains("disk write failed"))
        assertEquals(1, loggedWrites.size)
        assertEquals("deleteServerCardDetailsCache", loggedWrites.single().first)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun loginForwardsEmptyPasswordVerbatimToRepository() = runTest {
        val loggedInServer = server("s-empty-pw", "无密码服务器").copy(loggedIn = true)
        val capturedRequests = mutableListOf<ServerLoginRequest>()
        val repository = MemoryServerRepository(
            onLogin = { request ->
                capturedRequests += request
                DomainResult.Success(authenticatedUser(loggedInServer, request.username))
            },
        )
        val holder = newHolder(repository)
        advanceUntilIdle()
        var authenticated: ServerProfile? = null

        holder.login(
            serverName = "无密码服务器",
            serverUrl = "https://empty-pw.example.test:8096",
            alternateLines = emptyList(),
            username = "demo",
            password = "",
            onAuthenticated = { authenticated = it },
        )
        advanceUntilIdle()

        val request = capturedRequests.single()
        assertEquals("https://empty-pw.example.test:8096", request.serverUrl)
        assertEquals("demo", request.username)
        assertEquals("", request.password)
        assertEquals("无密码服务器", request.serverName)
        assertEquals(loggedInServer, authenticated)
    }

    private suspend fun newHolder(
        repository: ServerRepository,
        cacheStore: ServerCardDetailsCacheStore = MemoryServerCardDetailsCacheStore(),
    ): ServerManagementStateHolder = ServerManagementStateHolder(
        serverRepo = repository,
        mediaRepo = FakeMediaRepository(),
        categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
        cacheStore = cacheStore,
        scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.currentCoroutineContext()),
        readIconPresentation = { ServerIconPresentation.Leading },
        writeIconPresentation = {},
        readUsernameVisibleServerIds = { emptySet() },
        writeUsernameVisibleServerIds = {},
    )

    private fun server(id: String, name: String): ServerProfile = ServerProfile(
        id = ServerId(id),
        name = name,
        baseUrl = "https://$id.example.test",
        type = ServerType.Emby,
    )

    // 卡片详情缓存的内存假实现：初始为空 = 缓存未命中，走与引入缓存前一致的真实拉取路径。
    // 只做 map 读写，不复制过期判定等生产逻辑，避免测试依赖缓存策略细节。
    private class MemoryServerCardDetailsCacheStore(
        private val deleteFailure: Throwable? = null,
    ) : ServerCardDetailsCacheStore {
        private val entries = mutableMapOf<String, ServerCardDetailsCache>()
        var writeCount: Int = 0
            private set
        var deleteCount: Int = 0
            private set

        override suspend fun read(serverId: ServerId, expectedUserId: UserId): ServerCardDetailsCache? =
            entries[serverId.value]?.takeIf { it.userId != null && it.userId == expectedUserId.value }

        override suspend fun write(cache: ServerCardDetailsCache) {
            writeCount++
            entries[cache.serverId] = cache
        }

        override suspend fun delete(serverId: ServerId) {
            deleteFailure?.let { throw it }
            deleteCount++
            entries.remove(serverId.value)
        }

        fun rawEntry(serverId: ServerId): ServerCardDetailsCache? = entries[serverId.value]
    }

    private class MemoryServerRepository(
        initialServers: List<ServerProfile> = emptyList(),
        private val pinUpdateResult: DomainResult<Unit> = DomainResult.Success(Unit),
        private val logoutResult: DomainResult<Unit> = DomainResult.Success(Unit),
        private val deleteResult: DomainResult<Unit> = DomainResult.Success(Unit),
        initialCurrentUsers: Map<ServerId, DomainResult<AuthenticatedUser?>> = emptyMap(),
        private val onCurrentUser: (suspend (ServerId) -> DomainResult<AuthenticatedUser?>)? = null,
        private val customTagsUpdate: suspend (ServerId, List<String>) -> DomainResult<Unit> = { _, _ ->
            DomainResult.Success(Unit)
        },
        private val onLogin: (suspend (ServerLoginRequest) -> DomainResult<AuthenticatedUser>)? = null,
    ) : ServerRepository {
        private var storedServers = initialServers
        val currentUsers = initialCurrentUsers.toMutableMap()
        val pinUpdates = mutableListOf<Pair<ServerId, Boolean>>()
        val currentUserRequests = mutableListOf<ServerId>()
        val customTagUpdates = mutableListOf<Pair<ServerId, List<String>>>()
        var persistedOrder: List<ServerId> = initialServers.map { it.id }
            private set

        override suspend fun servers(): DomainResult<List<ServerProfile>> = DomainResult.Success(storedServers)

        override suspend fun server(id: ServerId): DomainResult<ServerProfile> = unsupported()

        override suspend fun activeServer(): DomainResult<ServerProfile?> = unsupported()

        override suspend fun sidebarServers(): DomainResult<List<ServerProfile>> =
            DomainResult.Success(storedServers.filter { it.pinnedToSidebar })

        override suspend fun updateServerPinnedToSidebar(
            serverId: ServerId,
            pinned: Boolean,
        ): DomainResult<Unit> {
            pinUpdates += serverId to pinned
            if (pinUpdateResult is DomainResult.Success) {
                storedServers = storedServers.map { server ->
                    if (server.id == serverId) server.copy(pinnedToSidebar = pinned) else server
                }
            }
            return pinUpdateResult
        }

        override suspend fun reorderSidebarServers(serverIds: List<ServerId>): DomainResult<Unit> = unsupported()

        override suspend fun activateServer(serverId: ServerId): DomainResult<Unit> = unsupported()

        override suspend fun currentUser(serverId: ServerId): DomainResult<AuthenticatedUser?> {
            currentUserRequests += serverId
            onCurrentUser?.let { return it(serverId) }
            return currentUsers[serverId] ?: DomainResult.Success(null)
        }

        override suspend fun testConnection(serverUrl: String): DomainResult<Unit> = unsupported()

        override suspend fun login(request: ServerLoginRequest): DomainResult<AuthenticatedUser> =
            onLogin?.invoke(request) ?: unsupported()

        override suspend fun logout(serverId: ServerId): DomainResult<Unit> {
            if (logoutResult is DomainResult.Success) {
                storedServers = storedServers.map { server ->
                    if (server.id == serverId) server.copy(loggedIn = false, loggedInUserId = null) else server
                }
            }
            return logoutResult
        }

        override suspend fun deleteServer(serverId: ServerId): DomainResult<Unit> {
            if (deleteResult is DomainResult.Success) {
                storedServers = storedServers.filterNot { it.id == serverId }
            }
            return deleteResult
        }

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

        override suspend fun updateServerCustomTags(
            serverId: ServerId,
            tags: List<String>,
        ): DomainResult<Unit> {
            customTagUpdates += serverId to tags
            val result = customTagsUpdate(serverId, tags)
            if (result is DomainResult.Success) {
                storedServers = storedServers.map { server ->
                    if (server.id == serverId) server.copy(customTags = tags) else server
                }
            }
            return result
        }

        override suspend fun updateServerParticipatesInAggregation(
            serverId: ServerId,
            participates: Boolean,
        ): DomainResult<Unit> = unsupported()

        private fun unsupported(): Nothing = error("not needed for this test")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun tagEditorOpensFromServerAndClosesWithoutChangingTags() = runTest {
        val target = server("s1", "第一台").copy(customTags = listOf("家庭", "4K"))
        val holder = newHolder(MemoryServerRepository(listOf(target)))
        advanceUntilIdle()

        holder.openTagEditor(target)

        val editor = assertIs<ServerManagementUiState.Content>(holder.state.value).tagEditor
        assertEquals(target.id, editor?.serverId)
        assertEquals(target.name, editor?.serverName)
        assertEquals(target.customTags, editor?.tags)
        assertEquals(target.customTags, editor?.lastPersistedTags)
        assertFalse(editor?.saving ?: true)

        holder.closeTagEditor()

        assertEquals(null, assertIs<ServerManagementUiState.Content>(holder.state.value).tagEditor)
        assertEquals(target.customTags, assertIs<ServerManagementUiState.Content>(holder.state.value).servers.single().customTags)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun tagUpdateOptimisticallyPersistsAndAdvancesRollbackBaseline() = runTest {
        val target = server("s1", "第一台").copy(customTags = listOf("家庭"))
        val repository = MemoryServerRepository(listOf(target))
        val holder = newHolder(repository)
        advanceUntilIdle()
        holder.openTagEditor(target)

        holder.replaceServerCustomTags(target.id, listOf("家庭", "4K"))
        advanceUntilIdle()

        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertEquals(listOf(target.id to listOf("家庭", "4K")), repository.customTagUpdates)
        assertEquals(listOf("家庭", "4K"), content.servers.single().customTags)
        assertEquals(listOf("家庭", "4K"), content.tagEditor?.tags)
        assertEquals(listOf("家庭", "4K"), content.tagEditor?.lastPersistedTags)
        assertFalse(content.tagEditor?.saving ?: true)
        assertEquals(null, content.tagEditor.message)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun tagUpdateFailureRollsBackAndStaysInsideOpenEditor() = runTest {
        val target = server("s1", "第一台").copy(customTags = listOf("家庭"))
        val repository = MemoryServerRepository(
            initialServers = listOf(target),
            customTagsUpdate = { _, _ -> DomainResult.Failure(DomainError.ExternalFailure("disk failed")) },
        )
        val holder = newHolder(repository)
        advanceUntilIdle()
        holder.openTagEditor(target)

        holder.replaceServerCustomTags(target.id, listOf("家庭", "4K"))
        advanceUntilIdle()

        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertEquals(listOf("家庭"), content.servers.single().customTags)
        assertEquals(listOf("家庭"), content.tagEditor?.tags)
        assertEquals(listOf("家庭"), content.tagEditor?.lastPersistedTags)
        assertTrue(content.tagEditor?.message?.contains("服务器标签保存失败：网络或服务端异常") == true)
        assertFalse(content.tagEditor?.message?.contains("disk failed") == true)
        assertEquals(null, content.message)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun closingDuringTagSaveRoutesFailureToPageAndSavingRejectsReentry() = runTest {
        val target = server("s1", "第一台").copy(customTags = listOf("家庭"))
        val completion = CompletableDeferred<DomainResult<Unit>>()
        val repository = MemoryServerRepository(
            initialServers = listOf(target),
            customTagsUpdate = { _, _ -> completion.await() },
        )
        val holder = newHolder(repository)
        advanceUntilIdle()
        holder.openTagEditor(target)

        holder.replaceServerCustomTags(target.id, listOf("家庭", "4K"))
        runCurrent()
        holder.replaceServerCustomTags(target.id, listOf("不应保存"))
        holder.closeTagEditor()
        completion.complete(DomainResult.Failure(DomainError.ExternalFailure("disk failed")))
        advanceUntilIdle()

        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertEquals(listOf(target.id to listOf("家庭", "4K")), repository.customTagUpdates)
        assertEquals(listOf("家庭"), content.servers.single().customTags)
        assertEquals(null, content.tagEditor)
        assertTrue(content.message?.contains("服务器标签保存失败：网络或服务端异常") == true)
        assertFalse(content.message?.contains("disk failed") == true)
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
            cacheStore = MemoryServerCardDetailsCacheStore(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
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
            cacheStore = MemoryServerCardDetailsCacheStore(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
        )
        advanceUntilIdle()

        holder.openCategoryManager(target)
        advanceUntilIdle()

        val manager = assertIs<ServerManagementUiState.Content>(holder.state.value).categoryManager
        val error = assertIs<ServerCategoryManagerPhase.Error>(manager?.phase)
        assertTrue(error.message.contains("网络或服务端异常"), "应展示本地化错误信息，实际：${error.message}")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun retryCategoryManagerRecoversFromErrorToReadyWithoutClosingDialog() = runTest {
        val target = server("s1", "第一台")
        val libraries = listOf(
            librarySummary("lib-a", "电影"),
            librarySummary("lib-b", "剧集"),
        )
        val mediaRepo = FakeMediaRepository(
            librariesByServer = mapOf(target.id to libraries),
            librariesError = DomainError.NetworkFailure("timeout"),
        )
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(listOf(target)),
            mediaRepo = mediaRepo,
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = MemoryServerCardDetailsCacheStore(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
        )
        advanceUntilIdle()

        holder.openCategoryManager(target)
        advanceUntilIdle()
        val failedManager = assertIs<ServerManagementUiState.Content>(holder.state.value).categoryManager
        assertIs<ServerCategoryManagerPhase.Error>(failedManager?.phase)

        mediaRepo.librariesError = null
        holder.retryCategoryManager()
        advanceUntilIdle()

        val recoveredManager = assertIs<ServerManagementUiState.Content>(holder.state.value).categoryManager
        assertEquals(target.id, recoveredManager?.serverId)
        val ready = assertIs<ServerCategoryManagerPhase.Ready>(recoveredManager?.phase)
        assertEquals(listOf("电影", "剧集"), ready.categories.map { it.library.name })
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
            cacheStore = MemoryServerCardDetailsCacheStore(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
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
            cacheStore = MemoryServerCardDetailsCacheStore(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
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
            cacheStore = MemoryServerCardDetailsCacheStore(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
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

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun loggedInServersLoadUsernameAndCountsWhileLoggedOutServersMakeNoRequests() = runTest {
        val loggedIn = server("signed-in", "已登录").copy(loggedIn = true)
        val restored = loggedIn.copy(serverVersion = "4.8.11.0")
        val loggedOut = server("signed-out", "未登录")
        val serverRepository = MemoryServerRepository(
            initialServers = listOf(loggedIn, loggedOut),
            initialCurrentUsers = mapOf(
                loggedIn.id to DomainResult.Success(authenticatedUser(restored, "Alice")),
            ),
        )
        val expectedLastPlayed = kotlin.time.Instant.parse("2026-07-10T08:00:00Z")
        val mediaRepository = FakeMediaRepository(
            initialCountsByServer = mapOf(
                loggedIn.id to DomainResult.Success(collectionCounts(movieCount = 0, seriesCount = 7)),
            ),
            initialLastPlayedByServer = mapOf(
                loggedIn.id to DomainResult.Success(expectedLastPlayed),
            ),
        )
        val holder = ServerManagementStateHolder(
            serverRepo = serverRepository,
            mediaRepo = mediaRepository,
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = MemoryServerCardDetailsCacheStore(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { setOf(loggedIn.id) },
            writeUsernameVisibleServerIds = {},
        )

        advanceUntilIdle()

        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertEquals(
            "4.8.11.0",
            content.servers.single { it.id == loggedIn.id }.serverVersion,
        )
        val signedInDetails = content.cardDetails.getValue(loggedIn.id)
        assertEquals("Alice", assertIs<ServerCardFieldState.Ready<String?>>(signedInDetails.username).value)
        assertEquals(
            ServerCardCollectionCounts(movieCount = 0, seriesCount = 7),
            assertIs<ServerCardFieldState.Ready<ServerCardCollectionCounts>>(signedInDetails.collectionCounts).value,
        )
        assertEquals(
            expectedLastPlayed,
            assertIs<ServerCardFieldState.Ready<kotlin.time.Instant?>>(signedInDetails.lastPlayedDate).value,
        )
        val signedOutDetails = content.cardDetails.getValue(loggedOut.id)
        assertIs<ServerCardFieldState.NotRequested>(signedOutDetails.username)
        assertIs<ServerCardFieldState.NotRequested>(signedOutDetails.lastPlayedDate)
        assertIs<ServerCardFieldState.NotRequested>(signedOutDetails.collectionCounts)
        assertEquals(listOf(loggedIn.id), serverRepository.currentUserRequests)
        assertEquals(listOf(loggedIn.id), mediaRepository.collectionCountRequests)
        assertEquals(
            setOf(loggedIn.id),
            assertIs<ServerUsernameVisibilityState.Ready>(content.usernameVisibility).serverIds,
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun usernameAndCountFailuresStayInsideCardContent() = runTest {
        val server = server("failure", "失败服").copy(loggedIn = true)
        val serverRepository = MemoryServerRepository(
            initialServers = listOf(server),
            initialCurrentUsers = mapOf(
                server.id to DomainResult.Failure(DomainError.Unauthorized("session expired")),
            ),
        )
        val mediaRepository = FakeMediaRepository(
            initialCountsByServer = mapOf(
                server.id to DomainResult.Failure(DomainError.ExternalFailure("count failed")),
            ),
        )
        val holder = ServerManagementStateHolder(
            serverRepo = serverRepository,
            mediaRepo = mediaRepository,
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = MemoryServerCardDetailsCacheStore(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
        )

        advanceUntilIdle()

        val details = assertIs<ServerManagementUiState.Content>(holder.state.value).cardDetails.getValue(server.id)
        assertIs<ServerCardFieldState.Failure>(details.username)
        assertIs<ServerCardFieldState.Failure>(details.lastPlayedDate)
        assertIs<ServerCardFieldState.Failure>(details.collectionCounts)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun usernameVisibilityPersistsPerServerAndRollsBackWriteFailure() = runTest {
        val first = server("first", "第一台")
        val second = server("second", "第二台")
        var persisted = setOf(first.id)
        var failWrites = false
        val loggedWrites = mutableListOf<Pair<String, Throwable>>()
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(listOf(first, second)),
            mediaRepo = FakeMediaRepository(),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = MemoryServerCardDetailsCacheStore(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { persisted },
            writeUsernameVisibleServerIds = { ids ->
                if (failWrites) error("settings write failed")
                persisted = ids
            },
            onSanitizedWriteFailureLog = { action, error -> loggedWrites += action to error },
        )
        advanceUntilIdle()

        holder.setUsernameVisible(second.id, true)
        advanceUntilIdle()
        assertEquals(setOf(first.id, second.id), persisted)

        failWrites = true
        holder.setUsernameVisible(first.id, false)
        advanceUntilIdle()

        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertEquals(
            setOf(first.id, second.id),
            assertIs<ServerUsernameVisibilityState.Ready>(content.usernameVisibility).serverIds,
        )
        assertEquals(
            presentOperationalError(OperationalErrorCode.ServerUsernameVisibilitySaveFailed),
            content.message,
        )
        assertFalse(content.message.orEmpty().contains("settings write failed"))
        assertEquals(listOf("writeUsernameVisibleServerIds"), loggedWrites.map { it.first })
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun lastPlayedVisibilityPersistsIndependentlyAndRollsBackWriteFailure() = runTest {
        val first = server("first-last-played", "第一台")
        val second = server("second-last-played", "第二台")
        var persisted = setOf(first.id)
        var failWrites = false
        val loggedWrites = mutableListOf<Pair<String, Throwable>>()
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(listOf(first, second)),
            mediaRepo = FakeMediaRepository(),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = MemoryServerCardDetailsCacheStore(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { setOf(second.id) },
            writeUsernameVisibleServerIds = {},
            readLastPlayedVisibleServerIds = { persisted },
            writeLastPlayedVisibleServerIds = { ids ->
                if (failWrites) error("last-played settings write failed")
                persisted = ids
            },
            onSanitizedWriteFailureLog = { action, error -> loggedWrites += action to error },
        )
        advanceUntilIdle()

        holder.setLastPlayedVisible(second.id, true)
        advanceUntilIdle()
        assertEquals(setOf(first.id, second.id), persisted)

        failWrites = true
        holder.setLastPlayedVisible(first.id, false)
        advanceUntilIdle()

        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertEquals(
            setOf(first.id, second.id),
            assertIs<ServerLastPlayedVisibilityState.Ready>(content.lastPlayedVisibility).serverIds,
        )
        assertEquals(
            setOf(second.id),
            assertIs<ServerUsernameVisibilityState.Ready>(content.usernameVisibility).serverIds,
        )
        assertEquals(
            presentOperationalError(OperationalErrorCode.ServerLastPlayedVisibilitySaveFailed),
            content.message,
        )
        assertFalse(content.message.orEmpty().contains("last-played settings write failed"))
        assertEquals(listOf("writeLastPlayedVisibleServerIds"), loggedWrites.map { it.first })
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun corruptUsernameVisibilitySettingIsExposedWithoutHidingServerContent() = runTest {
        val target = server("visible", "可见服务器")
        val loggedReads = mutableListOf<Pair<String, Throwable>>()
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(listOf(target)),
            mediaRepo = FakeMediaRepository(),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = MemoryServerCardDetailsCacheStore(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { error("corrupted setting") },
            writeUsernameVisibleServerIds = {},
            onSettingsReadFailure = { action, error -> loggedReads += action to error },
        )

        advanceUntilIdle()

        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertEquals(listOf(target), content.servers)
        assertIs<ServerUsernameVisibilityState.Failure>(content.usernameVisibility)
        assertEquals(
            presentOperationalError(OperationalErrorCode.ServerUsernameVisibilityLoadFailed),
            content.message,
        )
        assertFalse(content.message.orEmpty().contains("corrupted setting"))
        assertEquals(listOf("readUsernameVisibleServerIds"), loggedReads.map { it.first })
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun cardRefreshKeepsCachedFieldsThatFailedToRefresh() = runTest {
        // 已有（已过期）缓存：用户名 / 计数 / 最近播放都有值。本次只有 currentUser 成功。
        // 失败字段必须保留旧值，cachedAt 不前移（否则未刷新的旧值会被当作新鲜值再挡 24 小时自动重试）。
        val userId = UserId("user-partial")
        val server = server("partial", "部分失败服").copy(loggedIn = true, loggedInUserId = userId)
        val oldLastPlayed = kotlin.time.Instant.parse("2026-07-01T00:00:00Z")
        val oldCache = ServerCardDetailsCache(
            serverId = server.id.value,
            userId = userId.value,
            username = "Old",
            serverVersion = "4.7.0.0",
            movieCount = 3,
            seriesCount = 4,
            lastPlayedDate = oldLastPlayed.toEpochMilliseconds(),
            cachedAt = 1L,
        )
        val cacheStore = MemoryServerCardDetailsCacheStore()
        cacheStore.write(oldCache)
        val failures = mutableListOf<ServerCardRefreshFailure>()
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(
                initialServers = listOf(server),
                initialCurrentUsers = mapOf(
                    server.id to DomainResult.Success(authenticatedUser(server.copy(serverVersion = "4.8.0.0"), "Alice")),
                ),
            ),
            mediaRepo = FakeMediaRepository(
                initialCountsByServer = mapOf(server.id to DomainResult.Failure(DomainError.ExternalFailure("offline"))),
                initialLastPlayedByServer = mapOf(server.id to DomainResult.Failure(DomainError.ExternalFailure("offline"))),
            ),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = cacheStore,
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
            notifyCardRefreshFailed = { failures += it },
        )

        advanceUntilIdle()

        assertEquals(
            oldCache.copy(username = "Alice", serverVersion = "4.8.0.0"),
            cacheStore.read(server.id, userId),
        )
        // 刷新失败的字段在界面上保留旧缓存值（已过期也保留），失败只经一次性提示告知。
        val details = assertIs<ServerManagementUiState.Content>(holder.state.value).cardDetails.getValue(server.id)
        assertEquals("Alice", assertIs<ServerCardFieldState.Ready<String?>>(details.username).value)
        assertEquals(
            ServerCardCollectionCounts(movieCount = 3, seriesCount = 4),
            assertIs<ServerCardFieldState.Ready<ServerCardCollectionCounts>>(details.collectionCounts).value,
        )
        assertEquals(oldLastPlayed, assertIs<ServerCardFieldState.Ready<kotlin.time.Instant?>>(details.lastPlayedDate).value)
        assertEquals(kotlin.time.Instant.fromEpochMilliseconds(1L), details.cachedAt)
        assertEquals(listOf(server.id), failures.map { it.serverId })
        assertTrue(failures.single().message.contains("部分失败服"))
        assertTrue(failures.single().message.contains("网络或服务端异常"))
        assertFalse(failures.single().message.contains("offline"))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun cardRefreshFailureKeepsShownValuesAndNotifiesOnce() = runTest {
        // 已显示在线数据后断网手动刷新：三项全部失败，卡片保留刚才显示的值并结束刷新态，只提示一次。
        val server = server("offline", "断网服").copy(loggedIn = true)
        val lastPlayed = kotlin.time.Instant.parse("2026-07-10T08:00:00Z")
        val serverRepository = MemoryServerRepository(
            initialServers = listOf(server),
            initialCurrentUsers = mapOf(server.id to DomainResult.Success(authenticatedUser(server, "Alice"))),
        )
        val mediaRepository = FakeMediaRepository(
            initialCountsByServer = mapOf(server.id to DomainResult.Success(collectionCounts(movieCount = 5, seriesCount = 6))),
            initialLastPlayedByServer = mapOf(server.id to DomainResult.Success(lastPlayed)),
        )
        val failures = mutableListOf<ServerCardRefreshFailure>()
        val holder = ServerManagementStateHolder(
            serverRepo = serverRepository,
            mediaRepo = mediaRepository,
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = MemoryServerCardDetailsCacheStore(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
            notifyCardRefreshFailed = { failures += it },
        )
        advanceUntilIdle()
        val online = assertIs<ServerManagementUiState.Content>(holder.state.value).cardDetails.getValue(server.id)
        assertEquals(emptyList<ServerCardRefreshFailure>(), failures)

        val offline = DomainError.ExternalFailure("network unreachable")
        serverRepository.currentUsers[server.id] = DomainResult.Failure(offline)
        mediaRepository.countsByServer[server.id] = DomainResult.Failure(offline)
        mediaRepository.lastPlayedByServer[server.id] = DomainResult.Failure(offline)
        holder.refreshServer(server.id)
        advanceUntilIdle()

        val details = assertIs<ServerManagementUiState.Content>(holder.state.value).cardDetails.getValue(server.id)
        assertEquals(online, details)
        assertEquals("Alice", assertIs<ServerCardFieldState.Ready<String?>>(details.username).value)
        assertFalse(details.isRefreshing)
        assertEquals(listOf(server.id), failures.map { it.serverId })
        assertTrue(failures.single().message.contains("断网服"))
        assertTrue(failures.single().message.contains("网络或服务端异常"))
        assertFalse(failures.single().message.contains("network unreachable"))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun cardRefreshNotifiesOnlyForRealFailures() = runTest {
        // Unsupported 是数据源不提供该字段，不是刷新失败：不提示。无旧值可保留的真实失败照常显示失败并提示。
        val unsupportedOnly = server("unsupported", "不支持服").copy(loggedIn = true)
        val failedNoHistory = server("no-history", "无历史服").copy(loggedIn = true)
        val failures = mutableListOf<ServerCardRefreshFailure>()
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(
                initialServers = listOf(unsupportedOnly, failedNoHistory),
                initialCurrentUsers = mapOf(
                    unsupportedOnly.id to DomainResult.Success(authenticatedUser(unsupportedOnly, "Alice")),
                    failedNoHistory.id to DomainResult.Failure(DomainError.ExternalFailure("offline")),
                ),
            ),
            mediaRepo = FakeMediaRepository(),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = MemoryServerCardDetailsCacheStore(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
            notifyCardRefreshFailed = { failures += it },
        )

        advanceUntilIdle()

        assertEquals(listOf(failedNoHistory.id), failures.map { it.serverId })
        val details = assertIs<ServerManagementUiState.Content>(holder.state.value).cardDetails
        assertIs<ServerCardFieldState.Failure>(details.getValue(failedNoHistory.id).username)
        assertIs<ServerCardFieldState.Failure>(details.getValue(unsupportedOnly.id).collectionCounts)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun cardRefreshWritesNothingWhenNoCompleteValueExists() = runTest {
        // 全部失败：不写。无旧缓存且部分失败：失败字段没有可保留的旧值，写入只会把失败固化成
        // 24 小时有效的 null，同样不写。
        val allFailedUserId = UserId("user-all-failed")
        val partialNewUserId = UserId("user-partial-new")
        val allFailed = server("all-failed", "全失败").copy(loggedIn = true, loggedInUserId = allFailedUserId)
        val partialNoCache = server("partial-new", "无缓存部分失败").copy(loggedIn = true, loggedInUserId = partialNewUserId)
        val oldCache = ServerCardDetailsCache(
            serverId = allFailed.id.value,
            userId = allFailedUserId.value,
            username = "Old",
            movieCount = 9,
            cachedAt = 1L,
        )
        val cacheStore = MemoryServerCardDetailsCacheStore()
        cacheStore.write(oldCache)
        val writesBefore = cacheStore.writeCount
        ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(
                initialServers = listOf(allFailed, partialNoCache),
                initialCurrentUsers = mapOf(
                    allFailed.id to DomainResult.Failure(DomainError.ExternalFailure("offline")),
                    partialNoCache.id to DomainResult.Success(authenticatedUser(partialNoCache, "Bob")),
                ),
            ),
            mediaRepo = FakeMediaRepository(
                initialCountsByServer = mapOf(
                    allFailed.id to DomainResult.Failure(DomainError.ExternalFailure("offline")),
                    partialNoCache.id to DomainResult.Success(collectionCounts(movieCount = 1, seriesCount = 2)),
                ),
                initialLastPlayedByServer = mapOf(
                    allFailed.id to DomainResult.Failure(DomainError.ExternalFailure("offline")),
                    partialNoCache.id to DomainResult.Failure(DomainError.ExternalFailure("offline")),
                ),
            ),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = cacheStore,
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
        )

        advanceUntilIdle()

        assertEquals(writesBefore, cacheStore.writeCount)
        assertEquals(oldCache, cacheStore.read(allFailed.id, allFailedUserId))
        assertEquals(null, cacheStore.read(partialNoCache.id, partialNewUserId))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun cardRefreshWithAllFieldsSucceededAdvancesCachedAt() = runTest {
        val userId = UserId("user-ok")
        val server = server("ok", "全成功").copy(loggedIn = true, loggedInUserId = userId)
        val lastPlayed = kotlin.time.Instant.parse("2026-07-10T08:00:00Z")
        val cacheStore = MemoryServerCardDetailsCacheStore()
        cacheStore.write(
            ServerCardDetailsCache(
                serverId = server.id.value,
                userId = userId.value,
                username = "Old",
                cachedAt = 1L,
            ),
        )
        ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(
                initialServers = listOf(server),
                initialCurrentUsers = mapOf(server.id to DomainResult.Success(authenticatedUser(server, "Alice"))),
            ),
            mediaRepo = FakeMediaRepository(
                initialCountsByServer = mapOf(server.id to DomainResult.Success(collectionCounts(movieCount = 5, seriesCount = 6))),
                initialLastPlayedByServer = mapOf(server.id to DomainResult.Success(lastPlayed)),
            ),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = cacheStore,
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
        )

        advanceUntilIdle()

        val written = assertNotNull(cacheStore.read(server.id, userId))
        assertEquals(userId.value, written.userId)
        assertEquals("Alice", written.username)
        assertEquals(5, written.movieCount)
        assertEquals(6, written.seriesCount)
        assertEquals(lastPlayed.toEpochMilliseconds(), written.lastPlayedDate)
        assertTrue(written.cachedAt > 1L)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun cardRefreshExecutesThreeRequestsConcurrently() = runTest {
        val userId = UserId("user-concurrent")
        val server = server("concurrent", "并发服").copy(loggedIn = true, loggedInUserId = userId)
        val lastPlayed = kotlin.time.Instant.parse("2026-07-12T10:00:00Z")
        val d1 = 100L
        val d2 = 250L
        val d3 = 150L
        var inFlight = 0
        var maxInFlight = 0

        suspend fun <T> trackOverlap(delayMs: Long, result: T): T {
            inFlight++
            if (inFlight > maxInFlight) maxInFlight = inFlight
            try {
                delay(delayMs)
                return result
            } finally {
                inFlight--
            }
        }

        val cacheStore = MemoryServerCardDetailsCacheStore()
        // 写入未过期缓存，使 init 阶段的 loadCardDetails 命中缓存；随后手动 refreshServer 单独度量刷新耗时。
        cacheStore.write(
            ServerCardDetailsCache(
                serverId = server.id.value,
                userId = userId.value,
                username = "Cached",
                cachedAt = kotlin.time.Clock.System.now().toEpochMilliseconds(),
            ),
        )
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(
                initialServers = listOf(server),
                onCurrentUser = {
                    trackOverlap(d1, DomainResult.Success(authenticatedUser(server.copy(serverVersion = "4.8.1.0"), "Alice")))
                },
            ),
            mediaRepo = FakeMediaRepository(
                onLastPlayedDate = {
                    trackOverlap(d2, DomainResult.Success(lastPlayed))
                },
                onCollectionCounts = {
                    trackOverlap(d3, DomainResult.Success(collectionCounts(movieCount = 12, seriesCount = 8)))
                },
            ),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = cacheStore,
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
        )
        advanceUntilIdle()
        assertEquals(0, maxInFlight)

        val beforeMs = testScheduler.currentTime
        holder.refreshServer(server.id)
        advanceUntilIdle()
        val elapsedMs = testScheduler.currentTime - beforeMs

        assertEquals(maxOf(d1, d2, d3), elapsedMs)
        assertEquals(3, maxInFlight)

        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertEquals("4.8.1.0", content.servers.single().serverVersion)
        val details = content.cardDetails.getValue(server.id)
        assertEquals("Alice", assertIs<ServerCardFieldState.Ready<String?>>(details.username).value)
        assertEquals(lastPlayed, assertIs<ServerCardFieldState.Ready<kotlin.time.Instant?>>(details.lastPlayedDate).value)
        assertEquals(
            ServerCardCollectionCounts(movieCount = 12, seriesCount = 8),
            assertIs<ServerCardFieldState.Ready<ServerCardCollectionCounts>>(details.collectionCounts).value,
        )
        assertFalse(details.isRefreshing)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun cardRefreshPartialFailurePreservesCacheAndDeterministicFailureOrder() = runTest {
        val userId = UserId("user-partial-concurrent")
        val server = server("partial-concurrent", "并发部分失败服").copy(loggedIn = true, loggedInUserId = userId)
        val oldLastPlayed = kotlin.time.Instant.parse("2026-07-01T00:00:00Z")
        val oldCache = ServerCardDetailsCache(
            serverId = server.id.value,
            userId = userId.value,
            username = "OldUser",
            serverVersion = "4.7.0.0",
            movieCount = 1,
            seriesCount = 2,
            lastPlayedDate = oldLastPlayed.toEpochMilliseconds(),
            cachedAt = 1L,
        )
        val cacheStore = MemoryServerCardDetailsCacheStore()
        cacheStore.write(oldCache)
        val failures = mutableListOf<ServerCardRefreshFailure>()

        val dUser = 200L
        val dLastPlayed = 100L
        val dCounts = 50L
        val beforeMs = testScheduler.currentTime

        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(
                initialServers = listOf(server),
                onCurrentUser = {
                    delay(dUser)
                    DomainResult.Failure(DomainError.Unauthorized("session expired"))
                },
            ),
            mediaRepo = FakeMediaRepository(
                onLastPlayedDate = {
                    delay(dLastPlayed)
                    DomainResult.Failure(DomainError.ExternalFailure("offline"))
                },
                onCollectionCounts = {
                    delay(dCounts)
                    DomainResult.Success(collectionCounts(movieCount = 20, seriesCount = 30))
                },
            ),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = cacheStore,
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
            notifyCardRefreshFailed = { failures += it },
        )
        advanceUntilIdle()
        val elapsedMs = testScheduler.currentTime - beforeMs

        assertEquals(maxOf(dUser, dLastPlayed, dCounts), elapsedMs)
        // 仅成功的 collectionCounts 合并入缓存，失败字段和 cachedAt 保持旧值。
        assertEquals(
            oldCache.copy(movieCount = 20, seriesCount = 30),
            cacheStore.read(server.id, userId),
        )
        val details = assertIs<ServerManagementUiState.Content>(holder.state.value).cardDetails.getValue(server.id)
        assertEquals("OldUser", assertIs<ServerCardFieldState.Ready<String?>>(details.username).value)
        assertEquals(oldLastPlayed, assertIs<ServerCardFieldState.Ready<kotlin.time.Instant?>>(details.lastPlayedDate).value)
        assertEquals(
            ServerCardCollectionCounts(movieCount = 20, seriesCount = 30),
            assertIs<ServerCardFieldState.Ready<ServerCardCollectionCounts>>(details.collectionCounts).value,
        )
        assertEquals("4.7.0.0", details.serverVersion)
        assertEquals(kotlin.time.Instant.fromEpochMilliseconds(1L), details.cachedAt)
        assertFalse(details.isRefreshing)
        // 即使 lastPlayedDate 更早失败，仍按 currentUser -> lastPlayed -> counts 的固定顺序选取提示。
        assertEquals(listOf(server.id), failures.map { it.serverId })
        assertTrue(failures.single().message.contains("未授权，请重新登录"))
        assertFalse(failures.single().message.contains("网络或服务端异常"))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun cardRefreshCancellationCancelsAllInFlightRequestsAndPropagates() = runTest {
        val server = server("cancel", "取消服").copy(loggedIn = true)
        val started = mutableSetOf<String>()
        val cancelled = mutableSetOf<String>()
        val userGate = CompletableDeferred<DomainResult<AuthenticatedUser?>>()
        val lastPlayedGate = CompletableDeferred<DomainResult<kotlin.time.Instant?>>()
        val countsGate = CompletableDeferred<DomainResult<MediaCollectionCounts>>()
        val cacheStore = MemoryServerCardDetailsCacheStore()
        val failures = mutableListOf<ServerCardRefreshFailure>()
        val holderScope = CoroutineScope(coroutineContext + Job())

        ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(
                initialServers = listOf(server),
                onCurrentUser = {
                    started += "currentUser"
                    try {
                        userGate.await()
                    } catch (e: CancellationException) {
                        cancelled += "currentUser"
                        throw e
                    }
                },
            ),
            mediaRepo = FakeMediaRepository(
                onLastPlayedDate = {
                    started += "lastPlayedDate"
                    try {
                        lastPlayedGate.await()
                    } catch (e: CancellationException) {
                        cancelled += "lastPlayedDate"
                        throw e
                    }
                },
                onCollectionCounts = {
                    started += "collectionCounts"
                    try {
                        countsGate.await()
                    } catch (e: CancellationException) {
                        cancelled += "collectionCounts"
                        throw e
                    }
                },
            ),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = cacheStore,
            scope = holderScope,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
            notifyCardRefreshFailed = { failures += it },
        )

        runCurrent()
        assertEquals(setOf("currentUser", "lastPlayedDate", "collectionCounts"), started)

        holderScope.cancel()
        runCurrent()

        assertEquals(setOf("currentUser", "lastPlayedDate", "collectionCounts"), cancelled)
        assertEquals(0, cacheStore.writeCount)
        assertTrue(failures.isEmpty())
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun categoryManagerPreferenceReadFailureNeverWritesBack() = runTest {
        val target = server("s1", "第一台")
        val preferenceRepo = FailingReadCategoryPreferenceRepository()
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(listOf(target)),
            mediaRepo = FakeMediaRepository(
                librariesByServer = mapOf(target.id to listOf(librarySummary("lib-a", "电影"), librarySummary("lib-b", "剧集"))),
            ),
            categoryPreferenceRepo = preferenceRepo,
            cacheStore = MemoryServerCardDetailsCacheStore(),
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
        )
        advanceUntilIdle()

        holder.openCategoryManager(target)
        advanceUntilIdle()

        // 仍以默认（全部可见）展示，不阻断弹窗。
        val ready = assertIs<ServerCategoryManagerPhase.Ready>(
            assertIs<ServerManagementUiState.Content>(holder.state.value).categoryManager?.phase,
        )
        assertEquals(listOf(true, true), ready.categories.map { it.visible })
        assertEquals(1, preferenceRepo.getCount)
        assertEquals(0, preferenceRepo.setCount)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun accountSwitchOnSameServerIdDoesNotLeakPreviousUserCache() = runTest {
        val serverId = ServerId("shared-url")
        val userA = UserId("user-a")
        val userB = UserId("user-b")
        val serverAsA = server(serverId.value, "同址服").copy(loggedIn = true, loggedInUserId = userA)
        val serverAsB = serverAsA.copy(loggedIn = true, loggedInUserId = userB)
        val cacheStore = MemoryServerCardDetailsCacheStore()
        val nowMs = kotlin.time.Clock.System.now().toEpochMilliseconds()
        // 先写入用户 A 的未过期缓存
        cacheStore.write(
            ServerCardDetailsCache(
                serverId = serverId.value,
                userId = userA.value,
                username = "Alice",
                serverVersion = "4.8.0",
                movieCount = 99,
                seriesCount = 88,
                lastPlayedDate = nowMs - 1_000L,
                cachedAt = nowMs,
            ),
        )
        var currentServers = listOf(serverAsA)
        val userBLastPlayed = kotlin.time.Instant.parse("2026-08-01T12:00:00Z")
        val serverRepo = MemoryServerRepository(
            initialServers = currentServers,
            initialCurrentUsers = mapOf(
                serverId to DomainResult.Success(
                    AuthenticatedUser(
                        server = serverAsB.copy(serverVersion = "4.9.1"),
                        profile = UserProfile(userB, "Bob"),
                        session = AuthSessionRef("session-b"),
                    ),
                ),
            ),
            onLogin = {
                currentServers = listOf(serverAsB)
                DomainResult.Success(
                    AuthenticatedUser(
                        server = serverAsB,
                        profile = UserProfile(userB, "Bob"),
                        session = AuthSessionRef("session-b"),
                    ),
                )
            },
        )
        val holder = ServerManagementStateHolder(
            serverRepo = object : ServerRepository by serverRepo {
                override suspend fun servers(): DomainResult<List<ServerProfile>> = DomainResult.Success(currentServers)
            },
            mediaRepo = FakeMediaRepository(
                initialCountsByServer = mapOf(serverId to DomainResult.Success(collectionCounts(movieCount = 2, seriesCount = 3))),
                initialLastPlayedByServer = mapOf(serverId to DomainResult.Success(userBLastPlayed)),
            ),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = cacheStore,
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
        )
        advanceUntilIdle()
        // 初始用户 A 命中缓存
        val detailsA = assertIs<ServerManagementUiState.Content>(holder.state.value).cardDetails.getValue(serverId)
        assertEquals("Alice", assertIs<ServerCardFieldState.Ready<String?>>(detailsA.username).value)

        // 切换到用户 B 登录同一服务器
        var authenticated: ServerProfile? = null
        holder.login(
            serverName = serverAsB.name,
            serverUrl = serverAsB.baseUrl,
            alternateLines = emptyList(),
            username = "Bob",
            password = "secret",
            onAuthenticated = { authenticated = it },
        )
        advanceUntilIdle()

        assertEquals(serverAsB, authenticated)
        assertTrue(cacheStore.deleteCount >= 1)
        val detailsB = assertIs<ServerManagementUiState.Content>(holder.state.value).cardDetails.getValue(serverId)
        assertEquals("Bob", assertIs<ServerCardFieldState.Ready<String?>>(detailsB.username).value)
        assertEquals(
            ServerCardCollectionCounts(movieCount = 2, seriesCount = 3),
            assertIs<ServerCardFieldState.Ready<ServerCardCollectionCounts>>(detailsB.collectionCounts).value,
        )
        assertEquals(userBLastPlayed, assertIs<ServerCardFieldState.Ready<kotlin.time.Instant?>>(detailsB.lastPlayedDate).value)
        assertNull(cacheStore.read(serverId, userA))
        val cachedB = assertNotNull(cacheStore.read(serverId, userB))
        assertEquals(userB.value, cachedB.userId)
        assertEquals("Bob", cachedB.username)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun partialRefreshFailureDoesNotMergePreviousUsersCache() = runTest {
        val serverId = ServerId("isolated-partial")
        val userA = UserId("user-a")
        val userB = UserId("user-b")
        val serverAsB = server(serverId.value, "隔离服").copy(loggedIn = true, loggedInUserId = userB)
        val cacheStore = MemoryServerCardDetailsCacheStore()
        // 磁盘上残留用户 A 的缓存条目
        val userACache = ServerCardDetailsCache(
            serverId = serverId.value,
            userId = userA.value,
            username = "Alice",
            serverVersion = "4.8.0",
            movieCount = 500,
            seriesCount = 400,
            lastPlayedDate = 999_999L,
            cachedAt = kotlin.time.Clock.System.now().toEpochMilliseconds(),
        )
        cacheStore.write(userACache)
        val writesBefore = cacheStore.writeCount

        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(
                initialServers = listOf(serverAsB),
                initialCurrentUsers = mapOf(
                    serverId to DomainResult.Success(
                        AuthenticatedUser(
                            server = serverAsB.copy(serverVersion = "4.9.0"),
                            profile = UserProfile(userB, "Bob"),
                            session = AuthSessionRef("session-b"),
                        ),
                    ),
                ),
            ),
            mediaRepo = FakeMediaRepository(
                initialCountsByServer = mapOf(serverId to DomainResult.Failure(DomainError.ExternalFailure("offline"))),
                initialLastPlayedByServer = mapOf(serverId to DomainResult.Failure(DomainError.ExternalFailure("offline"))),
            ),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = cacheStore,
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
        )
        advanceUntilIdle()

        // 未将用户 A 的缓存字段合并给用户 B，也没有写入混合缓存
        assertEquals(writesBefore, cacheStore.writeCount)
        assertNull(cacheStore.read(serverId, userB))
        val details = assertIs<ServerManagementUiState.Content>(holder.state.value).cardDetails.getValue(serverId)
        assertEquals("Bob", assertIs<ServerCardFieldState.Ready<String?>>(details.username).value)
        assertIs<ServerCardFieldState.Failure>(details.collectionCounts)
        assertIs<ServerCardFieldState.Failure>(details.lastPlayedDate)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun logoutInvalidatesServerCardCache() = runTest {
        val userId = UserId("user-logout")
        val server = server("logout-cache", "登出清缓存服").copy(loggedIn = true, loggedInUserId = userId)
        val cacheStore = MemoryServerCardDetailsCacheStore()
        cacheStore.write(
            ServerCardDetailsCache(
                serverId = server.id.value,
                userId = userId.value,
                username = "Alice",
                cachedAt = kotlin.time.Clock.System.now().toEpochMilliseconds(),
            ),
        )
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(initialServers = listOf(server)),
            mediaRepo = FakeMediaRepository(),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = cacheStore,
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
        )
        advanceUntilIdle()
        assertNotNull(cacheStore.rawEntry(server.id))

        var loggedOutCalled = false
        holder.logout(server) { loggedOutCalled = true }
        advanceUntilIdle()

        assertTrue(loggedOutCalled)
        assertNull(cacheStore.rawEntry(server.id))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun staleInFlightRefreshIsDroppedAfterLogout() = runTest {
        val userId = UserId("user-race-logout")
        val server = server("race-logout", "登出竞态服").copy(loggedIn = true, loggedInUserId = userId)
        val userGate = CompletableDeferred<DomainResult<AuthenticatedUser?>>()
        var cancelledDuringRefresh = false
        val cacheStore = MemoryServerCardDetailsCacheStore()
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(
                initialServers = listOf(server),
                onCurrentUser = {
                    try {
                        userGate.await()
                    } catch (e: CancellationException) {
                        cancelledDuringRefresh = true
                        throw e
                    }
                },
            ),
            mediaRepo = FakeMediaRepository(
                initialCountsByServer = mapOf(server.id to DomainResult.Success(collectionCounts(movieCount = 7, seriesCount = 8))),
                initialLastPlayedByServer = mapOf(server.id to DomainResult.Success(kotlin.time.Instant.fromEpochMilliseconds(1000L))),
            ),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = cacheStore,
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
        )

        runCurrent()
        holder.logout(server) {}
        runCurrent()

        userGate.complete(
            DomainResult.Success(
                AuthenticatedUser(
                    server = server,
                    profile = UserProfile(userId, "Alice"),
                    session = AuthSessionRef("session-a"),
                ),
            ),
        )
        advanceUntilIdle()

        assertTrue(cancelledDuringRefresh)
        assertEquals(0, cacheStore.writeCount)
        assertNull(cacheStore.rawEntry(server.id))
        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertFalse(content.servers.single().loggedIn)
        assertEquals(ServerCardFieldState.NotRequested, content.cardDetails.getValue(server.id).username)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun staleInFlightRefreshIsDroppedAfterDeleteServer() = runTest {
        val userId = UserId("user-race-delete")
        val server = server("race-delete", "删除竞态服").copy(loggedIn = true, loggedInUserId = userId)
        val userGate = CompletableDeferred<DomainResult<AuthenticatedUser?>>()
        var cancelledDuringRefresh = false
        val cacheStore = MemoryServerCardDetailsCacheStore()
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(
                initialServers = listOf(server),
                onCurrentUser = {
                    try {
                        userGate.await()
                    } catch (e: CancellationException) {
                        cancelledDuringRefresh = true
                        throw e
                    }
                },
            ),
            mediaRepo = FakeMediaRepository(
                initialCountsByServer = mapOf(server.id to DomainResult.Success(collectionCounts(movieCount = 7, seriesCount = 8))),
                initialLastPlayedByServer = mapOf(server.id to DomainResult.Success(kotlin.time.Instant.fromEpochMilliseconds(1000L))),
            ),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = cacheStore,
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
        )

        runCurrent()
        holder.deleteServer(server) {}
        runCurrent()

        userGate.complete(
            DomainResult.Success(
                AuthenticatedUser(
                    server = server,
                    profile = UserProfile(userId, "Alice"),
                    session = AuthSessionRef("session-a"),
                ),
            ),
        )
        advanceUntilIdle()

        assertTrue(cancelledDuringRefresh)
        assertEquals(0, cacheStore.writeCount)
        assertNull(cacheStore.rawEntry(server.id))
        val content = assertIs<ServerManagementUiState.Content>(holder.state.value)
        assertTrue(content.servers.isEmpty())
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun refreshDiscardsResultWhenCurrentUserReturnsMismatchedUserId() = runTest {
        val expectedUserId = UserId("user-expected")
        val wrongUserId = UserId("user-other")
        val server = server("mismatch", "身份不一致服").copy(loggedIn = true, loggedInUserId = expectedUserId)
        val cacheStore = MemoryServerCardDetailsCacheStore()
        val holder = ServerManagementStateHolder(
            serverRepo = MemoryServerRepository(
                initialServers = listOf(server),
                initialCurrentUsers = mapOf(
                    server.id to DomainResult.Success(
                        AuthenticatedUser(
                            server = server,
                            profile = UserProfile(wrongUserId, "WrongUser"),
                            session = AuthSessionRef("session-wrong"),
                        ),
                    ),
                ),
            ),
            mediaRepo = FakeMediaRepository(
                initialCountsByServer = mapOf(server.id to DomainResult.Success(collectionCounts(movieCount = 5, seriesCount = 6))),
                initialLastPlayedByServer = mapOf(server.id to DomainResult.Success(kotlin.time.Instant.fromEpochMilliseconds(2000L))),
            ),
            categoryPreferenceRepo = MemoryCategoryPreferenceRepository(),
            cacheStore = cacheStore,
            scope = this,
            readIconPresentation = { ServerIconPresentation.Leading },
            writeIconPresentation = {},
            readUsernameVisibleServerIds = { emptySet() },
            writeUsernameVisibleServerIds = {},
        )

        advanceUntilIdle()

        assertEquals(0, cacheStore.writeCount)
        assertNull(cacheStore.rawEntry(server.id))
        val details = assertIs<ServerManagementUiState.Content>(holder.state.value).cardDetails.getValue(server.id)
        assertFalse(details.isRefreshing)
        assertEquals(ServerCardFieldState.Loading, details.username)
    }

    private fun authenticatedUser(server: ServerProfile, displayName: String): AuthenticatedUser = AuthenticatedUser(
        server = server,
        profile = UserProfile(UserId("user-${server.id.value}"), displayName),
        session = AuthSessionRef("session-${server.id.value}"),
    )

    private fun collectionCounts(movieCount: Int?, seriesCount: Int?): MediaCollectionCounts = MediaCollectionCounts(
        movieCount = movieCount,
        seriesCount = seriesCount,
        episodeCount = null,
        artistCount = null,
        programCount = null,
        trailerCount = null,
        songCount = null,
        albumCount = null,
        musicVideoCount = null,
        boxSetCount = null,
        bookCount = null,
        itemCount = null,
    )

    private fun librarySummary(id: String, name: String): LibrarySummary = LibrarySummary(
        id = LibraryId(id),
        serverId = ServerId("s1"),
        name = name,
    )

    /** 仅实现分类管理链路需要的 [MediaRepository.libraries]，其余操作不参与本测试。 */
    private class FakeMediaRepository(
        private val librariesByServer: Map<ServerId, List<LibrarySummary>> = emptyMap(),
        var librariesError: DomainError? = null,
        initialCountsByServer: Map<ServerId, DomainResult<MediaCollectionCounts>> = emptyMap(),
        initialLastPlayedByServer: Map<ServerId, DomainResult<kotlin.time.Instant?>> = emptyMap(),
        private val onLastPlayedDate: (suspend (ServerId) -> DomainResult<kotlin.time.Instant?>)? = null,
        private val onCollectionCounts: (suspend (ServerId) -> DomainResult<MediaCollectionCounts>)? = null,
    ) : MediaRepository {
        val countsByServer = initialCountsByServer.toMutableMap()
        val lastPlayedByServer = initialLastPlayedByServer.toMutableMap()
        val collectionCountRequests = mutableListOf<ServerId>()

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> =
            librariesError?.let { DomainResult.Failure(it) }
                ?: DomainResult.Success(librariesByServer[query.serverId].orEmpty())

        override suspend fun lastPlayedDate(serverId: ServerId): DomainResult<kotlin.time.Instant?> {
            onLastPlayedDate?.let { return it(serverId) }
            return lastPlayedByServer[serverId] ?: DomainResult.Failure(DomainError.Unsupported("not configured"))
        }

        override suspend fun collectionCounts(serverId: ServerId): DomainResult<MediaCollectionCounts> {
            collectionCountRequests += serverId
            onCollectionCounts?.let { return it(serverId) }
            return countsByServer[serverId]
                ?: DomainResult.Failure(DomainError.Unsupported("not configured"))
        }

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

    /** 读取恒失败（存储里有用户偏好但解不出），记录读写次数。 */
    private class FailingReadCategoryPreferenceRepository : LibraryCategoryPreferenceRepository {
        var getCount: Int = 0
            private set
        var setCount: Int = 0
            private set

        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> {
            getCount++
            return DomainResult.Failure(DomainError.ExternalFailure("preference storage unreadable"))
        }

        override suspend fun set(
            serverId: ServerId,
            preference: LibraryCategoryPreference,
        ): DomainResult<Unit> {
            setCount++
            return DomainResult.Success(Unit)
        }
    }
}
