package me.paxton.yanamix.data.playback

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.server.serverSessionConsistencyGuardFor
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.platform.api.storage.SettingsStore

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RealTrackSelectionRepositoryTest {
    private val serverId = ServerId("server-1")
    private val ref = MediaRef(serverId, MediaId("media-1"))

    private val sessionJson = """
        {"servers":[{"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://example.test","session":{"sessionId":"s","userId":"user-1","userName":"Demo"}}]}
    """.trimIndent()

    @Test
    fun setThenGetReturnsPersistedSelection() = runTest {
        val store = MemorySettingsStore()
        store.writeString("emby.servers", sessionJson)
        val repo = RealTrackSelectionRepository(store)

        val selection = UserTrackSelection(audioTrackId = "2", subtitleTrackId = "5")
        assertIs<DomainResult.Success<Unit>>(repo.set(ref, selection))

        val result = assertIs<DomainResult.Success<UserTrackSelection?>>(repo.get(ref))
        assertEquals(selection, result.value)
    }

    @Test
    fun getReturnsNullWhenNoSelectionStored() = runTest {
        val store = MemorySettingsStore()
        store.writeString("emby.servers", sessionJson)
        val repo = RealTrackSelectionRepository(store)

        val result = assertIs<DomainResult.Success<UserTrackSelection?>>(repo.get(ref))
        assertNull(result.value)
    }

    @Test
    fun selectionsAreScopedPerMedia() = runTest {
        val store = MemorySettingsStore()
        store.writeString("emby.servers", sessionJson)
        val repo = RealTrackSelectionRepository(store)
        val other = MediaRef(serverId, MediaId("media-2"))

        repo.set(ref, UserTrackSelection(audioTrackId = "1"))
        repo.set(other, UserTrackSelection(audioTrackId = "9"))

        assertEquals("1", (repo.get(ref) as DomainResult.Success).value?.audioTrackId)
        assertEquals("9", (repo.get(other) as DomainResult.Success).value?.audioTrackId)
    }

    @Test
    fun getWithoutSessionReturnsNullWithoutFabricating() = runTest {
        val store = MemorySettingsStore()
        val repo = RealTrackSelectionRepository(store)

        val result = assertIs<DomainResult.Success<UserTrackSelection?>>(repo.get(ref))
        assertNull(result.value)
    }

    @Test
    fun setWithoutSessionReturnsUnauthorizedFailure() = runTest {
        val store = MemorySettingsStore()
        val repo = RealTrackSelectionRepository(store)

        assertIs<DomainResult.Failure>(repo.set(ref, UserTrackSelection(audioTrackId = "1")))
    }

    @Test
    fun cancellationFromStorageIsRethrownInsteadOfMappedToFailure() = runTest {
        val repo = RealTrackSelectionRepository(CancellingSettingsStore())

        assertFailsWith<CancellationException> { repo.get(ref) }
    }

    @Test
    fun observeEmitsInitialStoredValueThenReEmitsAfterMatchingWrite() = runTest {
        val store = MemorySettingsStore()
        store.writeString("emby.servers", sessionJson)
        val repo = RealTrackSelectionRepository(store)
        repo.set(ref, UserTrackSelection(audioTrackId = "1"))

        val emissions = mutableListOf<UserTrackSelection?>()
        val collector = launch { repo.observe(ref).take(2).toList(emissions) }
        runCurrent()
        // A write for the same ref pushes a fresh read to the observer.
        repo.set(ref, UserTrackSelection(audioTrackId = "2", subtitleTrackId = "5"))
        collector.join()

        assertEquals(
            listOf<UserTrackSelection?>(
                UserTrackSelection(audioTrackId = "1"),
                UserTrackSelection(audioTrackId = "2", subtitleTrackId = "5"),
            ),
            emissions,
        )
    }

    @Test
    fun observeIgnoresWritesForOtherMedia() = runTest {
        val store = MemorySettingsStore()
        store.writeString("emby.servers", sessionJson)
        val repo = RealTrackSelectionRepository(store)
        val other = MediaRef(serverId, MediaId("media-2"))

        val emissions = mutableListOf<UserTrackSelection?>()
        val collector = launch { repo.observe(ref).toList(emissions) }
        runCurrent()
        repo.set(other, UserTrackSelection(audioTrackId = "9"))
        runCurrent()

        // Only the initial (null) emission; the unrelated write does not push to this observer.
        assertEquals(listOf<UserTrackSelection?>(null), emissions)
        collector.cancel()
    }

    @Test
    fun concurrentSetCallsForDifferentMediaPreserveBothSelections() = runTest {
        val backing = mutableMapOf("emby.servers" to sessionJson)
        val firstSelectionReadEntered = CompletableDeferred<Unit>()
        val releaseFirstSelectionRead = CompletableDeferred<Unit>()
        var selectionReads = 0
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? {
                val value = backing[key]
                if (key.startsWith("trackSelection.") && ++selectionReads == 1) {
                    firstSelectionReadEntered.complete(Unit)
                    releaseFirstSelectionRead.await()
                }
                return value
            }
            override suspend fun writeString(key: String, value: String?) {
                if (value == null) backing.remove(key) else backing[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val repo = RealTrackSelectionRepository(store)
        val other = MediaRef(serverId, MediaId("media-2"))

        val first = async { repo.set(ref, UserTrackSelection(audioTrackId = "1")) }
        firstSelectionReadEntered.await()
        val second = async { repo.set(other, UserTrackSelection(audioTrackId = "9")) }
        releaseFirstSelectionRead.complete(Unit)

        assertIs<DomainResult.Success<Unit>>(first.await())
        assertIs<DomainResult.Success<Unit>>(second.await())
        assertEquals("1", (repo.get(ref) as DomainResult.Success).value?.audioTrackId)
        assertEquals("9", (repo.get(other) as DomainResult.Success).value?.audioTrackId)
    }

    @Test
    fun observeSerializesReadsSoSlowInitialReadNeverEmitsAfterNewerWrite() = runTest {
        val backing = mutableMapOf("emby.servers" to sessionJson)
        val firstReadEntered = CompletableDeferred<Unit>()
        val releaseFirstRead = CompletableDeferred<Unit>()
        var suspendNextSelectionRead = false
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? {
                val snapshot = backing[key]
                if (suspendNextSelectionRead && key.startsWith("trackSelection.")) {
                    suspendNextSelectionRead = false
                    firstReadEntered.complete(Unit)
                    releaseFirstRead.await()
                }
                return snapshot
            }
            override suspend fun writeString(key: String, value: String?) {
                if (value == null) backing.remove(key) else backing[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val repo = RealTrackSelectionRepository(store)
        val initial = UserTrackSelection(audioTrackId = "1")
        val updated = UserTrackSelection(audioTrackId = "2", subtitleTrackId = "5")
        assertIs<DomainResult.Success<Unit>>(repo.set(ref, initial))

        suspendNextSelectionRead = true
        val emissions = mutableListOf<UserTrackSelection?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repo.observe(ref).toList(emissions)
        }
        firstReadEntered.await()
        runCurrent()

        assertIs<DomainResult.Success<Unit>>(repo.set(ref, updated))
        runCurrent()
        releaseFirstRead.complete(Unit)
        runCurrent()

        assertEquals(listOf<UserTrackSelection?>(initial, updated), emissions)
        assertEquals(updated, (repo.get(ref) as DomainResult.Success).value)
    }

    @Test
    fun observeConvergesAfterWriteBurstBeyondOldBufferDuringSlowRead() = runTest {
        val backing = mutableMapOf("emby.servers" to sessionJson)
        val slowReadEntered = CompletableDeferred<Unit>()
        val releaseSlowRead = CompletableDeferred<Unit>()
        var suspendNextSelectionRead = false
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? {
                val snapshot = backing[key]
                if (suspendNextSelectionRead && key.startsWith("trackSelection.")) {
                    suspendNextSelectionRead = false
                    slowReadEntered.complete(Unit)
                    releaseSlowRead.await()
                }
                return snapshot
            }
            override suspend fun writeString(key: String, value: String?) {
                if (value == null) backing.remove(key) else backing[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val repo = RealTrackSelectionRepository(store)
        suspendNextSelectionRead = true
        val emissions = mutableListOf<UserTrackSelection?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repo.observe(ref).toList(emissions)
        }
        slowReadEntered.await()
        runCurrent()

        repeat(70) { index ->
            assertIs<DomainResult.Success<Unit>>(repo.set(ref, UserTrackSelection(audioTrackId = "${index + 1}")))
        }
        releaseSlowRead.complete(Unit)
        runCurrent()

        val expected = UserTrackSelection(audioTrackId = "70")
        assertEquals(expected, emissions.last())
        assertEquals(expected, (repo.get(ref) as DomainResult.Success).value)
    }

    @Test
    fun quarantinedSessionReturnsNullOnGetAndUnauthorizedOnSet() = runTest {
        val store = MemorySettingsStore()
        val otherServerId = ServerId("server-2")
        val otherRef = MediaRef(otherServerId, MediaId("media-2"))
        store.writeString(
            "emby.servers",
            """
            {"servers":[
              {"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://one.test","session":{"sessionId":"s1","userId":"user-1","userName":"Demo 1"}},
              {"id":"server-2","name":"server-2","type":"Emby","baseUrl":"https://two.test","session":{"sessionId":"s2","userId":"user-2","userName":"Demo 2"}}
            ]}
            """.trimIndent(),
        )
        val repo = RealTrackSelectionRepository(store)
        val selection = UserTrackSelection(audioTrackId = "2")
        val otherSelection = UserTrackSelection(audioTrackId = "7")
        assertIs<DomainResult.Success<Unit>>(repo.set(ref, selection))
        assertIs<DomainResult.Success<Unit>>(repo.set(otherRef, otherSelection))

        val guard = serverSessionConsistencyGuardFor(store)
        guard.markSessionUnconfirmed(serverId)

        val quarantinedGet = assertIs<DomainResult.Success<UserTrackSelection?>>(repo.get(ref))
        assertNull(quarantinedGet.value)
        val quarantinedSet = assertIs<DomainResult.Failure>(repo.set(ref, UserTrackSelection(audioTrackId = "3")))
        assertIs<DomainError.Unauthorized>(quarantinedSet.error)
        // Other servers remain unaffected while server-1 is quarantined.
        assertEquals(otherSelection, (repo.get(otherRef) as DomainResult.Success).value)

        guard.markSessionConfirmed(serverId)
        assertEquals(selection, (repo.get(ref) as DomainResult.Success).value)
    }

    @Test
    fun readUserIdWaitsForInFlightSessionMutation() = runTest {
        val store = MemorySettingsStore()
        store.writeString("emby.servers", sessionJson)
        val repo = RealTrackSelectionRepository(store)
        val user1Selection = UserTrackSelection(audioTrackId = "1")
        assertIs<DomainResult.Success<Unit>>(repo.set(ref, user1Selection))

        val user2SessionJson = """
            {"servers":[{"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://example.test","session":{"sessionId":"s2","userId":"user-2","userName":"Demo 2"}}]}
        """.trimIndent()
        val user2Selection = UserTrackSelection(audioTrackId = "8")
        store.writeString("trackSelection.server-1.user-2", """{"media-1":{"audioTrackId":"8"}}""")

        val guard = serverSessionConsistencyGuardFor(store)
        val mutationEntered = CompletableDeferred<Unit>()
        val releaseMutation = CompletableDeferred<Unit>()
        val mutation = launch(start = CoroutineStart.UNDISPATCHED) {
            guard.withMutation {
                mutationEntered.complete(Unit)
                releaseMutation.await()
                store.writeString("emby.servers", user2SessionJson)
            }
        }
        mutationEntered.await()

        val reader = async(start = CoroutineStart.UNDISPATCHED) { repo.get(ref) }
        runCurrent()
        assertFalse(reader.isCompleted, "get() must wait while a session mutation is in flight")

        releaseMutation.complete(Unit)
        mutation.join()

        val result = assertIs<DomainResult.Success<UserTrackSelection?>>(reader.await())
        assertEquals(user2Selection, result.value)
    }

    @Test
    fun updatePreservesPreferredSourceIdAndReEmitsToObserver() = runTest {
        val store = MemorySettingsStore()
        store.writeString("emby.servers", sessionJson)
        val repo = RealTrackSelectionRepository(store)
        val initial = UserTrackSelection(
            videoTrackId = "0",
            audioTrackId = "1",
            subtitleTrackId = "4",
            preferredSourceId = "source-2",
        )
        assertIs<DomainResult.Success<Unit>>(repo.set(ref, initial))

        val emissions = mutableListOf<UserTrackSelection?>()
        val collector = launch { repo.observe(ref).take(2).toList(emissions) }
        runCurrent()

        assertIs<DomainResult.Success<Unit>>(
            repo.update(ref) { existing ->
                (existing ?: UserTrackSelection()).copy(
                    videoTrackId = "0",
                    audioTrackId = "2",
                    subtitleTrackId = null,
                )
            },
        )
        collector.join()

        val expected = UserTrackSelection(
            videoTrackId = "0",
            audioTrackId = "2",
            subtitleTrackId = null,
            preferredSourceId = "source-2",
        )
        assertEquals(listOf<UserTrackSelection?>(initial, expected), emissions)
        assertEquals(expected, (repo.get(ref) as DomainResult.Success).value)
    }

    @Test
    fun updatePassesNullWhenNoSelectionExistsYet() = runTest {
        val store = MemorySettingsStore()
        store.writeString("emby.servers", sessionJson)
        val repo = RealTrackSelectionRepository(store)
        var seenExisting: UserTrackSelection? = UserTrackSelection(preferredSourceId = "sentinel")

        assertIs<DomainResult.Success<Unit>>(
            repo.update(ref) { existing ->
                seenExisting = existing
                (existing ?: UserTrackSelection()).copy(audioTrackId = "2", subtitleTrackId = "5")
            },
        )

        assertNull(seenExisting)
        assertEquals(
            UserTrackSelection(audioTrackId = "2", subtitleTrackId = "5", preferredSourceId = null),
            (repo.get(ref) as DomainResult.Success).value,
        )
    }

    @Test
    fun updateWithoutSessionReturnsUnauthorizedWithoutBumpingRevisions() = runTest {
        val store = MemorySettingsStore()
        val repo = RealTrackSelectionRepository(store)

        val emissions = mutableListOf<UserTrackSelection?>()
        val collector = launch { repo.observe(ref).toList(emissions) }
        runCurrent()

        val failure = assertIs<DomainResult.Failure>(
            repo.update(ref) { (it ?: UserTrackSelection()).copy(audioTrackId = "1") },
        )
        assertIs<DomainError.Unauthorized>(failure.error)
        runCurrent()

        assertEquals(listOf<UserTrackSelection?>(null), emissions)
        collector.cancel()
    }

    @Test
    fun updateMapsStorageFailureAndPropagatesCancellationWithoutBumpingRevisions() = runTest {
        val backing = mutableMapOf("emby.servers" to sessionJson)
        var failWrite = false
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? = backing[key]
            override suspend fun writeString(key: String, value: String?) {
                if (failWrite && key.startsWith("trackSelection.")) {
                    throw IllegalStateException("disk full")
                }
                if (value == null) backing.remove(key) else backing[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val repo = RealTrackSelectionRepository(store)
        val initial = UserTrackSelection(preferredSourceId = "source-1")
        assertIs<DomainResult.Success<Unit>>(repo.set(ref, initial))

        val emissions = mutableListOf<UserTrackSelection?>()
        val collector = launch { repo.observe(ref).toList(emissions) }
        runCurrent()

        failWrite = true
        val failure = assertIs<DomainResult.Failure>(
            repo.update(ref) { (it ?: UserTrackSelection()).copy(audioTrackId = "3") },
        )
        assertIs<DomainError.ExternalFailure>(failure.error)
        runCurrent()

        assertEquals(listOf<UserTrackSelection?>(initial), emissions)
        assertEquals(initial, (repo.get(ref) as DomainResult.Success).value)
        collector.cancel()

        val cancellingRepo = RealTrackSelectionRepository(CancellingSettingsStore())
        assertFailsWith<CancellationException> {
            cancellingRepo.update(ref) { (it ?: UserTrackSelection()).copy(audioTrackId = "3") }
        }
    }

    @Test
    fun concurrentUpdateCallsForSameMediaPreserveBothFields() = runTest {
        val backing = mutableMapOf("emby.servers" to sessionJson)
        val firstSelectionReadEntered = CompletableDeferred<Unit>()
        val releaseFirstSelectionRead = CompletableDeferred<Unit>()
        var selectionReads = 0
        val store = object : SettingsStore {
            override suspend fun readString(key: String): String? {
                val value = backing[key]
                if (key.startsWith("trackSelection.") && ++selectionReads == 1) {
                    firstSelectionReadEntered.complete(Unit)
                    releaseFirstSelectionRead.await()
                }
                return value
            }
            override suspend fun writeString(key: String, value: String?) {
                if (value == null) backing.remove(key) else backing[key] = value
            }
            override suspend fun readBoolean(key: String): Boolean? = null
            override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
        }
        val repo = RealTrackSelectionRepository(store)

        val first = async {
            repo.update(ref) { (it ?: UserTrackSelection()).copy(preferredSourceId = "source-2") }
        }
        firstSelectionReadEntered.await()
        val second = async {
            repo.update(ref) { (it ?: UserTrackSelection()).copy(audioTrackId = "3", subtitleTrackId = "7") }
        }
        releaseFirstSelectionRead.complete(Unit)

        assertIs<DomainResult.Success<Unit>>(first.await())
        assertIs<DomainResult.Success<Unit>>(second.await())
        assertEquals(
            UserTrackSelection(
                audioTrackId = "3",
                subtitleTrackId = "7",
                preferredSourceId = "source-2",
            ),
            (repo.get(ref) as DomainResult.Success).value,
        )
    }

    @Test
    fun clearServerDeletesAllIndexedUserKeysAndIndexWithoutTouchingOtherServers() = runTest {
        val store = MemorySettingsStore()
        val otherServerId = ServerId("server-2")
        val otherServerRef = MediaRef(otherServerId, MediaId("media-1"))
        val user1Selection = UserTrackSelection(audioTrackId = "1")
        val user2Selection = UserTrackSelection(audioTrackId = "2")
        val otherServerSelection = UserTrackSelection(audioTrackId = "9")
        val repo = RealTrackSelectionRepository(store)

        store.writeString(
            "emby.servers",
            """
            {"servers":[
              {"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://one.test","session":{"sessionId":"s1","userId":"user-1","userName":"Demo 1"}},
              {"id":"server-2","name":"server-2","type":"Emby","baseUrl":"https://two.test","session":{"sessionId":"s2","userId":"user-1","userName":"Demo 2"}}
            ]}
            """.trimIndent(),
        )
        assertIs<DomainResult.Success<Unit>>(repo.set(ref, user1Selection))
        assertIs<DomainResult.Success<Unit>>(repo.set(otherServerRef, otherServerSelection))

        // Switch server-1 to user-2 and persist a second user's selection.
        store.writeString(
            "emby.servers",
            """
            {"servers":[
              {"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://one.test","session":{"sessionId":"s3","userId":"user-2","userName":"Demo 2"}},
              {"id":"server-2","name":"server-2","type":"Emby","baseUrl":"https://two.test","session":{"sessionId":"s2","userId":"user-1","userName":"Demo 2"}}
            ]}
            """.trimIndent(),
        )
        assertIs<DomainResult.Success<Unit>>(repo.set(ref, user2Selection))

        repo.clearServer(serverId)

        assertNull(store.readString("trackSelection.server-1.user-1"))
        assertNull(store.readString("trackSelection.server-1.user-2"))
        assertNull(store.readString("trackSelectionUsers.server-1"))
        assertNull((repo.get(ref) as DomainResult.Success).value)
        // Other server selections and index remain intact.
        assertEquals(otherServerSelection, (repo.get(otherServerRef) as DomainResult.Success).value)

        // Repeated clearServer calls are idempotent.
        repo.clearServer(serverId)
        assertEquals(otherServerSelection, (repo.get(otherServerRef) as DomainResult.Success).value)
    }

    @Test
    fun clearServerRemovesLegacyPreIndexActiveUserKey() = runTest {
        val store = MemorySettingsStore()
        store.writeString("emby.servers", sessionJson)
        store.writeString("trackSelection.server-1.user-1", """{"media-1":{"audioTrackId":"4"}}""")
        val repo = RealTrackSelectionRepository(store)

        assertEquals(UserTrackSelection(audioTrackId = "4"), (repo.get(ref) as DomainResult.Success).value)

        repo.clearServer(serverId)

        assertNull(store.readString("trackSelection.server-1.user-1"))
        assertNull((repo.get(ref) as DomainResult.Success).value)
    }

    @Test
    fun clearServerCausesActiveObserverToReEmitNull() = runTest {
        val store = MemorySettingsStore()
        store.writeString("emby.servers", sessionJson)
        val repo = RealTrackSelectionRepository(store)
        val initial = UserTrackSelection(audioTrackId = "3")
        assertIs<DomainResult.Success<Unit>>(repo.set(ref, initial))

        val emissions = mutableListOf<UserTrackSelection?>()
        val collector = launch { repo.observe(ref).take(2).toList(emissions) }
        runCurrent()

        repo.clearServer(serverId)
        collector.join()

        assertEquals(listOf<UserTrackSelection?>(initial, null), emissions)
    }

    @Test
    fun onSessionChangedCausesObserveToReEmitOnUserSwitchAndLogoutWithoutAffectingOtherServers() = runTest {
        val store = MemorySettingsStore()
        val otherServerId = ServerId("server-2")
        val otherServerRef = MediaRef(otherServerId, MediaId("media-1"))
        val user1Selection = UserTrackSelection(audioTrackId = "1")
        val user2Selection = UserTrackSelection(audioTrackId = "2")
        val otherServerSelection = UserTrackSelection(audioTrackId = "9")
        val repo = RealTrackSelectionRepository(store)

        val user1ServersJson = """
            {"servers":[
              {"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://one.test","session":{"sessionId":"s1","userId":"user-1","userName":"Demo 1"}},
              {"id":"server-2","name":"server-2","type":"Emby","baseUrl":"https://two.test","session":{"sessionId":"s2","userId":"user-1","userName":"Demo 2"}}
            ]}
        """.trimIndent()
        val user2ServersJson = """
            {"servers":[
              {"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://one.test","session":{"sessionId":"s3","userId":"user-2","userName":"Demo 2"}},
              {"id":"server-2","name":"server-2","type":"Emby","baseUrl":"https://two.test","session":{"sessionId":"s2","userId":"user-1","userName":"Demo 2"}}
            ]}
        """.trimIndent()
        val loggedOutServersJson = """
            {"servers":[
              {"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://one.test","session":null},
              {"id":"server-2","name":"server-2","type":"Emby","baseUrl":"https://two.test","session":{"sessionId":"s2","userId":"user-1","userName":"Demo 2"}}
            ]}
        """.trimIndent()

        store.writeString("emby.servers", user1ServersJson)
        assertIs<DomainResult.Success<Unit>>(repo.set(ref, user1Selection))
        assertIs<DomainResult.Success<Unit>>(repo.set(otherServerRef, otherServerSelection))

        store.writeString("emby.servers", user2ServersJson)
        assertIs<DomainResult.Success<Unit>>(repo.set(ref, user2Selection))

        store.writeString("emby.servers", user1ServersJson)

        val server1Emissions = mutableListOf<UserTrackSelection?>()
        val server2Emissions = mutableListOf<UserTrackSelection?>()
        val collector1 = launch { repo.observe(ref).toList(server1Emissions) }
        val collector2 = launch { repo.observe(otherServerRef).toList(server2Emissions) }
        runCurrent()

        store.writeString("emby.servers", user2ServersJson)
        repo.onSessionChanged(serverId)
        runCurrent()

        store.writeString("emby.servers", loggedOutServersJson)
        repo.onSessionChanged(serverId)
        runCurrent()

        assertEquals(
            listOf<UserTrackSelection?>(user1Selection, user2Selection, null),
            server1Emissions,
        )
        assertEquals(listOf<UserTrackSelection?>(otherServerSelection), server2Emissions)
        collector1.cancel()
        collector2.cancel()
    }

    @Test
    fun clearServerDeletesSelectionsWrittenViaDirectUpdateAndSetWithPreferredSourceIdAndSessionNotifications() = runTest {
        val store = MemorySettingsStore()
        val repo = RealTrackSelectionRepository(store)
        val user1ServersJson = """
            {"servers":[{"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://one.test","session":{"sessionId":"s1","userId":"user-1","userName":"Demo 1"}}]}
        """.trimIndent()
        val user2ServersJson = """
            {"servers":[{"id":"server-1","name":"server-1","type":"Emby","baseUrl":"https://one.test","session":{"sessionId":"s2","userId":"user-2","userName":"Demo 2"}}]}
        """.trimIndent()

        // User 1 persists via set(), then updates tracks via update() while preserving preferredSourceId.
        store.writeString("emby.servers", user1ServersJson)
        assertIs<DomainResult.Success<Unit>>(
            repo.set(ref, UserTrackSelection(audioTrackId = "1", preferredSourceId = "source-u1")),
        )
        assertIs<DomainResult.Success<Unit>>(
            repo.update(ref) { existing ->
                (existing ?: UserTrackSelection()).copy(audioTrackId = "1b", subtitleTrackId = "5")
            },
        )
        val expectedUser1 = UserTrackSelection(
            audioTrackId = "1b",
            subtitleTrackId = "5",
            preferredSourceId = "source-u1",
        )
        assertEquals(expectedUser1, (repo.get(ref) as DomainResult.Success).value)

        // User 2 persists ONLY via direct update() (never calling set()).
        store.writeString("emby.servers", user2ServersJson)
        assertIs<DomainResult.Success<Unit>>(
            repo.update(ref) { existing ->
                (existing ?: UserTrackSelection()).copy(audioTrackId = "2", preferredSourceId = "source-u2")
            },
        )
        val expectedUser2 = UserTrackSelection(
            audioTrackId = "2",
            preferredSourceId = "source-u2",
        )
        assertEquals(expectedUser2, (repo.get(ref) as DomainResult.Success).value)

        val emissions = mutableListOf<UserTrackSelection?>()
        val collector = launch { repo.observe(ref).toList(emissions) }
        runCurrent()
        assertEquals(listOf<UserTrackSelection?>(expectedUser2), emissions)

        // Session switch back to user-1 triggers observer re-emission with preserved preferredSourceId.
        store.writeString("emby.servers", user1ServersJson)
        repo.onSessionChanged(serverId)
        runCurrent()
        assertEquals(listOf<UserTrackSelection?>(expectedUser2, expectedUser1), emissions)

        // Server deletion clears both set()-written (user-1) and direct update()-written (user-2) entries.
        repo.clearServer(serverId)
        runCurrent()
        assertEquals(listOf<UserTrackSelection?>(expectedUser2, expectedUser1, null), emissions)
        collector.cancel()

        assertNull(store.readString("trackSelection.server-1.user-1"))
        assertNull(store.readString("trackSelection.server-1.user-2"))
        assertNull(store.readString("trackSelectionUsers.server-1"))
        assertNull((repo.get(ref) as DomainResult.Success).value)

        store.writeString("emby.servers", user2ServersJson)
        assertNull((repo.get(ref) as DomainResult.Success).value)
    }

    private class MemorySettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        override suspend fun readString(key: String): String? = strings[key]
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) strings.remove(key) else strings[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = booleans[key]
        override suspend fun writeBoolean(key: String, value: Boolean?) {
            if (value == null) booleans.remove(key) else booleans[key] = value
        }
    }

    private class CancellingSettingsStore : SettingsStore {
        override suspend fun readString(key: String): String? = throw CancellationException("test cancellation")
        override suspend fun writeString(key: String, value: String?) = throw CancellationException("test cancellation")
        override suspend fun readBoolean(key: String): Boolean? = null
        override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
    }
}
