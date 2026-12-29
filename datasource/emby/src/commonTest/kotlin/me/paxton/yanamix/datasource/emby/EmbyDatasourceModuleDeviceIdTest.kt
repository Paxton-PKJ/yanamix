package me.paxton.yanamix.datasource.emby

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.datasource.api.DatasourceConnectionRequest
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.emby.http.embyJson
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.platform.api.storage.SettingsStore
import org.koin.dsl.bind
import org.koin.dsl.koinApplication
import org.koin.dsl.module

/**
 * 分支 2 第 7 项：经生产模块装配发出的请求，`X-Emby-Authorization` 的 DeviceId 必须按安装区分并持久化。
 * 修复前模块默认 `yanamix-device`，所有安装共用同一个 DeviceId（Emby 按 DeviceId 管理设备与 token）。
 */
class EmbyDatasourceModuleDeviceIdTest {
    @Test
    fun closingApplicationClosesItsTransportAfterARealModuleRequest() = runTest {
        var transport: HttpClient? = null
        val app = koinApplication {
            modules(
                module { single<SettingsStore> { MemorySettingsStore() } },
                embyDatasourceModule("1.0.0", createTransport = {
                    HttpClient(MockEngine { respond("{}", HttpStatusCode.OK) }).also { transport = it }
                }),
            )
        }
        try {
            app.koin.get<MediaDatasource>().testConnection(
                DatasourceConnectionRequest(serverId = ServerId("server-1"), serverUrl = "https://example.test"),
            )
            val client = assertNotNull(transport, "The module request must initialize the transport")
            assertTrue(client.coroutineContext[Job]!!.isActive)
            app.close()
            // Before onClose was wired the Ktor client remained active after app.close().
            assertFalse(client.coroutineContext[Job]!!.isActive)
        } finally {
            app.close()
            transport?.close()
        }
    }

    @Test
    fun deviceIdIsPerInstallationAndPersistedAcrossRestarts() = runTest {
        val installA = MemorySettingsStore()
        val firstRun = sentDeviceId(installA)
        val restarted = sentDeviceId(installA)
        val installB = sentDeviceId(MemorySettingsStore())

        assertNotEquals("yanamix-device", firstRun, "不得使用所有安装共用的固定 DeviceId")
        assertTrue(firstRun.isNotBlank())
        assertEquals(firstRun, restarted, "同一安装重启后沿用已持久化的 DeviceId")
        assertNotEquals(firstRun, installB, "不同安装的 DeviceId 不同")
    }

    private suspend fun sentDeviceId(settings: MemorySettingsStore): String {
        val authorizations = mutableListOf<String>()
        val app = koinApplication {
            modules(
                module { single { settings } bind SettingsStore::class },
                embyDatasourceModule(version = "1.0.0", createTransport = { _ ->
                    HttpClient(
                        MockEngine { request ->
                            request.headers["X-Emby-Authorization"]?.let { authorizations += it }
                            respond("{}", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()))
                        },
                    ) {
                        expectSuccess = false
                        install(ContentNegotiation) { json(embyJson) }
                    }
                }),
            )
        }
        try {
            app.koin.get<MediaDatasource>().testConnection(
                DatasourceConnectionRequest(serverId = ServerId("server-1"), serverUrl = "https://example.test"),
            )
        } finally {
            app.close()
        }
        val header = assertNotNull(authorizations.firstOrNull(), "必须经模块装配真实发出请求")
        return assertNotNull(Regex("DeviceId=\"([^\"]*)\"").find(header)?.groupValues?.get(1), header)
    }

    private class MemorySettingsStore : SettingsStore {
        private val values = mutableMapOf<String, String>()
        override suspend fun readString(key: String): String? = values[key]
        override suspend fun writeString(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
        override suspend fun readBoolean(key: String): Boolean? = null
        override suspend fun writeBoolean(key: String, value: Boolean?) = Unit
    }
}
