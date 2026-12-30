package me.paxton.yanamix.data.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.platform.api.storage.CachingTokenStore
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

/**
 * 分支 2 第 6 项：旧版本把 access token 存成 sessionId。共同读取入口把它当作缺失，避免 token 经会话指纹、
 * datasource 会话流向日志上下文；记录里缺 sessionId（新版本在服务器未返回时不写）也必须能读出会话。
 */
class StoredSessionReaderTest {
    @Test
    fun legacyTokenStoredAsSessionIdIsReadAsMissing() = runTest {
        val session = readStoredSession(ServerId("s1"), settings(""""sessionId":"token-s1","""), tokens("token-s1"))

        assertNotNull(session)
        assertNull(session.sessionId)
        assertEquals("token-s1", session.accessToken)
    }

    @Test
    fun recordWithoutSessionIdStillYieldsTheSession() = runTest {
        val session = readStoredSession(ServerId("s1"), settings(""), tokens("token-s1"))

        assertNotNull(session)
        assertNull(session.sessionId)
        assertEquals("u", session.user.id.value)
    }

    @Test
    fun realSessionIdIsKept() = runTest {
        val session = readStoredSession(ServerId("s1"), settings(""""sessionId":"session-a","""), tokens("token-s1"))

        assertEquals("session-a", session?.sessionId)
    }

    @Test
    fun accountSwitchDuringSuspendedTokenReadNeverPairsOldUserWithNewTokenOrNewUserWithOldToken() = runTest {
        val tokenKey = RealServerRepository.tokenKey(ServerId("s1"))
        val capturedOld = CompletableDeferred<Unit>()
        val releaseOld = CompletableDeferred<Unit>()
        var readCalls = 0
        val settings = MutableSettingsStore(
            serverJson(userId = "user-a", userName = "User A", sessionId = "session-a"),
        )
        val backing = SuspendingTokenStore(
            initial = mutableMapOf(tokenKey to "synthetic-token-a"),
            onRead = {
                if (++readCalls == 1) {
                    capturedOld.complete(Unit)
                    releaseOld.await()
                }
            },
        )
        CachingTokenStore(backing).use { caching ->
            val inFlightReader = async(start = CoroutineStart.UNDISPATCHED) {
                readStoredSession(ServerId("s1"), settings, caching)
            }
            capturedOld.await()

            // Complete account switch to user-b while old token read is suspended after capturing old token.
            caching.write(tokenKey, "synthetic-token-b")
            settings.raw = serverJson(userId = "user-b", userName = "User B", sessionId = "session-b")

            releaseOld.complete(Unit)
            val resolved = inFlightReader.await()
            assertNotNull(resolved)
            assertEquals("user-b", resolved.user.id.value)
            assertEquals("session-b", resolved.sessionId)
            assertEquals("synthetic-token-b", resolved.accessToken)
        }
    }

    @Test
    fun logoutDuringSuspendedTokenReadReturnsNullAndNeverReturnsOldToken() = runTest {
        val tokenKey = RealServerRepository.tokenKey(ServerId("s1"))
        val capturedOld = CompletableDeferred<Unit>()
        val releaseOld = CompletableDeferred<Unit>()
        var readCalls = 0
        val settings = MutableSettingsStore(
            serverJson(userId = "user-a", userName = "User A", sessionId = "session-a"),
        )
        val backing = SuspendingTokenStore(
            initial = mutableMapOf(tokenKey to "synthetic-token-a"),
            onRead = {
                if (++readCalls == 1) {
                    capturedOld.complete(Unit)
                    releaseOld.await()
                }
            },
        )
        CachingTokenStore(backing).use { caching ->
            val inFlightReader = async(start = CoroutineStart.UNDISPATCHED) {
                readStoredSession(ServerId("s1"), settings, caching)
            }
            capturedOld.await()

            // Complete logout while old token read is suspended.
            caching.write(tokenKey, null)
            settings.raw = """{"servers":[{"id":"s1","name":"s1","type":"Emby","baseUrl":"https://one.test"}]}"""

            releaseOld.complete(Unit)
            assertNull(inFlightReader.await())
            assertNull(readStoredSession(ServerId("s1"), settings, caching))
        }
    }

    @Test
    fun sharedReaderCancellationAndStoreCloseDuringSuspendedSessionReadAreHandledCleanly() = runTest {
        val tokenKey = RealServerRepository.tokenKey(ServerId("s1"))
        val capturedOld = CompletableDeferred<Unit>()
        val releaseOld = CompletableDeferred<Unit>()
        var readCalls = 0
        val settings = MutableSettingsStore(
            serverJson(userId = "user-a", userName = "User A", sessionId = "session-a"),
        )
        val backing = SuspendingTokenStore(
            initial = mutableMapOf(tokenKey to "synthetic-token-a"),
            onRead = {
                if (++readCalls == 1) {
                    capturedOld.complete(Unit)
                    releaseOld.await()
                }
            },
        )
        val caching = CachingTokenStore(backing)
        val cancelledReader = async(start = CoroutineStart.UNDISPATCHED) {
            readStoredSession(ServerId("s1"), settings, caching)
        }
        val survivingReader = async(start = CoroutineStart.UNDISPATCHED) {
            readStoredSession(ServerId("s1"), settings, caching)
        }
        capturedOld.await()

        cancelledReader.cancel()
        assertFailsWith<CancellationException> { cancelledReader.await() }

        caching.write(tokenKey, "synthetic-token-b")
        settings.raw = serverJson(userId = "user-b", userName = "User B", sessionId = "session-b")
        releaseOld.complete(Unit)

        val surviving = survivingReader.await()
        assertNotNull(surviving)
        assertEquals("user-b", surviving.user.id.value)
        assertEquals("synthetic-token-b", surviving.accessToken)

        caching.close()
        assertFailsWith<CancellationException> {
            readStoredSession(ServerId("s1"), settings, caching)
        }
    }

    private fun serverJson(userId: String, userName: String, sessionId: String): String =
        """{"servers":[{"id":"s1","name":"s1","type":"Emby","baseUrl":"https://one.test","session":{"sessionId":"$sessionId","userId":"$userId","userName":"$userName"}}]}"""

    private class MutableSettingsStore(var raw: String?) : SettingsStore {
        override suspend fun readString(key: String): String? = raw.takeIf { key == "emby.servers" }
        override suspend fun writeString(key: String, value: String?) {
            if (key == "emby.servers") raw = value
        }
        override suspend fun readBoolean(key: String): Boolean? = null
        override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
    }

    private class SuspendingTokenStore(
        val initial: MutableMap<String, String>,
        private val onRead: suspend (String) -> Unit = {},
    ) : TokenStore {
        override suspend fun read(key: String): String? {
            val captured = initial[key]
            onRead(key)
            return captured
        }

        override suspend fun write(key: String, value: String?) {
            if (value == null) initial.remove(key) else initial[key] = value
        }
    }

    private fun settings(sessionIdField: String): SettingsStore = object : SettingsStore {
        val raw = """{"servers":[{"id":"s1","name":"s1","type":"Emby","baseUrl":"https://one.test","session":{$sessionIdField"userId":"u","userName":"U"}}]}"""
        override suspend fun readString(key: String): String? = raw.takeIf { key == "emby.servers" }
        override suspend fun writeString(key: String, value: String?) = Unit
        override suspend fun readBoolean(key: String): Boolean? = null
        override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
    }

    private fun tokens(token: String): TokenStore = object : TokenStore {
        override suspend fun read(key: String): String? = token.takeIf { key == RealServerRepository.tokenKey(ServerId("s1")) }
        override suspend fun write(key: String, value: String?) = Unit
    }
}
