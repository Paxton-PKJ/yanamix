package me.paxton.yanamix.data.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import me.paxton.yanamix.datasource.api.DatasourceAuthRequest
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceCapabilities
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourceIdentity
import me.paxton.yanamix.datasource.api.DatasourceId
import me.paxton.yanamix.datasource.api.DatasourceKind
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceServerInfo
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.api.PagedResult
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.repository.ServerLoginRequest
import me.paxton.yanamix.domain.server.ServerConnectionLine
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

@OptIn(ExperimentalCoroutinesApi::class)
class RealServerRepositoryTest {
    @Test
    fun loginPersistsServerAndTokenThenRestoresCurrentUser() = runTest {
        val tokenStore = MemoryTokenStore()
        val settingsStore = MemorySettingsStore()
        val datasource = FakeAuthDatasource(resolvedServerVersion = "4.8.11.0")
        val repository = newRepository(datasource, settingsStore, tokenStore)

        val login = repository.login(
            ServerLoginRequest(
                serverUrl = "https://emby.example.test/",
                username = "demo",
                password = "secret",
                serverName = "家庭服务器",
                alternateLines = listOf(
                    ServerConnectionLine(
                        name = "公网线路",
                        baseUrl = "https://public.example.test/emby/",
                    ),
                ),
            ),
        )

        val authenticated = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(login)
        assertEquals("Demo", authenticated.value.profile.displayName)

        val servers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.servers())
        assertEquals(1, servers.value.size)
        assertEquals("家庭服务器", servers.value.first().name)
        assertEquals("4.8.11.0", servers.value.first().serverVersion)
        assertEquals("https://emby.example.test", servers.value.first().baseUrl)
        assertEquals(
            listOf(ServerConnectionLine("公网线路", "https://public.example.test/emby")),
            servers.value.first().alternateLines,
        )
        assertEquals("token-1", tokenStore.read(RealServerRepository.tokenKey(servers.value.first().id)))

        val active = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.ServerProfile?>>(repository.activeServer())
        assertEquals(servers.value.first().id, active.value?.id)

        val current = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(repository.currentUser(servers.value.first().id))
        assertEquals("Demo", current.value?.profile?.displayName)
    }

    @Test
    fun loginPassesEmptyPasswordVerbatimToDatasourceAndPersistsSession() = runTest {
        val tokenStore = MemoryTokenStore()
        val settingsStore = MemorySettingsStore()
        val datasource = FakeAuthDatasource(resolvedServerVersion = "4.8.11.0")
        val repository = newRepository(datasource, settingsStore, tokenStore)

        val login = repository.login(
            ServerLoginRequest(
                serverUrl = "https://empty-pw.example.test",
                username = "demo",
                password = "",
                serverName = "无密码服务器",
            ),
        )

        val authenticated = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(login)
        assertEquals("Demo", authenticated.value.profile.displayName)
        val authRequest = datasource.authRequests.single()
        assertEquals("demo", authRequest.username)
        assertEquals("", authRequest.password)
        assertEquals("token-1", tokenStore.read(RealServerRepository.tokenKey(authenticated.value.server.id)))
    }

    @Test
    fun successfulLoginNotifiesSessionUpdatedAfterLocalPersistence() = runTest {
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        val updated = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = { updated += it },
        )

        val result = repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret"))

        val authenticated = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(result)
        assertEquals(listOf(authenticated.value.server.id), updated)
        assertEquals("token-1", tokenStore.read(RealServerRepository.tokenKey(authenticated.value.server.id)))
    }

    @Test
    fun currentUserPersistsVersionReturnedWhileRestoringLegacySession() = runTest {
        val settingsStore = MemorySettingsStore().apply {
            seedString(
                "emby.servers",
                """{"servers":[{"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby","session":{"sessionId":"a","userId":"u","userName":"U"}}]}""",
            )
        }
        val tokenStore = MemoryTokenStore().apply {
            write(RealServerRepository.tokenKey(ServerId("s1")), "token-1")
        }
        val repository = newRepository(
            FakeAuthDatasource(restoredServerVersion = " 4.8.11.0 "),
            settingsStore,
            tokenStore,
        )

        val current = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(
            repository.currentUser(ServerId("s1")),
        ).value
        val persisted = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
            repository.servers(),
        ).value.single()

        assertEquals("4.8.11.0", current?.server?.serverVersion)
        assertEquals("4.8.11.0", persisted.serverVersion)
    }

    @Test
    fun oldServerRecordsDefaultTagsEmptyAndTagUpdatePreservesOrderAndOtherFields() = runTest {
        val settingsStore = MemorySettingsStore().apply {
            seedString(
                "emby.servers",
                """{"servers":[{
                    "id":"s1",
                    "name":"One",
                    "baseUrl":"https://one.test",
                    "type":"Emby",
                    "alternateLines":[{"name":"Backup","baseUrl":"https://backup.test"}],
                    "customIcon":{"packId":"pack-1","iconName":"one","localFilePath":"one.svg"},
                    "session":{"sessionId":"session-1","userId":"user-1","userName":"Demo"},
                    "participatesInAggregation":true
                }]}""",
            )
            seedString("emby.sidebarPinnedServers", """{"serverIds":["s1"]}""")
        }
        val repository = newRepository(FakeAuthDatasource(), settingsStore, MemoryTokenStore())

        val before = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
            repository.servers(),
        ).value.single()
        assertEquals(emptyList(), before.customTags)
        assertNull(before.serverVersion)

        assertIs<DomainResult.Success<Unit>>(
            repository.updateServerCustomTags(ServerId("s1"), listOf("家庭", "4K", "儿童")),
        )

        val after = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
            repository.servers(),
        ).value.single()
        assertEquals(listOf("家庭", "4K", "儿童"), after.customTags)
        assertEquals(before.name, after.name)
        assertEquals(before.baseUrl, after.baseUrl)
        assertEquals(before.alternateLines, after.alternateLines)
        assertEquals(before.customIcon, after.customIcon)
        assertEquals(before.loggedIn, after.loggedIn)
        assertEquals(before.pinnedToSidebar, after.pinnedToSidebar)
        assertEquals(before.participatesInAggregation, after.participatesInAggregation)
    }

    @Test
    fun updateServerCustomTagsReturnsNotFoundWithoutChangingStoredRecords() = runTest {
        val settingsStore = MemorySettingsStore().apply {
            seedString(
                "emby.servers",
                """{"servers":[{"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby"}]}""",
            )
        }
        val repository = newRepository(FakeAuthDatasource(), settingsStore, MemoryTokenStore())
        val before = settingsStore.readString("emby.servers")

        val failure = assertIs<DomainResult.Failure>(
            repository.updateServerCustomTags(ServerId("missing"), listOf("tag")),
        )

        assertIs<DomainError.NotFound>(failure.error)
        assertEquals(before, settingsStore.readString("emby.servers"))
    }

    @Test
    fun activateServerPersistsLastActiveServer() = runTest {
        val tokenStore = MemoryTokenStore()
        val settingsStore = MemorySettingsStore()
        val repository = newRepository(FakeAuthDatasource(), settingsStore, tokenStore)
        val first = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://first.example.test", "demo", "secret")),
        ).value.server
        val second = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://second.example.test", "demo", "secret")),
        ).value.server

        assertIs<DomainResult.Success<Unit>>(repository.activateServer(first.id))

        val active = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.ServerProfile?>>(repository.activeServer())
        assertEquals(first.id, active.value?.id)
        assertEquals(second.id, assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.ServerProfile>>(repository.server(second.id)).value.id)
    }

    @Test
    fun sidebarServersMigratesLegacyVisibleSixOnceAndClearsUsageFields() = runTest {
        val settingsStore = MemorySettingsStore()
        settingsStore.seedString(
            "emby.servers",
            """
            {"servers":[
              {"id":"s-freq7","name":"Freq7","baseUrl":"https://f7.test","type":"Emby","usageCount":7,"lastUsedAt":100,"session":{"sessionId":"a","userId":"u","userName":"U"}},
              {"id":"s-freq6","name":"Freq6","baseUrl":"https://f6.test","type":"Emby","usageCount":6,"lastUsedAt":200,"session":{"sessionId":"b","userId":"u","userName":"U"}},
              {"id":"s-freq5","name":"Freq5","baseUrl":"https://f5.test","type":"Emby","usageCount":5,"lastUsedAt":300,"session":{"sessionId":"c","userId":"u","userName":"U"}},
              {"id":"s-freq4","name":"Freq4","baseUrl":"https://f4.test","type":"Emby","usageCount":4,"lastUsedAt":400,"session":{"sessionId":"d","userId":"u","userName":"U"}},
              {"id":"s-tie-new","name":"TieNew","baseUrl":"https://tn.test","type":"Emby","usageCount":3,"lastUsedAt":600,"session":{"sessionId":"e","userId":"u","userName":"U"}},
              {"id":"s-tie-old","name":"TieOld","baseUrl":"https://to.test","type":"Emby","usageCount":3,"lastUsedAt":500,"session":{"sessionId":"f","userId":"u","userName":"U"}},
              {"id":"s-seventh","name":"Seventh","baseUrl":"https://seventh.test","type":"Emby","usageCount":2,"lastUsedAt":999,"session":{"sessionId":"g","userId":"u","userName":"U"}},
              {"id":"s-logged-out","name":"LoggedOut","baseUrl":"https://out.test","type":"Emby","usageCount":99,"lastUsedAt":999}
            ]}
            """.trimIndent(),
        )
        val repository = newRepository(FakeAuthDatasource(), settingsStore, MemoryTokenStore())

        val migrated = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
            repository.sidebarServers(),
        )

        assertEquals(
            listOf("s-freq7", "s-freq6", "s-freq5", "s-freq4", "s-tie-new", "s-tie-old"),
            migrated.value.map { it.id.value },
        )
        assertTrue(migrated.value.all { it.loggedIn && it.pinnedToSidebar })
        val savedPins = settingsStore.readString("emby.sidebarPinnedServers").orEmpty()
        assertTrue(savedPins.contains("s-freq7"))
        assertTrue(!savedPins.contains("s-seventh"))
        val cleanedRecords = settingsStore.readString("emby.servers").orEmpty()
        assertTrue(!cleanedRecords.contains("usageCount"))
        assertTrue(!cleanedRecords.contains("lastUsedAt"))

        // 已有显式空列表时表示用户主动清空，不得再次按旧算法迁移。
        migrated.value.forEach { server ->
            assertIs<DomainResult.Success<Unit>>(repository.updateServerPinnedToSidebar(server.id, false))
        }
        assertEquals(
            emptyList(),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.sidebarServers(),
            ).value,
        )
    }

    @Test
    fun newLoginDefaultsUnpinnedAndPinOrderIsManual() = runTest {
        val repository = newRepository(FakeAuthDatasource(), MemorySettingsStore(), MemoryTokenStore())
        val first = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://first.example.test", "demo", "secret", serverName = "First")),
        ).value.server
        val second = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://second.example.test", "demo", "secret", serverName = "Second")),
        ).value.server

        assertEquals(emptyList(), assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.sidebarServers()).value)
        assertIs<DomainResult.Success<Unit>>(repository.updateServerPinnedToSidebar(second.id, true))
        assertIs<DomainResult.Success<Unit>>(repository.updateServerPinnedToSidebar(first.id, true))
        assertEquals(
            listOf(second.id, first.id),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.sidebarServers()).value.map { it.id },
        )

        assertIs<DomainResult.Success<Unit>>(repository.reorderSidebarServers(listOf(first.id, second.id)))
        assertIs<DomainResult.Success<Unit>>(repository.updateServerPinnedToSidebar(first.id, false))
        assertIs<DomainResult.Success<Unit>>(repository.updateServerPinnedToSidebar(first.id, true))
        assertEquals(
            listOf(second.id, first.id),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.sidebarServers()).value.map { it.id },
        )
    }

    @Test
    fun logoutAndActivationKeepPinsWhileDeleteRemovesPinAndCurrentServer() = runTest {
        val repository = newRepository(FakeAuthDatasource(), MemorySettingsStore(), MemoryTokenStore())
        val first = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://first.example.test", "demo", "secret")),
        ).value.server
        val second = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://second.example.test", "demo", "secret")),
        ).value.server
        assertIs<DomainResult.Success<Unit>>(repository.updateServerPinnedToSidebar(first.id, true))
        assertIs<DomainResult.Success<Unit>>(repository.updateServerPinnedToSidebar(second.id, true))

        assertIs<DomainResult.Success<Unit>>(repository.activateServer(first.id))
        assertIs<DomainResult.Success<Unit>>(repository.logout(second.id))
        val afterLogout = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.sidebarServers()).value
        assertEquals(listOf(first.id, second.id), afterLogout.map { it.id })
        assertEquals(listOf(true, false), afterLogout.map { it.loggedIn })

        assertIs<DomainResult.Success<Unit>>(repository.deleteServer(first.id))
        assertEquals(
            listOf(second.id),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.sidebarServers()).value.map { it.id },
        )
        assertNull(assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.ServerProfile?>>(repository.activeServer()).value)
    }

    @Test
    fun sidebarStorageFailuresAreExposed() = runTest {
        val settingsStore = MemorySettingsStore(writeStringFailureKeys = setOf("emby.sidebarPinnedServers"))
        settingsStore.seedString(
            "emby.servers",
            """{"servers":[{"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby","session":{"sessionId":"a","userId":"u","userName":"U"}}]}""",
        )
        val repository = newRepository(FakeAuthDatasource(), settingsStore, MemoryTokenStore())

        val result = repository.sidebarServers()

        val failure = assertIs<DomainResult.Failure>(result)
        val error = assertIs<DomainError.ExternalFailure>(failure.error)
        assertTrue(error.cause?.contains("write failed for emby.sidebarPinnedServers") == true)
    }

    @Test
    fun sidebarMutationsSerializeUnpinBeforeFollowingReorder() = runTest {
        val settingsStore = MemorySettingsStore()
        settingsStore.seedString(
            "emby.servers",
            """{"servers":[
                {"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby"},
                {"id":"s2","name":"Two","baseUrl":"https://two.test","type":"Emby"},
                {"id":"s3","name":"Three","baseUrl":"https://three.test","type":"Emby"}
            ]}""",
        )
        settingsStore.seedString(
            "emby.sidebarPinnedServers",
            """{"serverIds":["s1","s2","s3"]}""",
        )
        val repository = newRepository(FakeAuthDatasource(), settingsStore, MemoryTokenStore())
        val writeStarted = CompletableDeferred<Unit>()
        val continueWrite = CompletableDeferred<Unit>()
        settingsStore.blockNextStringWrite("emby.sidebarPinnedServers", writeStarted, continueWrite)

        val unpin = async { repository.updateServerPinnedToSidebar(ServerId("s1"), false) }
        writeStarted.await()
        val reorder = async {
            repository.reorderSidebarServers(listOf(ServerId("s3"), ServerId("s2")))
        }
        runCurrent()

        val reorderCompletedBeforeUnpin = reorder.isCompleted
        continueWrite.complete(Unit)
        val unpinResult = unpin.await()
        val reorderResult = reorder.await()
        assertFalse(reorderCompletedBeforeUnpin)
        assertIs<DomainResult.Success<Unit>>(unpinResult)
        assertIs<DomainResult.Success<Unit>>(reorderResult)
        assertEquals(
            listOf("s3", "s2"),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.sidebarServers(),
            ).value.map { it.id.value },
        )
    }

    @Test
    fun activateServerSerializesWithConcurrentDelete() = runTest {
        val settingsStore = MemorySettingsStore().apply {
            seedString(
                "emby.servers",
                """{"servers":[
                    {"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby"},
                    {"id":"s2","name":"Two","baseUrl":"https://two.test","type":"Emby"}
                ]}""",
            )
            seedString("emby.sidebarPinnedServers", """{"serverIds":[]}""")
            seedString("emby.lastActiveServer", "s2")
        }
        val repository = newRepository(FakeAuthDatasource(), settingsStore, MemoryTokenStore())
        val writeStarted = CompletableDeferred<Unit>()
        val continueWrite = CompletableDeferred<Unit>()
        settingsStore.blockNextStringWrite("emby.lastActiveServer", writeStarted, continueWrite)

        val activation = async { repository.activateServer(ServerId("s1")) }
        writeStarted.await()
        val deletion = async { repository.deleteServer(ServerId("s1")) }
        runCurrent()

        val deletionCompletedBeforeActivation = deletion.isCompleted
        continueWrite.complete(Unit)

        assertFalse(deletionCompletedBeforeActivation)
        assertIs<DomainResult.Success<Unit>>(activation.await())
        assertIs<DomainResult.Success<Unit>>(deletion.await())
        assertEquals("", settingsStore.readString("emby.lastActiveServer"))
        assertEquals(
            listOf("s2"),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.map { it.id.value },
        )
    }

    @Test
    fun reorderServersSerializesWithConcurrentDelete() = runTest {
        val settingsStore = MemorySettingsStore().apply {
            seedString(
                "emby.servers",
                """{"servers":[
                    {"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby"},
                    {"id":"s2","name":"Two","baseUrl":"https://two.test","type":"Emby"}
                ]}""",
            )
            seedString("emby.sidebarPinnedServers", """{"serverIds":[]}""")
            seedString("emby.lastActiveServer", "s2")
        }
        val repository = newRepository(FakeAuthDatasource(), settingsStore, MemoryTokenStore())
        val writeStarted = CompletableDeferred<Unit>()
        val continueWrite = CompletableDeferred<Unit>()
        settingsStore.blockNextStringWrite("emby.servers", writeStarted, continueWrite)

        val reorder = async {
            repository.reorderServers(listOf(ServerId("s2"), ServerId("s1")))
        }
        writeStarted.await()
        val deletion = async { repository.deleteServer(ServerId("s1")) }
        runCurrent()

        val deletionCompletedBeforeReorder = deletion.isCompleted
        continueWrite.complete(Unit)

        assertFalse(deletionCompletedBeforeReorder)
        assertIs<DomainResult.Success<Unit>>(reorder.await())
        assertIs<DomainResult.Success<Unit>>(deletion.await())
        assertEquals(
            listOf("s2"),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.map { it.id.value },
        )
    }

    @Test
    fun updateServerCustomIconSerializesWithConcurrentDelete() = runTest {
        val settingsStore = MemorySettingsStore().apply {
            seedString(
                "emby.servers",
                """{"servers":[
                    {"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby"},
                    {"id":"s2","name":"Two","baseUrl":"https://two.test","type":"Emby"}
                ]}""",
            )
            seedString("emby.sidebarPinnedServers", """{"serverIds":[]}""")
            seedString("emby.lastActiveServer", "s2")
        }
        val repository = newRepository(FakeAuthDatasource(), settingsStore, MemoryTokenStore())
        val writeStarted = CompletableDeferred<Unit>()
        val continueWrite = CompletableDeferred<Unit>()
        settingsStore.blockNextStringWrite("emby.servers", writeStarted, continueWrite)

        val update = async {
            repository.updateServerCustomIcon(
                ServerId("s1"),
                me.paxton.yanamix.domain.icon.ServerCustomIcon(
                    packId = me.paxton.yanamix.domain.icon.IconPackId("pack"),
                    iconName = "one",
                    localFilePath = "one.svg",
                ),
            )
        }
        writeStarted.await()
        val deletion = async { repository.deleteServer(ServerId("s1")) }
        runCurrent()

        val deletionCompletedBeforeUpdate = deletion.isCompleted
        continueWrite.complete(Unit)

        assertFalse(deletionCompletedBeforeUpdate)
        assertIs<DomainResult.Success<Unit>>(update.await())
        assertIs<DomainResult.Success<Unit>>(deletion.await())
        assertEquals(
            listOf("s2"),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.map { it.id.value },
        )
    }

    @Test
    fun updateServerAggregationSettingSerializesWithConcurrentDelete() = runTest {
        val settingsStore = MemorySettingsStore().apply {
            seedString(
                "emby.servers",
                """{"servers":[
                    {"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby"},
                    {"id":"s2","name":"Two","baseUrl":"https://two.test","type":"Emby"}
                ]}""",
            )
            seedString("emby.sidebarPinnedServers", """{"serverIds":[]}""")
            seedString("emby.lastActiveServer", "s2")
        }
        val repository = newRepository(FakeAuthDatasource(), settingsStore, MemoryTokenStore())
        val writeStarted = CompletableDeferred<Unit>()
        val continueWrite = CompletableDeferred<Unit>()
        settingsStore.blockNextStringWrite("emby.servers", writeStarted, continueWrite)

        val update = async {
            repository.updateServerParticipatesInAggregation(ServerId("s1"), true)
        }
        writeStarted.await()
        val deletion = async { repository.deleteServer(ServerId("s1")) }
        runCurrent()

        val deletionCompletedBeforeUpdate = deletion.isCompleted
        continueWrite.complete(Unit)

        assertFalse(deletionCompletedBeforeUpdate)
        assertIs<DomainResult.Success<Unit>>(update.await())
        assertIs<DomainResult.Success<Unit>>(deletion.await())
        assertEquals(
            listOf("s2"),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.map { it.id.value },
        )
    }

    @Test
    fun pendingLogoutDoesNotRestoreConcurrentlyDeletedServer() = runTest {
        val logoutStarted = CompletableDeferred<Unit>()
        val continueLogout = CompletableDeferred<Unit>()
        val settingsStore = MemorySettingsStore().apply {
            seedString(
                "emby.servers",
                """{"servers":[
                    {"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby","session":{"sessionId":"a","userId":"u","userName":"U"}}
                ]}""",
            )
            seedString("emby.sidebarPinnedServers", """{"serverIds":["s1"]}""")
            seedString("emby.lastActiveServer", "s1")
        }
        val tokenStore = MemoryTokenStore().apply {
            seed(RealServerRepository.tokenKey(ServerId("s1")), "token-s1")
        }
        val repository = newRepository(
            datasource = FakeAuthDatasource(
                logoutStarted = logoutStarted,
                continueLogout = continueLogout,
            ),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
        )

        val pendingLogout = async { repository.logout(ServerId("s1")) }
        logoutStarted.await()
        val deletion = async { repository.deleteServer(ServerId("s1")) }
        runCurrent()
        continueLogout.complete(Unit)

        assertIs<DomainResult.Success<Unit>>(pendingLogout.await())
        assertIs<DomainResult.Success<Unit>>(deletion.await())
        assertTrue(
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.isEmpty(),
        )
    }
    @Test
    fun deleteServerReleasesStorageMutexBeforeRemoteLogout() = runTest {
        val logoutStarted = CompletableDeferred<Unit>()
        val continueLogout = CompletableDeferred<Unit>()
        val settingsStore = MemorySettingsStore().apply {
            seedString(
                "emby.servers",
                """{"servers":[
                    {"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby","session":{"sessionId":"a","userId":"u","userName":"U"}},
                    {"id":"s2","name":"Two","baseUrl":"https://two.test","type":"Emby"}
                ]}""",
            )
            seedString("emby.sidebarPinnedServers", """{"serverIds":["s1","s2"]}""")
        }
        val tokenStore = MemoryTokenStore().apply {
            seed(RealServerRepository.tokenKey(ServerId("s1")), "token-s1")
        }
        val repository = newRepository(
            datasource = FakeAuthDatasource(
                logoutStarted = logoutStarted,
                continueLogout = continueLogout,
            ),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
        )

        val deletion = async { repository.deleteServer(ServerId("s1")) }
        logoutStarted.await()
        val unpinRemaining = async { repository.updateServerPinnedToSidebar(ServerId("s2"), false) }
        runCurrent()

        val unpinCompletedWhileLogoutPending = unpinRemaining.isCompleted
        continueLogout.complete(Unit)
        val unpinResult = unpinRemaining.await()
        val deletionResult = deletion.await()

        assertTrue(unpinCompletedWhileLogoutPending)
        assertIs<DomainResult.Success<Unit>>(unpinResult)
        assertIs<DomainResult.Success<Unit>>(deletionResult)
        assertTrue(
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.sidebarServers(),
            ).value.isEmpty(),
        )
    }
    @Test
    fun serverLookupsExposeTheSamePinnedStateAsServers() = runTest {
        val settingsStore = MemorySettingsStore()
        settingsStore.seedString(
            "emby.servers",
            """{"servers":[
                {"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby"},
                {"id":"s2","name":"Two","baseUrl":"https://two.test","type":"Emby","session":{"sessionId":"b","userId":"u","userName":"U"}}
            ]}""",
        )
        settingsStore.seedString("emby.sidebarPinnedServers", """{"serverIds":["s2"]}""")
        settingsStore.seedString("emby.lastActiveServer", "s2")
        val tokenStore = MemoryTokenStore().apply {
            seed(RealServerRepository.tokenKey(ServerId("s2")), "token-s2")
        }
        val repository = newRepository(FakeAuthDatasource(), settingsStore, tokenStore)

        val allServers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
            repository.servers(),
        ).value.associateBy { it.id }
        val direct = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.ServerProfile>>(
            repository.server(ServerId("s2")),
        ).value
        val active = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.ServerProfile?>>(
            repository.activeServer(),
        ).value
        val currentUser = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(
            repository.currentUser(ServerId("s2")),
        ).value

        assertTrue(allServers.getValue(ServerId("s2")).pinnedToSidebar)
        assertTrue(direct.pinnedToSidebar)
        assertTrue(active?.pinnedToSidebar == true)
        assertTrue(currentUser?.server?.pinnedToSidebar == true)
    }

    @Test
    fun deleteImplicitCurrentServerDoesNotActivateTheNextServer() = runTest {
        val settingsStore = MemorySettingsStore()
        settingsStore.seedString(
            "emby.servers",
            """{"servers":[
                {"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby","session":{"sessionId":"a","userId":"u","userName":"U"}},
                {"id":"s2","name":"Two","baseUrl":"https://two.test","type":"Emby"}
            ]}""",
        )
        settingsStore.seedString("emby.sidebarPinnedServers", """{"serverIds":["s1","s2"]}""")
        val tokenStore = MemoryTokenStore().apply {
            seed(RealServerRepository.tokenKey(ServerId("s1")), "token-s1")
        }
        val repository = newRepository(FakeAuthDatasource(), settingsStore, tokenStore)
        assertEquals(
            ServerId("s1"),
            assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.ServerProfile?>>(
                repository.activeServer(),
            ).value?.id,
        )

        assertIs<DomainResult.Success<Unit>>(repository.deleteServer(ServerId("s1")))

        assertNull(
            assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.ServerProfile?>>(
                repository.activeServer(),
            ).value,
        )
        assertEquals(
            listOf(ServerId("s2")),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.map { it.id },
        )
    }
    @Test
    fun deleteCurrentServerActiveWriteFailureRestoresServerPinsAndToken() = runTest {
        val settingsStore = MemorySettingsStore(writeStringFailureKeys = setOf("emby.lastActiveServer"))
        settingsStore.seedString(
            "emby.servers",
            """{"servers":[
                {"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby","session":{"sessionId":"a","userId":"u","userName":"U"}},
                {"id":"s2","name":"Two","baseUrl":"https://two.test","type":"Emby"}
            ]}""",
        )
        settingsStore.seedString("emby.sidebarPinnedServers", """{"serverIds":["s1","s2"]}""")
        settingsStore.seedString("emby.lastActiveServer", "s1")
        val tokenStore = MemoryTokenStore().apply {
            seed(RealServerRepository.tokenKey(ServerId("s1")), "token-s1")
        }
        val repository = newRepository(FakeAuthDatasource(), settingsStore, tokenStore)

        val result = repository.deleteServer(ServerId("s1"))

        val failure = assertIs<DomainResult.Failure>(result)
        val error = assertIs<DomainError.ExternalFailure>(failure.error)
        assertTrue(error.cause?.contains("write failed for emby.lastActiveServer") == true)
        assertEquals(
            listOf("s1", "s2"),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.map { it.id.value },
        )
        assertEquals(
            listOf("s1", "s2"),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.sidebarServers(),
            ).value.map { it.id.value },
        )
        assertEquals(
            "s1",
            assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.ServerProfile?>>(
                repository.activeServer(),
            ).value?.id?.value,
        )
        assertEquals("token-s1", tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))))
    }

    @Test
    fun deleteCurrentServerRecordWriteFailureRollsBackActivePinsAndToken() = runTest {
        val settingsStore = MemorySettingsStore()
        settingsStore.seedString(
            "emby.servers",
            """{"servers":[
                {"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby","session":{"sessionId":"a","userId":"u","userName":"U"}},
                {"id":"s2","name":"Two","baseUrl":"https://two.test","type":"Emby"}
            ]}""",
        )
        settingsStore.seedString("emby.sidebarPinnedServers", """{"serverIds":["s1","s2"]}""")
        settingsStore.seedString("emby.lastActiveServer", "s1")
        settingsStore.failNextStringWrite("emby.servers")
        val tokenStore = MemoryTokenStore().apply {
            seed(RealServerRepository.tokenKey(ServerId("s1")), "token-s1")
        }
        val repository = newRepository(FakeAuthDatasource(), settingsStore, tokenStore)

        val result = repository.deleteServer(ServerId("s1"))

        val failure = assertIs<DomainResult.Failure>(result)
        assertIs<DomainError.ExternalFailure>(failure.error)
        assertEquals(
            listOf("s1", "s2"),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.sidebarServers(),
            ).value.map { it.id.value },
        )
        assertEquals(
            "s1",
            assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.ServerProfile?>>(
                repository.activeServer(),
            ).value?.id?.value,
        )
        assertEquals("token-s1", tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))))
    }

    @Test
    fun reorderServersPersistsListOrder() = runTest {
        val tokenStore = MemoryTokenStore()
        val settingsStore = MemorySettingsStore()
        val datasource = FakeAuthDatasource()
        val repository = newRepository(datasource, settingsStore, tokenStore)
        val first = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://first.example.test", "demo", "secret", serverName = "First")),
        ).value.server
        val second = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://second.example.test", "demo", "secret", serverName = "Second")),
        ).value.server
        val third = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://third.example.test", "demo", "secret", serverName = "Third")),
        ).value.server

        assertIs<DomainResult.Success<Unit>>(repository.reorderServers(listOf(third.id, first.id, second.id)))

        val servers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.servers())
        assertEquals(listOf(third.id, first.id, second.id), servers.value.map { it.id })
        val restored = newRepository(datasource, settingsStore, tokenStore)
        val restoredServers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(restored.servers())
        assertEquals(listOf("Third", "First", "Second"), restoredServers.value.map { it.name })
    }

    @Test
    fun logoutClearsTokenAndCurrentUser() = runTest {
        val tokenStore = MemoryTokenStore()
        val settingsStore = MemorySettingsStore()
        val repository = newRepository(FakeAuthDatasource(), settingsStore, tokenStore)
        val login = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret")),
        )

        val logout = repository.logout(login.value.server.id)

        assertIs<DomainResult.Success<Unit>>(logout)
        assertNull(tokenStore.read(RealServerRepository.tokenKey(login.value.server.id)))
        val current = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(repository.currentUser(login.value.server.id))
        assertNull(current.value)
    }

    @Test
    fun logoutClearsLocalSessionWhenRemoteLogoutFailsWithNetworkFailure() = runTest {
        assertLocalLogoutSucceedsOnRemoteFailure(
            DatasourceError.NetworkFailure("Server unreachable", cause = "ConnectException"),
        )
    }

    @Test
    fun logoutClearsLocalSessionWhenRemoteLogoutFailsWithResponseFailure() = runTest {
        assertLocalLogoutSucceedsOnRemoteFailure(
            DatasourceError.ResponseFailure("Internal server error", statusCode = 500),
        )
    }

    @Test
    fun logoutClearsLocalSessionWhenRemoteLogoutFailsWithAuthenticationFailed() = runTest {
        assertLocalLogoutSucceedsOnRemoteFailure(
            DatasourceError.AuthenticationFailed("Session rejected"),
        )
    }

    private suspend fun TestScope.assertLocalLogoutSucceedsOnRemoteFailure(remoteFailure: DatasourceError) {
        val serverId = ServerId("s1")
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val datasource = FakeAuthDatasource(logoutFailure = remoteFailure)
        val inFlightInvalidations = mutableListOf<ServerId>()
        val cacheInvalidations = mutableListOf<ServerId>()
        val discardedQueues = mutableListOf<ServerId>()
        val clearedCallbacks = mutableListOf<ServerId>()
        val identityCallbacks = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = datasource,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            invalidateServerCache = { cacheInvalidations += it },
            invalidateInFlightCache = { inFlightInvalidations += it },
            discardPendingOperations = { discardedQueues += it },
            onSessionCleared = { clearedCallbacks += it },
            onSessionIdentityChanged = { identityCallbacks += it },
        )

        val logout = repository.logout(serverId)

        assertIs<DomainResult.Success<Unit>>(logout)
        assertEquals(1, datasource.logoutCalls.size)
        assertNull(tokenStore.read(RealServerRepository.tokenKey(serverId)))
        val servers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
            repository.servers(),
        ).value
        assertEquals(listOf(serverId), servers.map { it.id })
        assertFalse(servers.single().loggedIn)
        val current = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(
            repository.currentUser(serverId),
        )
        assertNull(current.value)
        assertEquals(listOf(serverId), inFlightInvalidations)
        assertEquals(listOf(serverId), clearedCallbacks)
        assertEquals(listOf(serverId), identityCallbacks)
        assertTrue(cacheInvalidations.isEmpty(), "Best-effort logout must retain server disk cache")
        assertTrue(discardedQueues.isEmpty(), "Best-effort logout must retain pending operations")
    }

    @Test
    fun failingRemoteLogoutSkipsStaleCleanupAfterConcurrentRelogin() = runTest {
        val serverId = ServerId("s1")
        val logoutStarted = CompletableDeferred<Unit>()
        val continueLogout = CompletableDeferred<Unit>()
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val clearedCallbacks = mutableListOf<ServerId>()
        val identityCallbacks = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(
                logoutFailure = DatasourceError.NetworkFailure("Server offline"),
                logoutStarted = logoutStarted,
                continueLogout = continueLogout,
            ),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionCleared = { clearedCallbacks += it },
            onSessionIdentityChanged = { identityCallbacks += it },
        )

        val pendingLogout = async { repository.logout(serverId) }
        logoutStarted.await()

        val relogin = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://one.test", "demo", "secret")),
        )
        assertEquals(serverId, relogin.value.server.id)
        val identityCallbacksAfterRelogin = identityCallbacks.size

        continueLogout.complete(Unit)

        assertIs<DomainResult.Success<Unit>>(pendingLogout.await())
        assertEquals("token-1", tokenStore.read(RealServerRepository.tokenKey(serverId)))
        val servers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
            repository.servers(),
        ).value
        assertEquals(listOf(serverId), servers.map { it.id })
        assertTrue(servers.single().loggedIn)
        val current = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(
            repository.currentUser(serverId),
        ).value
        assertEquals(UserId("user-1"), current?.profile?.id)
        assertTrue(clearedCallbacks.isEmpty(), "Stale failing logout must not fire onSessionCleared after concurrent re-login")
        assertEquals(
            identityCallbacksAfterRelogin,
            identityCallbacks.size,
            "Stale failing logout must not fire onSessionIdentityChanged after concurrent re-login",
        )
    }

    @Test
    fun failingRemoteLogoutSkipsStaleCleanupAfterConcurrentDelete() = runTest {
        val serverId = ServerId("s1")
        val logoutStarted = CompletableDeferred<Unit>()
        val continueLogout = CompletableDeferred<Unit>()
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val clearedCallbacks = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(
                logoutFailure = DatasourceError.NetworkFailure("Server offline"),
                logoutStarted = logoutStarted,
                continueLogout = continueLogout,
            ),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionCleared = { clearedCallbacks += it },
        )

        val pendingLogout = async { repository.logout(serverId) }
        logoutStarted.await()

        val deletion = async { repository.deleteServer(serverId) }
        runCurrent()
        continueLogout.complete(Unit)

        assertIs<DomainResult.Success<Unit>>(pendingLogout.await())
        assertIs<DomainResult.Success<Unit>>(deletion.await())
        assertTrue(
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.isEmpty(),
        )
        assertNull(tokenStore.read(RealServerRepository.tokenKey(serverId)))
        assertTrue(clearedCallbacks.isEmpty(), "Stale failing logout must not fire onSessionCleared after concurrent delete")
    }

    @Test
    fun logoutServerRecordWriteFailureRestoresTokenAndSession() = runTest {
        val settingsStore = MemorySettingsStore().apply {
            seedString(
                "emby.servers",
                """{"servers":[
                    {"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby","session":{"sessionId":"a","userId":"u","userName":"U"}}
                ]}""",
            )
            seedString("emby.sidebarPinnedServers", """{"serverIds":["s1"]}""")
            seedString("emby.lastActiveServer", "s1")
            failNextStringWrite("emby.servers")
        }
        val tokenStore = MemoryTokenStore().apply {
            seed(RealServerRepository.tokenKey(ServerId("s1")), "token-s1")
        }
        val repository = newRepository(FakeAuthDatasource(), settingsStore, tokenStore)

        val logout = repository.logout(ServerId("s1"))

        val failure = assertIs<DomainResult.Failure>(logout)
        val error = assertIs<DomainError.ExternalFailure>(failure.error)
        assertTrue(error.cause?.contains("write failed for emby.servers") == true)
        assertEquals("token-s1", tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))))
        assertTrue(
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.single().loggedIn,
        )
    }

    @Test
    fun logoutRollbackErrorCodeRedactsSensitiveExceptionMessagesWhileKeepingFailureStage() = runTest {
        val sensitivePath = "C:\\Users\\alice\\AppData\\Local\\Yanamix\\session.db"
        val sensitiveUrl = "https://emby.example.test/Users/Me?api_key=synth-key&X-Amz-Signature=synth-sig"
        val tokenStore = object : me.paxton.yanamix.platform.api.storage.TokenStore {
            private val values = mutableMapOf(RealServerRepository.tokenKey(ServerId("s1")) to "token-s1")
            private var writeCount = 0
            override suspend fun read(key: String): String? = values[key]
            override suspend fun write(key: String, value: String?) {
                writeCount += 1
                if (writeCount == 1) {
                    values.remove(key)
                } else {
                    throw IllegalStateException("rollback failed at $sensitivePath for $sensitiveUrl")
                }
            }
        }
        val settingsStore = object : me.paxton.yanamix.platform.api.storage.SettingsStore {
            private val values = mutableMapOf(
                "emby.servers" to """{"servers":[{"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby","session":{"sessionId":"a","userId":"u","userName":"U"}}]}""",
            )
            override suspend fun readString(key: String): String? = values[key]
            override suspend fun writeString(key: String, value: String?) {
                if (key == "emby.servers") {
                    throw IllegalStateException("write failed at $sensitivePath for $sensitiveUrl")
                }
                if (value == null) values.remove(key) else values[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) {}
        }
        val repository = newRepository(FakeAuthDatasource(), settingsStore, tokenStore)

        val failure = assertIs<DomainResult.Failure>(repository.logout(ServerId("s1")))
        val error = assertIs<DomainError.ExternalFailure>(failure.error)
        val code = assertIs<me.paxton.yanamix.domain.error.DomainErrorCode.ServerLogoutLocalClearFailed>(error.code)
        assertEquals("IllegalStateException", code.primaryErrorType)
        assertEquals(
            listOf(
                me.paxton.yanamix.domain.error.ServerStorageRollbackFailure(
                    target = me.paxton.yanamix.domain.error.ServerStorageRollbackTarget.Token,
                    errorType = "IllegalStateException",
                ),
                me.paxton.yanamix.domain.error.ServerStorageRollbackFailure(
                    target = me.paxton.yanamix.domain.error.ServerStorageRollbackTarget.ServerRecord,
                    errorType = "IllegalStateException",
                ),
            ),
            code.rollbackFailures,
        )
        assertFalse(code.primaryErrorType.orEmpty().contains("session.db"))
        assertFalse(code.primaryErrorType.orEmpty().contains("synth-sig"))
        code.rollbackFailures.forEach { rollback ->
            assertFalse(rollback.errorType.orEmpty().contains("session.db"))
            assertFalse(rollback.errorType.orEmpty().contains("synth-sig"))
        }
    }

    @Test
    fun loginTokenWriteFailureIncludesCauseAndDoesNotPersistServer() = runTest {
        val tokenStore = MemoryTokenStore(writeFailure = IllegalStateException("credential write denied"))
        val settingsStore = MemorySettingsStore()
        val repository = newRepository(FakeAuthDatasource(), settingsStore, tokenStore)

        val login = repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret"))

        val failure = assertIs<DomainResult.Failure>(login)
        val error = assertIs<DomainError.ExternalFailure>(failure.error)
        assertEquals("Failed to store Emby login token.", error.message)
        assertTrue(error.cause?.contains("credential write denied") == true)
        assertEquals(emptyList(), assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.servers()).value)
    }

    @Test
    fun loginServerRecordWriteFailureRestoresPreviousToken() = runTest {
        val tokenStore = MemoryTokenStore()
        val serverId = RealServerRepository.serverIdFromUrl("https://emby.example.test")
        tokenStore.write(RealServerRepository.tokenKey(serverId), "previous-token")
        val settingsStore = MemorySettingsStore(writeStringFailureKeys = setOf("emby.servers"))
        val repository = newRepository(FakeAuthDatasource(), settingsStore, tokenStore)

        val login = repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret"))

        val failure = assertIs<DomainResult.Failure>(login)
        val error = assertIs<DomainError.ExternalFailure>(failure.error)
        assertEquals("Failed to store Emby server session.", error.message)
        assertTrue(error.cause?.contains("write failed for emby.servers") == true)
        assertEquals("previous-token", tokenStore.read(RealServerRepository.tokenKey(serverId)))
    }

    @Test
    fun loginLastActiveWriteFailureRollsBackServerAndToken() = runTest {
        val tokenStore = MemoryTokenStore()
        val settingsStore = MemorySettingsStore(writeStringFailureKeys = setOf("emby.lastActiveServer"))
        val repository = newRepository(FakeAuthDatasource(), settingsStore, tokenStore)
        val serverId = RealServerRepository.serverIdFromUrl("https://emby.example.test")

        val login = repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret"))

        val failure = assertIs<DomainResult.Failure>(login)
        val error = assertIs<DomainError.ExternalFailure>(failure.error)
        assertEquals("Failed to store active Emby server.", error.message)
        assertTrue(error.cause?.contains("write failed for emby.lastActiveServer") == true)
        assertNull(tokenStore.read(RealServerRepository.tokenKey(serverId)))
        assertEquals(emptyList(), assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.servers()).value)
    }

    @Test
    fun loginWithoutServerNameUsesDatasourceResolvedName() = runTest {
        val tokenStore = MemoryTokenStore()
        val settingsStore = MemorySettingsStore()
        val datasource = FakeAuthDatasource(resolvedServerName = "我的影院")
        val repository = newRepository(datasource, settingsStore, tokenStore)

        val login = repository.login(
            ServerLoginRequest(
                serverUrl = "https://emby.example.test",
                username = "demo",
                password = "secret",
                serverName = null,
            ),
        )

        assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(login)
        val servers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.servers())
        assertEquals("我的影院", servers.value.first().name)
    }

    @Test
    fun loginWithoutServerNameFallsBackToUsernameWhenDatasourceHasNoName() = runTest {
        val tokenStore = MemoryTokenStore()
        val settingsStore = MemorySettingsStore()
        val datasource = FakeAuthDatasource(resolvedServerName = null)
        val repository = newRepository(datasource, settingsStore, tokenStore)

        val login = repository.login(
            ServerLoginRequest(
                serverUrl = "https://emby.example.test",
                username = "demo",
                password = "secret",
                serverName = null,
            ),
        )

        assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(login)
        val servers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.servers())
        assertEquals("demo", servers.value.first().name)
    }

    @Test
    fun deleteServerInvalidatesOnlyTheDeletedServerCacheScope() = runTest {
        val invalidated = mutableListOf<ServerId>()
        val discarded = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = MemorySettingsStore(),
            tokenStore = MemoryTokenStore(),
            invalidateServerCache = { invalidated += it },
            discardPendingOperations = { discarded += it },
        )
        val login = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://delete.example.test", "demo", "secret")),
        )

        assertIs<DomainResult.Success<Unit>>(repository.deleteServer(login.value.server.id))

        assertEquals(listOf(login.value.server.id), invalidated)
        assertEquals(listOf(login.value.server.id), discarded)
    }

    @Test
    fun cacheInvalidationFailureLeavesServerAccountStateUntouched() = runTest {
        val tokenStore = MemoryTokenStore()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = MemorySettingsStore(),
            tokenStore = tokenStore,
            invalidateServerCache = { error("cache invalidation failed") },
        )
        val login = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://retain.example.test", "demo", "secret")),
        )

        val deletion = repository.deleteServer(login.value.server.id)

        val failure = assertIs<DomainResult.Failure>(deletion)
        assertTrue(failure.error.toString().contains("cache invalidation failed"))
        val servers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
            repository.servers(),
        ).value
        assertEquals(listOf(login.value.server.id), servers.map { it.id })
        assertNotNull(tokenStore.read(RealServerRepository.tokenKey(login.value.server.id)))
    }

    @Test
    fun deleteServerClearsServerRecordsAndTokensBeforeCacheInvalidation() = runTest {
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        var tokenDuringCacheInvalidation: String? = "uninitialized"
        var serversJsonDuringCacheInvalidation: String? = "uninitialized"
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            invalidateServerCache = { deletedId ->
                tokenDuringCacheInvalidation = tokenStore.read(RealServerRepository.tokenKey(deletedId))
                serversJsonDuringCacheInvalidation = settingsStore.readString("emby.servers")
            },
        )
        val login = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://ordered-delete.example.test", "demo", "secret")),
        )

        assertIs<DomainResult.Success<Unit>>(repository.deleteServer(login.value.server.id))

        assertNull(tokenDuringCacheInvalidation, "token must be cleared before cache invalidation runs")
        assertFalse(
            serversJsonDuringCacheInvalidation.orEmpty().contains(login.value.server.id.value),
            "server record must be removed before cache invalidation runs",
        )
    }

    @Test
    fun deleteServerQueueDiscardFailureRollsBackServerStorageAndRetryCleansUp() = runTest {
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        var failDiscard = true
        var tokenDuringDiscard: String? = "uninitialized"
        var serversDuringDiscard: String? = "uninitialized"
        val discarded = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            discardPendingOperations = { serverId ->
                tokenDuringDiscard = tokenStore.read(RealServerRepository.tokenKey(serverId))
                serversDuringDiscard = settingsStore.readString("emby.servers")
                if (failDiscard) error("pending queue discard failed")
                discarded += serverId
            },
        )
        val serverA = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://alpha.example.test", "demo-a", "secret")),
        ).value.server
        val serverB = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://beta.example.test", "demo-b", "secret")),
        ).value.server
        assertIs<DomainResult.Success<Unit>>(repository.updateServerPinnedToSidebar(serverA.id, pinned = true))
        assertIs<DomainResult.Success<Unit>>(repository.updateServerPinnedToSidebar(serverB.id, pinned = true))
        assertIs<DomainResult.Success<Unit>>(repository.activateServer(serverA.id))

        val firstDelete = repository.deleteServer(serverA.id)

        val failure = assertIs<DomainResult.Failure>(firstDelete)
        assertIs<DomainError.ExternalFailure>(failure.error)
        assertTrue(failure.error.toString().contains("pending queue discard failed"))
        assertNull(tokenDuringDiscard, "token should already be removed when queue discard is invoked")
        assertFalse(
            serversDuringDiscard.orEmpty().contains(serverA.id.value),
            "server record should already be removed when queue discard is invoked",
        )
        assertTrue(discarded.isEmpty())
        assertEquals(
            listOf(serverA.id, serverB.id),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.map { it.id },
            "rollback must restore serverA while leaving serverB untouched",
        )
        assertEquals(
            listOf(serverA.id, serverB.id),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.sidebarServers(),
            ).value.map { it.id },
        )
        assertEquals(
            serverA.id,
            assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.ServerProfile?>>(
                repository.activeServer(),
            ).value?.id,
        )
        assertEquals("token-1", tokenStore.read(RealServerRepository.tokenKey(serverA.id)))
        assertEquals("token-1", tokenStore.read(RealServerRepository.tokenKey(serverB.id)))

        failDiscard = false
        assertIs<DomainResult.Success<Unit>>(repository.deleteServer(serverA.id))
        assertEquals(listOf(serverA.id), discarded)
        assertEquals(
            listOf(serverB.id),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.map { it.id },
        )
        assertEquals("token-1", tokenStore.read(RealServerRepository.tokenKey(serverB.id)))
    }

    @Test
    fun deleteServerQueueDiscardFailureWithRollbackFailureRetainsPendingCleanupAcrossRetryAndRestart() = runTest {
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        var failDiscard = true
        var failRollbackOnce = true
        val discarded = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            discardPendingOperations = { serverId ->
                if (failDiscard) {
                    // Inject rollback failure on emby.servers so server record remains removed while queue discard fails.
                    if (failRollbackOnce) {
                        failRollbackOnce = false
                        settingsStore.failNextStringWrite("emby.servers")
                    }
                    error("pending queue discard failed")
                }
                discarded += serverId
            },
        )
        val serverA = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://partial-delete.example.test", "demo", "secret")),
        ).value.server
        val serverB = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://untouched.example.test", "demo", "secret")),
        ).value.server

        val firstDelete = repository.deleteServer(serverA.id)
        val firstFailure = assertIs<DomainResult.Failure>(firstDelete)
        assertTrue(firstFailure.error.toString().contains("pending queue discard failed"))
        assertFalse(
            settingsStore.readString("emby.servers").orEmpty().contains(serverA.id.value),
            "serverA record is absent after rollback failure",
        )

        // Retrying while discardPendingOperations still fails must NOT pretend to succeed.
        val secondDelete = repository.deleteServer(serverA.id)
        assertIs<DomainResult.Failure>(secondDelete, "retry must fail while pending queue cleanup still fails")
        assertTrue(discarded.isEmpty())

        // Simulate restart with a fresh repository instance on the same persistent stores.
        failDiscard = false
        val restartedRepository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            discardPendingOperations = { serverId -> discarded += serverId },
        )
        assertIs<DomainResult.Success<Unit>>(restartedRepository.deleteServer(serverA.id))
        assertEquals(listOf(serverA.id), discarded, "restarted retry must complete pending queue discard")
        assertEquals(
            listOf(serverB.id),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                restartedRepository.servers(),
            ).value.map { it.id },
        )
        assertEquals("token-1", tokenStore.read(RealServerRepository.tokenKey(serverB.id)))
    }

    @Test
    fun deleteServerRecordWriteFailureDoesNotDiscardPendingOperations() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        settingsStore.failNextStringWrite("emby.servers")
        val discarded = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            discardPendingOperations = { discarded += it },
        )

        val result = repository.deleteServer(ServerId("s1"))

        assertIs<DomainResult.Failure>(result)
        assertTrue(discarded.isEmpty(), "pending operations must not be discarded before server record removal succeeds")
        assertEquals(
            listOf(ServerId("s1")),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.map { it.id },
        )
    }

    @Test
    fun deleteServerCancelledDuringPendingOperationDiscardCompletesLocalCleanupAndPropagatesCancellation() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val discardStarted = CompletableDeferred<Unit>()
        val continueDiscard = CompletableDeferred<Unit>()
        var discardCompleted = false
        val datasource = FakeAuthDatasource()
        val repository = newRepository(
            datasource = datasource,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            discardPendingOperations = {
                discardStarted.complete(Unit)
                continueDiscard.await()
                discardCompleted = true
            },
        )

        var result: DomainResult<Unit>? = null
        val caller = async { result = repository.deleteServer(ServerId("s1")) }
        discardStarted.await()
        caller.cancel()
        continueDiscard.complete(Unit)
        assertFailsWith<CancellationException> { caller.await() }

        assertNull(result, "cancelled caller must not receive a DomainResult")
        assertTrue(discardCompleted, "pending operation discard inside NonCancellable must finish")
        assertTrue(datasource.logoutCalls.isEmpty(), "remote logout must not run after cancellation")
        assertTrue(
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.isEmpty(),
        )
        assertNull(tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))))
    }

    @Test
    fun deleteServerRethrowsDirectCancellationExceptionFromPendingOperationDiscard() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            discardPendingOperations = { throw CancellationException("discard cancelled directly") },
        )

        assertFailsWith<CancellationException> {
            repository.deleteServer(ServerId("s1"))
        }
        // Direct cancellation before queue discard completes must roll back all mutated state.
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"))
        assertEquals("""{"serverIds":["s1"]}""", settingsStore.readString("emby.sidebarPinnedServers"))
        assertEquals(
            listOf(ServerId("s1")),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.map { it.id },
        )
        assertEquals("token-s1", tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))))
        assertNull(settingsStore.readString(RealServerRepository.pendingDeletedServerCleanupsKey))
    }

    @Test
    fun deleteServerStorageCancellationMidWriteRollsBackAllStateIncludingCleanupMarker() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = object : TokenStore {
            private val delegate = seededTokenStore()
            private var threw = false
            override suspend fun read(key: String): String? = delegate.read(key)
            override suspend fun write(key: String, value: String?) {
                if (!threw && value == null) {
                    threw = true
                    throw CancellationException("token delete cancelled mid-write")
                }
                delegate.write(key, value)
            }
        }
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
        )

        val cancelled = assertFailsWith<CancellationException> {
            repository.deleteServer(ServerId("s1"))
        }
        assertEquals("token delete cancelled mid-write", cancelled.message)
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"), "active server must be rolled back")
        assertEquals("""{"serverIds":["s1"]}""", settingsStore.readString("emby.sidebarPinnedServers"), "pins must be rolled back")
        assertEquals(
            listOf(ServerId("s1")),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.map { it.id },
            "server record must be rolled back",
        )
        assertEquals("token-s1", tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))), "token must remain intact")
        assertNull(settingsStore.readString(RealServerRepository.pendingDeletedServerCleanupsKey), "cleanup marker must be rolled back")
    }

    @Test
    fun deleteServerStorageCancellationDuringRollbackCompletesRemainingStepsIncludingCleanupMarker() = runTest {
        val settingsStore = seededServerStore()
        val primaryFailure = IllegalStateException("token delete failed")
        val tokenStore = object : TokenStore {
            private val delegate = seededTokenStore()
            private var writeCalls = 0
            override suspend fun read(key: String): String? = delegate.read(key)
            override suspend fun write(key: String, value: String?) {
                writeCalls++
                when (writeCalls) {
                    1 -> throw primaryFailure
                    2 -> throw CancellationException("token rollback cancelled")
                    else -> delegate.write(key, value)
                }
            }
        }
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
        )

        val cancelled = assertFailsWith<CancellationException> {
            repository.deleteServer(ServerId("s1"))
        }
        assertEquals("token rollback cancelled", cancelled.message)
        assertTrue(
            cancelled.hasSuppressedMatching { it === primaryFailure },
            "propagated cancellation must retain primary error as suppressed exception",
        )
        // Remaining rollback steps (records, pins, active, cleanup marker) must still have completed.
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"), "active server must be restored")
        assertEquals("""{"serverIds":["s1"]}""", settingsStore.readString("emby.sidebarPinnedServers"), "pins must be restored")
        assertEquals(
            listOf(ServerId("s1")),
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.map { it.id },
            "server record must be restored",
        )
        assertNull(settingsStore.readString(RealServerRepository.pendingDeletedServerCleanupsKey), "cleanup marker must be restored")
    }

    @Test
    fun deleteServerMarkerClearCancellationAfterQueueDiscardDoesNotReviveServer() = runTest {
        val baseSettings = seededServerStore()
        var failMarkerClear = true
        val settingsStore = object : SettingsStore {
            override suspend fun readString(key: String): String? = baseSettings.readString(key)
            override suspend fun writeString(key: String, value: String?) {
                if (key == RealServerRepository.pendingDeletedServerCleanupsKey && value == null && failMarkerClear) {
                    failMarkerClear = false
                    throw CancellationException("marker clear cancelled after queue discard")
                }
                baseSettings.writeString(key, value)
            }
            override suspend fun readBoolean(key: String): Boolean? = baseSettings.readBoolean(key)
            override suspend fun writeBoolean(key: String, value: Boolean?) = baseSettings.writeBoolean(key, value)
        }
        val tokenStore = seededTokenStore()
        var discardCalls = 0
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            discardPendingOperations = { discardCalls++ },
        )

        assertFailsWith<CancellationException> {
            repository.deleteServer(ServerId("s1"))
        }
        assertEquals(1, discardCalls)
        // Queue was already irreversibly discarded: server MUST stay deleted (no fake-complete revival).
        assertTrue(
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.isEmpty(),
            "deleted server must not be revived after queue discard",
        )
        assertNull(tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))))
        assertNotNull(baseSettings.readString(RealServerRepository.pendingDeletedServerCleanupsKey), "marker must remain for idempotent retry")

        // Idempotent retry finishes clearing the marker cleanly.
        assertIs<DomainResult.Success<Unit>>(repository.deleteServer(ServerId("s1")))
        assertNull(baseSettings.readString(RealServerRepository.pendingDeletedServerCleanupsKey))
    }

    @Test
    fun logoutRetainsServerCache() = runTest {
        val invalidated = mutableListOf<ServerId>()
        val discarded = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = MemorySettingsStore(),
            tokenStore = MemoryTokenStore(),
            invalidateServerCache = { invalidated += it },
            discardPendingOperations = { discarded += it },
        )
        val login = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://logout.example.test", "demo", "secret")),
        )

        assertIs<DomainResult.Success<Unit>>(repository.logout(login.value.server.id))

        assertTrue(invalidated.isEmpty())
        assertTrue(discarded.isEmpty())
    }

    // ── 取消契约（ADR-0051 v1.2 §3.2）────────────────────────────────────────────
    // 三个时机：(a) 还没开始改就被取消 ⇒ 什么都不改；(b) 已开始改 ⇒ 改完并补齐必要通知；
    // (c) 已提交但还没返回 ⇒ 通知不丢、调用方拿不到返回值。
    // 每条都用「把返回值赋给外部变量、断言它从未被赋值」来判定调用方是否真的没拿到结果——
    // 只断言 `await()` 抛取消不够：协程自身被取消时它无论如何都会抛，区分不出成功返回。

    @Test
    fun currentUserCancelledDuringRestoreDoesNotPersistOrNotify() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val before = settingsStore.readString("emby.servers")
        val restoreStarted = CompletableDeferred<Unit>()
        val continueRestore = CompletableDeferred<Unit>()
        val updated = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(
                restoredServerVersion = "4.8.11.0",
                restoreStarted = restoreStarted,
                continueRestore = continueRestore,
            ),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = { updated += it },
        )

        var result: DomainResult<me.paxton.yanamix.domain.server.AuthenticatedUser?>? = null
        val caller = async { result = repository.currentUser(ServerId("s1")) }
        restoreStarted.await()
        caller.cancel()
        assertFailsWith<CancellationException> { caller.await() }
        continueRestore.complete(Unit)

        assertNull(result, "被取消的恢复流程不得拿到返回值，也不得被报成 ExternalFailure")
        assertTrue(updated.isEmpty(), "会话钩子不得被调用")
        assertEquals(before, settingsStore.readString("emby.servers"), "不得写入任何记录")
    }

    @Test
    fun currentUserSessionHookCompletesWhenCallerCancelledDuringHook() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val hookStarted = CompletableDeferred<Unit>()
        val hookRelease = CompletableDeferred<Unit>()
        var hookFinished = false
        val repository = newRepository(
            datasource = FakeAuthDatasource(restoredServerVersion = "4.8.11.0"),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = {
                hookStarted.complete(Unit)
                hookRelease.await()
                hookFinished = true
            },
        )

        var result: DomainResult<me.paxton.yanamix.domain.server.AuthenticatedUser?>? = null
        val caller = async { result = repository.currentUser(ServerId("s1")) }
        hookStarted.await()
        caller.cancel()
        hookRelease.complete(Unit)
        assertFailsWith<CancellationException> { caller.await() }

        assertTrue(hookFinished, "钩子必须跑完：它负责解除队列阻塞并启动成员同步")
        assertNull(result, "调用方不得拿到返回值")
    }

    @Test
    fun loginSessionHookCompletesWhenCallerCancelledDuringHook() = runTest {
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        val hookStarted = CompletableDeferred<Unit>()
        val hookRelease = CompletableDeferred<Unit>()
        var hookFinished = false
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = {
                hookStarted.complete(Unit)
                hookRelease.await()
                hookFinished = true
            },
        )

        var result: DomainResult<me.paxton.yanamix.domain.server.AuthenticatedUser>? = null
        val caller = async {
            result = repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret"))
        }
        hookStarted.await()
        caller.cancel()
        hookRelease.complete(Unit)
        assertFailsWith<CancellationException> { caller.await() }

        assertTrue(hookFinished, "登录路径的钩子同样必须跑完")
        assertNull(result, "调用方不得拿到返回值")
        assertEquals(
            "token-1",
            tokenStore.read(RealServerRepository.tokenKey(RealServerRepository.serverIdFromUrl("https://emby.example.test"))),
            "登录结果必须已经持久化（那是不可逆点）",
        )
    }

    @Test
    fun cancellationAfterSessionHookIsRethrownInsteadOfSuccess() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        var callerJob: Job? = null
        val repository = newRepository(
            datasource = FakeAuthDatasource(restoredServerVersion = "4.8.11.0"),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            // 钩子的最后一行取消调用方：会话已经持久化，但调用方不该再拿到 Success 去覆盖共享状态。
            onSessionUpdated = { callerJob?.cancel() },
        )

        var result: DomainResult<me.paxton.yanamix.domain.server.AuthenticatedUser?>? = null
        val caller = async {
            callerJob = currentCoroutineContext()[Job]
            result = repository.currentUser(ServerId("s1"))
        }
        assertFailsWith<CancellationException> { caller.await() }

        assertNull(result, "钩子后立即被取消：不得把 Success 交回调用方")
    }

    @Test
    fun deleteServerCancelledBeforeMutationLeavesEverythingUntouched() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val before = settingsStore.readString("emby.servers")
        val inFlightStarted = CompletableDeferred<Unit>()
        val continueInFlight = CompletableDeferred<Unit>()
        val invalidated = mutableListOf<ServerId>()
        val discarded = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            invalidateServerCache = { invalidated += it },
            invalidateInFlightCache = {
                inFlightStarted.complete(Unit)
                continueInFlight.await()
            },
            discardPendingOperations = { discarded += it },
        )

        var result: DomainResult<Unit>? = null
        val caller = async { result = repository.deleteServer(ServerId("s1")) }
        inFlightStarted.await()
        caller.cancel()
        assertFailsWith<CancellationException> { caller.await() }
        continueInFlight.complete(Unit)

        assertNull(result, "取消不得被报成存储失败")
        assertTrue(invalidated.isEmpty(), "清缓存不得被调用")
        assertTrue(discarded.isEmpty(), "丢弃队列不得被调用")
        assertEquals(before, settingsStore.readString("emby.servers"), "记录不得变化")
        assertEquals("""{"serverIds":["s1"]}""", settingsStore.readString("emby.sidebarPinnedServers"), "pins 不得变化")
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"), "当前服务器不得变化")
        assertEquals("token-s1", tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))), "token 不得变化")
    }

    @Test
    fun deleteServerCancelledDuringCacheInvalidationCompletesLocalDeletion() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val invalidateStarted = CompletableDeferred<Unit>()
        val continueInvalidate = CompletableDeferred<Unit>()
        val discarded = mutableListOf<ServerId>()
        val datasource = FakeAuthDatasource()
        val repository = newRepository(
            datasource = datasource,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            invalidateServerCache = {
                invalidateStarted.complete(Unit)
                continueInvalidate.await()
            },
            discardPendingOperations = { discarded += it },
        )

        var result: DomainResult<Unit>? = null
        val caller = async { result = repository.deleteServer(ServerId("s1")) }
        invalidateStarted.await()
        caller.cancel()
        continueInvalidate.complete(Unit)
        assertFailsWith<CancellationException> { caller.await() }

        assertNull(result, "调用方不得拿到返回值")
        assertEquals(listOf(ServerId("s1")), discarded, "丢弃队列必须完成")
        assertEquals("", settingsStore.readString("emby.lastActiveServer"), "active 必须已清除")
        // pins 走 domain 读回断言，不比对落盘 JSON 文本：`SidebarPinnedServersDto.serverIds` 有默认值，
        // 空列表在 encodeDefaults=false 下被省略，落盘形态是 `{}` 而不是 `{"serverIds":[]}`。
        assertTrue(
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.sidebarServers(),
            ).value.isEmpty(),
            "pins 必须已移除",
        )
        assertTrue(
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.isEmpty(),
            "记录必须已删除",
        )
        assertNull(tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))), "token 必须已清除")
        assertTrue(datasource.logoutCalls.isEmpty(), "远端登出不得发起")
    }

    @Test
    fun deleteServerCancelledDuringRemoteLogoutKeepsLocalDeletion() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val logoutStarted = CompletableDeferred<Unit>()
        val continueLogout = CompletableDeferred<Unit>()
        val discarded = mutableListOf<ServerId>()
        val datasource = FakeAuthDatasource(
            logoutStarted = logoutStarted,
            continueLogout = continueLogout,
        )
        val repository = newRepository(
            datasource = datasource,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            discardPendingOperations = { discarded += it },
        )

        var result: DomainResult<Unit>? = null
        val caller = async { result = repository.deleteServer(ServerId("s1")) }
        logoutStarted.await()
        caller.cancel()
        assertFailsWith<CancellationException> { caller.await() }
        continueLogout.complete(Unit)

        assertNull(result, "调用方不得拿到返回值")
        assertEquals(listOf(ServerId("s1")), discarded, "本地删除必须已完成")
        assertEquals("", settingsStore.readString("emby.lastActiveServer"))
        assertNull(tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))))
        assertEquals(1, datasource.logoutCalls.size, "远端登出已经发起，取消它不撤销已完成的本地删除")
    }

    @Test
    fun loginCancelledMidWriteCompletesLocalCommitAndPropagatesCancellation() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val writeStarted = CompletableDeferred<Unit>()
        val continueWrite = CompletableDeferred<Unit>()
        settingsStore.blockNextStringWrite("emby.servers", writeStarted, continueWrite)
        val updated = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = { updated += it },
        )
        val newServerId = RealServerRepository.serverIdFromUrl("https://emby.example.test")

        var result: DomainResult<me.paxton.yanamix.domain.server.AuthenticatedUser>? = null
        val caller = async {
            result = repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret"))
        }
        writeStarted.await()
        caller.cancel()
        continueWrite.complete(Unit)
        assertFailsWith<CancellationException> { caller.await() }

        assertNull(result, "调用方在本地写入期间被取消后不得收到 Success 或 Failure 返回值")
        assertEquals("token-1", tokenStore.read(RealServerRepository.tokenKey(newServerId)), "token 必须已持久化")
        val servers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
            repository.servers(),
        ).value
        assertTrue(servers.any { it.id == newServerId && it.loggedIn }, "服务器记录与登录态必须一并提交")
        assertEquals(newServerId.value, settingsStore.readString("emby.lastActiveServer"), "当前激活服务器必须一致更新")
        assertEquals(listOf(newServerId), updated, "已提交的登录必须补齐 onSessionUpdated 钩子")
    }

    @Test
    fun loginCancelledDuringPreMutationReadLeavesStorageUntouchedAndPropagatesCancellation() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val beforeRecords = settingsStore.readString("emby.servers")
        val readStarted = CompletableDeferred<Unit>()
        val continueRead = CompletableDeferred<Unit>()
        settingsStore.blockNextStringRead("emby.lastActiveServer", readStarted, continueRead)
        val updated = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = { updated += it },
        )
        val newServerId = RealServerRepository.serverIdFromUrl("https://emby.example.test")

        var result: DomainResult<me.paxton.yanamix.domain.server.AuthenticatedUser>? = null
        val caller = async {
            result = repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret"))
        }
        readStarted.await()
        caller.cancel()
        assertFailsWith<CancellationException> { caller.await() }
        continueRead.complete(Unit)

        assertNull(result, "写前读取被取消不得伪装成 DomainResult.Failure")
        assertTrue(updated.isEmpty(), "未写入任何数据时不得触发 onSessionUpdated")
        assertNull(tokenStore.read(RealServerRepository.tokenKey(newServerId)), "不得写入新 token")
        assertEquals(beforeRecords, settingsStore.readString("emby.servers"), "服务器记录不得变化")
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"), "当前激活服务器不得变化")
    }

    @Test
    fun loginCancelledDuringMidWriteStorageFailureRollsBackAndPropagatesCancellation() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val beforeRecords = settingsStore.readString("emby.servers")
        val writeStarted = CompletableDeferred<Unit>()
        val continueWrite = CompletableDeferred<Unit>()
        settingsStore.blockNextStringWrite("emby.servers", writeStarted, continueWrite)
        settingsStore.failNextStringWrite("emby.servers")
        val updated = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = { updated += it },
        )
        val newServerId = RealServerRepository.serverIdFromUrl("https://emby.example.test")

        var result: DomainResult<me.paxton.yanamix.domain.server.AuthenticatedUser>? = null
        val caller = async {
            result = repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret"))
        }
        writeStarted.await()
        caller.cancel()
        continueWrite.complete(Unit)
        assertFailsWith<CancellationException> { caller.await() }

        assertNull(result, "调用方被取消后不得收到过期 Failure 结果")
        assertTrue(updated.isEmpty(), "回滚后不得触发 onSessionUpdated")
        assertNull(tokenStore.read(RealServerRepository.tokenKey(newServerId)), "失败回滚必须清除已写入的新 token")
        assertEquals(beforeRecords, settingsStore.readString("emby.servers"), "服务器记录必须恢复为写入前状态")
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"), "当前激活服务器必须保持原值")
    }

    @Test
    fun logoutCancelledMidWriteCompletesLocalCleanupAndPropagatesCancellation() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val writeStarted = CompletableDeferred<Unit>()
        val continueWrite = CompletableDeferred<Unit>()
        settingsStore.blockNextStringWrite("emby.servers", writeStarted, continueWrite)
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
        )

        var result: DomainResult<Unit>? = null
        val caller = async { result = repository.logout(ServerId("s1")) }
        writeStarted.await()
        caller.cancel()
        continueWrite.complete(Unit)
        assertFailsWith<CancellationException> { caller.await() }

        assertNull(result, "调用方在登出本地写入期间被取消后不得拿到返回值")
        assertNull(tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))), "token 必须已清除")
        assertFalse(
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.single().loggedIn,
            "服务器记录中的 session 必须同步清除，避免半提交",
        )
    }

    @Test
    fun logoutCancelledDuringRemoteLogoutRemainsCancellableAndLeavesLocalSessionIntact() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val logoutStarted = CompletableDeferred<Unit>()
        val continueLogout = CompletableDeferred<Unit>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(
                logoutStarted = logoutStarted,
                continueLogout = continueLogout,
            ),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
        )

        var result: DomainResult<Unit>? = null
        val caller = async { result = repository.logout(ServerId("s1")) }
        logoutStarted.await()
        caller.cancel()
        assertFailsWith<CancellationException> { caller.await() }
        continueLogout.complete(Unit)

        assertNull(result, "远端登出被取消不得伪装成存储失败")
        assertEquals("token-s1", tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))), "本地 token 不得被清除")
        assertTrue(
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.single().loggedIn,
            "本地会话记录不得被清除",
        )
    }

    @Test
    fun logoutCancelledDuringMidWriteStorageFailureRollsBackAndPropagatesCancellation() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val writeStarted = CompletableDeferred<Unit>()
        val continueWrite = CompletableDeferred<Unit>()
        settingsStore.blockNextStringWrite("emby.servers", writeStarted, continueWrite)
        settingsStore.failNextStringWrite("emby.servers")
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
        )

        var result: DomainResult<Unit>? = null
        val caller = async { result = repository.logout(ServerId("s1")) }
        writeStarted.await()
        caller.cancel()
        continueWrite.complete(Unit)
        assertFailsWith<CancellationException> { caller.await() }

        assertNull(result, "调用方被取消后不得收到过期 Failure 结果")
        assertEquals("token-s1", tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))), "NonCancellable 回滚必须恢复 token")
        assertTrue(
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.single().loggedIn,
            "NonCancellable 回滚必须保持原登录态一致",
        )
    }

    @Test
    fun loginStorageCancellationOnRecordsWriteRollsBackTokenAndPropagatesCancellation() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val beforeRecords = settingsStore.readString("emby.servers")
        settingsStore.queueStringWriteOutcomes("emby.servers", CancellationException("records store cancelled"))
        val updated = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = { updated += it },
        )
        val newServerId = RealServerRepository.serverIdFromUrl("https://emby.example.test")

        assertFailsWith<CancellationException> {
            repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret"))
        }

        assertTrue(updated.isEmpty(), "存储层抛出取消后不得触发 onSessionUpdated")
        assertNull(tokenStore.read(RealServerRepository.tokenKey(newServerId)), "已写入的新 token 必须被回滚清除")
        assertEquals(beforeRecords, settingsStore.readString("emby.servers"), "服务器记录必须保持写入前状态")
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"), "当前激活服务器必须保持原值")
    }

    @Test
    fun loginStorageCancellationOnActiveServerWriteRollsBackTokenAndRecordsAndPropagatesCancellation() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val beforeRecords = settingsStore.readString("emby.servers")
        settingsStore.queueStringWriteOutcomes("emby.lastActiveServer", CancellationException("active server store cancelled"))
        val updated = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = { updated += it },
        )
        val newServerId = RealServerRepository.serverIdFromUrl("https://emby.example.test")

        assertFailsWith<CancellationException> {
            repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret"))
        }

        assertTrue(updated.isEmpty(), "存储层抛出取消后不得触发 onSessionUpdated")
        assertNull(tokenStore.read(RealServerRepository.tokenKey(newServerId)), "已写入的新 token 必须被回滚清除")
        assertEquals(beforeRecords, settingsStore.readString("emby.servers"), "已写入的新服务器记录必须被回滚")
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"), "当前激活服务器必须保持原值")
    }

    @Test
    fun loginStorageCancellationDuringRollbackStillCompletesRemainingRollbackSteps() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val beforeRecords = settingsStore.readString("emby.servers")
        val newServerId = RealServerRepository.serverIdFromUrl("https://emby.example.test")
        // 第 1 次 token 写入成功；第 2 次（回滚阶段）主动抛出 CancellationException。
        tokenStore.queueWriteOutcomes(
            RealServerRepository.tokenKey(newServerId),
            null,
            CancellationException("token rollback cancelled"),
        )
        // activeServer 写入抛普通存储异常，触发 rollbackLoginStorage。
        settingsStore.queueStringWriteOutcomes("emby.lastActiveServer", IllegalStateException("disk full"))
        val updated = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = { updated += it },
        )

        val thrown = assertFailsWith<CancellationException> {
            repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret"))
        }

        assertTrue(
            thrown.hasSuppressedMatching { it is IllegalStateException && it.message == "disk full" },
            "重抛回滚取消时必须保留主存储异常作为 suppressed 诊断信息",
        )
        assertTrue(updated.isEmpty(), "回滚后不得触发 onSessionUpdated")
        assertEquals(beforeRecords, settingsStore.readString("emby.servers"), "token 回滚抛取消后仍必须回滚服务器记录")
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"), "token 回滚抛取消后仍必须回滚当前激活服务器")
    }

    @Test
    fun loginTokenWriteMutatesThenThrowsStorageErrorRestoresExistingToken() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val beforeRecords = settingsStore.readString("emby.servers")
        val tokenKey = RealServerRepository.tokenKey(ServerId("s1"))
        tokenStore.queueWriteOutcomesWithEffects(
            tokenKey,
            QueuedTokenWriteOutcome(
                failure = IllegalStateException("token store flush failed"),
                applyBeforeFailure = true,
            ),
        )
        val updated = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = { updated += it },
        )

        val result = repository.login(ServerLoginRequest("https://one.test", "demo", "secret"))

        val failure = assertIs<DomainResult.Failure>(result)
        val error = assertIs<DomainError.ExternalFailure>(failure.error)
        assertEquals("Failed to store Emby login token.", error.message)
        assertTrue(error.cause?.contains("token store flush failed") == true)
        assertTrue(updated.isEmpty(), "登录失败后不得触发 onSessionUpdated")
        assertEquals("token-s1", tokenStore.read(tokenKey), "首次 token 写入已生效后抛存储错误时必须恢复原凭据")
        assertEquals(beforeRecords, settingsStore.readString("emby.servers"), "服务器记录必须保持写入前状态")
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"), "当前激活服务器必须保持原值")
    }

    @Test
    fun loginTokenWriteMutatesThenThrowsStorageErrorClearsWhenNoPreviousToken() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val beforeRecords = settingsStore.readString("emby.servers")
        val newServerId = RealServerRepository.serverIdFromUrl("https://emby.example.test")
        val newTokenKey = RealServerRepository.tokenKey(newServerId)
        tokenStore.queueWriteOutcomesWithEffects(
            newTokenKey,
            QueuedTokenWriteOutcome(
                failure = IllegalStateException("token store flush failed"),
                applyBeforeFailure = true,
            ),
        )
        val updated = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = { updated += it },
        )

        val result = repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret"))

        val failure = assertIs<DomainResult.Failure>(result)
        val error = assertIs<DomainError.ExternalFailure>(failure.error)
        assertEquals("Failed to store Emby login token.", error.message)
        assertTrue(error.cause?.contains("token store flush failed") == true)
        assertTrue(updated.isEmpty(), "登录失败后不得触发 onSessionUpdated")
        assertNull(tokenStore.read(newTokenKey), "原凭据不存在时，首次 token 写入已生效后抛错必须清除残留新凭据")
        assertEquals(beforeRecords, settingsStore.readString("emby.servers"), "服务器记录必须保持写入前状态")
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"), "当前激活服务器必须保持原值")
    }

    @Test
    fun loginTokenWriteMutatesThenThrowsCancellationRestoresExistingTokenAndPropagatesCancellation() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val beforeRecords = settingsStore.readString("emby.servers")
        val tokenKey = RealServerRepository.tokenKey(ServerId("s1"))
        tokenStore.queueWriteOutcomesWithEffects(
            tokenKey,
            QueuedTokenWriteOutcome(
                failure = CancellationException("token store cancelled after write"),
                applyBeforeFailure = true,
            ),
        )
        val updated = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = { updated += it },
        )

        assertFailsWith<CancellationException> {
            repository.login(ServerLoginRequest("https://one.test", "demo", "secret"))
        }

        assertTrue(updated.isEmpty(), "存储层抛出取消后不得触发 onSessionUpdated")
        assertEquals("token-s1", tokenStore.read(tokenKey), "首次 token 写入已生效后抛取消时必须恢复原凭据")
        assertEquals(beforeRecords, settingsStore.readString("emby.servers"), "服务器记录必须保持写入前状态")
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"), "当前激活服务器必须保持原值")
    }

    @Test
    fun loginTokenWriteMutatesThenThrowsCancellationClearsWhenNoPreviousTokenAndPropagatesCancellation() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val beforeRecords = settingsStore.readString("emby.servers")
        val newServerId = RealServerRepository.serverIdFromUrl("https://emby.example.test")
        val newTokenKey = RealServerRepository.tokenKey(newServerId)
        tokenStore.queueWriteOutcomesWithEffects(
            newTokenKey,
            QueuedTokenWriteOutcome(
                failure = CancellationException("token store cancelled after write"),
                applyBeforeFailure = true,
            ),
        )
        val updated = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = { updated += it },
        )

        assertFailsWith<CancellationException> {
            repository.login(ServerLoginRequest("https://emby.example.test", "demo", "secret"))
        }

        assertTrue(updated.isEmpty(), "存储层抛出取消后不得触发 onSessionUpdated")
        assertNull(tokenStore.read(newTokenKey), "原凭据不存在时，首次 token 写入已生效后抛取消必须清除残留新凭据")
        assertEquals(beforeRecords, settingsStore.readString("emby.servers"), "服务器记录必须保持写入前状态")
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"), "当前激活服务器必须保持原值")
    }

    @Test
    fun loginTokenWriteMutatesThenThrowsStorageErrorReportsRollbackFailure() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val beforeRecords = settingsStore.readString("emby.servers")
        val tokenKey = RealServerRepository.tokenKey(ServerId("s1"))
        tokenStore.queueWriteOutcomesWithEffects(
            tokenKey,
            QueuedTokenWriteOutcome(
                failure = IllegalStateException("token store flush failed"),
                applyBeforeFailure = true,
            ),
            QueuedTokenWriteOutcome(
                failure = IllegalStateException("token rollback denied"),
                applyBeforeFailure = false,
            ),
        )
        val updated = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = { updated += it },
        )

        val result = repository.login(ServerLoginRequest("https://one.test", "demo", "secret"))

        val failure = assertIs<DomainResult.Failure>(result)
        val error = assertIs<DomainError.ExternalFailure>(failure.error)
        assertEquals("Failed to store Emby login token.", error.message)
        assertTrue(error.cause?.contains("token store flush failed") == true)
        assertTrue(
            error.cause?.contains("token rollback failed: IllegalStateException: token rollback denied") == true,
            "回滚失败原因必须保留在外部失败诊断中：${error.cause}",
        )
        assertTrue(updated.isEmpty(), "登录失败后不得触发 onSessionUpdated")
        assertEquals(beforeRecords, settingsStore.readString("emby.servers"), "服务器记录必须保持写入前状态")
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"), "当前激活服务器必须保持原值")
    }

    @Test
    fun loginTokenWriteMutatesThenThrowsCancellationPreservesRollbackFailureAsSuppressed() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val beforeRecords = settingsStore.readString("emby.servers")
        val tokenKey = RealServerRepository.tokenKey(ServerId("s1"))
        tokenStore.queueWriteOutcomesWithEffects(
            tokenKey,
            QueuedTokenWriteOutcome(
                failure = CancellationException("token store cancelled after write"),
                applyBeforeFailure = true,
            ),
            QueuedTokenWriteOutcome(
                failure = IllegalStateException("token rollback denied"),
                applyBeforeFailure = false,
            ),
        )
        val updated = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = { updated += it },
        )

        val thrown = assertFailsWith<CancellationException> {
            repository.login(ServerLoginRequest("https://one.test", "demo", "secret"))
        }

        assertTrue(
            thrown.hasSuppressedMatching { it is IllegalStateException && it.message == "token rollback denied" },
            "重抛取消异常时必须保留 token 回滚失败作为 suppressed 诊断信息",
        )
        assertTrue(updated.isEmpty(), "存储层抛出取消后不得触发 onSessionUpdated")
        assertEquals(beforeRecords, settingsStore.readString("emby.servers"), "服务器记录必须保持写入前状态")
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"), "当前激活服务器必须保持原值")
    }

    @Test
    fun logoutStorageCancellationMidWriteRollsBackTokenAndPropagatesCancellation() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        settingsStore.queueStringWriteOutcomes("emby.servers", CancellationException("records write cancelled"))
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
        )

        assertFailsWith<CancellationException> {
            repository.logout(ServerId("s1"))
        }

        assertEquals("token-s1", tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))), "登出写记录抛取消时必须回滚已清除的 token")
        assertTrue(
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.single().loggedIn,
            "登出回滚后原登录态必须保持一致",
        )
    }

    @Test
    fun logoutStorageCancellationDuringRollbackStillRestoresServerRecords() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val tokenKey = RealServerRepository.tokenKey(ServerId("s1"))
        // 第 1 次清空 token 成功；第 2 次（回滚阶段）主动抛出 CancellationException。
        tokenStore.queueWriteOutcomes(tokenKey, null, CancellationException("token rollback cancelled"))
        // 第 1 次写 emby.servers 抛普通存储异常，触发 rollbackLogoutStorage。
        settingsStore.queueStringWriteOutcomes("emby.servers", IllegalStateException("records write failed"))
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
        )

        val thrown = assertFailsWith<CancellationException> {
            repository.logout(ServerId("s1"))
        }

        assertTrue(
            thrown.hasSuppressedMatching { it is IllegalStateException && it.message == "records write failed" },
            "重抛回滚取消时必须保留主存储异常作为 suppressed 诊断信息",
        )
        assertEquals(
            2,
            settingsStore.stringWriteAttempts.count { it == "emby.servers" },
            "token 回滚抛取消后仍必须继续执行服务器记录回滚写入",
        )
        assertTrue(
            assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                repository.servers(),
            ).value.single().loggedIn,
            "服务器记录必须保持已登录状态",
        )
    }

    @Test
    fun deleteServerStorageCancellationMidWriteRollsBackAllStateAndPropagatesCancellation() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val beforeRecords = settingsStore.readString("emby.servers")
        val beforePins = settingsStore.readString("emby.sidebarPinnedServers")
        val datasource = FakeAuthDatasource()
        tokenStore.queueWriteOutcomes(
            RealServerRepository.tokenKey(ServerId("s1")),
            CancellationException("token delete cancelled"),
        )
        val repository = newRepository(
            datasource = datasource,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
        )

        assertFailsWith<CancellationException> {
            repository.deleteServer(ServerId("s1"))
        }

        assertEquals("token-s1", tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))), "token 必须保持原值")
        assertEquals(beforeRecords, settingsStore.readString("emby.servers"), "已删除的服务器记录必须回滚")
        assertEquals(beforePins, settingsStore.readString("emby.sidebarPinnedServers"), "侧栏钉选记录必须回滚")
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"), "当前激活服务器必须回滚")
        assertTrue(datasource.logoutCalls.isEmpty(), "本地删除未提交时不得发起远端登出")
    }

    @Test
    fun deleteServerStorageCancellationDuringRollbackStillCompletesRemainingRollbackSteps() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val beforeRecords = settingsStore.readString("emby.servers")
        val beforePins = settingsStore.readString("emby.sidebarPinnedServers")
        val datasource = FakeAuthDatasource()
        // 第 1 次删除 token 抛普通异常触发回滚；第 2 次（回滚阶段）主动抛 CancellationException。
        tokenStore.queueWriteOutcomes(
            RealServerRepository.tokenKey(ServerId("s1")),
            IllegalStateException("token delete failed"),
            CancellationException("token rollback cancelled"),
        )
        val repository = newRepository(
            datasource = datasource,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
        )

        val thrown = assertFailsWith<CancellationException> {
            repository.deleteServer(ServerId("s1"))
        }

        assertTrue(
            thrown.hasSuppressedMatching { it is IllegalStateException && it.message == "token delete failed" },
            "重抛回滚取消时必须保留主存储异常作为 suppressed 诊断信息",
        )
        assertEquals(beforeRecords, settingsStore.readString("emby.servers"), "token 回滚抛取消后仍必须恢复服务器记录")
        assertEquals(beforePins, settingsStore.readString("emby.sidebarPinnedServers"), "token 回滚抛取消后仍必须恢复侧栏钉选")
        assertEquals("s1", settingsStore.readString("emby.lastActiveServer"), "token 回滚抛取消后仍必须恢复当前激活服务器")
        assertTrue(datasource.logoutCalls.isEmpty(), "本地删除回滚后不得发起远端登出")
    }

    // 分支 2 第 1 项：两个地址按旧规则得到同一 ID（只保留字母数字）。修复前第二次登录静默覆盖第一台的
    // 记录与 token 键（servers 只剩一台，第一台 baseUrl 被改写）。
    @Test
    fun loginToCollidingUrlKeepsBothServersWithDistinctIds() = runTest {
        val settingsStore = MemorySettingsStore()
        val tokenStore = MemoryTokenStore()
        val repository = newRepository(FakeAuthDatasource(), settingsStore, tokenStore)
        val first = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("http://192.168.1.10:8096", "demo", "secret")),
        ).value.server.id
        val second = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("http://192.168.11.0:8096", "demo", "secret")),
        ).value.server.id

        assertEquals(ServerId("emby-http1921681108096"), first, "已有 ID 规则不变：缓存、队列与选轨以它为键")
        assertNotEquals(first, second)
        val servers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.servers()).value
        assertEquals(
            mapOf(first to "http://192.168.1.10:8096", second to "http://192.168.11.0:8096"),
            servers.associate { it.id to it.baseUrl },
        )
        assertEquals("token-1", tokenStore.read(RealServerRepository.tokenKey(first)))
        assertEquals("token-1", tokenStore.read(RealServerRepository.tokenKey(second)))

        // 重新登录同一地址沿用该服务器自己的 ID（大小写不同的同一地址按旧规则视为同一台），不新增第三台。
        val reLoginSecond = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("HTTP://192.168.11.0:8096/", "demo", "secret")),
        ).value.server.id
        val reLoginFirst = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("http://192.168.1.10:8096", "demo", "secret")),
        ).value.server.id
        assertEquals(second, reLoginSecond)
        assertEquals(first, reLoginFirst)
        assertEquals(2, assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(repository.servers()).value.size)
    }

    // 分支 2 第 6 项：旧版本在认证响应缺 SessionInfo 时把 access token 存成 sessionId，写进了普通设置的
    // `emby.servers`。成功恢复会话（必然写回记录）时清掉它；修复前恢复把同一 sessionId 原样写回。
    @Test
    fun currentUserRestoreRemovesLegacyTokenStoredAsSessionId() = runTest {
        val settingsStore = MemorySettingsStore().apply {
            seedString(
                "emby.servers",
                """{"servers":[{"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby","session":{"sessionId":"secret-token-s1","userId":"u","userName":"U"}}]}""",
            )
        }
        val tokenStore = MemoryTokenStore().apply { seed(RealServerRepository.tokenKey(ServerId("s1")), "secret-token-s1") }
        val repository = newRepository(FakeAuthDatasource(restoredServerVersion = "4.8.11.0"), settingsStore, tokenStore)

        val current = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(
            repository.currentUser(ServerId("s1")),
        ).value

        assertEquals(UserId("u"), current?.profile?.id)
        val stored = settingsStore.readString("emby.servers").orEmpty()
        assertFalse(stored.contains("secret-token-s1"), "token 不得留在普通设置里：$stored")
        assertEquals("secret-token-s1", tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))), "TokenStore 中的 token 不受影响")
        assertFalse(current?.session?.value == "secret-token-s1", "领域会话引用不得携带 token")
    }

    // 分支 2 第 5 项：恢复请求在锁外等待网络期间，同一服务器完成了另一用户的登录（token 与记录已换成 B）。
    // 修复前写回只检查「还有 session」，把恢复前读到的 A 的 sessionId/userId/userName 写到 B 的记录上，
    // 记录变成「A 的身份 + B 的 token」，并再次触发会话钩子。
    @Test
    fun currentUserRestoreDoesNotOverwriteSessionReplacedDuringRestore() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val restoreStarted = CompletableDeferred<Unit>()
        val continueRestore = CompletableDeferred<Unit>()
        val updated = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(
                restoredServerVersion = "4.8.11.0",
                restoreStarted = restoreStarted,
                continueRestore = continueRestore,
            ),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionUpdated = { updated += it },
        )

        val caller = async { repository.currentUser(ServerId("s1")) }
        restoreStarted.await()
        // 交错的登录已持久化：token、记录 session 都换成用户 B（login 的 persistLogin 顺序）。
        tokenStore.write(RealServerRepository.tokenKey(ServerId("s1")), "token-b")
        settingsStore.writeString(
            "emby.servers",
            """{"servers":[{"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby","session":{"sessionId":"b","userId":"user-b","userName":"B"}}]}""",
        )
        continueRestore.complete(Unit)
        val result = caller.await()

        val stored = settingsStore.readString("emby.servers").orEmpty()
        assertTrue(stored.contains("\"userId\":\"user-b\""), "B 的身份不得被旧恢复结果覆盖：$stored")
        assertFalse(stored.contains("\"userId\":\"u\""), "A 的身份不得写回：$stored")
        assertEquals("token-b", tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))))
        assertTrue(updated.isEmpty(), "过期的恢复结果不得触发会话钩子（B 的登录已自行通知）")
        val current = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser?>>(result).value
        assertEquals(UserId("user-b"), current?.profile?.id)
    }

    @Test
    fun logoutInvokesOnSessionClearedAfterLocalCommitWithoutDiscardingQueue() = runTest {
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val cleared = mutableListOf<ServerId>()
        val discarded = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            discardPendingOperations = { discarded += it },
            onSessionCleared = { cleared += it },
        )

        assertIs<DomainResult.Success<Unit>>(repository.logout(ServerId("s1")))
        assertEquals(listOf(ServerId("s1")), cleared)
        assertTrue(discarded.isEmpty(), "Ordinary logout must not discard pending operations")
        assertNull(tokenStore.read(RealServerRepository.tokenKey(ServerId("s1"))))
    }

    @Test
    fun failedLogoutAndDeleteDoNotFireOnSessionIdentityChangedDespiteEarlyInFlightInvalidation() = runTest {
        val serverId = ServerId("s1")
        val backing = seededServerStore()
        val settingsStore = object : SettingsStore by backing {
            override suspend fun writeString(key: String, value: String?) {
                if (key == "emby.servers") error("disk full")
                backing.writeString(key, value)
            }
        }
        val tokenStore = seededTokenStore()
        val inFlightInvalidations = mutableListOf<ServerId>()
        val identityChanges = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            invalidateInFlightCache = { inFlightInvalidations += it },
            onSessionIdentityChanged = { identityChanges += it },
        )

        assertIs<DomainResult.Failure>(repository.logout(serverId))
        assertIs<DomainResult.Failure>(repository.deleteServer(serverId))

        assertEquals(listOf(serverId, serverId), inFlightInvalidations)
        assertTrue(identityChanges.isEmpty(), "Failed logout/delete must not fire onSessionIdentityChanged")
    }

    @Test
    fun loginInvalidatesInFlightCacheOnSameAccountAndCrossAccountBeforeSessionHooks() = runTest {
        val serverId = ServerId("s1")
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val events = mutableListOf<String>()
        var nextUserId = "u"
        var nextToken = "token-same-account-2"
        var authFailure: DatasourceError? = null
        val datasource = object : MediaDatasource by FakeAuthDatasource() {
            override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> {
                authFailure?.let { return DatasourceResult.Failure(it) }
                return DatasourceResult.Success(
                    DatasourceAuthSession(
                        sessionId = "session-$nextToken",
                        serverId = request.serverId,
                        serverUrl = request.serverUrl,
                        user = DatasourceUser(UserId(nextUserId), "User $nextUserId"),
                        authState = DatasourceAuthState.Authenticated,
                        accessToken = nextToken,
                    ),
                )
            }
        }
        val repository = newRepository(
            datasource = datasource,
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            invalidateInFlightCache = { events += "invalidateInFlight:${it.value}" },
            onSessionIdentityChanged = { events += "identityChanged:${it.value}" },
            onSessionUpdated = { events += "sessionUpdated:${it.value}" },
        )

        // 1. Same-account re-login on existing serverId.
        assertIs<DomainResult.Success<*>>(
            repository.login(ServerLoginRequest(serverUrl = "https://one.test", username = "u", password = "pw")),
        )
        assertEquals(
            listOf("invalidateInFlight:s1", "identityChanged:s1", "sessionUpdated:s1"),
            events,
            "Same-account re-login must invalidate in-flight cache before firing session hooks",
        )

        // 2. Cross-account login on the same serverId.
        events.clear()
        nextUserId = "u2"
        nextToken = "token-cross-account-3"
        assertIs<DomainResult.Success<*>>(
            repository.login(ServerLoginRequest(serverUrl = "https://one.test", username = "u2", password = "pw")),
        )
        assertEquals(
            listOf("invalidateInFlight:s1", "identityChanged:s1", "sessionUpdated:s1"),
            events,
            "Cross-account login must invalidate in-flight cache before firing session hooks",
        )

        // 3. Failed login must not invalidate in-flight cache or fire hooks.
        events.clear()
        authFailure = DatasourceError.AuthenticationFailed("bad credentials")
        assertIs<DomainResult.Failure>(
            repository.login(ServerLoginRequest(serverUrl = "https://one.test", username = "u2", password = "wrong")),
        )
        assertTrue(events.isEmpty(), "Failed login must not invalidate in-flight cache: $events")
    }

    @Test
    fun successfulLogoutAndDeleteFireOnSessionIdentityChangedOnceOutsideStorageLock() = runTest {
        val serverId = ServerId("s1")
        val settingsStore = seededServerStore()
        val tokenStore = seededTokenStore()
        val identityChanges = mutableListOf<Pair<ServerId, Boolean>>()
        lateinit var repository: RealServerRepository
        repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionIdentityChanged = { id ->
                // Calling servers() acquires sidebarStorageMutex; succeeds only if notification is outside the lock.
                val servers = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.server.ServerProfile>>>(
                    repository.servers(),
                ).value
                identityChanges += id to (servers.find { it.id == id }?.loggedIn == true)
            },
        )

        assertIs<DomainResult.Success<Unit>>(repository.logout(serverId))
        assertEquals(listOf(serverId to false), identityChanges)

        // Second logout on already-logged-out server should not fire duplicate session identity change.
        assertIs<DomainResult.Success<Unit>>(repository.logout(serverId))
        assertEquals(1, identityChanges.size)

        assertIs<DomainResult.Success<Unit>>(repository.deleteServer(serverId))
        assertEquals(2, identityChanges.size)
        assertEquals(serverId to false, identityChanges[1])
    }

    @Test
    fun failedLoginRollbackDoesNotFireOnSessionIdentityChanged() = runTest {
        val backing = MemorySettingsStore()
        val settingsStore = object : SettingsStore by backing {
            override suspend fun writeString(key: String, value: String?) {
                if (key == "emby.servers") error("disk full")
                backing.writeString(key, value)
            }
        }
        val tokenStore = MemoryTokenStore()
        val identityChanges = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = settingsStore,
            tokenStore = tokenStore,
            onSessionIdentityChanged = { identityChanges += it },
        )

        val result = repository.login(
            ServerLoginRequest(
                serverUrl = "https://one.test",
                username = "demo",
                password = "secret",
            ),
        )
        assertIs<DomainResult.Failure>(result)
        assertTrue(identityChanges.isEmpty(), "Failed login rollback must not fire onSessionIdentityChanged")
    }

    @Test
    fun deleteServerClearsTrackSelectionsWhileLogoutDoesNot() = runTest {
        val clearedTrackSelections = mutableListOf<ServerId>()
        val repository = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = MemorySettingsStore(),
            tokenStore = MemoryTokenStore(),
            clearTrackSelections = { clearedTrackSelections += it },
        )
        val login = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://tracks-lifecycle.example.test", "demo", "secret")),
        )
        val serverId = login.value.server.id

        assertIs<DomainResult.Success<Unit>>(repository.logout(serverId))
        assertTrue(clearedTrackSelections.isEmpty(), "logout must not clear persisted track selections")

        assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            repository.login(ServerLoginRequest("https://tracks-lifecycle.example.test", "demo", "secret")),
        )
        assertIs<DomainResult.Success<Unit>>(repository.deleteServer(serverId))
        assertEquals(listOf(serverId), clearedTrackSelections)
    }

    @Test
    fun pendingCleanupRecoveryOnRetryAndReAddClearsTrackSelections() = runTest {
        val retryServerId = ServerId("s1")
        val retrySettings = MemorySettingsStore().apply {
            seedString(
                RealServerRepository.pendingDeletedServerCleanupsKey,
                """{"serverIds":["s1"],"cleanupTokens":{"s1":"pending-token-1"}}""",
            )
        }
        val retryCleared = mutableListOf<ServerId>()
        val retryRepo = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = retrySettings,
            tokenStore = MemoryTokenStore(),
            clearTrackSelections = { retryCleared += it },
        )

        assertIs<DomainResult.Success<Unit>>(retryRepo.deleteServer(retryServerId))
        assertEquals(listOf(retryServerId), retryCleared)
        assertNull(retrySettings.readString(RealServerRepository.pendingDeletedServerCleanupsKey))

        val reAddUrl = "https://recover-tracks.example.test"
        val expectedServerId = RealServerRepository.serverIdFromUrl(reAddUrl)
        val reAddSettings = MemorySettingsStore().apply {
            seedString(
                RealServerRepository.pendingDeletedServerCleanupsKey,
                """{"serverIds":["${expectedServerId.value}"],"cleanupTokens":{"${expectedServerId.value}":"pending-token-2"}}""",
            )
        }
        val reAddCleared = mutableListOf<ServerId>()
        val reAddRepo = newRepository(
            datasource = FakeAuthDatasource(),
            settingsStore = reAddSettings,
            tokenStore = MemoryTokenStore(),
            clearTrackSelections = { reAddCleared += it },
        )

        val reAdded = assertIs<DomainResult.Success<me.paxton.yanamix.domain.server.AuthenticatedUser>>(
            reAddRepo.login(ServerLoginRequest(reAddUrl, "demo", "secret")),
        )
        assertEquals(expectedServerId, reAdded.value.server.id)
        assertEquals(listOf(expectedServerId), reAddCleared)
        assertNull(reAddSettings.readString(RealServerRepository.pendingDeletedServerCleanupsKey))
    }

    private fun Throwable.hasSuppressedMatching(predicate: (Throwable) -> Boolean): Boolean {
        var current: Throwable? = this
        while (current != null) {
            if (current.suppressedExceptions.any(predicate)) return true
            current = current.cause
        }
        return false
    }

    private fun seededServerStore(): MemorySettingsStore = MemorySettingsStore().apply {
        seedString(
            "emby.servers",
            """{"servers":[{"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby","session":{"sessionId":"a","userId":"u","userName":"U"}}]}""",
        )
        seedString("emby.sidebarPinnedServers", """{"serverIds":["s1"]}""")
        seedString("emby.lastActiveServer", "s1")
    }

    private fun seededTokenStore(): MemoryTokenStore = MemoryTokenStore().apply {
        seed(RealServerRepository.tokenKey(ServerId("s1")), "token-s1")
    }

    private fun TestScope.newRepository(
        datasource: MediaDatasource,
        settingsStore: SettingsStore,
        tokenStore: TokenStore,
        // 清缓存改为 suspend（ADR-0051 v1.2）：它要把整段删除事务搬到 storageContext 上。
        invalidateServerCache: suspend (ServerId) -> Unit = {},
        invalidateInFlightCache: suspend (ServerId) -> Unit = {},
        discardPendingOperations: suspend (ServerId) -> Unit = {},
        onSessionCleared: suspend (ServerId) -> Unit = {},
        onSessionUpdated: suspend (ServerId) -> Unit = {},
        onSessionIdentityChanged: suspend (ServerId) -> Unit = {},
        clearTrackSelections: suspend (ServerId) -> Unit = {},
    ): RealServerRepository = RealServerRepository(
        datasource = datasource,
        settingsStore = settingsStore,
        tokenStore = tokenStore,
        invalidateServerCache = invalidateServerCache,
        invalidateInFlightCache = invalidateInFlightCache,
        discardPendingOperations = discardPendingOperations,
        cpuDispatcher = StandardTestDispatcher(testScheduler),
        onSessionCleared = onSessionCleared,
        onSessionUpdated = onSessionUpdated,
        onSessionIdentityChanged = onSessionIdentityChanged,
        clearTrackSelections = clearTrackSelections,
    )

    private class FakeAuthDatasource(
        private val restoreFailures: Map<String, DatasourceError> = emptyMap(),
        private val logoutFailure: DatasourceError? = null,
        private val resolvedServerName: String? = null,
        private val resolvedServerVersion: String? = null,
        private val restoredServerVersion: String? = null,
        private val logoutStarted: CompletableDeferred<Unit>? = null,
        private val continueLogout: CompletableDeferred<Unit>? = null,
        private val restoreStarted: CompletableDeferred<Unit>? = null,
        private val continueRestore: CompletableDeferred<Unit>? = null,
    ) : MediaDatasource {
        /** 远端登出是否真的发起过——取消用例断言「本地删除完成了，但远端登出没发」。 */
        val logoutCalls = mutableListOf<DatasourceAuthSession>()
        override val identity = DatasourceIdentity(DatasourceId("emby"), DatasourceKind.MediaServer, "Emby")
        override val capabilities = DatasourceCapabilities()

        override suspend fun testConnection(request: DatasourceConnectionRequest): DatasourceResult<Unit> = DatasourceResult.Success(Unit)

        override suspend fun resolveServerName(
            request: me.paxton.yanamix.datasource.api.DatasourceServerNameRequest,
        ): DatasourceResult<String?> = DatasourceResult.Success(resolvedServerName)

        override suspend fun resolveServerInfo(
            request: me.paxton.yanamix.datasource.api.DatasourceServerNameRequest,
        ): DatasourceResult<me.paxton.yanamix.datasource.api.DatasourceServerInfo?> =
            DatasourceResult.Success(
                me.paxton.yanamix.datasource.api.DatasourceServerInfo(
                    serverName = resolvedServerName,
                    version = resolvedServerVersion,
                ),
            )

        val authRequests = mutableListOf<DatasourceAuthRequest>()

        override suspend fun authenticate(request: DatasourceAuthRequest): DatasourceResult<DatasourceAuthSession> {
            authRequests += request
            return DatasourceResult.Success(
                DatasourceAuthSession(
                    sessionId = "session-1",
                    serverId = request.serverId,
                    serverUrl = request.serverUrl,
                    user = DatasourceUser(UserId("user-1"), "Demo"),
                    authState = DatasourceAuthState.Authenticated,
                    accessToken = "token-1",
                ),
            )
        }

        override suspend fun restoreSession(session: DatasourceAuthSession): DatasourceResult<DatasourceAuthSession> {
            restoreStarted?.complete(Unit)
            continueRestore?.await()
            val failure = restoreFailures[session.serverUrl]
            return if (failure == null) {
                DatasourceResult.Success(
                    session.copy(serverInfo = DatasourceServerInfo(version = restoredServerVersion)),
                )
            } else {
                DatasourceResult.Failure(failure)
            }
        }

        override suspend fun logout(session: DatasourceAuthSession): DatasourceResult<Unit> {
            logoutCalls += session
            logoutStarted?.complete(Unit)
            continueLogout?.await()
            return logoutFailure?.let { DatasourceResult.Failure(it) } ?: DatasourceResult.Success(Unit)
        }

        override suspend fun libraries(session: DatasourceAuthSession, query: LibraryQuery): DatasourceResult<List<LibrarySummary>> = unsupported()
        override suspend fun latest(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun browse(session: DatasourceAuthSession, query: MediaQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun genres(session: DatasourceAuthSession, query: GenreQuery): DatasourceResult<List<Genre>> = unsupported()
        override suspend fun search(session: DatasourceAuthSession, query: SearchQuery): DatasourceResult<PagedResult<MediaItem>> = unsupported()
        override suspend fun details(session: DatasourceAuthSession, ref: MediaRef): DatasourceResult<MediaDetail> = unsupported()
        override suspend fun personDetails(
            session: DatasourceAuthSession,
            ref: me.paxton.yanamix.domain.id.PersonRef,
        ): DatasourceResult<me.paxton.yanamix.domain.media.PersonDetail> = unsupported()
        override suspend fun setFavorite(session: DatasourceAuthSession, ref: MediaRef, favorite: Boolean): DatasourceResult<Unit> = unsupported()
        override suspend fun playback(
            session: DatasourceAuthSession,
            request: DatasourcePlaybackRequest,
        ): DatasourceResult<DatasourcePlayback> = unsupported()
        override fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter? = null

        private fun unsupported(): DatasourceResult.Failure = DatasourceResult.Failure(DatasourceError.Unsupported("not needed"))
    }

    private data class QueuedTokenWriteOutcome(
        val failure: Throwable? = null,
        val applyBeforeFailure: Boolean = false,
    )

    private class MemoryTokenStore(
        private val writeFailure: Throwable? = null,
    ) : TokenStore {
        private val values = mutableMapOf<String, String>()
        private val queuedWriteOutcomes = mutableMapOf<String, ArrayDeque<QueuedTokenWriteOutcome>>()
        fun seed(key: String, value: String) {
            values[key] = value
        }
        fun queueWriteOutcomes(key: String, vararg failures: Throwable?) {
            val queue = queuedWriteOutcomes.getOrPut(key) { ArrayDeque() }
            failures.forEach { queue.addLast(QueuedTokenWriteOutcome(failure = it)) }
        }
        fun queueWriteOutcomesWithEffects(key: String, vararg outcomes: QueuedTokenWriteOutcome) {
            val queue = queuedWriteOutcomes.getOrPut(key) { ArrayDeque() }
            outcomes.forEach { queue.addLast(it) }
        }
        override suspend fun read(key: String): String? = values[key]
        override suspend fun write(key: String, value: String?) {
            val queued = queuedWriteOutcomes[key]
            if (queued != null && queued.isNotEmpty()) {
                val outcome = queued.removeFirst()
                if (outcome.failure != null) {
                    if (outcome.applyBeforeFailure) {
                        applyWrite(key, value)
                    }
                    throw outcome.failure
                }
                applyWrite(key, value)
                return
            }
            writeFailure?.let { throw it }
            applyWrite(key, value)
        }
        private fun applyWrite(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }

    private class MemorySettingsStore(
        private val writeStringFailureKeys: Set<String> = emptySet(),
    ) : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        private val blockedStringReads = mutableMapOf<String, Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>>()
        private val blockedStringWrites = mutableMapOf<String, Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>>()
        private val nextStringWriteFailures = mutableSetOf<String>()
        private val queuedStringWriteFailures = mutableMapOf<String, ArrayDeque<Throwable?>>()
        val stringWriteAttempts = mutableListOf<String>()
        fun seedString(key: String, value: String) {
            strings[key] = value
        }
        fun blockNextStringRead(
            key: String,
            started: CompletableDeferred<Unit>,
            proceed: CompletableDeferred<Unit>,
        ) {
            blockedStringReads[key] = started to proceed
        }
        fun blockNextStringWrite(
            key: String,
            started: CompletableDeferred<Unit>,
            proceed: CompletableDeferred<Unit>,
        ) {
            blockedStringWrites[key] = started to proceed
        }
        fun failNextStringWrite(key: String) {
            nextStringWriteFailures += key
        }
        fun queueStringWriteOutcomes(key: String, vararg failures: Throwable?) {
            val queue = queuedStringWriteFailures.getOrPut(key) { ArrayDeque() }
            failures.forEach { queue.addLast(it) }
        }
        override suspend fun readString(key: String): String? {
            blockedStringReads.remove(key)?.let { (started, proceed) ->
                started.complete(Unit)
                proceed.await()
            }
            return strings[key]
        }
        override suspend fun writeString(key: String, value: String?) {
            stringWriteAttempts += key
            blockedStringWrites.remove(key)?.let { (started, proceed) ->
                started.complete(Unit)
                proceed.await()
            }
            val queued = queuedStringWriteFailures[key]
            if (queued != null && queued.isNotEmpty()) {
                queued.removeFirst()?.let { throw it }
            }
            if (nextStringWriteFailures.remove(key) || key in writeStringFailureKeys) {
                error("write failed for $key")
            }
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = booleans[key]
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) booleans.remove(key) else booleans[key] = value
        }
    }
}
