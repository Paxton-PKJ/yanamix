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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.fake.FakeServerRepository
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.icon.IconPack
import me.paxton.yanamix.domain.icon.IconPackIcon
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore

class RealIconPackRepositoryTest {
    @Test
    fun cacheBatchLogsOneSummaryWithoutIconUrlsNamesOrPaths() = runTest {
        val logger = RecordingLogger()
        val client = iconPackHttpClient(
            packJson = { packJson("private-first" to firstIconUrl, "private-second" to secondIconUrl) },
            imageBytes = mapOf(firstIconUrl to byteArrayOf(1), secondIconUrl to byteArrayOf(2)),
        )
        try {
            val repository = repository(MemorySettingsStore(), MemoryFileSystem(), client, logger)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            val cached = assertSuccess<IconPack>(
                repository.cacheIcons(pack.id, listOf(firstIconUrl, secondIconUrl, firstIconUrl)),
            )

            assertTrue(cached.icons.all { it.localFilePath.isNotBlank() })
            val entry = logger.entries.single()
            assertEquals(LogLevel.Debug, entry.level)
            assertTrue(entry.message.contains("cache_icons; status=success; requested=2"))
            assertTrue(entry.message.contains("pack_icons=2; cached_icons=2"))
            assertEquals(LogDomain.Image, entry.context?.domain)
            logger.assertPrivate(firstIconUrl, secondIconUrl, "private-first", "private-second", pack.id.value, "/cache")
        } finally {
            client.close()
        }
    }

    @Test
    fun downloadFailureLogsActualHttpStatusWithoutSignedUrl() = runTest {
        val privateUrl = "https://cdn.example.test/private.png?token=secret-token"
        val logger = RecordingLogger()
        val client = HttpClient(MockEngine { request ->
            if (request.url.toString() == rawPackUrl) {
                respond(packJson("private-icon" to privateUrl), headers = headersOf(HttpHeaders.ContentType, "application/json"))
            } else {
                respondError(HttpStatusCode.Forbidden)
            }
        })
        try {
            val repository = repository(MemorySettingsStore(), MemoryFileSystem(), client, logger)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            assertIs<DomainResult.Failure>(repository.cacheIcons(pack.id, listOf(privateUrl)))

            assertEquals(2, logger.entries.size)
            assertTrue(logger.entries.any { it.message.contains("download_icon; status=failed; http_status=403") })
            assertTrue(logger.entries.any { it.message.contains("cache_icons; status=failed") })
            assertTrue(logger.entries.all { it.level == LogLevel.Warning })
            logger.assertPrivate(privateUrl, "secret-token", "private-icon", "/cache")
        } finally {
            client.close()
        }
    }

    @Test
    fun transportFailureKeepsExceptionTypesButDoesNotLogSensitiveMessages() = runTest {
        checkTransportFailure(wrapOriginal = false)
    }

    @Test
    fun sameTypeTransportWrapperDoesNotHideTheUnderlyingCauseType() = runTest {
        checkTransportFailure(wrapOriginal = true)
    }

    private suspend fun checkTransportFailure(wrapOriginal: Boolean) {
        val privateDetail = "https://private.example.test/icon?token=secret-token Z:\\fixture\\private\\cache.png"
        val logger = RecordingLogger()
        val client = HttpClient(MockEngine { request ->
            if (request.url.toString() == rawPackUrl) {
                respond(packJson("first" to firstIconUrl), headers = headersOf(HttpHeaders.ContentType, "application/json"))
            } else {
                val original = IllegalStateException(privateDetail, IllegalArgumentException("secret-cause"))
                throw if (wrapOriginal) IllegalStateException(privateDetail, original) else original
            }
        })
        try {
            val repository = repository(MemorySettingsStore(), MemoryFileSystem(), client, logger)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            val failure = assertIs<DomainResult.Failure>(repository.cacheIcons(pack.id, listOf(firstIconUrl)))

            // Keep the existing error result for the UI; only the log representation changes.
            assertTrue(assertIs<DomainError.ExternalFailure>(failure.error).cause.orEmpty().contains(privateDetail))
            logger.assertPrivate(firstIconUrl, privateDetail, "secret-token", "secret-cause", "Z:\\fixture", "/cache")
            assertTrue(logger.entries.any {
                it.message.contains("download_icon; status=failed; exception_type=IllegalStateException; cause_type=IllegalArgumentException")
            }, "Expected transport and distinct cause types; wrapped=$wrapOriginal")
        } finally {
            client.close()
        }
    }

    @Test
    fun cacheCancellationPropagatesAndIsNotReportedAsFailure() = runTest {
        val logger = RecordingLogger()
        val client = HttpClient(MockEngine { request ->
            if (request.url.toString() == rawPackUrl) {
                respond(packJson("first" to firstIconUrl), headers = headersOf(HttpHeaders.ContentType, "application/json"))
            } else {
                throw CancellationException("private-cancellation-token")
            }
        })
        try {
            val repository = repository(MemorySettingsStore(), MemoryFileSystem(), client, logger)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            assertFailsWith<CancellationException> { repository.cacheIcons(pack.id, listOf(firstIconUrl)) }

            val entry = logger.entries.single()
            assertEquals(LogLevel.Verbose, entry.level)
            assertTrue(entry.message.contains("cache_icons; status=cancelled"))
            logger.assertPrivate(firstIconUrl, "private-cancellation-token")
        } finally {
            client.close()
        }
    }

    @Test
    fun pickFailureLogsResultWithoutServerIdentityOrCachedPath() = runTest {
        val logger = RecordingLogger()
        val client = iconPackHttpClient(packJson = { packJson("private-icon" to firstIconUrl) }, imageBytes = emptyMap())
        try {
            val repository = repository(MemorySettingsStore(), MemoryFileSystem(), client, logger)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            val icon = pack.icons.single().copy(localFilePath = "/private/cache/icon.png")

            val failure = assertIs<DomainResult.Failure>(repository.setServerIcon(ServerId("private-server-token"), icon))

            assertIs<DomainError.NotFound>(failure.error)
            val entry = logger.entries.single()
            assertEquals(LogLevel.Warning, entry.level)
            assertTrue(entry.message.contains("set_server_icon; status=failed; cached=true; error_type=NotFound"))
            logger.assertPrivate("private-server-token", "private-icon", icon.localFilePath, firstIconUrl, pack.id.value)
        } finally {
            client.close()
        }
    }

    @Test
    fun setServerIconMissingIconEmitsIconNotFoundWithRedactedFingerprint() = runTest {
        val logger = RecordingLogger()
        val missingSignedUrl = "https://cdn.example.test/icons/missing.png?X-Amz-Signature=synth-sig-42&token=synth-token-99"
        val client = iconPackHttpClient(packJson = { packJson("present-icon" to firstIconUrl) }, imageBytes = emptyMap())
        try {
            val repository = repository(MemorySettingsStore(), MemoryFileSystem(), client, logger)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            val missingIcon = IconPackIcon(
                packId = pack.id,
                name = "stale-icon",
                remoteUrl = missingSignedUrl,
                localFilePath = "",
            )

            val failure = assertIs<DomainResult.Failure>(repository.setServerIcon(ServerId("server-1"), missingIcon))

            val error = assertIs<DomainError.NotFound>(failure.error)
            val code = assertIs<DomainErrorCode.IconPackIconNotFound>(error.code)
            assertEquals(pack.id.value, code.packId)
            assertTrue(!code.iconFingerprint.isNullOrBlank())
            assertTrue(error.message.contains("icon_hash=${code.iconFingerprint}"))
            assertFalse(error.message.contains("cdn.example.test"))
            assertFalse(error.message.contains("X-Amz-Signature"))
            assertFalse(error.message.contains("synth-token-99"))
            assertFalse(code.iconFingerprint.orEmpty().contains("cdn.example.test"))
            assertFalse(code.iconFingerprint.orEmpty().contains("synth-sig-42"))
            logger.assertPrivate(missingSignedUrl, "synth-sig-42", "synth-token-99", "stale-icon")
        } finally {
            client.close()
        }
    }

    @Test
    fun closingRepositoryKeepsAnInjectedSharedClientUsable() = runTest {
        val client = iconPackHttpClient(packJson = { packJson("first" to firstIconUrl) }, imageBytes = emptyMap())
        try {
            val repository = repository(MemorySettingsStore(), MemoryFileSystem(), client)
            repository.close()
            repository.close()
            assertTrue(client.coroutineContext[Job]!!.isActive)
            assertSuccess<IconPack>(repository.importOrUpdate(githubPackUrl))
        } finally {
            client.close()
        }
    }

    @Test
    fun importGithubFileLinkPersistsPackMetadataThenCachesIconsInRequestedOrder() = runTest {
        val firstIconBytes = byteArrayOf(1, 2, 3)
        val secondIconBytes = byteArrayOf(4, 5, 6)
        val requests = mutableListOf<String>()
        val httpClient = iconPackHttpClient(
            packJson = {
                packJson(
                    "first" to "https://cdn.example.test/first.png",
                    "second" to "https://cdn.example.test/second.png",
                )
            },
            imageBytes = mapOf(
                "https://cdn.example.test/first.png" to firstIconBytes,
                "https://cdn.example.test/second.png" to secondIconBytes,
            ),
            requests = requests,
        )
        val fileSystem = MemoryFileSystem()
        val repository = repository(
            settingsStore = MemorySettingsStore(),
            fileSystem = fileSystem,
            httpClient = httpClient,
        )

        val result = repository.importOrUpdate(githubPackUrl)

        val imported = assertSuccess<IconPack>(result)
        assertEquals("离歌Emby专用", imported.name)
        assertEquals(listOf("first", "second"), imported.icons.map { it.name })
        assertEquals(listOf("", ""), imported.icons.map { it.localFilePath })
        assertEquals(listOf(rawPackUrl), requests)

        val cached = assertSuccess<IconPack>(repository.cacheIcons(imported.id, listOf("https://cdn.example.test/second.png", "https://cdn.example.test/first.png")))

        assertEquals(
            listOf(
                rawPackUrl,
                "https://cdn.example.test/second.png",
                "https://cdn.example.test/first.png",
            ),
            requests,
        )
        val firstCachedIcon = cached.icons.single { it.name == "first" }
        val secondCachedIcon = cached.icons.single { it.name == "second" }
        assertContentEquals(firstIconBytes, fileSystem.readBytes(FileRef(firstCachedIcon.localFilePath)))
        assertContentEquals(secondIconBytes, fileSystem.readBytes(FileRef(secondCachedIcon.localFilePath)))
        val stored = assertSuccess<List<IconPack>>(repository.iconPacks())
        assertEquals(cached.icons.map { it.localFilePath }, stored.single().icons.map { it.localFilePath })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun concurrentCacheBatchesPreservePathsCommittedByBothBatches() = runTest {
        val firstRequestStarted = CompletableDeferred<Unit>()
        val releaseFirstRequest = CompletableDeferred<Unit>()
        val httpClient = HttpClient(
            MockEngine { request ->
                when (val url = request.url.toString()) {
                    rawPackUrl -> respond(
                        content = packJson("first" to firstIconUrl, "second" to secondIconUrl),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    firstIconUrl -> {
                        firstRequestStarted.complete(Unit)
                        releaseFirstRequest.await()
                        respond(
                            content = byteArrayOf(1, 2, 3),
                            headers = headersOf(HttpHeaders.ContentType, "image/png"),
                        )
                    }
                    secondIconUrl -> respond(
                        content = byteArrayOf(4, 5, 6),
                        headers = headersOf(HttpHeaders.ContentType, "image/png"),
                    )
                    else -> error("unexpected request: $url")
                }
            },
        )
        val repository = repository(
            settingsStore = MemorySettingsStore(),
            fileSystem = MemoryFileSystem(),
            httpClient = httpClient,
        )
        val imported = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

        val firstBatch = async { repository.cacheIcons(imported.id, listOf(firstIconUrl)) }
        firstRequestStarted.await()
        val secondBatch = async { repository.cacheIcons(imported.id, listOf(secondIconUrl)) }
        runCurrent()
        releaseFirstRequest.complete(Unit)
        assertSuccess<IconPack>(firstBatch.await())
        assertSuccess<IconPack>(secondBatch.await())

        val stored = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
        assertTrue(stored.icons.single { it.name == "first" }.localFilePath.isNotBlank())
        assertTrue(stored.icons.single { it.name == "second" }.localFilePath.isNotBlank())
    }

    @Test
    fun cacheIconsRollsBackStagedFilesWhenMetadataWriteFails() = runTest {
        val settingsStore = MemorySettingsStore()
        val fileSystem = MemoryFileSystem()
        val logger = RecordingLogger()
        val repository = repository(
            settingsStore = settingsStore,
            fileSystem = fileSystem,
            httpClient = iconPackHttpClient(
                packJson = { packJson("first" to firstIconUrl) },
                imageBytes = mapOf(firstIconUrl to byteArrayOf(1, 2, 3)),
            ),
            logger = logger,
        )
        val imported = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
        settingsStore.failNextStringWrite = true

        val result = repository.cacheIcons(imported.id, listOf(firstIconUrl))

        assertIs<DomainResult.Failure>(result)
        assertTrue(fileSystem.filePaths().isEmpty())
        val stored = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
        assertEquals("", stored.icons.single().localFilePath)
        assertTrue(logger.entries.any {
            it.message.contains("local_storage; status=failed; exception_type=IllegalStateException")
        })
        assertTrue(logger.entries.any { it.message.contains("cache_icons; status=failed") })
        logger.assertPrivate(firstIconUrl, "/cache", "injected settings write failure")
    }

    @Test
    fun deleteRemovesWholePackTreeIncludingOrphanGenerations() = runTest {
        val fileSystem = MemoryFileSystem()
        val repository = repository(
            settingsStore = MemorySettingsStore(),
            fileSystem = fileSystem,
            httpClient = iconPackHttpClient(
                packJson = { packJson("first" to firstIconUrl) },
                imageBytes = mapOf(firstIconUrl to byteArrayOf(1)),
            ),
        )
        val imported = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
        val cached = assertSuccess<IconPack>(repository.cacheIcons(imported.id, listOf(firstIconUrl)))
        val packDirectory = cached.icons.single().localFilePath.substringBeforeLast('/').substringBeforeLast('/')
        val orphan = "$packDirectory/orphan-generation/orphan.png"
        fileSystem.createDirectories(FileRef(orphan.substringBeforeLast('/')))
        fileSystem.writeBytes(FileRef(orphan), byteArrayOf(9))

        val result = repository.delete(imported.id, clearServerIcons = false)

        assertSuccess<Unit>(result)
        assertTrue(assertSuccess<List<IconPack>>(repository.iconPacks()).isEmpty())
        assertTrue(fileSystem.filePaths().none { it == packDirectory || it.startsWith("$packDirectory/") })
        assertEquals(listOf(packDirectory to "/cache/icon-packs"), fileSystem.recursiveDeletes)
    }

    @Test
    fun updateDeletesGenerationThatNextMetadataNoLongerReferences() = runTest {
        var currentPackJson = packJson("first" to firstIconUrl)
        val fileSystem = MemoryFileSystem()
        val repository = repository(
            settingsStore = MemorySettingsStore(),
            fileSystem = fileSystem,
            httpClient = iconPackHttpClient(
                packJson = { currentPackJson },
                imageBytes = mapOf(firstIconUrl to byteArrayOf(1)),
            ),
        )
        val imported = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
        val cached = assertSuccess<IconPack>(repository.cacheIcons(imported.id, listOf(firstIconUrl)))
        val oldPath = cached.icons.single().localFilePath
        val oldGeneration = oldPath.substringBeforeLast('/')
        currentPackJson = packJson("replacement" to replacementIconUrl)

        val updated = assertSuccess<IconPack>(repository.update(imported.id))

        assertEquals(listOf("replacement"), updated.icons.map { it.name })
        assertFalse(fileSystem.exists(FileRef(oldPath)))
        assertEquals(listOf(oldGeneration to "/cache/icon-packs"), fileSystem.recursiveDeletes)
    }

    @Test
    fun updatePreservesGenerationStillReferencedByAnotherIcon() = runTest {
        var currentPackJson = packJson("first" to firstIconUrl, "second" to secondIconUrl)
        val fileSystem = MemoryFileSystem()
        val repository = repository(
            settingsStore = MemorySettingsStore(),
            fileSystem = fileSystem,
            httpClient = iconPackHttpClient(
                packJson = { currentPackJson },
                imageBytes = mapOf(
                    firstIconUrl to byteArrayOf(1),
                    secondIconUrl to byteArrayOf(2),
                ),
            ),
        )
        val imported = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
        val cached = assertSuccess<IconPack>(repository.cacheIcons(imported.id, listOf(firstIconUrl, secondIconUrl)))
        val firstPath = cached.icons.single { it.name == "first" }.localFilePath
        val secondPath = cached.icons.single { it.name == "second" }.localFilePath
        currentPackJson = packJson("first" to firstIconUrl, "second" to replacementIconUrl)

        val updated = assertSuccess<IconPack>(repository.update(imported.id))

        assertEquals(firstPath, updated.icons.single { it.name == "first" }.localFilePath)
        assertEquals("", updated.icons.single { it.name == "second" }.localFilePath)
        assertTrue(fileSystem.exists(FileRef(firstPath)))
        assertTrue(fileSystem.exists(FileRef(secondPath)))
        assertTrue(fileSystem.recursiveDeletes.isEmpty())
    }

    @Test
    fun updateKeepsPackAtItsOriginalPosition() = runTest {
        val fileSystem = MemoryFileSystem()
        val repository = repository(
            settingsStore = MemorySettingsStore(),
            fileSystem = fileSystem,
            httpClient = twoPackHttpClient(),
        )
        val packA = assertSuccess<IconPack>(repository.importOrUpdate(packAUrl))
        assertSuccess<IconPack>(repository.importOrUpdate(packBUrl))

        // 更新第一个包后其位置必须保持不变（R1）。
        repository.update(packA.id)

        val order = assertSuccess<List<IconPack>>(repository.iconPacks()).map { it.sourceUrl }
        assertEquals(listOf(packAUrl, packBUrl), order)
    }

    @Test
    fun reorderPersistsRequestedOrder() = runTest {
        val fileSystem = MemoryFileSystem()
        val repository = repository(
            settingsStore = MemorySettingsStore(),
            fileSystem = fileSystem,
            httpClient = twoPackHttpClient(),
        )
        val packA = assertSuccess<IconPack>(repository.importOrUpdate(packAUrl))
        val packB = assertSuccess<IconPack>(repository.importOrUpdate(packBUrl))

        val reordered = assertSuccess<List<IconPack>>(
            repository.reorder(listOf(packB.id, packA.id)),
        )

        assertEquals(listOf(packBUrl, packAUrl), reordered.map { it.sourceUrl })
        val persisted = assertSuccess<List<IconPack>>(repository.iconPacks()).map { it.sourceUrl }
        assertEquals(listOf(packBUrl, packAUrl), persisted)
    }

    @Test
    fun recursiveDeleteRejectsRootAndEscapedTarget() = runTest {
        val fileSystem = MemoryFileSystem()

        assertFailsWith<IllegalStateException> {
            fileSystem.deleteRecursively(FileRef("/cache/icon-packs"), FileRef("/cache/icon-packs"))
        }
        assertFailsWith<IllegalStateException> {
            fileSystem.deleteRecursively(FileRef("/cache/icon-packs/../outside"), FileRef("/cache/icon-packs"))
        }
    }


    @Test
    fun deleteRejectsPersistedPackIdThatEscapesCacheRootBeforeMetadataChanges() = runTest {
        val settingsStore = MemorySettingsStore().apply {
            setString(
                "iconPacks.v1",
                """{"packs":[{"id":"../outside","sourceUrl":"https://example.test/pack.json","name":"Pack","icons":[]}]}""",
            )
        }
        val repository = repository(
            settingsStore = settingsStore,
            fileSystem = MemoryFileSystem(),
            httpClient = iconPackHttpClient(packJson = { packJson() }, imageBytes = emptyMap()),
        )

        val result = repository.delete(me.paxton.yanamix.domain.icon.IconPackId("../outside"), clearServerIcons = false)

        assertIs<DomainResult.Failure>(result)
        assertEquals(1, assertSuccess<List<IconPack>>(repository.iconPacks()).size)
    }

    @Test
    fun importPropagatesCancellation() = runTest {
        val repository = repository(
            settingsStore = MemorySettingsStore(),
            fileSystem = MemoryFileSystem(),
            httpClient = HttpClient(MockEngine { throw CancellationException("cancelled") }),
        )

        assertFailsWith<CancellationException> {
            repository.importOrUpdate(rawPackUrl)
        }
    }

    private fun repository(
        settingsStore: MemorySettingsStore,
        fileSystem: MemoryFileSystem,
        httpClient: HttpClient,
        logger: AppLogger? = null,
    ): RealIconPackRepository = RealIconPackRepository(
        settingsStore = settingsStore,
        fileSystem = fileSystem,
        serverRepository = FakeServerRepository(),
        httpClient = httpClient,
        logger = logger,
    )

    private fun iconPackHttpClient(
        packJson: () -> String,
        imageBytes: Map<String, ByteArray>,
        requests: MutableList<String>? = null,
    ): HttpClient = HttpClient(
        MockEngine { request ->
            val url = request.url.toString()
            requests?.add(url)
            when {
                url == rawPackUrl -> respond(
                    content = packJson(),
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                url in imageBytes -> respond(
                    content = imageBytes.getValue(url),
                    headers = headersOf(HttpHeaders.ContentType, "image/png"),
                )
                else -> respondError(HttpStatusCode.NotFound)
            }
        },
    )

    private fun twoPackHttpClient(): HttpClient = HttpClient(
        MockEngine { request ->
            when (request.url.toString()) {
                packAUrl, packBUrl -> respond(
                    content = packJson(),
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                else -> respondError(HttpStatusCode.NotFound)
            }
        },
    )

    private fun packJson(vararg icons: Pair<String, String>): String = """
        {
          "name": "离歌Emby专用",
          "description": "测试图标包",
          "icons": [
            ${icons.joinToString(",\n") { (name, url) -> """{"name":"$name","url":"$url"}""" }}
          ]
        }
    """.trimIndent()

    private class RecordingLogger : AppLogger {
        data class Entry(val level: LogLevel, val message: String, val cause: Throwable?, val context: LogContext?)

        val entries = mutableListOf<Entry>()

        override fun log(level: LogLevel, tag: String, message: String, cause: Throwable?, context: LogContext?) {
            assertEquals("RealIconPackRepository", tag)
            entries += Entry(level, message, cause, context)
        }

        fun assertPrivate(vararg secrets: String) {
            assertTrue(entries.isNotEmpty())
            entries.forEach { entry ->
                assertEquals(null, entry.cause)
                val rendered = "${entry.message} ${entry.context}"
                secrets.forEach { secret -> assertFalse(rendered.contains(secret), "Sensitive value appeared in log") }
            }
        }
    }

    private class MemorySettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        var failNextStringWrite: Boolean = false

        override suspend fun readString(key: String): String? = strings[key]

        fun setString(key: String, value: String) {
            strings[key] = value
        }

        override suspend fun writeString(key: String, value: String?) {
            if (failNextStringWrite) {
                failNextStringWrite = false
                error("injected settings write failure")
            }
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
        val recursiveDeletes = mutableListOf<Pair<String, String>>()
        override val directories: AppDirectories = AppDirectories(
            cache = FileRef("/cache"),
            database = FileRef("/database"),
            settings = FileRef("/settings"),
            downloads = FileRef("/downloads"),
            fonts = FileRef("/fonts"),
            logs = FileRef("/logs"),
        )

        override suspend fun exists(file: FileRef): Boolean {
            val path = normalizePath(file.value)
            return path in files || path in createdDirectories
        }

        override suspend fun readBytes(file: FileRef): ByteArray =
            files[normalizePath(file.value)] ?: error("file not found: ${file.value}")

        override suspend fun writeBytes(file: FileRef, bytes: ByteArray) {
            files[normalizePath(file.value)] = bytes
        }

        override suspend fun delete(file: FileRef) {
            val path = normalizePath(file.value)
            files.remove(path)
            createdDirectories.remove(path)
        }

        override suspend fun deleteRecursively(directory: FileRef, allowedRoot: FileRef) {
            val root = normalizePath(allowedRoot.value)
            val target = normalizePath(directory.value)
            check(target != root && target.startsWith("$root/")) {
                "Refusing to recursively delete $target outside $root"
            }
            recursiveDeletes += target to root
            files.keys.filter { it == target || it.startsWith("$target/") }.forEach(files::remove)
            createdDirectories.filter { it == target || it.startsWith("$target/") }
                .forEach(createdDirectories::remove)
        }

        override suspend fun createDirectories(directory: FileRef) {
            createdDirectories += normalizePath(directory.value)
        }

        fun filePaths(): Set<String> = files.keys.toSet()

        private fun normalizePath(path: String): String {
            val segments = mutableListOf<String>()
            path.replace('\\', '/').split('/').forEach { segment ->
                when (segment) {
                    "", "." -> Unit
                    ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
                    else -> segments += segment
                }
            }
            return "/" + segments.joinToString("/")
        }
    }

    private companion object {
        const val githubPackUrl = "https://github.com/owner/repo/blob/main/icons/pack.json"
        const val rawPackUrl = "https://raw.githubusercontent.com/owner/repo/main/icons/pack.json"
        const val firstIconUrl = "https://cdn.example.test/first.png"
        const val secondIconUrl = "https://cdn.example.test/second.png"
        const val replacementIconUrl = "https://cdn.example.test/replacement.png"
        const val packAUrl = "https://raw.githubusercontent.com/owner/repo/main/icons/a.json"
        const val packBUrl = "https://raw.githubusercontent.com/owner/repo/main/icons/b.json"
    }
}

private inline fun <reified T> assertSuccess(result: DomainResult<T>): T =
    assertIs<DomainResult.Success<T>>(result).value
