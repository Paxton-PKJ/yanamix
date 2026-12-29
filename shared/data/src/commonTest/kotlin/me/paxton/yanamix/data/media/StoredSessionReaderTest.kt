package me.paxton.yanamix.data.media

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.domain.id.ServerId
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
