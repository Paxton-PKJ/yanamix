package me.paxton.yanamix.data.server

import java.awt.EventQueue
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceServerInfo
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.server.AuthenticatedUser
import me.paxton.yanamix.domain.server.ServerProfile
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class RealServerRepositoryThreadingTest {
    @Test
    fun legacyConstructorCallsKeepDefaultsAndSessionHooks() = runBlocking {
        val fixture = Fixture(cpu = null)
        try {
            fixture.legacyConstructorCalls().forEach { (form, repository, hasHook) ->
                fixture.events.clear()
                val user = assertIs<DomainResult.Success<AuthenticatedUser?>>(
                    fixture.scope.async { repository.currentUser(ServerId("s1")) }.await(),
                    form,
                ).value
                assertEquals("Restored", user?.profile?.displayName, form)
                assertEquals("Restored", fixture.settings.persistedUserName(), form)
                assertEquals(if (hasHook) listOf("persist", "hook") else listOf("persist"), fixture.events, form)
            }
        } finally {
            fixture.close()
        }
    }

    @Test
    fun malformedRecordsWaitForCpuBeforeReturningStorageFailure() = runBlocking {
        val cpu = PausedCpuDispatcher()
        val fixture = Fixture(cpu, initialRecords = "{")
        try {
            val request = fixture.scope.async { fixture.repository.servers() }
            fixture.marker()
            assertEquals(1, fixture.settings.recordReads)
            assertTrue(request.isActive, "Malformed JSON must wait for CPU before parsing can fail")
            cpu.assertQueued()
            assertEquals(0, fixture.settings.recordWrites)
            cpu.runNext()
            val failure = assertIs<DomainResult.Failure>(request.await())
            assertIs<DomainError.ExternalFailure>(failure.error)
            assertEquals(0, fixture.settings.recordWrites)
            assertEquals(0, fixture.tokenReads)
            assertTrue(fixture.events.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun serversQueuesDecodeAndLeavesEdtAvailable() = runBlocking {
        val cpu = PausedCpuDispatcher()
        val fixture = Fixture(cpu)
        try {
            val request = fixture.scope.async { fixture.repository.servers() }
            fixture.marker()
            assertEquals(1, fixture.settings.recordReads)
            assertTrue(request.isActive, "Real servers() must suspend before decoding")
            cpu.assertQueued()
            assertEquals(0, fixture.settings.recordWrites)
            cpu.runNext()
            val profile = assertIs<DomainResult.Success<List<ServerProfile>>>(request.await()).value.single()
            assertEquals(ServerId("s1"), profile.id)
            assertEquals("One", profile.name)
            assertTrue(profile.pinnedToSidebar)
            assertEquals(listOf("archive"), profile.customTags)
            assertEquals(0, fixture.restores)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun currentUserQueuesBothDecodesAndEncodeBeforePersistenceAndHook() = runBlocking {
        val cpu = PausedCpuDispatcher()
        val fixture = Fixture(cpu)
        try {
            val request = fixture.scope.async { fixture.repository.currentUser(ServerId("s1")) }
            fixture.marker()
            cpu.assertQueued()
            assertEquals(0, fixture.tokenReads)
            assertEquals(0, fixture.restores)
            cpu.runNext()
            fixture.marker()
            cpu.assertQueued()
            assertEquals(1, fixture.tokenReads)
            assertEquals(1, fixture.restores)
            assertEquals(2, fixture.settings.recordReads)
            assertEquals(0, fixture.settings.recordWrites)
            cpu.runNext()
            fixture.marker()
            cpu.assertQueued()
            assertTrue(request.isActive, "Encode must suspend the real restore path")
            assertEquals(InitialRecords, fixture.settings.records)
            assertTrue(fixture.events.isEmpty(), "No persistence or hook before encode")
            cpu.runNext()
            val user = assertIs<DomainResult.Success<AuthenticatedUser?>>(request.await()).value
            assertEquals("Restored", user?.profile?.displayName)
            assertEquals("4.8.test", user?.server?.serverVersion)
            assertEquals(listOf("persist", "hook"), fixture.events)
            assertEquals("Restored", fixture.settings.persistedUserName())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun cancellationWhileDecodeQueuedPropagatesAndReleasesStorageLock() = runBlocking {
        val cpu = PausedCpuDispatcher()
        val fixture = Fixture(cpu)
        try {
            val first = fixture.scope.async { fixture.repository.currentUser(ServerId("s1")) }
            fixture.marker()
            cpu.assertQueued()
            val second = fixture.scope.async { fixture.repository.servers() }
            fixture.marker()
            assertEquals(1, fixture.settings.recordReads, "Mutex covers suspended CPU work")
            val cancellation = CancellationException("cancel queued decode")
            first.cancel(cancellation)
            cpu.runNext()
            assertEquals("cancel queued decode", assertFailsWith<CancellationException> { first.await() }.message)
            fixture.marker()
            cpu.assertQueued()
            cpu.runNext()
            assertIs<DomainResult.Success<List<ServerProfile>>>(second.await())
            assertEquals(0, fixture.tokenReads)
            assertEquals(0, fixture.restores)
            assertTrue(fixture.events.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun cancellationWhileEncodeQueuedDoesNotPersistOrNotifySession() = runBlocking {
        val cpu = PausedCpuDispatcher()
        val fixture = Fixture(cpu)
        try {
            val request = fixture.scope.async { fixture.repository.currentUser(ServerId("s1")) }
            fixture.marker()
            cpu.assertQueued()
            cpu.runNext()
            fixture.marker()
            cpu.assertQueued()
            cpu.runNext()
            fixture.marker()
            cpu.assertQueued()
            request.cancel(CancellationException("cancel queued encode"))
            cpu.runNext()
            assertEquals("cancel queued encode", assertFailsWith<CancellationException> { request.await() }.message)
            assertEquals(InitialRecords, fixture.settings.records)
            assertTrue(fixture.events.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun persistenceFailureAfterEncodeRemainsFailureAndSkipsHook() = runBlocking {
        val cpu = PausedCpuDispatcher()
        val fixture = Fixture(cpu, failWrite = true)
        try {
            val request = fixture.scope.async { fixture.repository.currentUser(ServerId("s1")) }
            repeat(3) {
                fixture.marker()
                cpu.assertQueued()
                cpu.runNext()
            }
            val failure = assertIs<DomainResult.Failure>(request.await())
            assertIs<DomainError.ExternalFailure>(failure.error)
            assertEquals(InitialRecords, fixture.settings.records)
            assertEquals(1, fixture.settings.recordWrites)
            assertTrue(fixture.events.isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun cancellationAfterPersistenceCompletesHookAndDoesNotReturnSuccess() = runBlocking {
        val cpu = PausedCpuDispatcher()
        val hookEntered = CompletableDeferred<Unit>()
        val hookRelease = CompletableDeferred<Unit>()
        val fixture = Fixture(cpu, hook = {
            hookEntered.complete(Unit)
            hookRelease.await()
        })
        try {
            val request = fixture.scope.async { fixture.repository.currentUser(ServerId("s1")) }
            repeat(3) {
                fixture.marker()
                cpu.assertQueued()
                cpu.runNext()
            }
            hookEntered.await()
            assertEquals("Restored", fixture.settings.persistedUserName())
            request.cancel(CancellationException("cancel persisted restore"))
            fixture.marker()
            assertTrue(request.isActive.not())
            assertFalse(request.isCompleted, "NonCancellable hook remains suspended")
            hookRelease.complete(Unit)
            assertFailsWith<CancellationException> { request.await() }
            assertEquals(listOf("persist", "hook"), fixture.events)
        } finally {
            hookRelease.complete(Unit)
            fixture.close()
        }
    }

    @Test
    fun defaultDispatcherRunsRestoreCpuContextsOutsideEdt() = runBlocking {
        val observation = DefaultCpuObservation()
        val fixture = Fixture(cpu = null, observation = observation)
        try {
            val user = assertIs<DomainResult.Success<AuthenticatedUser?>>(
                fixture.scope.async { fixture.repository.currentUser(ServerId("s1")) }.await(),
            ).value
            assertEquals("Restored", user?.profile?.displayName)
            assertEquals(3, observation.entries.get(), "Two decodes and one encode use default CPU context")
            assertEquals(0, observation.edtEntries.get(), "Default CPU contexts never execute on EDT")
            assertEquals(listOf("persist", "hook"), fixture.events)
        } finally {
            fixture.close()
        }
    }

    private class PausedCpuDispatcher : CoroutineDispatcher() {
        // Every queued runnable is an explicit pause signal. Tests inspect it after an EDT
        // marker, so a missing migration fails an assertion instead of hanging on await().
        private val queued = ConcurrentLinkedQueue<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queued.add(block)
        }
        fun assertQueued() = assertEquals(1, queued.size, "Real JSON work must be queued on injected CPU dispatcher")
        fun runNext() {
            assertFalse(EventQueue.isDispatchThread())
            assertNotNull(queued.poll(), "Expected queued JSON work").run()
        }
    }

    private class DefaultCpuObservation :
        AbstractCoroutineContextElement(Key), ThreadContextElement<Unit> {
        companion object Key : CoroutineContext.Key<DefaultCpuObservation>
        val entries = AtomicInteger()
        val edtEntries = AtomicInteger()
        override fun updateThreadContext(context: CoroutineContext) {
            if (context[ContinuationInterceptor] === Dispatchers.Default) {
                entries.incrementAndGet()
                if (EventQueue.isDispatchThread()) edtEntries.incrementAndGet()
            }
        }
        override fun restoreThreadContext(context: CoroutineContext, oldState: Unit) = Unit
    }

    private class Fixture(
        cpu: CoroutineDispatcher?,
        failWrite: Boolean = false,
        observation: CoroutineContext = kotlin.coroutines.EmptyCoroutineContext,
        initialRecords: String = InitialRecords,
        hook: suspend () -> Unit = {},
    ) {
        private val edt = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) = EventQueue.invokeLater(block)
        }
        val scope = CoroutineScope(SupervisorJob() + edt + observation)
        val events = mutableListOf<String>()
        val settings = MemorySettings(events, failWrite, initialRecords)
        var tokenReads = 0
        var restores = 0
        private val tokens = object : TokenStore {
            override suspend fun read(key: String): String {
                assertTrue(EventQueue.isDispatchThread(), "Token store retains caller context")
                assertEquals("emby.token.s1", key)
                tokenReads++
                return "synthetic-token"
            }
            override suspend fun write(key: String, value: String?) = error("Unused token write")
        }
        private val datasource = Proxy.newProxyInstance(
            MediaDatasource::class.java.classLoader,
            arrayOf(MediaDatasource::class.java),
        ) { _, method, arguments ->
            check(method.name == "restoreSession") { "Unexpected datasource call: ${method.name}" }
            assertTrue(EventQueue.isDispatchThread(), "Remote restore retains caller context")
            restores++
            val session = arguments[0] as DatasourceAuthSession
            assertEquals("synthetic-token", session.accessToken)
            DatasourceResult.Success(
                session.copy(
                    sessionId = "restored-session",
                    user = session.user.copy(displayName = "Restored"),
                    serverInfo = DatasourceServerInfo(version = "4.8.test"),
                ),
            )
        } as MediaDatasource
        private val sessionUpdated: suspend (ServerId) -> Unit = {
            assertTrue(EventQueue.isDispatchThread(), "Session hook retains caller context")
            assertEquals("Restored", settings.persistedUserName(), "Persistence precedes hook")
            hook()
            events += "hook"
        }
        val repository = if (cpu == null) {
            // Omit cpuDispatcher to cover the production default.
            RealServerRepository(datasource, settings, tokens, {}, onSessionUpdated = sessionUpdated)
        } else {
            RealServerRepository(datasource, settings, tokens, {}, cpuDispatcher = cpu, onSessionUpdated = sessionUpdated)
        }
        fun legacyConstructorCalls(): List<Triple<String, RealServerRepository, Boolean>> = listOf(
            Triple(
                "four required arguments with original defaults",
                RealServerRepository(datasource, settings, tokens, {}),
                false,
            ),
            Triple(
                "seven positional arguments with session hook",
                RealServerRepository(datasource, settings, tokens, {}, {}, {}, sessionUpdated),
                true,
            ),
            Triple(
                "trailing session hook",
                RealServerRepository(datasource, settings, tokens, {}) { sessionUpdated(it) },
                true,
            ),
            Triple(
                "named session hook",
                RealServerRepository(
                    datasource = datasource,
                    settingsStore = settings,
                    tokenStore = tokens,
                    invalidateServerCache = {},
                    onSessionUpdated = sessionUpdated,
                ),
                true,
            ),
        )
        suspend fun marker() = withContext(edt) {
            assertTrue(EventQueue.isDispatchThread(), "A later UI marker is dispatched while CPU is paused")
        }
        fun close() = scope.cancel()
    }

    private class MemorySettings(
        private val events: MutableList<String>,
        private val failWrite: Boolean,
        initialRecords: String,
    ) : SettingsStore {
        var records: String = initialRecords
        var recordReads = 0
        var recordWrites = 0
        override suspend fun readString(key: String): String? {
            assertTrue(EventQueue.isDispatchThread(), "Settings read retains caller context")
            return when (key) {
                "emby.servers" -> records.also { recordReads++ }
                "emby.sidebarPinnedServers" -> """{"serverIds":["s1"]}"""
                else -> error("Unexpected key: $key")
            }
        }
        override suspend fun writeString(key: String, value: String?) {
            assertTrue(EventQueue.isDispatchThread(), "Settings write retains caller context")
            assertEquals("emby.servers", key)
            recordWrites++
            check(!failWrite) { "synthetic persistence failure" }
            records = assertNotNull(value)
            events += "persist"
        }
        fun persistedUserName(): String = Json.parseToJsonElement(records)
            .jsonObject.getValue("servers").jsonArray.single().jsonObject
            .getValue("session").jsonObject.getValue("userName").jsonPrimitive.content
        override suspend fun readBoolean(key: String): Boolean? = error("Unused")
        override suspend fun writeBoolean(key: String, value: Boolean?) = error("Unused")
    }

    private companion object {
        const val InitialRecords = """{"servers":[{"id":"s1","name":"One","baseUrl":"https://one.test","type":"Emby","customTags":["archive"],"session":{"sessionId":"old","userId":"u1","userName":"Original"}}]}"""
    }
}
