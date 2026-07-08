package me.paxton.yanamix.data.icon

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.fake.FakeServerRepository
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.storage.SettingsStore

class RealIconPackRepositoryTest {
    @Test
    fun importGithubFileLinkPersistsPackMetadataThenCachesIconsInRequestedOrder() = runTest {
        val firstIconBytes = byteArrayOf(1, 2, 3)
        val secondIconBytes = byteArrayOf(4, 5, 6)
        val requests = mutableListOf<String>()
        val httpClient = HttpClient(
            MockEngine { request ->
                val url = request.url.toString()
                requests += url
                when (url) {
                    "https://raw.githubusercontent.com/owner/repo/main/icons/pack.json" -> respond(
                        content = """
                            {
                              "name": "离歌Emby专用",
                              "description": "测试图标包",
                              "icons": [
                                {
                                  "name": "first",
                                  "url": "https://cdn.example.test/first.png"
                                },
                                {
                                  "name": "second",
                                  "url": "https://cdn.example.test/second.png"
                                }
                              ]
                            }
                        """.trimIndent(),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    "https://cdn.example.test/first.png" -> respond(
                        content = firstIconBytes,
                        headers = headersOf(HttpHeaders.ContentType, "image/png"),
                    )
                    "https://cdn.example.test/second.png" -> respond(
                        content = secondIconBytes,
                        headers = headersOf(HttpHeaders.ContentType, "image/png"),
                    )
                    else -> respondError(HttpStatusCode.NotFound)
                }
            },
        )
        val fileSystem = MemoryFileSystem()
        val repository = RealIconPackRepository(
            settingsStore = MemorySettingsStore(),
            fileSystem = fileSystem,
            serverRepository = FakeServerRepository(),
            httpClient = httpClient,
        )

        val result = repository.importOrUpdate("https://github.com/owner/repo/blob/main/icons/pack.json")

        val imported = assertIs<DomainResult.Success<me.paxton.yanamix.domain.icon.IconPack>>(result).value
        assertEquals("离歌Emby专用", imported.name)
        assertEquals(listOf("first", "second"), imported.icons.map { it.name })
        assertEquals(listOf("", ""), imported.icons.map { it.localFilePath })
        assertEquals(listOf("https://raw.githubusercontent.com/owner/repo/main/icons/pack.json"), requests)

        val cached = assertIs<DomainResult.Success<me.paxton.yanamix.domain.icon.IconPack>>(
            repository.cacheIcons(imported.id, listOf("second", "first")),
        ).value

        assertEquals(
            listOf(
                "https://raw.githubusercontent.com/owner/repo/main/icons/pack.json",
                "https://cdn.example.test/second.png",
                "https://cdn.example.test/first.png",
            ),
            requests,
        )
        val firstCachedIcon = cached.icons.single { it.name == "first" }
        val secondCachedIcon = cached.icons.single { it.name == "second" }
        assertContentEquals(firstIconBytes, fileSystem.readBytes(FileRef(firstCachedIcon.localFilePath)))
        assertContentEquals(secondIconBytes, fileSystem.readBytes(FileRef(secondCachedIcon.localFilePath)))
        val stored = assertIs<DomainResult.Success<List<me.paxton.yanamix.domain.icon.IconPack>>>(
            repository.iconPacks(),
        ).value
        assertEquals(cached.icons.map { it.localFilePath }, stored.single().icons.map { it.localFilePath })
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

    private class MemoryFileSystem : AppFileSystem {
        private val files = mutableMapOf<String, ByteArray>()
        private val createdDirectories = mutableSetOf<String>()
        override val directories: AppDirectories = AppDirectories(
            cache = FileRef("/cache"),
            settings = FileRef("/settings"),
            downloads = FileRef("/downloads"),
            fonts = FileRef("/fonts"),
        )

        override suspend fun exists(file: FileRef): Boolean = file.value in files || file.value in createdDirectories

        override suspend fun readBytes(file: FileRef): ByteArray =
            files[file.value] ?: error("file not found: ${file.value}")

        override suspend fun writeBytes(file: FileRef, bytes: ByteArray) {
            files[file.value] = bytes
        }

        override suspend fun delete(file: FileRef) {
            files.remove(file.value)
            createdDirectories.remove(file.value)
        }

        override suspend fun createDirectories(directory: FileRef) {
            createdDirectories += directory.value
        }
    }
}

