package me.paxton.yanamix.data.icon

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import me.paxton.yanamix.data.fake.FakeServerRepository
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.icon.IconPack
import me.paxton.yanamix.domain.icon.IconPackIcon
import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.ServerProfile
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

            // Transport exceptions map to NetworkFailure while preserving the DomainErrorCode and log privacy.
            val error = assertIs<DomainError.NetworkFailure>(failure.error)
            assertTrue(error.cause.orEmpty().contains(privateDetail))
            assertEquals(DomainErrorCode.IconPackIconDownloadFailed(), error.code)
            logger.assertPrivate(firstIconUrl, privateDetail, "secret-token", "secret-cause", "Z:\\fixture", "/cache")
            assertTrue(logger.entries.any {
                it.message.contains("download_icon; status=failed; exception_type=IllegalStateException; cause_type=IllegalArgumentException")
            }, "Expected transport and distinct cause types; wrapped=$wrapOriginal")
        } finally {
            client.close()
        }
    }

    @Test
    fun defaultHttpClientInstallsHttpTimeoutWithExpectedConnectAndSocketTimeouts() = runTest {
        val repository = RealIconPackRepository(
            settingsStore = MemorySettingsStore(),
            fileSystem = MemoryFileSystem(),
            serverRepository = FakeServerRepository(),
        )
        try {
            assertNotNull(repository.httpClient.pluginOrNull(HttpTimeout))
        } finally {
            repository.close()
        }

        var capturedTimeout: HttpTimeoutConfig? = null
        val configuredClient = HttpClient(MockEngine { request ->
            capturedTimeout = request.getCapabilityOrNull(HttpTimeoutCapability)
            respond(byteArrayOf(1), HttpStatusCode.OK)
        }) {
            with(RealIconPackRepository) {
                configureDefaultHttpClient()
            }
        }
        try {
            assertNotNull(configuredClient.pluginOrNull(HttpTimeout))
            configuredClient.get(firstIconUrl)
            val timeout = assertNotNull(capturedTimeout)
            assertEquals(RealIconPackRepository.DEFAULT_CONNECT_TIMEOUT_MS, timeout.connectTimeoutMillis)
            assertEquals(RealIconPackRepository.DEFAULT_SOCKET_TIMEOUT_MS, timeout.socketTimeoutMillis)
            assertEquals(10_000L, timeout.connectTimeoutMillis)
            assertEquals(30_000L, timeout.socketTimeoutMillis)
            assertNull(timeout.requestTimeoutMillis)
        } finally {
            configuredClient.close()
        }
    }

    @Test
    fun timeoutExceptionsMapToNetworkFailureForImportAndCacheWhileHttpErrorsStayExternalFailure() = runTest {
        val importTimeoutClient = HttpClient(MockEngine {
            throw SocketTimeoutException("socket timeout on pack fetch")
        })
        try {
            val repository = repository(MemorySettingsStore(), MemoryFileSystem(), importTimeoutClient)
            val failure = assertIs<DomainResult.Failure>(repository.importOrUpdate(rawPackUrl))
            val error = assertIs<DomainError.NetworkFailure>(failure.error)
            assertEquals(DomainErrorCode.IconPackRequestFailed(httpStatusCode = null), error.code)
            assertTrue(error.cause.orEmpty().contains("socket timeout on pack fetch"))
        } finally {
            importTimeoutClient.close()
        }

        val cacheTimeoutClient = HttpClient(MockEngine { request ->
            when (request.url.toString()) {
                rawPackUrl -> respond(
                    packJson("first" to firstIconUrl, "second" to secondIconUrl),
                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                )
                firstIconUrl -> throw SocketTimeoutException("socket timeout on icon download")
                secondIconUrl -> respondError(HttpStatusCode.BadGateway)
                else -> respondError(HttpStatusCode.NotFound)
            }
        })
        try {
            val repository = repository(MemorySettingsStore(), MemoryFileSystem(), cacheTimeoutClient)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            val timeoutFailure = assertIs<DomainResult.Failure>(repository.cacheIcons(pack.id, listOf(firstIconUrl)))
            val timeoutError = assertIs<DomainError.NetworkFailure>(timeoutFailure.error)
            assertEquals(DomainErrorCode.IconPackIconDownloadFailed(httpStatusCode = null), timeoutError.code)
            assertTrue(timeoutError.cause.orEmpty().contains("socket timeout on icon download"))

            val httpFailure = assertIs<DomainResult.Failure>(repository.cacheIcons(pack.id, listOf(secondIconUrl)))
            val httpError = assertIs<DomainError.ExternalFailure>(httpFailure.error)
            assertEquals(DomainErrorCode.IconPackIconDownloadFailed(httpStatusCode = 502), httpError.code)
        } finally {
            cacheTimeoutClient.close()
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
    fun verifyPackLifecycleReadFailurePropagatesAsLocalStorageFailureAndLogs() = runTest {
        val logger = RecordingLogger()
        val settings = MemorySettingsStore()
        val fileSystem = MemoryFileSystem()
        val client = iconPackHttpClient(
            packJson = { packJson("first" to firstIconUrl) },
            imageBytes = mapOf(firstIconUrl to byteArrayOf(1)),
        )
        try {
            val repository = repository(settings, fileSystem, client, logger)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            var moveFailed = false
            fileSystem.onBeforeMoveAtomically = { _, _ ->
                moveFailed = true
                error("injected promotion move failure")
            }
            settings.onBeforeReadString = {
                if (moveFailed) {
                    error("injected lifecycle verify read failure")
                }
            }

            val failure = assertIs<DomainResult.Failure>(repository.cacheIcons(pack.id, listOf(firstIconUrl)))
            assertIs<DomainError.ExternalFailure>(failure.error)
            assertTrue(
                logger.entries.any {
                    it.level == LogLevel.Warning &&
                        it.message.contains("verify_pack_lifecycle_read; status=failed; exception_type=IllegalStateException")
                },
            )
            logger.assertPrivate("injected lifecycle verify read failure", "/cache")
        } finally {
            client.close()
        }
    }

    @Test
    fun verifyPackLifecycleReadCancellationPropagatesWithoutFailureLog() = runTest {
        val logger = RecordingLogger()
        val settings = MemorySettingsStore()
        val fileSystem = MemoryFileSystem()
        val client = iconPackHttpClient(
            packJson = { packJson("first" to firstIconUrl) },
            imageBytes = mapOf(firstIconUrl to byteArrayOf(1)),
        )
        try {
            val repository = repository(settings, fileSystem, client, logger)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            var moveFailed = false
            fileSystem.onBeforeMoveAtomically = { _, _ ->
                moveFailed = true
                error("injected promotion move failure")
            }
            settings.onBeforeReadString = {
                if (moveFailed) {
                    throw CancellationException("cancelled during lifecycle verify read")
                }
            }

            assertFailsWith<CancellationException> {
                repository.cacheIcons(pack.id, listOf(firstIconUrl))
            }
            assertFalse(
                logger.entries.any { it.message.contains("verify_pack_lifecycle_read; status=failed") },
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun persistRecordsLifecycleBumpReadFailureLogsWarningBeforeConservativeBump() = runTest {
        val logger = RecordingLogger()
        val settings = MemorySettingsStore()
        val fileSystem = MemoryFileSystem()
        val client = iconPackHttpClient(
            packJson = { packJson("first" to firstIconUrl) },
            imageBytes = mapOf(firstIconUrl to byteArrayOf(1)),
        )
        try {
            val repository = repository(settings, fileSystem, client, logger)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            var failVerifyRead = false
            settings.failNextStringWrite = true
            var readsAfterSetup = 0
            settings.onBeforeReadString = {
                readsAfterSetup += 1
                if (failVerifyRead) {
                    error("injected persist verify read failure")
                }
                if (readsAfterSetup == 1) {
                    // The next read after deletePack's initial readRecords() is the post-write failure verification read.
                    failVerifyRead = true
                }
            }

            val failure = assertIs<DomainResult.Failure>(repository.delete(pack.id, clearServerIcons = false))
            assertIs<DomainError.ExternalFailure>(failure.error)
            assertTrue(
                logger.entries.any {
                    it.level == LogLevel.Warning &&
                        it.message.contains("persist_records_verify_read; status=failed; exception_type=IllegalStateException")
                },
            )
            logger.assertPrivate("injected persist verify read failure", "/cache")
        } finally {
            client.close()
        }
    }

    @Test
    fun retireUnreferencedPromotedPathsReadFailureLogsAndReturnsLocalStorageFailure() = runTest {
        val logger = RecordingLogger()
        val settings = MemorySettingsStore()
        val fileSystem = MemoryFileSystem()
        val client = iconPackHttpClient(
            packJson = { packJson("first" to firstIconUrl) },
            imageBytes = mapOf(firstIconUrl to byteArrayOf(1)),
        )
        try {
            val repository = repository(settings, fileSystem, client, logger)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            var promotedFilePath: String? = null
            fileSystem.onBeforeMoveAtomically = { _, target ->
                promotedFilePath = target
                // Cause commitCachedIconsLocked's metadata read to fail, triggering rollback -> retireUnreferencedPromotedPathsLocked.
                settings.onBeforeReadString = {
                    error("injected rollback retire read failure")
                }
            }

            val failure = assertIs<DomainResult.Failure>(repository.cacheIcons(pack.id, listOf(firstIconUrl)))
            assertIs<DomainError.ExternalFailure>(failure.error)
            assertTrue(
                logger.entries.any {
                    it.level == LogLevel.Warning &&
                        it.message.contains("retire_unreferenced_promoted_paths_read; status=failed; exception_type=IllegalStateException")
                },
            )
            val finalPath = assertNotNull(promotedFilePath)
            assertTrue(finalPath in fileSystem.filePaths(), "Expected promoted file to be preserved conservatively when retire read fails")
            logger.assertPrivate("injected rollback retire read failure", "/cache")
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

        assertEquals(rawPackUrl, requests.first())
        assertEquals(3, requests.size)
        assertEquals(
            setOf(
                "https://cdn.example.test/second.png",
                "https://cdn.example.test/first.png",
            ),
            requests.drop(1).toSet(),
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
        assertTrue(fileSystem.filePaths().isEmpty())
        val retiredMove = fileSystem.moves.single { it.first == packDirectory }
        assertTrue(retiredMove.second.startsWith("/cache/icon-packs/.retiring-"))
        assertEquals(listOf(retiredMove.second to "/cache/icon-packs"), fileSystem.recursiveDeletes)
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
        val retiredMove = fileSystem.moves.single { it.first == oldGeneration }
        assertTrue(retiredMove.second.startsWith("/cache/icon-packs/.retiring-"))
        assertEquals(listOf(retiredMove.second to "/cache/icon-packs"), fileSystem.recursiveDeletes)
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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cacheIconsDoesNotBlockReorderOrUncachedSetServerIcon() = runTest {
        val firstRequestStarted = CompletableDeferred<Unit>()
        val releaseFirstRequest = CompletableDeferred<Unit>()
        val httpClient = HttpClient(
            MockEngine { request ->
                when (val url = request.url.toString()) {
                    packAUrl -> respond(
                        content = packJson("first" to firstIconUrl, "second" to secondIconUrl),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    packBUrl -> respond(
                        content = packJson("other" to replacementIconUrl),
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
        try {
            val serverRepository = FakeServerRepository()
            val targetServerId = assertSuccess(serverRepository.servers()).first().id
            val fileSystem = MemoryFileSystem()
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                serverRepository = serverRepository,
            )
            val packA = assertSuccess<IconPack>(repository.importOrUpdate(packAUrl))
            val packB = assertSuccess<IconPack>(repository.importOrUpdate(packBUrl))

            val scrollBatch = async { repository.cacheIcons(packA.id, listOf(firstIconUrl)) }
            firstRequestStarted.await()

            // Both reorder and an uncached setServerIcon must complete while scrollBatch is still suspended.
            val reordered = assertSuccess<List<IconPack>>(repository.reorder(listOf(packB.id, packA.id)))
            assertEquals(listOf(packB.id, packA.id), reordered.map { it.id })

            val uncachedSecondIcon = packA.icons.single { it.name == "second" }
            assertSuccess<Unit>(repository.setServerIcon(targetServerId, uncachedSecondIcon))
            val updatedServer = assertSuccess(serverRepository.server(targetServerId))
            assertEquals("second", updatedServer.customIcon?.iconName)
            assertTrue(updatedServer.customIcon?.localFilePath.orEmpty().isNotBlank())
            assertFalse(scrollBatch.isCompleted)

            releaseFirstRequest.complete(Unit)
            val finishedBatch = assertSuccess<IconPack>(scrollBatch.await())
            assertTrue(finishedBatch.icons.single { it.name == "first" }.localFilePath.isNotBlank())
            assertTrue(finishedBatch.icons.single { it.name == "second" }.localFilePath.isNotBlank())

            val persistedPacks = assertSuccess<List<IconPack>>(repository.iconPacks())
            assertEquals(listOf(packB.id, packA.id), persistedPacks.map { it.id })
            val persistedPackA = persistedPacks.single { it.id == packA.id }
            assertTrue(persistedPackA.icons.all { it.localFilePath.isNotBlank() })
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cacheIconsParallelBatchReducesElapsedTimeByConcurrencyFactor() = runTest {
        val iconCount = 8
        val perIconDelayMs = 100L
        val iconEntries = (1..iconCount).map { idx ->
            "icon-$idx" to "https://cdn.example.test/icon-$idx.png"
        }
        val iconUrls = iconEntries.map { it.second }

        val testDispatcher = StandardTestDispatcher(testScheduler)

        suspend fun measureBatchVirtualTime(concurrency: Int): Long {
            val fileSystem = MemoryFileSystem()
            val httpClient = HttpClient(MockEngine) {
                engine {
                    dispatcher = testDispatcher
                    addHandler { request ->
                        val url = request.url.toString()
                        if (url == rawPackUrl) {
                            respond(
                                content = packJson(*iconEntries.toTypedArray()),
                                headers = headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        } else {
                            delay(perIconDelayMs)
                            respond(
                                content = byteArrayOf(url.length.toByte()),
                                headers = headersOf(HttpHeaders.ContentType, "image/png"),
                            )
                        }
                    }
                }
            }
            try {
                val repository = repository(
                    settingsStore = MemorySettingsStore(),
                    fileSystem = fileSystem,
                    httpClient = httpClient,
                    maxConcurrentDownloads = concurrency,
                )
                val imported = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
                val startTime = currentTime
                val cached = assertSuccess<IconPack>(repository.cacheIcons(imported.id, iconUrls))
                val elapsed = currentTime - startTime
                assertTrue(cached.icons.all { it.localFilePath.isNotBlank() })
                assertEquals(iconCount, fileSystem.filePaths().size)
                return elapsed
            } finally {
                httpClient.close()
            }
        }

        val serialElapsedMs = measureBatchVirtualTime(concurrency = 1)
        val parallelElapsedMs = measureBatchVirtualTime(concurrency = RealIconPackRepository.DEFAULT_MAX_CONCURRENT_DOWNLOADS)

        assertEquals(800L, serialElapsedMs)
        assertEquals(200L, parallelElapsedMs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cacheIconsBoundsConcurrentDownloadsToSemaphoreLimit() = runTest {
        val configuredLimit = 3
        val iconCount = 10
        val iconEntries = (1..iconCount).map { idx ->
            "bounded-$idx" to "https://cdn.example.test/bounded-$idx.png"
        }
        val counterMutex = Mutex()
        var activeRequests = 0
        var peakActiveRequests = 0

        val httpClient = HttpClient(
            MockEngine { request ->
                val url = request.url.toString()
                if (url == rawPackUrl) {
                    respond(
                        content = packJson(*iconEntries.toTypedArray()),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                } else {
                    counterMutex.withLock {
                        activeRequests++
                        if (activeRequests > peakActiveRequests) peakActiveRequests = activeRequests
                    }
                    try {
                        delay(50)
                        respond(
                            content = byteArrayOf(1),
                            headers = headersOf(HttpHeaders.ContentType, "image/png"),
                        )
                    } finally {
                        counterMutex.withLock { activeRequests-- }
                    }
                }
            },
        )
        try {
            val fileSystem = MemoryFileSystem()
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                maxConcurrentDownloads = configuredLimit,
            )
            val imported = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            val cached = assertSuccess<IconPack>(
                repository.cacheIcons(imported.id, iconEntries.map { it.second }),
            )

            assertEquals(configuredLimit, peakActiveRequests)
            assertEquals(0, activeRequests)
            assertTrue(cached.icons.all { it.localFilePath.isNotBlank() })
            assertEquals(iconCount, fileSystem.filePaths().size)
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cacheIconsFailureCancelsSiblingsAndRollsBackOnlyNewlyStagedFiles() = runTest {
        val thirdIconUrl = "https://cdn.example.test/third.png"
        val fourthIconUrl = "https://cdn.example.test/fourth.png"
        val siblingStarted = CompletableDeferred<Unit>()
        val siblingCancelled = CompletableDeferred<Unit>()
        val allowFailure = CompletableDeferred<Unit>()
        val testDispatcher = StandardTestDispatcher(testScheduler)

        val httpClient = HttpClient(MockEngine) {
            engine {
                dispatcher = testDispatcher
                addHandler { request ->
                    when (val url = request.url.toString()) {
                        rawPackUrl -> respond(
                            content = packJson(
                                "first" to firstIconUrl,
                                "second" to secondIconUrl,
                                "third" to thirdIconUrl,
                                "fourth" to fourthIconUrl,
                            ),
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        firstIconUrl -> respond(byteArrayOf(1), headers = headersOf(HttpHeaders.ContentType, "image/png"))
                        secondIconUrl -> respond(byteArrayOf(2), headers = headersOf(HttpHeaders.ContentType, "image/png"))
                        thirdIconUrl -> {
                            siblingStarted.complete(Unit)
                            try {
                                CompletableDeferred<Unit>().await()
                                error("unreachable")
                            } catch (cancelled: CancellationException) {
                                siblingCancelled.complete(Unit)
                                throw cancelled
                            }
                        }
                        fourthIconUrl -> {
                            allowFailure.await()
                            respondError(HttpStatusCode.InternalServerError)
                        }
                        else -> error("unexpected request: $url")
                    }
                }
            }
        }
        try {
            val secondStaged = CompletableDeferred<Unit>()
            val fileSystem = MemoryFileSystem()
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )
            val imported = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            // Pre-cache first icon so its file and generation directory are already owned by persisted metadata.
            val preCached = assertSuccess<IconPack>(repository.cacheIcons(imported.id, listOf(firstIconUrl)))
            val ownedFirstPath = preCached.icons.single { it.name == "first" }.localFilePath
            fileSystem.onWrite = { path -> if (path != ownedFirstPath) secondStaged.complete(Unit) }

            val failingBatch = async {
                repository.cacheIcons(imported.id, listOf(secondIconUrl, thirdIconUrl, fourthIconUrl))
            }
            siblingStarted.await()
            secondStaged.await()
            // secondIconUrl is now guaranteed to be staged on disk before fourthIconUrl fails.
            assertEquals(2, fileSystem.filePaths().size)

            allowFailure.complete(Unit)
            assertIs<DomainResult.Failure>(failingBatch.await())
            runCurrent()

            assertTrue(siblingCancelled.isCompleted, "Sibling download should be cancelled when another icon fails")
            assertEquals(setOf(ownedFirstPath), fileSystem.filePaths())
            assertTrue(fileSystem.recursiveDeletes.isEmpty())
            val persisted = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
            assertEquals(ownedFirstPath, persisted.icons.single { it.name == "first" }.localFilePath)
            assertEquals("", persisted.icons.single { it.name == "second" }.localFilePath)
            assertEquals("", persisted.icons.single { it.name == "third" }.localFilePath)
            assertEquals("", persisted.icons.single { it.name == "fourth" }.localFilePath)
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cacheIconsRollsBackStagedFilesWhenPackDeletedConcurrently() = runTest {
        val requestStarted = CompletableDeferred<Unit>()
        val releaseRequest = CompletableDeferred<Unit>()
        val httpClient = HttpClient(
            MockEngine { request ->
                when (val url = request.url.toString()) {
                    rawPackUrl -> respond(
                        content = packJson("first" to firstIconUrl),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    firstIconUrl -> {
                        requestStarted.complete(Unit)
                        releaseRequest.await()
                        respond(byteArrayOf(1, 2, 3), headers = headersOf(HttpHeaders.ContentType, "image/png"))
                    }
                    else -> error("unexpected request: $url")
                }
            },
        )
        try {
            val fileSystem = MemoryFileSystem()
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
            )
            val imported = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            val batch = async { repository.cacheIcons(imported.id, listOf(firstIconUrl)) }
            requestStarted.await()

            assertSuccess<Unit>(repository.delete(imported.id, clearServerIcons = false))
            assertTrue(assertSuccess<List<IconPack>>(repository.iconPacks()).isEmpty())

            releaseRequest.complete(Unit)
            val failure = assertIs<DomainResult.Failure>(batch.await())
            assertIs<DomainError.NotFound>(failure.error)
            assertTrue(fileSystem.filePaths().isEmpty())
            assertTrue(assertSuccess<List<IconPack>>(repository.iconPacks()).isEmpty())
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cacheIconsRollsBackStagedFilesWhenPackGenerationUpdatesConcurrently() = runTest {
        var currentPackJson = packJson("first" to firstIconUrl, "second" to secondIconUrl)
        val secondStarted = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        val httpClient = HttpClient(
            MockEngine { request ->
                when (val url = request.url.toString()) {
                    rawPackUrl -> respond(
                        content = currentPackJson,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    firstIconUrl -> respond(byteArrayOf(1), headers = headersOf(HttpHeaders.ContentType, "image/png"))
                    secondIconUrl -> {
                        secondStarted.complete(Unit)
                        releaseSecond.await()
                        respond(byteArrayOf(2), headers = headersOf(HttpHeaders.ContentType, "image/png"))
                    }
                    else -> error("unexpected request: $url")
                }
            },
        )
        try {
            val fileSystem = MemoryFileSystem()
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
            )
            val imported = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            val preCached = assertSuccess<IconPack>(repository.cacheIcons(imported.id, listOf(firstIconUrl)))
            val ownedFirstPath = preCached.icons.single { it.name == "first" }.localFilePath

            val staleBatch = async { repository.cacheIcons(imported.id, listOf(secondIconUrl)) }
            secondStarted.await()

            // Update the pack to a new generation while keeping "first" still referenced in the old generation.
            currentPackJson = packJson("first" to firstIconUrl, "second" to replacementIconUrl)
            val updated = assertSuccess<IconPack>(repository.update(imported.id))
            assertEquals(ownedFirstPath, updated.icons.single { it.name == "first" }.localFilePath)

            releaseSecond.complete(Unit)
            val failure = assertIs<DomainResult.Failure>(staleBatch.await())
            assertIs<DomainError.Validation>(failure.error)
            // Stale staged file for old secondIconUrl must be removed while ownedFirstPath remains intact.
            assertEquals(setOf(ownedFirstPath), fileSystem.filePaths())
            val persisted = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
            assertEquals(replacementIconUrl, persisted.icons.single { it.name == "second" }.remoteUrl)
            assertEquals("", persisted.icons.single { it.name == "second" }.localFilePath)
            assertEquals(ownedFirstPath, persisted.icons.single { it.name == "first" }.localFilePath)
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cacheIconsCancellationMidDownloadCleansUpStagedFilesAndDoesNotBlockReorder() = runTest {
        val thirdIconUrl = "https://cdn.example.test/third.png"
        val thirdStarted = CompletableDeferred<Unit>()
        val logger = RecordingLogger()
        val httpClient = HttpClient(
            MockEngine { request ->
                when (val url = request.url.toString()) {
                    packAUrl -> respond(
                        content = packJson("first" to firstIconUrl, "second" to secondIconUrl, "third" to thirdIconUrl),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    packBUrl -> respond(
                        content = packJson(),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    firstIconUrl -> respond(byteArrayOf(1), headers = headersOf(HttpHeaders.ContentType, "image/png"))
                    secondIconUrl -> respond(byteArrayOf(2), headers = headersOf(HttpHeaders.ContentType, "image/png"))
                    thirdIconUrl -> {
                        thirdStarted.complete(Unit)
                        CompletableDeferred<Unit>().await()
                        error("unreachable")
                    }
                    else -> error("unexpected request: $url")
                }
            },
        )
        try {
            val secondStaged = CompletableDeferred<Unit>()
            val fileSystem = MemoryFileSystem()
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                logger = logger,
                maxConcurrentDownloads = 4,
            )
            val packA = assertSuccess<IconPack>(repository.importOrUpdate(packAUrl))
            val packB = assertSuccess<IconPack>(repository.importOrUpdate(packBUrl))
            val preCached = assertSuccess<IconPack>(repository.cacheIcons(packA.id, listOf(firstIconUrl)))
            val ownedFirstPath = preCached.icons.single { it.name == "first" }.localFilePath
            fileSystem.onWrite = { path -> if (path != ownedFirstPath) secondStaged.complete(Unit) }
            logger.entries.clear()

            val batch = async { repository.cacheIcons(packA.id, listOf(secondIconUrl, thirdIconUrl)) }
            thirdStarted.await()
            secondStaged.await()
            // secondIconUrl is guaranteed to be staged on disk while thirdIconUrl is suspended.
            assertEquals(2, fileSystem.filePaths().size)

            // Reorder must not be blocked by the in-flight download.
            val reordered = assertSuccess<List<IconPack>>(repository.reorder(listOf(packB.id, packA.id)))
            assertEquals(listOf(packB.id, packA.id), reordered.map { it.id })

            batch.cancel(CancellationException("private-cancel-reason"))
            assertFailsWith<CancellationException> { batch.await() }

            // Staged secondIconUrl must be cleaned up; previously owned firstIconUrl must remain intact.
            assertEquals(setOf(ownedFirstPath), fileSystem.filePaths())
            val cancelEntry = logger.entries.single()
            assertEquals(LogLevel.Verbose, cancelEntry.level)
            assertTrue(cancelEntry.message.contains("cache_icons; status=cancelled"))
            logger.assertPrivate(secondIconUrl, thirdIconUrl, "private-cancel-reason", "/cache")
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun concurrentBatchFailureRollbackDoesNotWipeInFlightBatchIcons() = runTest {
        val thirdIconUrl = "https://cdn.example.test/third.png"
        val fourthIconUrl = "https://cdn.example.test/fourth.png"
        val firstBytes = byteArrayOf(1, 1, 1)
        val thirdBytes = byteArrayOf(3, 3, 3)
        val fourthBytes = byteArrayOf(4, 4, 4)

        val allowBatchAFailure = CompletableDeferred<Unit>()
        val releaseBatchBFourth = CompletableDeferred<Unit>()
        val batchBFourthStarted = CompletableDeferred<Unit>()
        val batchAFirstStaged = CompletableDeferred<Unit>()
        val batchBThirdStaged = CompletableDeferred<Unit>()

        val httpClient = HttpClient(
            MockEngine { request ->
                when (val url = request.url.toString()) {
                    rawPackUrl -> respond(
                        content = packJson(
                            "first" to firstIconUrl,
                            "second" to secondIconUrl,
                            "third" to thirdIconUrl,
                            "fourth" to fourthIconUrl,
                        ),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    firstIconUrl -> respond(firstBytes, headers = headersOf(HttpHeaders.ContentType, "image/png"))
                    secondIconUrl -> {
                        allowBatchAFailure.await()
                        respondError(HttpStatusCode.InternalServerError)
                    }
                    thirdIconUrl -> respond(thirdBytes, headers = headersOf(HttpHeaders.ContentType, "image/png"))
                    fourthIconUrl -> {
                        batchBFourthStarted.complete(Unit)
                        releaseBatchBFourth.await()
                        respond(fourthBytes, headers = headersOf(HttpHeaders.ContentType, "image/png"))
                    }
                    else -> error("unexpected request: $url")
                }
            },
        )
        try {
            val fileSystem = MemoryFileSystem()
            fileSystem.onWrite = { path ->
                // Fresh pack: no icons committed yet; both batches stage into isolated per-batch directories.
                if (fileSystem.readBytesSync(path).contentEquals(firstBytes)) {
                    batchAFirstStaged.complete(Unit)
                } else if (fileSystem.readBytesSync(path).contentEquals(thirdBytes)) {
                    batchBThirdStaged.complete(Unit)
                }
            }
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )
            val imported = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            // Start two concurrent batches on a fresh pack (zero previously owned paths/generations).
            val batchB = async { repository.cacheIcons(imported.id, listOf(thirdIconUrl, fourthIconUrl)) }
            batchBThirdStaged.await()
            batchBFourthStarted.await()

            val batchA = async { repository.cacheIcons(imported.id, listOf(firstIconUrl, secondIconUrl)) }
            batchAFirstStaged.await()

            // Trigger Batch A failure and rollback while Batch B is still in-flight with thirdIconUrl already staged.
            allowBatchAFailure.complete(Unit)
            assertIs<DomainResult.Failure>(batchA.await())
            assertTrue(fileSystem.recursiveDeletes.isEmpty())

            // Now let Batch B complete and commit.
            releaseBatchBFourth.complete(Unit)
            val committed = assertSuccess<IconPack>(batchB.await())

            val thirdPath = committed.icons.single { it.name == "third" }.localFilePath
            val fourthPath = committed.icons.single { it.name == "fourth" }.localFilePath
            assertTrue(thirdPath.isNotBlank())
            assertTrue(fourthPath.isNotBlank())
            assertContentEquals(thirdBytes, fileSystem.readBytes(FileRef(thirdPath)))
            assertContentEquals(fourthBytes, fileSystem.readBytes(FileRef(fourthPath)))
            assertEquals(setOf(thirdPath, fourthPath), fileSystem.filePaths())
            assertTrue(fileSystem.recursiveDeletes.isEmpty())

            val persisted = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
            assertEquals("", persisted.icons.single { it.name == "first" }.localFilePath)
            assertEquals("", persisted.icons.single { it.name == "second" }.localFilePath)
            assertEquals(thirdPath, persisted.icons.single { it.name == "third" }.localFilePath)
            assertEquals(fourthPath, persisted.icons.single { it.name == "fourth" }.localFilePath)
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun concurrentBatchCancellationRollbackDoesNotWipeCommittedOrOverlappingBatchIcons() = runTest {
        val thirdIconUrl = "https://cdn.example.test/third.png"
        val firstBytes = byteArrayOf(1, 2, 3)
        val thirdBytes = byteArrayOf(7, 8, 9)

        val secondStarted = CompletableDeferred<Unit>()
        val batchAFirstStaged = CompletableDeferred<Unit>()

        val httpClient = HttpClient(
            MockEngine { request ->
                when (val url = request.url.toString()) {
                    rawPackUrl -> respond(
                        content = packJson(
                            "first" to firstIconUrl,
                            "second" to secondIconUrl,
                            "third" to thirdIconUrl,
                        ),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    firstIconUrl -> respond(firstBytes, headers = headersOf(HttpHeaders.ContentType, "image/png"))
                    secondIconUrl -> {
                        secondStarted.complete(Unit)
                        CompletableDeferred<Unit>().await()
                        error("unreachable")
                    }
                    thirdIconUrl -> respond(thirdBytes, headers = headersOf(HttpHeaders.ContentType, "image/png"))
                    else -> error("unexpected request: $url")
                }
            },
        )
        try {
            val fileSystem = MemoryFileSystem()
            fileSystem.onWrite = { path ->
                if (fileSystem.readBytesSync(path).contentEquals(firstBytes)) {
                    batchAFirstStaged.complete(Unit)
                }
            }
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )
            val imported = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            // Batch A starts on a fresh pack (zero previously owned paths) and stages firstIconUrl while suspending on secondIconUrl.
            val batchA = async { repository.cacheIcons(imported.id, listOf(firstIconUrl, secondIconUrl)) }
            batchAFirstStaged.await()
            secondStarted.await()

            // Batch B runs concurrently (including overlapping firstIconUrl plus thirdIconUrl) and commits completely.
            val committed = assertSuccess<IconPack>(repository.cacheIcons(imported.id, listOf(firstIconUrl, thirdIconUrl)))
            val firstPath = committed.icons.single { it.name == "first" }.localFilePath
            val thirdPath = committed.icons.single { it.name == "third" }.localFilePath
            assertTrue(firstPath.isNotBlank())
            assertTrue(thirdPath.isNotBlank())

            // Cancel Batch A and force its rollback after Batch B has already committed.
            batchA.cancel(CancellationException("cancel-batch-a"))
            assertFailsWith<CancellationException> { batchA.await() }

            // Surviving Batch B's committed files (both overlapping firstIconUrl and thirdIconUrl) must remain intact.
            assertTrue(fileSystem.recursiveDeletes.isEmpty())
            assertEquals(setOf(firstPath, thirdPath), fileSystem.filePaths())
            assertContentEquals(firstBytes, fileSystem.readBytes(FileRef(firstPath)))
            assertContentEquals(thirdBytes, fileSystem.readBytes(FileRef(thirdPath)))

            val persisted = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
            assertEquals(firstPath, persisted.icons.single { it.name == "first" }.localFilePath)
            assertEquals("", persisted.icons.single { it.name == "second" }.localFilePath)
            assertEquals(thirdPath, persisted.icons.single { it.name == "third" }.localFilePath)
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun deleteCleanupRaceDoesNotDeleteConcurrentlyReimportedPackCache() = runTest {
        val initialFirstBytes = byteArrayOf(1, 2, 3)
        val reimportedFirstBytes = byteArrayOf(11, 22, 33)
        val reimportedSecondBytes = byteArrayOf(44, 55, 66)
        var currentFirstBytes = initialFirstBytes
        val deleteEntered = CompletableDeferred<String>()
        val allowDelete = CompletableDeferred<Unit>()
        val fileSystem = MemoryFileSystem()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val httpClient = HttpClient(MockEngine) {
            engine {
                dispatcher = testDispatcher
                addHandler { request ->
                    when (request.url.toString()) {
                        rawPackUrl -> respond(
                            content = packJson("first" to firstIconUrl, "second" to secondIconUrl),
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        firstIconUrl -> respond(
                            content = currentFirstBytes,
                            headers = headersOf(HttpHeaders.ContentType, "image/png"),
                        )
                        secondIconUrl -> respond(
                            content = reimportedSecondBytes,
                            headers = headersOf(HttpHeaders.ContentType, "image/png"),
                        )
                        else -> respondError(HttpStatusCode.NotFound)
                    }
                }
            }
        }
        try {
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )
            val initialPack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            val initialCached = assertSuccess<IconPack>(
                repository.cacheIcons(initialPack.id, listOf(firstIconUrl)),
            )
            val oldPackDir = initialCached.icons
                .single { it.name == "first" }
                .localFilePath
                .substringBeforeLast('/')
                .substringBeforeLast('/')

            // 1. Delete A and suspend right before actual recursive deletion of the retired directory.
            fileSystem.onBeforeDeleteRecursively = { target ->
                if ((target == oldPackDir || target.startsWith("/cache/icon-packs/.retiring-")) && deleteEntered.complete(target)) {
                    allowDelete.await()
                }
            }
            val deleteJob = async { repository.delete(initialPack.id, clearServerIcons = false) }
            val deletingTarget = deleteEntered.await()
            assertTrue(
                deletingTarget == oldPackDir || deletingTarget.startsWith("/cache/icon-packs/.retiring-"),
                "Expected recursive delete target to be old pack dir or retiring dir, got: $deletingTarget",
            )

            // 2. Concurrently re-import the same URL and cache icons, then resume the old cleanup.
            // Do not assume whether the implementation serializes conflicting operations or isolates directories.
            currentFirstBytes = reimportedFirstBytes
            val reimportAndCacheJob = async {
                val reimported = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
                assertSuccess<IconPack>(
                    repository.cacheIcons(reimported.id, listOf(firstIconUrl, secondIconUrl)),
                )
            }
            runCurrent()
            allowDelete.complete(Unit)

            // 3. Wait for both operations to finish and verify the new pack metadata and cached files remain intact.
            assertSuccess<Unit>(deleteJob.await())
            val recached = reimportAndCacheJob.await()

            val persistedPacks = assertSuccess<List<IconPack>>(repository.iconPacks())
            assertEquals(1, persistedPacks.size)
            val persisted = persistedPacks.single()
            assertEquals(recached.id, persisted.id)

            val firstPath = persisted.icons.single { it.name == "first" }.localFilePath
            val secondPath = persisted.icons.single { it.name == "second" }.localFilePath
            assertTrue(firstPath.isNotBlank())
            assertTrue(secondPath.isNotBlank())
            assertTrue(fileSystem.exists(FileRef(firstPath)), "Expected newly cached first icon to exist after old delete cleanup")
            assertTrue(fileSystem.exists(FileRef(secondPath)), "Expected newly cached second icon to exist after old delete cleanup")
            assertContentEquals(reimportedFirstBytes, fileSystem.readBytes(FileRef(firstPath)))
            assertContentEquals(reimportedSecondBytes, fileSystem.readBytes(FileRef(secondPath)))
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun updateStaleGenerationCleanupRaceDoesNotDeleteConcurrentlyReadoptedGenerationCache() = runTest {
        val initialFirstBytes = byteArrayOf(1, 2, 3)
        val readoptedFirstBytes = byteArrayOf(7, 8, 9)
        var currentPackJson = packJson("first" to firstIconUrl)
        var currentFirstBytes = initialFirstBytes
        val staleDeleteEntered = CompletableDeferred<String>()
        val allowStaleDelete = CompletableDeferred<Unit>()
        val fileSystem = MemoryFileSystem()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val httpClient = HttpClient(MockEngine) {
            engine {
                dispatcher = testDispatcher
                addHandler { request ->
                    when (request.url.toString()) {
                        rawPackUrl -> respond(
                            content = currentPackJson,
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        firstIconUrl -> respond(
                            content = currentFirstBytes,
                            headers = headersOf(HttpHeaders.ContentType, "image/png"),
                        )
                        else -> respondError(HttpStatusCode.NotFound)
                    }
                }
            }
        }
        try {
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )
            val initialPack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            val initialCached = assertSuccess<IconPack>(
                repository.cacheIcons(initialPack.id, listOf(firstIconUrl)),
            )
            val gen1Dir = initialCached.icons.single().localFilePath.substringBeforeLast('/')

            // 1. Update pack from Gen1 to Gen2 and suspend right before actual deletion of retired Gen1 directory.
            currentPackJson = packJson("replacement" to replacementIconUrl)
            fileSystem.onBeforeDeleteRecursively = { target ->
                if ((target == gen1Dir || target.startsWith("/cache/icon-packs/.retiring-")) && staleDeleteEntered.complete(target)) {
                    allowStaleDelete.await()
                }
            }
            val updateToGen2Job = async { repository.update(initialPack.id) }
            val deletingTarget = staleDeleteEntered.await()
            assertTrue(
                deletingTarget == gen1Dir || deletingTarget.startsWith("/cache/icon-packs/.retiring-"),
                "Expected recursive delete target to be gen1 dir or retiring dir, got: $deletingTarget",
            )

            // 2. Concurrently revert/re-import back to Gen1 and cache its icon, then resume the stale Gen1 cleanup.
            currentPackJson = packJson("first" to firstIconUrl)
            currentFirstBytes = readoptedFirstBytes
            val revertAndCacheJob = async {
                val reverted = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
                assertSuccess<IconPack>(repository.cacheIcons(reverted.id, listOf(firstIconUrl)))
            }
            runCurrent()
            allowStaleDelete.complete(Unit)

            // 3. Wait for both operations to finish and verify the re-adopted Gen1 metadata and cached file remain intact.
            assertSuccess<IconPack>(updateToGen2Job.await())
            val recached = revertAndCacheJob.await()

            val persisted = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
            assertEquals(recached.id, persisted.id)
            assertEquals(listOf("first"), persisted.icons.map { it.name })
            val firstPath = persisted.icons.single().localFilePath
            assertTrue(firstPath.isNotBlank())
            assertTrue(fileSystem.exists(FileRef(firstPath)), "Expected re-adopted generation icon to exist after stale cleanup")
            assertContentEquals(readoptedFirstBytes, fileSystem.readBytes(FileRef(firstPath)))
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun staleDownloadBeforeDeleteDoesNotCommitOldBytesToReimportedPack() = runTest {
        val oldBytes = byteArrayOf(1, 2, 3)
        val newBytes = byteArrayOf(9, 8, 7)
        val oldDownloadReached = CompletableDeferred<Unit>()
        val releaseOldDownload = CompletableDeferred<Unit>()
        var iconRequestCount = 0
        val fileSystem = MemoryFileSystem()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val httpClient = HttpClient(MockEngine) {
            engine {
                dispatcher = testDispatcher
                addHandler { request ->
                    when (request.url.toString()) {
                        rawPackUrl -> respond(
                            content = packJson("first" to firstIconUrl),
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        firstIconUrl -> {
                            iconRequestCount += 1
                            if (iconRequestCount == 1) {
                                val responseBytes = oldBytes
                                oldDownloadReached.complete(Unit)
                                releaseOldDownload.await()
                                respond(
                                    content = responseBytes,
                                    headers = headersOf(HttpHeaders.ContentType, "image/png"),
                                )
                            } else {
                                respond(
                                    content = newBytes,
                                    headers = headersOf(HttpHeaders.ContentType, "image/png"),
                                )
                            }
                        }
                        else -> respondError(HttpStatusCode.NotFound)
                    }
                }
            }
        }
        try {
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )

            // 1. Import A and start cacheIcons, suspending after the old request has obtained old bytes
            //    but before returning them to the repository.
            val initialPack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            val staleCacheJob = async { repository.cacheIcons(initialPack.id, listOf(firstIconUrl)) }
            oldDownloadReached.await()

            // 2. Delete A and re-import A with the same source URL, pack name, and icon URL without caching yet.
            assertSuccess<Unit>(repository.delete(initialPack.id, clearServerIcons = false))
            val reimportedPack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            assertEquals(initialPack.id, reimportedPack.id)
            assertEquals("", reimportedPack.icons.single().localFilePath)

            // 3. Release the old request and verify it cannot publish old bytes/path to the new pack
            //    and cleans up its own staging file.
            releaseOldDownload.complete(Unit)
            val staleResult = assertIs<DomainResult.Failure>(staleCacheJob.await())
            assertIs<DomainError.Validation>(staleResult.error)

            val persistedAfterStale = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
            assertEquals(reimportedPack.id, persistedAfterStale.id)
            assertEquals(
                "",
                persistedAfterStale.icons.single().localFilePath,
                "Expected stale pre-delete download not to publish a localFilePath to the re-imported pack",
            )
            assertTrue(
                fileSystem.filePaths().isEmpty(),
                "Expected stale pre-delete download to clean up its staging file and write no cached file, found: ${fileSystem.filePaths()}",
            )

            // 4. Cache icons on the new pack and verify it fetches and persists the new bytes.
            val recached = assertSuccess<IconPack>(repository.cacheIcons(reimportedPack.id, listOf(firstIconUrl)))
            assertEquals(2, iconRequestCount, "Expected new pack cacheIcons to perform a fresh HTTP request")
            val newPath = recached.icons.single().localFilePath
            assertTrue(newPath.isNotBlank())
            assertContentEquals(newBytes, fileSystem.readBytes(FileRef(newPath)))

            val persistedAfterNew = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
            assertEquals(newPath, persistedAfterNew.icons.single().localFilePath)
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun staleDownloadAcrossManifestABATransitionDoesNotCommitOldBytes() = runTest {
        val oldBytes = byteArrayOf(1, 2, 3)
        val newBytes = byteArrayOf(4, 5, 6)
        var currentPackJson = packJson("first" to firstIconUrl)
        val oldDownloadReached = CompletableDeferred<Unit>()
        val releaseOldDownload = CompletableDeferred<Unit>()
        var iconRequestCount = 0
        val fileSystem = MemoryFileSystem()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val httpClient = HttpClient(MockEngine) {
            engine {
                dispatcher = testDispatcher
                addHandler { request ->
                    when (request.url.toString()) {
                        rawPackUrl -> respond(
                            content = currentPackJson,
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        firstIconUrl -> {
                            iconRequestCount += 1
                            if (iconRequestCount == 1) {
                                val responseBytes = oldBytes
                                oldDownloadReached.complete(Unit)
                                releaseOldDownload.await()
                                respond(
                                    content = responseBytes,
                                    headers = headersOf(HttpHeaders.ContentType, "image/png"),
                                )
                            } else {
                                respond(
                                    content = newBytes,
                                    headers = headersOf(HttpHeaders.ContentType, "image/png"),
                                )
                            }
                        }
                        else -> respondError(HttpStatusCode.NotFound)
                    }
                }
            }
        }
        try {
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )

            // 1. Import manifest A and suspend cacheIcons while the old request holds old bytes.
            val initialPack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            val staleCacheJob = async { repository.cacheIcons(initialPack.id, listOf(firstIconUrl)) }
            oldDownloadReached.await()

            // 2. Transition manifest A -> B -> A without caching icons for the reverted manifest A yet.
            currentPackJson = packJson("replacement" to replacementIconUrl)
            assertSuccess<IconPack>(repository.update(initialPack.id))
            currentPackJson = packJson("first" to firstIconUrl)
            val revertedPack = assertSuccess<IconPack>(repository.update(initialPack.id))
            assertEquals("", revertedPack.icons.single().localFilePath)

            // 3. Release the old download and verify it is rejected and cleaned up.
            releaseOldDownload.complete(Unit)
            val staleResult = assertIs<DomainResult.Failure>(staleCacheJob.await())
            assertIs<DomainError.Validation>(staleResult.error)

            val persistedAfterStale = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
            assertEquals(
                "",
                persistedAfterStale.icons.single().localFilePath,
                "Expected stale download across A->B->A not to publish a localFilePath to the reverted pack",
            )
            assertTrue(
                fileSystem.filePaths().isEmpty(),
                "Expected stale download across A->B->A to clean up its staging file and write no cached file, found: ${fileSystem.filePaths()}",
            )

            // 4. Cache icons on the reverted pack and verify it fetches and persists the new bytes.
            val recached = assertSuccess<IconPack>(repository.cacheIcons(revertedPack.id, listOf(firstIconUrl)))
            assertEquals(2, iconRequestCount, "Expected reverted pack cacheIcons to perform a fresh HTTP request")
            val newPath = recached.icons.single().localFilePath
            assertTrue(newPath.isNotBlank())
            assertContentEquals(newBytes, fileSystem.readBytes(FileRef(newPath)))
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun staleUpdateResponseAfterDeleteAndReimportDoesNotOverwriteNewPackOrDeleteItsCache() = runTest {
        val manifestA = packJson("first" to firstIconUrl)
        val manifestB = packJson("replacement" to replacementIconUrl)
        val replacementBytes = byteArrayOf(7, 8, 9, 10)
        var currentManifest = manifestA
        var manifestRequestCount = 0
        val staleManifestReached = CompletableDeferred<Unit>()
        val releaseStaleManifest = CompletableDeferred<Unit>()
        val fileSystem = MemoryFileSystem()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val httpClient = HttpClient(MockEngine) {
            engine {
                dispatcher = testDispatcher
                addHandler { request ->
                    when (request.url.toString()) {
                        rawPackUrl -> {
                            manifestRequestCount += 1
                            if (manifestRequestCount == 2) {
                                // Hold manifest A response for the in-flight update() request.
                                val staleResponse = manifestA
                                staleManifestReached.complete(Unit)
                                releaseStaleManifest.await()
                                respond(
                                    content = staleResponse,
                                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            } else {
                                respond(
                                    content = currentManifest,
                                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            }
                        }
                        replacementIconUrl -> respond(
                            content = replacementBytes,
                            headers = headersOf(HttpHeaders.ContentType, "image/png"),
                        )
                        else -> respondError(HttpStatusCode.NotFound)
                    }
                }
            }
        }
        try {
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )

            // 1. Import manifest A, then start update() and suspend MockEngine while holding stale manifest A.
            val initialPack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            val staleUpdateJob = async { repository.update(initialPack.id) }
            staleManifestReached.await()

            // 2. Delete the pack, re-import manifest B from the same source, and cache B's icon.
            assertSuccess<Unit>(repository.delete(initialPack.id, clearServerIcons = false))
            currentManifest = manifestB
            val reimportedB = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            assertEquals(initialPack.id, reimportedB.id)
            val cachedB = assertSuccess<IconPack>(repository.cacheIcons(reimportedB.id, listOf(replacementIconUrl)))
            val cachedBPath = cachedB.icons.single().localFilePath
            assertTrue(cachedBPath.isNotBlank())
            val cachedBBytes = fileSystem.readBytes(FileRef(cachedBPath))
            assertContentEquals(replacementBytes, cachedBBytes)
            val deleteCountBeforeStaleRelease = fileSystem.recursiveDeletes.size

            // 3. Release stale manifest A and verify B remains persisted with intact icon path and bytes.
            releaseStaleManifest.complete(Unit)
            val staleResult = assertIs<DomainResult.Failure>(staleUpdateJob.await())
            assertIs<DomainError.Validation>(staleResult.error)

            val persisted = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
            assertEquals(reimportedB.id, persisted.id)
            assertEquals(listOf("replacement"), persisted.icons.map { it.name })
            assertEquals(cachedBPath, persisted.icons.single().localFilePath)
            assertTrue(
                fileSystem.exists(FileRef(cachedBPath)),
                "Expected stale update response not to delete re-imported pack B's cached icon",
            )
            assertContentEquals(cachedBBytes, fileSystem.readBytes(FileRef(cachedBPath)))
            assertEquals(
                deleteCountBeforeStaleRelease,
                fileSystem.recursiveDeletes.size,
                "Expected stale update response not to trigger any generation directory cleanup",
            )
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun staleUpdateAllResponseSkipsReimportedPackWhileUpdatingOthersAndPreservingReorder() = runTest {
        val packAManifestOld = packJson("first" to firstIconUrl)
        val packAManifestNew = packJson("replacement" to replacementIconUrl)
        val packBManifestOld = packJson("second" to secondIconUrl)
        val packBManifestNew = packJson("third" to "https://cdn.example.test/third.png")
        val replacementBytes = byteArrayOf(12, 34, 56, 78)
        var currentPackAManifest = packAManifestOld
        var currentPackBManifest = packBManifestOld
        var packARequestCount = 0
        val stalePackAManifestReached = CompletableDeferred<Unit>()
        val releaseStalePackAManifest = CompletableDeferred<Unit>()
        val fileSystem = MemoryFileSystem()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val httpClient = HttpClient(MockEngine) {
            engine {
                dispatcher = testDispatcher
                addHandler { request ->
                    when (request.url.toString()) {
                        packAUrl -> {
                            packARequestCount += 1
                            if (packARequestCount == 2) {
                                // Hold old manifest A response for the in-flight updateAll() request.
                                val staleResponse = packAManifestOld
                                stalePackAManifestReached.complete(Unit)
                                releaseStalePackAManifest.await()
                                respond(
                                    content = staleResponse,
                                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            } else {
                                respond(
                                    content = currentPackAManifest,
                                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            }
                        }
                        packBUrl -> respond(
                            content = currentPackBManifest,
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        replacementIconUrl -> respond(
                            content = replacementBytes,
                            headers = headersOf(HttpHeaders.ContentType, "image/png"),
                        )
                        else -> respondError(HttpStatusCode.NotFound)
                    }
                }
            }
        }
        try {
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )

            // 1. Import pack A and pack B, then start updateAll() and suspend while holding stale manifest for pack A.
            val packA = assertSuccess<IconPack>(repository.importOrUpdate(packAUrl))
            val packB = assertSuccess<IconPack>(repository.importOrUpdate(packBUrl))
            val updateAllJob = async { repository.updateAll() }
            stalePackAManifestReached.await()

            // 2. Delete pack A, re-import manifest B for pack A and cache its icon; also update pack B's remote
            //    manifest and concurrently reorder to [packB, packA].
            assertSuccess<Unit>(repository.delete(packA.id, clearServerIcons = false))
            currentPackAManifest = packAManifestNew
            val reimportedA = assertSuccess<IconPack>(repository.importOrUpdate(packAUrl))
            assertEquals(packA.id, reimportedA.id)
            val cachedA = assertSuccess<IconPack>(repository.cacheIcons(reimportedA.id, listOf(replacementIconUrl)))
            val cachedAPath = cachedA.icons.single().localFilePath
            assertTrue(cachedAPath.isNotBlank())
            val cachedABytes = fileSystem.readBytes(FileRef(cachedAPath))
            assertContentEquals(replacementBytes, cachedABytes)

            currentPackBManifest = packBManifestNew
            val reordered = assertSuccess<List<IconPack>>(repository.reorder(listOf(packB.id, packA.id)))
            assertEquals(listOf(packB.id, packA.id), reordered.map { it.id })

            // 3. Release stale pack A response in updateAll() and verify:
            //    - pack A stays on manifest B with intact icon path & bytes
            //    - pack B is updated to its new manifest
            //    - concurrent reorder [packB, packA] is preserved
            releaseStalePackAManifest.complete(Unit)
            val updatedAll = assertSuccess<List<IconPack>>(updateAllJob.await())
            val persisted = assertSuccess<List<IconPack>>(repository.iconPacks())

            assertEquals(listOf(packB.id, packA.id), updatedAll.map { it.id })
            assertEquals(listOf(packB.id, packA.id), persisted.map { it.id })

            val persistedPackB = persisted[0]
            assertEquals(listOf("third"), persistedPackB.icons.map { it.name })

            val persistedPackA = persisted[1]
            assertEquals(listOf("replacement"), persistedPackA.icons.map { it.name })
            assertEquals(cachedAPath, persistedPackA.icons.single().localFilePath)
            assertTrue(
                fileSystem.exists(FileRef(cachedAPath)),
                "Expected stale updateAll response not to delete re-imported pack A's cached icon",
            )
            assertContentEquals(cachedABytes, fileSystem.readBytes(FileRef(cachedAPath)))
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun staleImportOrUpdateResponseAfterDeleteAndReimportDoesNotOverwriteNewPackOrDeleteItsCache() = runTest {
        val manifestA = packJson("first" to firstIconUrl)
        val manifestB = packJson("replacement" to replacementIconUrl)
        val replacementBytes = byteArrayOf(21, 22, 23, 24)
        var currentManifest = manifestA
        var manifestRequestCount = 0
        val staleManifestReached = CompletableDeferred<Unit>()
        val releaseStaleManifest = CompletableDeferred<Unit>()
        val fileSystem = MemoryFileSystem()
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val httpClient = HttpClient(MockEngine) {
            engine {
                dispatcher = testDispatcher
                addHandler { request ->
                    when (request.url.toString()) {
                        rawPackUrl -> {
                            manifestRequestCount += 1
                            if (manifestRequestCount == 2) {
                                // Hold manifest A response for the in-flight importOrUpdate() on an existing pack.
                                val staleResponse = manifestA
                                staleManifestReached.complete(Unit)
                                releaseStaleManifest.await()
                                respond(
                                    content = staleResponse,
                                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            } else {
                                respond(
                                    content = currentManifest,
                                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            }
                        }
                        replacementIconUrl -> respond(
                            content = replacementBytes,
                            headers = headersOf(HttpHeaders.ContentType, "image/png"),
                        )
                        else -> respondError(HttpStatusCode.NotFound)
                    }
                }
            }
        }
        try {
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )

            // 1. Import manifest A, then invoke importOrUpdate() on the existing pack and suspend on stale manifest A.
            val initialPack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            val staleImportJob = async { repository.importOrUpdate(rawPackUrl) }
            staleManifestReached.await()

            // 2. Delete the pack, re-import manifest B from the same source, and cache B's icon.
            assertSuccess<Unit>(repository.delete(initialPack.id, clearServerIcons = false))
            currentManifest = manifestB
            val reimportedB = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            assertEquals(initialPack.id, reimportedB.id)
            val cachedB = assertSuccess<IconPack>(repository.cacheIcons(reimportedB.id, listOf(replacementIconUrl)))
            val cachedBPath = cachedB.icons.single().localFilePath
            assertTrue(cachedBPath.isNotBlank())
            val cachedBBytes = fileSystem.readBytes(FileRef(cachedBPath))
            assertContentEquals(replacementBytes, cachedBBytes)
            val deleteCountBeforeStaleRelease = fileSystem.recursiveDeletes.size

            // 3. Release stale manifest A and verify B remains persisted with intact icon path and bytes.
            releaseStaleManifest.complete(Unit)
            val staleResult = assertIs<DomainResult.Failure>(staleImportJob.await())
            assertIs<DomainError.Validation>(staleResult.error)

            val persisted = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
            assertEquals(reimportedB.id, persisted.id)
            assertEquals(listOf("replacement"), persisted.icons.map { it.name })
            assertEquals(cachedBPath, persisted.icons.single().localFilePath)
            assertTrue(
                fileSystem.exists(FileRef(cachedBPath)),
                "Expected stale importOrUpdate response not to delete re-imported pack B's cached icon",
            )
            assertContentEquals(cachedBBytes, fileSystem.readBytes(FileRef(cachedBPath)))
            assertEquals(
                deleteCountBeforeStaleRelease,
                fileSystem.recursiveDeletes.size,
                "Expected stale importOrUpdate response not to trigger any generation directory cleanup",
            )
        } finally {
            httpClient.close()
        }
    }

    @Test
    fun staleFirstImportAfterConcurrentCreateAndDeleteDoesNotResurrectPack() = runTest {
        val manifestA = packJson("from-a" to firstIconUrl)
        val manifestB = packJson("from-b" to replacementIconUrl)
        val manifestC = packJson("from-c" to secondIconUrl)
        val staleImportReached = CompletableDeferred<Unit>()
        val releaseStaleImport = CompletableDeferred<Unit>()
        var requestCount = 0
        val requestMutex = Mutex()
        val httpClient = HttpClient(
            MockEngine { request ->
                when (request.url.toString()) {
                    rawPackUrl -> {
                        val callIndex = requestMutex.withLock { ++requestCount }
                        when (callIndex) {
                            1 -> {
                                staleImportReached.complete(Unit)
                                releaseStaleImport.await()
                                respond(
                                    content = manifestA,
                                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            }
                            2 -> respond(
                                content = manifestB,
                                headers = headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                            else -> respond(
                                content = manifestC,
                                headers = headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        }
                    }
                    else -> respondError(HttpStatusCode.NotFound)
                }
            },
        )
        try {
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = MemoryFileSystem(),
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )

            // 1. No pack exists for rawPackUrl; suspend first import A.
            assertEquals(emptyList(), assertSuccess<List<IconPack>>(repository.iconPacks()))
            val staleImportA = async { repository.importOrUpdate(rawPackUrl) }
            staleImportReached.await()

            // 2. Concurrent second import B creates the pack for the same source, then user deletes B.
            val createdB = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            assertEquals(listOf("from-b"), createdB.icons.map { it.name })
            assertSuccess<Unit>(repository.delete(createdB.id, clearServerIcons = false))
            assertEquals(emptyList(), assertSuccess<List<IconPack>>(repository.iconPacks()))

            // 3. Release A: must fail with Validation and must NOT resurrect the deleted pack.
            releaseStaleImport.complete(Unit)
            val staleResult = assertIs<DomainResult.Failure>(staleImportA.await())
            assertIs<DomainError.Validation>(staleResult.error)
            assertEquals(
                emptyList(),
                assertSuccess<List<IconPack>>(repository.iconPacks()),
                "Expected stale first import A not to resurrect pack deleted after import B",
            )

            // 4. Subsequent legitimate import C for the same source must still succeed.
            val createdC = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            assertEquals(listOf("from-c"), createdC.icons.map { it.name })
            assertEquals(listOf(createdC.id), assertSuccess<List<IconPack>>(repository.iconPacks()).map { it.id })
        } finally {
            httpClient.close()
        }
    }

    @Test
    fun firstImportSucceedsAfterUnrelatedPackUpdateReorderAndFailedSameSourceImport() = runTest {
        val firstImportReached = CompletableDeferred<Unit>()
        val releaseFirstImport = CompletableDeferred<Unit>()
        var rawPackAttempts = 0
        var packAManifest = packJson("a-v1" to firstIconUrl)
        val requestMutex = Mutex()
        val httpClient = HttpClient(
            MockEngine { request ->
                when (request.url.toString()) {
                    packAUrl -> respond(
                        content = packAManifest,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    packBUrl -> respond(
                        content = packJson("b-v1" to secondIconUrl),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    rawPackUrl -> {
                        val attempt = requestMutex.withLock { ++rawPackAttempts }
                        when (attempt) {
                            1 -> {
                                firstImportReached.complete(Unit)
                                releaseFirstImport.await()
                                respond(
                                    content = packJson("target-v1" to replacementIconUrl),
                                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            }
                            else -> respondError(HttpStatusCode.InternalServerError)
                        }
                    }
                    else -> respondError(HttpStatusCode.NotFound)
                }
            },
        )
        try {
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = MemoryFileSystem(),
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )

            val packA = assertSuccess<IconPack>(repository.importOrUpdate(packAUrl))
            val packB = assertSuccess<IconPack>(repository.importOrUpdate(packBUrl))

            // Suspend first import of rawPackUrl (initially absent).
            val targetImportJob = async { repository.importOrUpdate(rawPackUrl) }
            firstImportReached.await()

            // Perform unrelated pack update, reorder, and a failed same-source import while targetImportJob is in flight.
            packAManifest = packJson("a-v2" to firstIconUrl)
            assertSuccess<IconPack>(repository.update(packA.id))
            assertSuccess<List<IconPack>>(repository.reorder(listOf(packB.id, packA.id)))
            assertIs<DomainResult.Failure>(repository.importOrUpdate(rawPackUrl))

            // Releasing the original first import must still succeed and preserve unrelated mutations.
            releaseFirstImport.complete(Unit)
            val importedTarget = assertSuccess<IconPack>(targetImportJob.await())
            assertEquals(listOf("target-v1"), importedTarget.icons.map { it.name })

            val persisted = assertSuccess<List<IconPack>>(repository.iconPacks())
            assertEquals(listOf(packB.id, packA.id, importedTarget.id), persisted.map { it.id })
            assertEquals(listOf("a-v2"), persisted.first { it.id == packA.id }.icons.map { it.name })
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cacheIconsFirstConcurrentWriteInitializesStagingDirWithoutRacing() = runTest {
        val iconUrls = (1..4).map { "https://cdn.example.test/concurrent-$it.png" }
        val imageBytes = iconUrls.mapIndexed { index, url -> url to byteArrayOf((index + 1).toByte(), 42) }.toMap()
        val settingsStore = MemorySettingsStore()
        val fileSystem = MemoryFileSystem().apply {
            failOnConcurrentCreateDirectories = true
        }
        val barrierMutex = Mutex()
        var stagingCreateCallers = 0
        val allReachedStagingCreate = CompletableDeferred<Unit>()
        fileSystem.onCreateDirectoriesCheck = { path, existed ->
            if (!existed && path.contains("/staging-")) {
                val count = barrierMutex.withLock { ++stagingCreateCallers }
                if (count >= 2) {
                    allReachedStagingCreate.complete(Unit)
                }
                if (count == 1) {
                    // Yield so concurrent sibling tasks also check existence before directory is recorded.
                    yield()
                }
            }
        }
        val httpClient = iconPackHttpClient(
            packJson = {
                packJson(*iconUrls.mapIndexed { index, url -> "icon-$index" to url }.toTypedArray())
            },
            imageBytes = imageBytes,
        )
        try {
            val repository = repository(
                settingsStore = settingsStore,
                fileSystem = fileSystem,
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            val cached = assertSuccess<IconPack>(repository.cacheIcons(pack.id, iconUrls))
            assertEquals(4, cached.icons.count { it.localFilePath.isNotBlank() })
            cached.icons.forEach { icon ->
                assertTrue(fileSystem.exists(FileRef(icon.localFilePath)))
                assertContentEquals(imageBytes.getValue(icon.remoteUrl), fileSystem.readBytesSync(icon.localFilePath))
            }
            assertTrue(
                fileSystem.directoryPaths().none { it.contains("/staging-") },
                "Expected no staging directory left behind after successful concurrent batch",
            )
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cacheIconsFailureAndCancellationLeaveNoEmptyStagingDirectory() = runTest {
        val schedulerDispatcher = StandardTestDispatcher(testScheduler)
        val firstDownloadReached = CompletableDeferred<Unit>()
        val releaseFirstDownload = CompletableDeferred<Unit>()
        var failDownloads = true
        val httpClient = HttpClient(
            MockEngine { request ->
                when (request.url.toString()) {
                    rawPackUrl -> respond(
                        content = packJson("first" to firstIconUrl, "second" to secondIconUrl),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    firstIconUrl -> {
                        if (failDownloads) {
                            respondError(HttpStatusCode.InternalServerError)
                        } else {
                            firstDownloadReached.complete(Unit)
                            releaseFirstDownload.await()
                            respond(
                                content = byteArrayOf(1, 2, 3),
                                headers = headersOf(HttpHeaders.ContentType, "image/png"),
                            )
                        }
                    }
                    secondIconUrl -> respondError(HttpStatusCode.InternalServerError)
                    else -> respondError(HttpStatusCode.NotFound)
                }
            },
        )
        try {
            val fileSystem = MemoryFileSystem()
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            // Failure before any file write leaves no empty staging directory.
            assertIs<DomainResult.Failure>(repository.cacheIcons(pack.id, listOf(firstIconUrl, secondIconUrl)))
            assertTrue(
                fileSystem.directoryPaths().none { it.contains("/staging-") },
                "Expected no empty staging directory after failed downloads, found ${fileSystem.directoryPaths()}",
            )

            // Cancellation while download is in flight leaves no empty staging directory.
            failDownloads = false
            val job = async(schedulerDispatcher) { repository.cacheIcons(pack.id, listOf(firstIconUrl)) }
            runCurrent()
            firstDownloadReached.await()
            job.cancel()
            assertFailsWith<CancellationException> { job.await() }
            assertTrue(
                fileSystem.directoryPaths().none { it.contains("/staging-") },
                "Expected no empty staging directory after cancelled download, found ${fileSystem.directoryPaths()}",
            )
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancelDuringCommitRereadCleansUpBatchStagingAndPropagatesCancellation() = runTest {
        val schedulerDispatcher = StandardTestDispatcher(testScheduler)
        val settingsStore = MemorySettingsStore()
        val fileSystem = MemoryFileSystem()
        val client = iconPackHttpClient(
            packJson = { packJson("first" to firstIconUrl, "second" to secondIconUrl) },
            imageBytes = mapOf(
                firstIconUrl to byteArrayOf(11, 22),
                secondIconUrl to byteArrayOf(33, 44),
            ),
        )
        try {
            val repository = repository(settingsStore, fileSystem, client)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            var readCount = 0
            val commitRereadReached = CompletableDeferred<Unit>()
            val releaseCommitReread = CompletableDeferred<Unit>()
            settingsStore.onBeforeReadString = {
                readCount += 1
                // Read #1 is snapshotCacheBatch, Read #2 is commitCachedIcons's readRecordsResult().
                if (readCount == 2) {
                    commitRereadReached.complete(Unit)
                    releaseCommitReread.await()
                }
            }

            val cacheJob = async(schedulerDispatcher) {
                repository.cacheIcons(pack.id, listOf(firstIconUrl, secondIconUrl))
            }
            runCurrent()
            commitRereadReached.await()

            assertTrue(
                fileSystem.filePaths().any { it.contains("/staging-") },
                "Expected staged files to exist before commit reread cancellation",
            )

            cacheJob.cancel()
            releaseCommitReread.complete(Unit)
            assertFailsWith<CancellationException> { cacheJob.await() }

            assertTrue(
                fileSystem.filePaths().none { it.contains("/staging-") },
                "Expected all staged files to be cleaned up when cancelled during commit reread, found ${fileSystem.filePaths()}",
            )
            assertTrue(
                fileSystem.directoryPaths().none { it.contains("/staging-") },
                "Expected staging directory to be cleaned up when cancelled during commit reread, found ${fileSystem.directoryPaths()}",
            )

            settingsStore.onBeforeReadString = null
            val persisted = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
            assertTrue(persisted.icons.all { it.localFilePath.isBlank() })
        } finally {
            client.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancelAfterCommitWritePersistsPreservesCommittedFinalFilesAndCleansStaging() = runTest {
        val schedulerDispatcher = StandardTestDispatcher(testScheduler)
        val settingsStore = MemorySettingsStore()
        val fileSystem = MemoryFileSystem()
        val firstBytes = byteArrayOf(11, 22, 33)
        val secondBytes = byteArrayOf(44, 55, 66)
        val client = iconPackHttpClient(
            packJson = { packJson("first" to firstIconUrl, "second" to secondIconUrl) },
            imageBytes = mapOf(firstIconUrl to firstBytes, secondIconUrl to secondBytes),
        )
        try {
            val repository = repository(settingsStore, fileSystem, client)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            val writePersisted = CompletableDeferred<Unit>()
            val releaseAfterWrite = CompletableDeferred<Unit>()
            settingsStore.onAfterWriteString = { _, _ ->
                writePersisted.complete(Unit)
                releaseAfterWrite.await()
            }

            val cacheJob = async(schedulerDispatcher) {
                repository.cacheIcons(pack.id, listOf(firstIconUrl, secondIconUrl))
            }
            runCurrent()
            writePersisted.await()

            // Cancel while writeRecords has already persisted to storage and is returning to caller dispatcher.
            cacheJob.cancel()
            releaseAfterWrite.complete(Unit)
            assertFailsWith<CancellationException> { cacheJob.await() }

            settingsStore.onAfterWriteString = null
            assertTrue(
                fileSystem.filePaths().none { it.contains("/staging-") },
                "Expected batch staging files to be cleaned up, found ${fileSystem.filePaths()}",
            )
            assertTrue(
                fileSystem.directoryPaths().none { it.contains("/staging-") },
                "Expected batch staging directory to be cleaned up, found ${fileSystem.directoryPaths()}",
            )

            val persisted = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
            assertEquals(2, persisted.icons.count { it.localFilePath.isNotBlank() })
            persisted.icons.forEach { icon ->
                assertTrue(
                    fileSystem.exists(FileRef(icon.localFilePath)),
                    "Expected persisted final file to remain intact after post-write cancel: ${icon.localFilePath}",
                )
            }
            assertContentEquals(firstBytes, fileSystem.readBytesSync(persisted.icons.first { it.remoteUrl == firstIconUrl }.localFilePath))
            assertContentEquals(secondBytes, fileSystem.readBytesSync(persisted.icons.first { it.remoteUrl == secondIconUrl }.localFilePath))
        } finally {
            client.close()
        }
    }

    @Test
    fun postWriteErrorAfterCommitWritePersistsPreservesCommittedFinalFilesAndCleansStaging() = runTest {
        val settingsStore = MemorySettingsStore()
        val fileSystem = MemoryFileSystem()
        val firstBytes = byteArrayOf(71, 72, 73)
        val secondBytes = byteArrayOf(81, 82, 83)
        val client = iconPackHttpClient(
            packJson = { packJson("first" to firstIconUrl, "second" to secondIconUrl) },
            imageBytes = mapOf(firstIconUrl to firstBytes, secondIconUrl to secondBytes),
        )
        try {
            val repository = repository(settingsStore, fileSystem, client)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            settingsStore.onAfterWriteString = { _, _ ->
                error("injected post-write flush error")
            }

            val failure = assertIs<DomainResult.Failure>(repository.cacheIcons(pack.id, listOf(firstIconUrl, secondIconUrl)))
            assertIs<DomainError.ExternalFailure>(failure.error)

            settingsStore.onAfterWriteString = null
            assertTrue(
                fileSystem.filePaths().none { it.contains("/staging-") },
                "Expected batch staging files to be cleaned up after post-write error",
            )
            assertTrue(
                fileSystem.directoryPaths().none { it.contains("/staging-") },
                "Expected batch staging directory to be cleaned up after post-write error",
            )

            val persisted = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
            assertEquals(2, persisted.icons.count { it.localFilePath.isNotBlank() })
            persisted.icons.forEach { icon ->
                assertTrue(
                    fileSystem.exists(FileRef(icon.localFilePath)),
                    "Expected persisted final file to remain intact after post-write error: ${icon.localFilePath}",
                )
            }
            assertContentEquals(firstBytes, fileSystem.readBytesSync(persisted.icons.first { it.remoteUrl == firstIconUrl }.localFilePath))
            assertContentEquals(secondBytes, fileSystem.readBytesSync(persisted.icons.first { it.remoteUrl == secondIconUrl }.localFilePath))
        } finally {
            client.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancelAfterDeleteWritePersistsStillAdvancesPackRevisionToBlockStaleDownload() = runTest {
        val schedulerDispatcher = StandardTestDispatcher(testScheduler)
        val settingsStore = MemorySettingsStore()
        val fileSystem = MemoryFileSystem()
        val oldBytes = byteArrayOf(1, 2, 3)
        val newBytes = byteArrayOf(9, 8, 7)
        val oldDownloadReached = CompletableDeferred<Unit>()
        val releaseOldDownload = CompletableDeferred<Unit>()
        var iconRequestCount = 0
        val requestMutex = Mutex()
        val httpClient = HttpClient(
            MockEngine { request ->
                when (request.url.toString()) {
                    rawPackUrl -> respond(
                        content = packJson("first" to firstIconUrl),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    firstIconUrl -> {
                        val call = requestMutex.withLock { ++iconRequestCount }
                        if (call == 1) {
                            oldDownloadReached.complete(Unit)
                            releaseOldDownload.await()
                            respond(content = oldBytes, headers = headersOf(HttpHeaders.ContentType, "image/png"))
                        } else {
                            respond(content = newBytes, headers = headersOf(HttpHeaders.ContentType, "image/png"))
                        }
                    }
                    else -> respondError(HttpStatusCode.NotFound)
                }
            },
        )
        try {
            val repository = repository(settingsStore, fileSystem, httpClient)
            val initialPack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            // 1. Start cacheIcons on initialPack and suspend while holding oldBytes.
            val staleCacheJob = async(schedulerDispatcher) {
                repository.cacheIcons(initialPack.id, listOf(firstIconUrl))
            }
            runCurrent()
            oldDownloadReached.await()

            // 2. Delete initialPack, but cancel right after writeRecords persisted removal.
            val deleteWritePersisted = CompletableDeferred<Unit>()
            val releaseDeleteWrite = CompletableDeferred<Unit>()
            settingsStore.onAfterWriteString = { _, _ ->
                deleteWritePersisted.complete(Unit)
                releaseDeleteWrite.await()
            }
            val deleteJob = async(schedulerDispatcher) {
                repository.delete(initialPack.id, clearServerIcons = false)
            }
            runCurrent()
            deleteWritePersisted.await()
            deleteJob.cancel()
            releaseDeleteWrite.complete(Unit)
            assertFailsWith<CancellationException> { deleteJob.await() }
            settingsStore.onAfterWriteString = null

            // 3. Re-import the same manifest URL so packId and cacheGeneration are reused.
            val rebuiltPack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            assertEquals(initialPack.id, rebuiltPack.id)
            assertTrue(rebuiltPack.icons.single().localFilePath.isBlank())

            // 4. Release stale download; it must be rejected because delete's persisted write advanced pack revision.
            releaseOldDownload.complete(Unit)
            val staleResult = staleCacheJob.await()
            assertIs<DomainResult.Failure>(
                staleResult,
                "Expected stale download to be rejected after delete persisted removal and was cancelled before returning",
            )
            assertIs<DomainError.Validation>(staleResult.error)

            val afterStale = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
            assertTrue(afterStale.icons.single().localFilePath.isBlank())
            assertTrue(fileSystem.filePaths().none { it.contains("/staging-") })

            val freshlyCached = assertSuccess<IconPack>(repository.cacheIcons(rebuiltPack.id, listOf(firstIconUrl)))
            assertContentEquals(newBytes, fileSystem.readBytesSync(freshlyCached.icons.single().localFilePath))
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancelAfterUpdateWritePersistsStillAdvancesPackRevisionToBlockStaleUpdate() = runTest {
        val schedulerDispatcher = StandardTestDispatcher(testScheduler)
        val settingsStore = MemorySettingsStore()
        val fileSystem = MemoryFileSystem()
        val manifestA = packJson("a-icon" to firstIconUrl)
        val manifestB = packJson("b-icon" to replacementIconUrl)
        val staleUpdateReached = CompletableDeferred<Unit>()
        val releaseStaleUpdate = CompletableDeferred<Unit>()
        var requestCount = 0
        val requestMutex = Mutex()
        val httpClient = HttpClient(
            MockEngine { request ->
                when (request.url.toString()) {
                    rawPackUrl -> {
                        val call = requestMutex.withLock { ++requestCount }
                        when (call) {
                            1 -> respond(content = manifestA, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                            2 -> {
                                // Stale update holding manifest A
                                staleUpdateReached.complete(Unit)
                                releaseStaleUpdate.await()
                                respond(content = manifestA, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                            }
                            else -> respond(content = manifestB, headers = headersOf(HttpHeaders.ContentType, "application/json"))
                        }
                    }
                    else -> respondError(HttpStatusCode.NotFound)
                }
            },
        )
        try {
            val repository = repository(settingsStore, fileSystem, httpClient)
            val packA = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            // 1. Start stale update that captures initial packRevision and suspends in MockEngine.
            val staleUpdateJob = async(schedulerDispatcher) { repository.update(packA.id) }
            runCurrent()
            staleUpdateReached.await()

            // 2. Run a newer update to manifest B, cancelling right after writeRecords has persisted B.
            val updateWritePersisted = CompletableDeferred<Unit>()
            val releaseUpdateWrite = CompletableDeferred<Unit>()
            settingsStore.onAfterWriteString = { _, _ ->
                updateWritePersisted.complete(Unit)
                releaseUpdateWrite.await()
            }
            val newerUpdateJob = async(schedulerDispatcher) { repository.update(packA.id) }
            runCurrent()
            updateWritePersisted.await()
            newerUpdateJob.cancel()
            releaseUpdateWrite.complete(Unit)
            assertFailsWith<CancellationException> { newerUpdateJob.await() }
            settingsStore.onAfterWriteString = null

            // Confirm manifest B actually persisted.
            val persistedAfterCancel = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
            assertEquals(listOf("b-icon"), persistedAfterCancel.icons.map { it.name })

            // 3. Release stale update holding manifest A; it must be rejected and NOT overwrite persisted B.
            releaseStaleUpdate.complete(Unit)
            val staleResult = staleUpdateJob.await()
            assertIs<DomainResult.Failure>(
                staleResult,
                "Expected stale update to be rejected after newer update persisted before post-write cancellation",
            )
            assertIs<DomainError.Validation>(staleResult.error)

            val finalPersisted = assertSuccess<List<IconPack>>(repository.iconPacks()).single()
            assertEquals(listOf("b-icon"), finalPersisted.icons.map { it.name })
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun deleteSuspendedAfterServerSnapshotCoordinatesWithSetServerIconWithoutDanglingReference() = runTest {
        val schedulerDispatcher = StandardTestDispatcher(testScheduler)
        val settingsStore = MemorySettingsStore()
        val fileSystem = MemoryFileSystem()
        val baseServers = FakeServerRepository()
        val targetServerId = assertSuccess<List<ServerProfile>>(baseServers.servers()).first().id
        val serversSnapshotTaken = CompletableDeferred<Unit>()
        val releaseDeleteAfterSnapshot = CompletableDeferred<Unit>()
        var interceptServers = false
        val serverRepository = HookedServerRepository(
            delegate = baseServers,
            onAfterServers = {
                if (interceptServers) {
                    interceptServers = false
                    serversSnapshotTaken.complete(Unit)
                    releaseDeleteAfterSnapshot.await()
                }
            },
        )
        val client = iconPackHttpClient(
            packJson = { packJson("first" to firstIconUrl) },
            imageBytes = mapOf(firstIconUrl to byteArrayOf(5, 6, 7, 8)),
        )
        try {
            val repository = repository(settingsStore, fileSystem, client, serverRepository = serverRepository)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            val cachedPack = assertSuccess<IconPack>(repository.cacheIcons(pack.id, listOf(firstIconUrl)))
            val cachedIcon = cachedPack.icons.single()
            assertTrue(cachedIcon.localFilePath.isNotBlank())

            // 1. Start delete and suspend right after it reads unoccupied server snapshot.
            interceptServers = true
            val deleteJob = async(schedulerDispatcher) {
                repository.delete(pack.id, clearServerIcons = false)
            }
            runCurrent()
            serversSnapshotTaken.await()

            // 2. Concurrently attempt setServerIcon with the previously cached localFilePath.
            val setIconJob = async(schedulerDispatcher) {
                repository.setServerIcon(targetServerId, cachedIcon)
            }
            runCurrent()

            // 3. Resume delete and wait for both to finish.
            releaseDeleteAfterSnapshot.complete(Unit)
            val deleteResult = deleteJob.await()
            val setIconResult = setIconJob.await()

            assertSuccess<Unit>(deleteResult)
            val setFailure = assertIs<DomainResult.Failure>(
                setIconResult,
                "Expected setServerIcon to fail once delete holds lock and removes the pack",
            )
            assertIs<DomainError.NotFound>(setFailure.error)

            val serverAfter = assertSuccess<List<ServerProfile>>(baseServers.servers()).first { it.id == targetServerId }
            assertEquals(
                null,
                serverAfter.customIcon,
                "Server must never hold a dangling reference to a deleted icon pack file",
            )
            assertFalse(fileSystem.exists(FileRef(cachedIcon.localFilePath)))
        } finally {
            client.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun setServerIconBeforeDeletePreventsDanglingReferenceForBothClearModes() = runTest {
        val schedulerDispatcher = StandardTestDispatcher(testScheduler)
        val iconBytes = byteArrayOf(15, 16, 17, 18)

        // Subcase A: setServerIcon binds first, concurrent delete(clearServerIcons = false) must fail with Validation
        // and keep the file intact so the server reference remains valid.
        run {
            val settingsStore = MemorySettingsStore()
            val fileSystem = MemoryFileSystem()
            val baseServers = FakeServerRepository()
            val targetServerId = assertSuccess<List<ServerProfile>>(baseServers.servers()).first().id
            val bindingReached = CompletableDeferred<Unit>()
            val releaseBinding = CompletableDeferred<Unit>()
            val serverRepository = HookedServerRepository(
                delegate = baseServers,
                onBeforeUpdateCustomIcon = { _, icon ->
                    if (icon != null && !bindingReached.isCompleted) {
                        bindingReached.complete(Unit)
                        releaseBinding.await()
                    }
                },
            )
            val client = iconPackHttpClient(
                packJson = { packJson("first" to firstIconUrl) },
                imageBytes = mapOf(firstIconUrl to iconBytes),
            )
            try {
                val repository = repository(settingsStore, fileSystem, client, serverRepository = serverRepository)
                val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
                val cachedIcon = assertSuccess<IconPack>(repository.cacheIcons(pack.id, listOf(firstIconUrl))).icons.single()

                val setIconJob = async(schedulerDispatcher) {
                    repository.setServerIcon(targetServerId, cachedIcon)
                }
                runCurrent()
                bindingReached.await()

                val deleteJob = async(schedulerDispatcher) {
                    repository.delete(pack.id, clearServerIcons = false)
                }
                runCurrent()

                releaseBinding.complete(Unit)
                assertSuccess<Unit>(setIconJob.await())
                val deleteFailure = assertIs<DomainResult.Failure>(deleteJob.await())
                assertIs<DomainError.Validation>(deleteFailure.error)

                val serverAfter = assertSuccess<List<ServerProfile>>(baseServers.servers()).first { it.id == targetServerId }
                val boundIcon = serverAfter.customIcon
                assertTrue(boundIcon != null, "Expected server to keep valid customIcon binding")
                assertEquals(cachedIcon.localFilePath, boundIcon.localFilePath)
                assertTrue(fileSystem.exists(FileRef(boundIcon.localFilePath)))
                assertContentEquals(iconBytes, fileSystem.readBytesSync(boundIcon.localFilePath))
            } finally {
                client.close()
            }
        }

        // Subcase B: setServerIcon binds first, concurrent delete(clearServerIcons = true) must clear the server icon
        // and remove the pack files, leaving no dangling reference.
        run {
            val settingsStore = MemorySettingsStore()
            val fileSystem = MemoryFileSystem()
            val baseServers = FakeServerRepository()
            val targetServerId = assertSuccess<List<ServerProfile>>(baseServers.servers()).first().id
            val bindingReached = CompletableDeferred<Unit>()
            val releaseBinding = CompletableDeferred<Unit>()
            val serverRepository = HookedServerRepository(
                delegate = baseServers,
                onBeforeUpdateCustomIcon = { _, icon ->
                    if (icon != null && !bindingReached.isCompleted) {
                        bindingReached.complete(Unit)
                        releaseBinding.await()
                    }
                },
            )
            val client = iconPackHttpClient(
                packJson = { packJson("first" to firstIconUrl) },
                imageBytes = mapOf(firstIconUrl to iconBytes),
            )
            try {
                val repository = repository(settingsStore, fileSystem, client, serverRepository = serverRepository)
                val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
                val cachedIcon = assertSuccess<IconPack>(repository.cacheIcons(pack.id, listOf(firstIconUrl))).icons.single()

                val setIconJob = async(schedulerDispatcher) {
                    repository.setServerIcon(targetServerId, cachedIcon)
                }
                runCurrent()
                bindingReached.await()

                val deleteJob = async(schedulerDispatcher) {
                    repository.delete(pack.id, clearServerIcons = true)
                }
                runCurrent()

                releaseBinding.complete(Unit)
                assertSuccess<Unit>(setIconJob.await())
                assertSuccess<Unit>(deleteJob.await())

                val serverAfter = assertSuccess<List<ServerProfile>>(baseServers.servers()).first { it.id == targetServerId }
                assertEquals(null, serverAfter.customIcon, "Expected delete(clearServerIcons=true) to clear server icon")
                assertFalse(fileSystem.exists(FileRef(cachedIcon.localFilePath)))
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun deleteOccupiedPackEmitsTypedServerCountCodeForOneAndTwoServers() = runTest {
        val settingsStore = MemorySettingsStore()
        val fileSystem = MemoryFileSystem()
        val serverRepository = FakeServerRepository()
        val servers = assertSuccess<List<ServerProfile>>(serverRepository.servers())
        assertTrue(servers.size >= 2, "Expected FakeServerRepository to seed at least two servers")
        val serverOneId = servers[0].id
        val serverTwoId = servers[1].id
        val client = iconPackHttpClient(
            packJson = { packJson("first" to firstIconUrl) },
            imageBytes = mapOf(firstIconUrl to byteArrayOf(1, 2, 3, 4)),
        )
        try {
            val repository = repository(settingsStore, fileSystem, client, serverRepository = serverRepository)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            val cachedIcon = assertSuccess<IconPack>(repository.cacheIcons(pack.id, listOf(firstIconUrl))).icons.single()

            assertSuccess<Unit>(repository.setServerIcon(serverOneId, cachedIcon))
            val singleFailure = assertIs<DomainResult.Failure>(repository.delete(pack.id, clearServerIcons = false))
            val singleValidation = assertIs<DomainError.Validation>(singleFailure.error)
            assertEquals(DomainErrorCode.IconPackOccupiedByServers(1), singleValidation.code)

            assertSuccess<Unit>(repository.setServerIcon(serverTwoId, cachedIcon))
            val multiFailure = assertIs<DomainResult.Failure>(repository.delete(pack.id, clearServerIcons = false))
            val multiValidation = assertIs<DomainError.Validation>(multiFailure.error)
            assertEquals(DomainErrorCode.IconPackOccupiedByServers(2), multiValidation.code)
        } finally {
            client.close()
        }
    }

    @Test
    fun importRejectsUnsafeSourceUrlsWithoutIssuingRequestsOrLeakingUrlsInLogs() = runTest {
        val blockedUrls = listOf(
            "http://127.0.0.1:18080/pack.json",
            "http://127.0.0.2/pack.json",
            "http://localhost:8080/pack.json",
            "http://localhost./pack.json",
            "http://sub.localhost/pack.json",
            "http://printer.local/pack.json",
            "http://169.254.169.254/latest/meta-data/",
            "http://10.0.0.1/pack.json",
            "http://172.16.0.1/pack.json",
            "http://192.168.1.1/pack.json",
            "http://[::1]:8080/pack.json",
            "http://[fe80::1]/pack.json",
            "http://[fc00::1]/pack.json",
            "http://[fd12::1]/pack.json",
            "http://[::ffff:127.0.0.1]/pack.json",
            "http://[::ffff:169.254.169.254]/pack.json",
            "http://2130706433/pack.json",
            "http://0x7f000001/pack.json",
            "file:///etc/passwd",
            "ftp://cdn.example.test/pack.json",
            "javascript:alert(1)",
            "https://user:secret@cdn.example.test/pack.json",
        )
        val requestedUrls = mutableListOf<String>()
        val logger = RecordingLogger()
        val client = HttpClient(
            MockEngine { request ->
                requestedUrls += request.url.toString()
                respond(packJson(), headers = headersOf(HttpHeaders.ContentType, "application/json"))
            },
        )
        try {
            val repository = repository(MemorySettingsStore(), MemoryFileSystem(), client, logger)
            blockedUrls.forEach { blockedUrl ->
                val result = repository.importOrUpdate(blockedUrl)
                val failure = assertIs<DomainResult.Failure>(result, "Expected rejection for $blockedUrl")
                val error = assertIs<DomainError.Validation>(failure.error, "Expected Validation error for $blockedUrl")
                assertEquals(DomainErrorCode.IconPackInvalidSourceUrl, error.code, "Unexpected code for $blockedUrl")
            }
            assertTrue(requestedUrls.isEmpty(), "Expected no HTTP requests for blocked URLs, got: $requestedUrls")
            logger.assertPrivate(*blockedUrls.toTypedArray(), "127.0.0.1", "169.254.169.254", "user:secret", "etc/passwd")
        } finally {
            client.close()
        }
    }

    @Test
    fun importRejectsManifestContainingUnsafeIconUrlsBeforeCaching() = runTest {
        val manifestUrl = "https://pack.example.invalid/pack.json"
        val unsafeIconUrls = listOf(
            "http://127.0.0.1:18080/internal-marker",
            "http://169.254.169.254/internal-marker",
            "http://10.0.0.5/internal.png",
            "http://192.168.1.5/internal.png",
            "http://[::1]/internal.png",
            "http://[::ffff:127.0.0.1]/internal.png",
            "file:///etc/passwd",
            "https://user:pass@cdn.example.test/icon.png",
        )
        unsafeIconUrls.forEach { unsafeIconUrl ->
            val requestedUrls = mutableListOf<String>()
            val logger = RecordingLogger()
            val client = HttpClient(
                MockEngine { request ->
                    requestedUrls += request.url.toString()
                    respond(
                        content = packJson("unsafe-icon" to unsafeIconUrl),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                },
            )
            try {
                val repository = repository(MemorySettingsStore(), MemoryFileSystem(), client, logger)
                val result = repository.importOrUpdate(manifestUrl)
                val failure = assertIs<DomainResult.Failure>(result, "Expected rejection for icon URL $unsafeIconUrl")
                val error = assertIs<DomainError.Validation>(failure.error)
                assertIs<DomainErrorCode.IconPackInvalidIconUrl>(error.code)
                assertEquals(listOf(manifestUrl), requestedUrls)
                logger.assertPrivate(unsafeIconUrl, "unsafe-icon")
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun cacheIconsRejectsPersistedUnsafeIconUrlsWithoutIssuingRequests() = runTest {
        val loopbackIconUrl = "http://127.0.0.1:18080/internal-marker"
        val linkLocalIconUrl = "http://169.254.169.254/internal-marker"
        val settingsStore = MemorySettingsStore().apply {
            setString(
                "iconPacks.v1",
                """{"packs":[{"id":"pack-legacy","sourceUrl":"$rawPackUrl","name":"Legacy","icons":[{"name":"loopback","remoteUrl":"$loopbackIconUrl"},{"name":"metadata","remoteUrl":"$linkLocalIconUrl"}]}]}""",
            )
        }
        val requestedUrls = mutableListOf<String>()
        val logger = RecordingLogger()
        val client = HttpClient(
            MockEngine { request ->
                requestedUrls += request.url.toString()
                respond(byteArrayOf(1, 2, 3), headers = headersOf(HttpHeaders.ContentType, "image/png"))
            },
        )
        try {
            val repository = repository(settingsStore, MemoryFileSystem(), client, logger)
            val result = repository.cacheIcons(
                me.paxton.yanamix.domain.icon.IconPackId("pack-legacy"),
                listOf(loopbackIconUrl, linkLocalIconUrl),
            )
            val failure = assertIs<DomainResult.Failure>(result)
            val error = assertIs<DomainError.Validation>(failure.error)
            assertIs<DomainErrorCode.IconPackInvalidIconUrl>(error.code)
            assertTrue(requestedUrls.isEmpty(), "Expected no HTTP requests for persisted unsafe icon URLs, got: $requestedUrls")
            logger.assertPrivate(loopbackIconUrl, linkLocalIconUrl)
        } finally {
            client.close()
        }
    }

    @Test
    fun importRejectsHostResolvingToPrivateLoopbackOrLinkLocalIpWithoutIssuingRequest() = runTest {
        val blockedResolvedIps = listOf(
            byteArrayOf(127, 0, 0, 1),
            byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()),
            byteArrayOf(10, 0, 0, 1),
            byteArrayOf(172.toByte(), 16, 0, 1),
            byteArrayOf(192.toByte(), 168.toByte(), 1, 1),
            ByteArray(16).apply { this[15] = 1 }, // ::1
            ByteArray(16).apply { this[0] = 0xFE.toByte(); this[1] = 0x80.toByte(); this[15] = 1 }, // fe80::1
            ByteArray(16).apply { this[0] = 0xFC.toByte(); this[15] = 1 }, // fc00::1
        )
        blockedResolvedIps.forEach { resolvedIp ->
            val requestedUrls = mutableListOf<String>()
            val client = HttpClient(
                MockEngine { request ->
                    requestedUrls += request.url.toString()
                    respond(packJson(), headers = headersOf(HttpHeaders.ContentType, "application/json"))
                },
            )
            try {
                val repository = repository(
                    settingsStore = MemorySettingsStore(),
                    fileSystem = MemoryFileSystem(),
                    httpClient = client,
                    resolveHostAddresses = { listOf(resolvedIp) },
                )
                val result = repository.importOrUpdate("https://rebind.example.test/pack.json")
                val failure = assertIs<DomainResult.Failure>(result)
                val error = assertIs<DomainError.Validation>(failure.error)
                assertEquals(DomainErrorCode.IconPackInvalidSourceUrl, error.code)
                assertTrue(requestedUrls.isEmpty(), "Expected no HTTP request when DNS resolves to non-public IP")
            } finally {
                client.close()
            }
        }
    }

    @Test
    fun redirectsToInternalTargetsAreBlockedBeforeRequestingTarget() = runTest {
        val internalManifestTarget = "http://127.0.0.1:18080/internal-pack.json"
        val internalIconTarget = "http://169.254.169.254/latest/meta-data/"
        val requestedUrls = mutableListOf<String>()
        val logger = RecordingLogger()
        val client = HttpClient(
            MockEngine { request ->
                val url = request.url.toString()
                requestedUrls += url
                when (url) {
                    packAUrl -> respond(
                        content = "",
                        status = HttpStatusCode.Found,
                        headers = headersOf(HttpHeaders.Location, internalManifestTarget),
                    )
                    rawPackUrl -> respond(
                        content = packJson("first" to firstIconUrl),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    firstIconUrl -> respond(
                        content = "",
                        status = HttpStatusCode.TemporaryRedirect,
                        headers = headersOf(HttpHeaders.Location, internalIconTarget),
                    )
                    else -> error("Blocked redirect target should never be requested: $url")
                }
            },
        )
        try {
            val repository = repository(MemorySettingsStore(), MemoryFileSystem(), client, logger)

            val manifestResult = repository.importOrUpdate(packAUrl)
            val manifestError = assertIs<DomainError.Validation>(assertIs<DomainResult.Failure>(manifestResult).error)
            assertEquals(DomainErrorCode.IconPackInvalidSourceUrl, manifestError.code)

            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            val iconResult = repository.cacheIcons(pack.id, listOf(firstIconUrl))
            val iconError = assertIs<DomainError.Validation>(assertIs<DomainResult.Failure>(iconResult).error)
            assertIs<DomainErrorCode.IconPackInvalidIconUrl>(iconError.code)

            assertFalse(internalManifestTarget in requestedUrls)
            assertFalse(internalIconTarget in requestedUrls)
            logger.assertPrivate(internalManifestTarget, internalIconTarget)
        } finally {
            client.close()
        }
    }

    @Test
    fun publicRedirectSucceedsAndExcessiveRedirectHopsFail() = runTest {
        val redirectedIconUrl = "https://cdn.example.test/redirected.png"
        val expectedBytes = byteArrayOf(7, 8, 9)
        val client = HttpClient(
            MockEngine { request ->
                val url = request.url.toString()
                when {
                    url == rawPackUrl -> respond(
                        content = packJson("first" to firstIconUrl),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    url == firstIconUrl -> respond(
                        content = "",
                        status = HttpStatusCode.Found,
                        headers = headersOf(HttpHeaders.Location, redirectedIconUrl),
                    )
                    url == redirectedIconUrl -> respond(
                        content = expectedBytes,
                        headers = headersOf(HttpHeaders.ContentType, "image/png"),
                    )
                    url.startsWith("https://cdn.example.test/loop/") -> respond(
                        content = "",
                        status = HttpStatusCode.Found,
                        headers = headersOf(HttpHeaders.Location, "https://cdn.example.test/loop/next"),
                    )
                    else -> respondError(HttpStatusCode.NotFound)
                }
            },
        )
        try {
            val fileSystem = MemoryFileSystem()
            val repository = repository(MemorySettingsStore(), fileSystem, client)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            val cached = assertSuccess<IconPack>(repository.cacheIcons(pack.id, listOf(firstIconUrl)))
            assertContentEquals(expectedBytes, fileSystem.readBytes(FileRef(cached.icons.single().localFilePath)))

            val loopResult = repository.importOrUpdate("https://cdn.example.test/loop/start")
            val loopError = assertIs<DomainError.ExternalFailure>(assertIs<DomainResult.Failure>(loopResult).error)
            assertIs<DomainErrorCode.IconPackRequestFailed>(loopError.code)
        } finally {
            client.close()
        }
    }

    @Test
    fun importAllowsManifestWithMoreThanFiveHundredValidIconsWithinByteLimit() = runTest {
        val largeIconCount = 501
        val icons = (1..largeIconCount).map { idx ->
            "icon-$idx" to "https://cdn.example.test/icon-$idx.png"
        }
        val manifestJson = packJson(*icons.toTypedArray())
        assertTrue(
            manifestJson.encodeToByteArray().size.toLong() < RealIconPackRepository.MAX_MANIFEST_BYTES,
            "Test manifest should remain well below MAX_MANIFEST_BYTES",
        )
        val targetIconUrl = icons.last().second
        val requestedUrls = mutableListOf<String>()
        val client = iconPackHttpClient(
            packJson = { manifestJson },
            imageBytes = mapOf(targetIconUrl to byteArrayOf(7, 8, 9)),
            requests = requestedUrls,
        )
        try {
            val repository = repository(MemorySettingsStore(), MemoryFileSystem(), client)
            val imported = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))
            assertEquals(largeIconCount, imported.icons.size)
            assertEquals(listOf(rawPackUrl), requestedUrls)

            val cached = assertSuccess<IconPack>(repository.cacheIcons(imported.id, listOf(targetIconUrl)))
            assertEquals(largeIconCount, cached.icons.size)
            assertEquals(1, cached.icons.count { it.localFilePath.isNotBlank() })
            assertTrue(cached.icons.last().localFilePath.isNotBlank())
            assertEquals(listOf(rawPackUrl, targetIconUrl), requestedUrls)
        } finally {
            client.close()
        }
    }

    @Test
    fun importRejectsOversizedManifestByContentLengthAndByStream() = runTest {
        val oversizedBytes = ByteArray(RealIconPackRepository.MAX_MANIFEST_BYTES.toInt() + 1) { 'a'.code.toByte() }
        val client = HttpClient(
            MockEngine { request ->
                when (request.url.toString()) {
                    packAUrl -> respond(
                        content = byteArrayOf(),
                        headers = headersOf(
                            HttpHeaders.ContentType to listOf("application/json"),
                            HttpHeaders.ContentLength to listOf((RealIconPackRepository.MAX_MANIFEST_BYTES + 1).toString()),
                        ),
                    )
                    packBUrl -> respond(
                        content = ByteReadChannel(oversizedBytes),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    else -> respondError(HttpStatusCode.NotFound)
                }
            },
        )
        try {
            val repository = repository(MemorySettingsStore(), MemoryFileSystem(), client)

            val byHeader = assertIs<DomainError.ExternalFailure>(
                assertIs<DomainResult.Failure>(repository.importOrUpdate(packAUrl)).error,
            )
            assertEquals(DomainErrorCode.IconPackPayloadTooLarge(RealIconPackRepository.MAX_MANIFEST_BYTES), byHeader.code)

            val byStream = assertIs<DomainError.ExternalFailure>(
                assertIs<DomainResult.Failure>(repository.importOrUpdate(packBUrl)).error,
            )
            assertEquals(DomainErrorCode.IconPackPayloadTooLarge(RealIconPackRepository.MAX_MANIFEST_BYTES), byStream.code)
        } finally {
            client.close()
        }
    }

    @Test
    fun cacheIconsRejectsOversizedIconByContentLengthAndByStream() = runTest {
        val oversizedIconBytes = ByteArray(RealIconPackRepository.MAX_ICON_BYTES.toInt() + 1) { 1 }
        val client = HttpClient(
            MockEngine { request ->
                when (request.url.toString()) {
                    rawPackUrl -> respond(
                        content = packJson("header-too-big" to firstIconUrl, "stream-too-big" to secondIconUrl),
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    firstIconUrl -> respond(
                        content = byteArrayOf(),
                        headers = headersOf(
                            HttpHeaders.ContentType to listOf("image/png"),
                            HttpHeaders.ContentLength to listOf((RealIconPackRepository.MAX_ICON_BYTES + 1).toString()),
                        ),
                    )
                    secondIconUrl -> respond(
                        content = ByteReadChannel(oversizedIconBytes),
                        headers = headersOf(HttpHeaders.ContentType, "image/png"),
                    )
                    else -> respondError(HttpStatusCode.NotFound)
                }
            },
        )
        try {
            val fileSystem = MemoryFileSystem()
            val repository = repository(MemorySettingsStore(), fileSystem, client)
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            val byHeader = assertIs<DomainError.ExternalFailure>(
                assertIs<DomainResult.Failure>(repository.cacheIcons(pack.id, listOf(firstIconUrl))).error,
            )
            assertEquals(DomainErrorCode.IconPackPayloadTooLarge(RealIconPackRepository.MAX_ICON_BYTES), byHeader.code)

            val byStream = assertIs<DomainError.ExternalFailure>(
                assertIs<DomainResult.Failure>(repository.cacheIcons(pack.id, listOf(secondIconUrl))).error,
            )
            assertEquals(DomainErrorCode.IconPackPayloadTooLarge(RealIconPackRepository.MAX_ICON_BYTES), byStream.code)
            assertTrue(fileSystem.filePaths().isEmpty())
        } finally {
            client.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun reorderAndSetServerIconCompleteWithoutBlockingDuringMoveStagingCleanupAndRetiredDelete() = runTest {
        val packCUrl = "https://raw.githubusercontent.com/owner/repo/main/icons/c.json"
        val schedulerDispatcher = StandardTestDispatcher(testScheduler)
        val httpClient = HttpClient(MockEngine) {
            engine {
                dispatcher = schedulerDispatcher
                addHandler { request ->
                    when (request.url.toString()) {
                        packAUrl -> respond(
                            content = packJson("first" to firstIconUrl),
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        packBUrl -> respond(
                            content = packJson("second" to secondIconUrl),
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        packCUrl -> respond(
                            content = packJson("third" to replacementIconUrl),
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        firstIconUrl -> respond(byteArrayOf(1, 2, 3), headers = headersOf(HttpHeaders.ContentType, "image/png"))
                        secondIconUrl -> respond(byteArrayOf(4, 5, 6), headers = headersOf(HttpHeaders.ContentType, "image/png"))
                        replacementIconUrl -> respond(byteArrayOf(7, 8, 9), headers = headersOf(HttpHeaders.ContentType, "image/png"))
                        else -> respondError(HttpStatusCode.NotFound)
                    }
                }
            }
        }
        try {
            val serverRepository = FakeServerRepository()
            val targetServerId = assertSuccess(serverRepository.servers()).first().id
            val fileSystem = MemoryFileSystem()
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                serverRepository = serverRepository,
            )
            val packA = assertSuccess<IconPack>(repository.importOrUpdate(packAUrl))
            val packB = assertSuccess<IconPack>(repository.importOrUpdate(packBUrl))
            val packC = assertSuccess<IconPack>(repository.importOrUpdate(packCUrl))
            val cachedBIcon = assertSuccess<IconPack>(repository.cacheIcons(packB.id, listOf(secondIconUrl))).icons.single()

            // 1. Suspend inside moveAtomically during icon promotion: reorder & setServerIcon must complete immediately.
            val moveBlocked = CompletableDeferred<Unit>()
            val releaseMove = CompletableDeferred<Unit>()
            fileSystem.onBeforeMoveAtomically = { source, _ ->
                if (source.contains("/staging-") && moveBlocked.complete(Unit)) {
                    releaseMove.await()
                }
            }
            val moveBatchJob = async(schedulerDispatcher) { repository.cacheIcons(packA.id, listOf(firstIconUrl)) }
            runCurrent()
            moveBlocked.await()

            val reorderedDuringMove = assertSuccess<List<IconPack>>(repository.reorder(listOf(packB.id, packA.id, packC.id)))
            assertEquals(listOf(packB.id, packA.id, packC.id), reorderedDuringMove.map { it.id })
            assertSuccess<Unit>(repository.setServerIcon(targetServerId, cachedBIcon))
            assertFalse(moveBatchJob.isCompleted)

            releaseMove.complete(Unit)
            fileSystem.onBeforeMoveAtomically = null
            assertSuccess<IconPack>(moveBatchJob.await())

            // 2. Suspend inside cleanupBatchStaging (fileSystem.delete on staging dir): reorder & setServerIcon must not block.
            val cleanupBlocked = CompletableDeferred<Unit>()
            val releaseCleanup = CompletableDeferred<Unit>()
            fileSystem.onBeforeDelete = { path ->
                if (path.contains("/staging-") && cleanupBlocked.complete(Unit)) {
                    releaseCleanup.await()
                }
            }
            val cleanupBatchJob = async(schedulerDispatcher) { repository.cacheIcons(packC.id, listOf(replacementIconUrl)) }
            runCurrent()
            cleanupBlocked.await()

            val reorderedDuringCleanup = assertSuccess<List<IconPack>>(repository.reorder(listOf(packC.id, packB.id, packA.id)))
            assertEquals(listOf(packC.id, packB.id, packA.id), reorderedDuringCleanup.map { it.id })
            assertSuccess<Unit>(repository.setServerIcon(targetServerId, cachedBIcon))
            assertFalse(cleanupBatchJob.isCompleted)

            releaseCleanup.complete(Unit)
            fileSystem.onBeforeDelete = null
            assertSuccess<IconPack>(cleanupBatchJob.await())

            // 3. Suspend inside deleteRecursively of retired pack directory: reorder & setServerIcon must not block.
            val retiredDeleteBlocked = CompletableDeferred<Unit>()
            val releaseRetiredDelete = CompletableDeferred<Unit>()
            fileSystem.onBeforeDeleteRecursively = { target ->
                if (target.startsWith("/cache/icon-packs/.retiring-") && retiredDeleteBlocked.complete(Unit)) {
                    releaseRetiredDelete.await()
                }
            }
            val deleteJob = async(schedulerDispatcher) { repository.delete(packA.id, clearServerIcons = false) }
            runCurrent()
            retiredDeleteBlocked.await()

            val reorderedDuringDelete = assertSuccess<List<IconPack>>(repository.reorder(listOf(packB.id, packC.id)))
            assertEquals(listOf(packB.id, packC.id), reorderedDuringDelete.map { it.id })
            assertSuccess<Unit>(repository.setServerIcon(targetServerId, cachedBIcon))
            assertFalse(deleteJob.isCompleted)

            releaseRetiredDelete.complete(Unit)
            fileSystem.onBeforeDeleteRecursively = null
            assertSuccess<Unit>(deleteJob.await())
            assertTrue(fileSystem.filePaths().none { it.contains(".retiring-") })
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun overlappingBatchPromotionRollbackDoesNotDeleteFileInFlightForOtherBatch() = runTest {
        val schedulerDispatcher = StandardTestDispatcher(testScheduler)
        val firstBytes = byteArrayOf(10, 20, 30)
        val secondBytes = byteArrayOf(40, 50, 60)
        val httpClient = HttpClient(MockEngine) {
            engine {
                dispatcher = schedulerDispatcher
                addHandler { request ->
                    when (request.url.toString()) {
                        rawPackUrl -> respond(
                            content = packJson("first" to firstIconUrl, "second" to secondIconUrl),
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        firstIconUrl -> respond(firstBytes, headers = headersOf(HttpHeaders.ContentType, "image/png"))
                        secondIconUrl -> respond(secondBytes, headers = headersOf(HttpHeaders.ContentType, "image/png"))
                        else -> respondError(HttpStatusCode.NotFound)
                    }
                }
            }
        }
        try {
            val fileSystem = MemoryFileSystem()
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            val batchBInPromotion = CompletableDeferred<Unit>()
            val releaseBatchB = CompletableDeferred<Unit>()
            val batchAFailSecondMove = CompletableDeferred<Unit>()
            var firstMoveCount = 0
            var moveCallsForSecond = 0
            fileSystem.onBeforeMoveAtomically = { source, _ ->
                if (source.contains("/staging-1/")) {
                    // Batch B is batch #1: suspend while holding in-flight claim on firstIconUrl.
                    if (batchBInPromotion.complete(Unit)) {
                        releaseBatchB.await()
                    }
                } else if (source.contains("/staging-2/")) {
                    // Batch A is batch #2: allow its first icon move, then fail its second icon move.
                    firstMoveCount += 1
                    if (firstMoveCount == 2) {
                        moveCallsForSecond += 1
                        batchAFailSecondMove.complete(Unit)
                        error("injected move failure on second icon")
                    }
                }
            }

            // Batch B caches firstIconUrl and suspends inside promotion after registering in-flight path.
            val batchB = async(schedulerDispatcher) { repository.cacheIcons(pack.id, listOf(firstIconUrl)) }
            runCurrent()
            batchBInPromotion.await()

            // Batch A overlaps on firstIconUrl, promotes it, then fails while promoting secondIconUrl.
            val batchA = async(schedulerDispatcher) { repository.cacheIcons(pack.id, listOf(firstIconUrl, secondIconUrl)) }
            runCurrent()
            batchAFailSecondMove.await()
            val batchAResult = batchA.await()
            assertIs<DomainResult.Failure>(batchAResult)
            assertEquals(1, moveCallsForSecond)

            // Batch A's rollback MUST NOT delete firstIconUrl because Batch B still has it in-flight.
            assertTrue(
                fileSystem.filePaths().any { !it.contains("/staging-") },
                "Expected overlapping in-flight final file to survive Batch A rollback",
            )

            // Release Batch B and verify it commits cleanly with intact bytes.
            releaseBatchB.complete(Unit)
            val committed = assertSuccess<IconPack>(batchB.await())
            val firstPath = committed.icons.single { it.name == "first" }.localFilePath
            assertTrue(firstPath.isNotBlank())
            assertTrue(fileSystem.exists(FileRef(firstPath)))
            assertContentEquals(firstBytes, fileSystem.readBytesSync(firstPath))
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun overlappingBatchRollbackAfterUnregisterDoesNotDeleteSubsequentBatchFile() = runTest {
        val schedulerDispatcher = StandardTestDispatcher(testScheduler)
        val batchABytes = byteArrayOf(11, 22, 33)
        val batchBBytes = byteArrayOf(77, 88, 99)
        val secondBytes = byteArrayOf(44, 55, 66)
        var firstIconRequests = 0
        val httpClient = HttpClient(MockEngine) {
            engine {
                dispatcher = schedulerDispatcher
                addHandler { request ->
                    when (request.url.toString()) {
                        rawPackUrl -> respond(
                            content = packJson("first" to firstIconUrl, "second" to secondIconUrl),
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                        firstIconUrl -> {
                            firstIconRequests += 1
                            val payload = if (firstIconRequests == 1) batchABytes else batchBBytes
                            respond(payload, headers = headersOf(HttpHeaders.ContentType, "image/png"))
                        }
                        secondIconUrl -> respond(secondBytes, headers = headersOf(HttpHeaders.ContentType, "image/png"))
                        else -> respondError(HttpStatusCode.NotFound)
                    }
                }
            }
        }
        try {
            val fileSystem = MemoryFileSystem()
            val repository = repository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )
            val pack = assertSuccess<IconPack>(repository.importOrUpdate(rawPackUrl))

            val batchAFailSecondMove = CompletableDeferred<Unit>()
            val batchARollbackDeleteEntered = CompletableDeferred<Unit>()
            val releaseBatchARollbackDelete = CompletableDeferred<Unit>()
            var batchAMoveCount = 0
            fileSystem.onBeforeMoveAtomically = { source, _ ->
                if (source.contains("/staging-1/")) {
                    // Batch A promotes firstIconUrl, then fails when promoting secondIconUrl.
                    batchAMoveCount += 1
                    if (batchAMoveCount == 2) {
                        batchAFailSecondMove.complete(Unit)
                        error("injected move failure on second icon")
                    }
                }
            }
            fileSystem.onBeforeDelete = { path ->
                // Pause Batch A after it releases cacheMutationMutex and right before deleting the rolled-back final file.
                if (!path.contains("/staging-") && batchARollbackDeleteEntered.complete(Unit)) {
                    releaseBatchARollbackDelete.await()
                }
            }

            // Batch A promotes firstIconUrl, fails on secondIconUrl, unregisters in-flight claim, and pauses before delete.
            val batchA = async(schedulerDispatcher) {
                repository.cacheIcons(pack.id, listOf(firstIconUrl, secondIconUrl))
            }
            runCurrent()
            batchAFailSecondMove.await()
            batchARollbackDeleteEntered.await()

            // While Batch A is suspended right before its out-of-lock delete, Batch B caches and commits firstIconUrl.
            val batchBCommitted = assertSuccess<IconPack>(repository.cacheIcons(pack.id, listOf(firstIconUrl)))
            val committedFirstPath = batchBCommitted.icons.single { it.name == "first" }.localFilePath
            assertTrue(committedFirstPath.isNotBlank())
            assertTrue(fileSystem.exists(FileRef(committedFirstPath)))
            assertContentEquals(batchBBytes, fileSystem.readBytesSync(committedFirstPath))
            assertFalse(batchA.isCompleted)

            // Resume Batch A rollback delete; it must only delete its own isolated path and never touch Batch B's file.
            releaseBatchARollbackDelete.complete(Unit)
            val batchAResult = batchA.await()
            assertIs<DomainResult.Failure>(batchAResult)

            assertTrue(
                fileSystem.exists(FileRef(committedFirstPath)),
                "Batch A rollback must not delete file committed by subsequent Batch B",
            )
            assertContentEquals(batchBBytes, fileSystem.readBytesSync(committedFirstPath))
            val persistedPack = assertSuccess<List<IconPack>>(repository.iconPacks()).single { it.id == pack.id }
            assertEquals(committedFirstPath, persistedPack.icons.single { it.name == "first" }.localFilePath)
            assertTrue(fileSystem.filePaths().none { it.contains(".retiring-") || it.contains("/staging-") })

            // Subsequent cacheIcons call sees the intact cached file without re-downloading.
            val cachedAgain = assertSuccess<IconPack>(repository.cacheIcons(pack.id, listOf(firstIconUrl)))
            assertEquals(committedFirstPath, cachedAgain.icons.single { it.name == "first" }.localFilePath)
            assertEquals(2, firstIconRequests)
            assertContentEquals(batchBBytes, fileSystem.readBytesSync(committedFirstPath))
        } finally {
            httpClient.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cacheIconsPromotionPerformsZeroReadOrExtraWriteAndKeepsMutexWaitConstantAcrossBatchSizes() = runTest {
        val schedulerDispatcher = StandardTestDispatcher(testScheduler)

        suspend fun measureMutexWaitAndIo(iconCount: Int): Triple<Long, Int, Int> {
            val iconEntries = (1..iconCount).map { idx ->
                "icon-$idx" to "https://cdn.example.test/perf-$idx.png"
            }
            val iconUrls = iconEntries.map { it.second }
            val httpClient = HttpClient(MockEngine) {
                engine {
                    dispatcher = schedulerDispatcher
                    addHandler { request ->
                        val url = request.url.toString()
                        when (url) {
                            packAUrl -> respond(
                                content = packJson(*iconEntries.toTypedArray()),
                                headers = headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                            packBUrl -> respond(
                                content = packJson(),
                                headers = headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                            else -> respond(
                                content = byteArrayOf(url.length.toByte()),
                                headers = headersOf(HttpHeaders.ContentType, "image/png"),
                            )
                        }
                    }
                }
            }
            try {
                val fileSystem = MemoryFileSystem()
                val repository = repository(
                    settingsStore = MemorySettingsStore(),
                    fileSystem = fileSystem,
                    httpClient = httpClient,
                    maxConcurrentDownloads = 4,
                )
                val packA = assertSuccess<IconPack>(repository.importOrUpdate(packAUrl))
                val packB = assertSuccess<IconPack>(repository.importOrUpdate(packBUrl))

                val firstPromotionEntered = CompletableDeferred<Unit>()
                fileSystem.onBeforeMoveAtomically = { _, _ ->
                    firstPromotionEntered.complete(Unit)
                    delay(15L)
                }
                fileSystem.onBeforeDelete = { _ ->
                    delay(5L)
                }

                val batchJob = async(schedulerDispatcher) { repository.cacheIcons(packA.id, iconUrls) }
                runCurrent()
                firstPromotionEntered.await()

                val reorderStart = currentTime
                val reordered = assertSuccess<List<IconPack>>(repository.reorder(listOf(packB.id, packA.id)))
                val reorderWaitMs = currentTime - reorderStart
                assertEquals(listOf(packB.id, packA.id), reordered.map { it.id })

                val cached = assertSuccess<IconPack>(batchJob.await())
                assertEquals(iconCount, cached.icons.count { it.localFilePath.isNotBlank() })
                return Triple(reorderWaitMs, fileSystem.readCount, fileSystem.writeCount)
            } finally {
                httpClient.close()
            }
        }

        val (smallWaitMs, smallReads, smallWrites) = measureMutexWaitAndIo(iconCount = 4)
        val (largeWaitMs, largeReads, largeWrites) = measureMutexWaitAndIo(iconCount = 40)

        // Promotion must never read back or rewrite staged files (only 1 write per icon in Phase 2 staging).
        assertEquals(0, smallReads)
        assertEquals(4, smallWrites)
        assertEquals(0, largeReads)
        assertEquals(40, largeWrites)
        // Concurrent reorder must not wait behind per-icon promotion moves or staging cleanup.
        assertEquals(0L, smallWaitMs)
        assertEquals(0L, largeWaitMs)
    }

    private fun repository(
        settingsStore: MemorySettingsStore,
        fileSystem: MemoryFileSystem,
        httpClient: HttpClient,
        logger: AppLogger? = null,
        serverRepository: ServerRepository = FakeServerRepository(),
        maxConcurrentDownloads: Int = RealIconPackRepository.DEFAULT_MAX_CONCURRENT_DOWNLOADS,
        resolveHostAddresses: suspend (String) -> List<ByteArray> = { emptyList() },
    ): RealIconPackRepository = RealIconPackRepository(
        settingsStore = settingsStore,
        fileSystem = fileSystem,
        serverRepository = serverRepository,
        httpClient = httpClient,
        logger = logger,
        maxConcurrentDownloads = maxConcurrentDownloads,
        resolveHostAddresses = resolveHostAddresses,
    )

    private fun iconPackHttpClient(
        packJson: () -> String,
        imageBytes: Map<String, ByteArray>,
        requests: MutableList<String>? = null,
    ): HttpClient {
        val requestsMutex = Mutex()
        return HttpClient(
            MockEngine { request ->
                val url = request.url.toString()
                if (requests != null) {
                    requestsMutex.withLock { requests.add(url) }
                }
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
    }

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

    private class HookedServerRepository(
        private val delegate: ServerRepository,
        private val onAfterServers: (suspend () -> Unit)? = null,
        private val onBeforeUpdateCustomIcon: (suspend (ServerId, ServerCustomIcon?) -> Unit)? = null,
    ) : ServerRepository by delegate {
        override suspend fun servers(): DomainResult<List<ServerProfile>> {
            val result = delegate.servers()
            onAfterServers?.invoke()
            return result
        }

        override suspend fun updateServerCustomIcon(
            serverId: ServerId,
            icon: ServerCustomIcon?,
        ): DomainResult<Unit> {
            onBeforeUpdateCustomIcon?.invoke(serverId, icon)
            return delegate.updateServerCustomIcon(serverId, icon)
        }
    }

    private class MemorySettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        var failNextStringWrite: Boolean = false
        var onBeforeReadString: (suspend (String) -> Unit)? = null
        var onAfterWriteString: (suspend (String, String?) -> Unit)? = null

        override suspend fun readString(key: String): String? {
            onBeforeReadString?.invoke(key)
            return strings[key]
        }

        fun setString(key: String, value: String) {
            strings[key] = value
        }

        override suspend fun writeString(key: String, value: String?) {
            if (failNextStringWrite) {
                failNextStringWrite = false
                error("injected settings write failure")
            }
            if (value == null) strings.remove(key) else strings[key] = value
            onAfterWriteString?.invoke(key, value)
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
        val moves = mutableListOf<Pair<String, String>>()
        var readCount: Int = 0
            private set
        var writeCount: Int = 0
            private set
        var onWrite: ((String) -> Unit)? = null
        var onBeforeDelete: (suspend (String) -> Unit)? = null
        var onBeforeDeleteRecursively: (suspend (String) -> Unit)? = null
        var onBeforeMoveAtomically: (suspend (String, String) -> Unit)? = null
        var onCreateDirectoriesCheck: (suspend (String, Boolean) -> Unit)? = null
        var failOnConcurrentCreateDirectories: Boolean = false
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
            return path in files ||
                path in createdDirectories ||
                files.keys.any { it.startsWith("$path/") } ||
                createdDirectories.any { it.startsWith("$path/") }
        }

        override suspend fun readBytes(file: FileRef): ByteArray {
            readCount += 1
            return files[normalizePath(file.value)] ?: error("file not found: ${file.value}")
        }

        override suspend fun writeBytes(file: FileRef, bytes: ByteArray) {
            writeCount += 1
            val path = normalizePath(file.value)
            files[path] = bytes
            onWrite?.invoke(path)
        }

        override suspend fun delete(file: FileRef) {
            val path = normalizePath(file.value)
            onBeforeDelete?.invoke(path)
            files.remove(path)
            createdDirectories.remove(path)
        }

        override suspend fun deleteRecursively(directory: FileRef, allowedRoot: FileRef) {
            val root = normalizePath(allowedRoot.value)
            val target = normalizePath(directory.value)
            check(target != root && target.startsWith("$root/")) {
                "Refusing to recursively delete $target outside $root"
            }
            onBeforeDeleteRecursively?.invoke(target)
            recursiveDeletes += target to root
            files.keys.filter { it == target || it.startsWith("$target/") }.forEach(files::remove)
            createdDirectories.filter { it == target || it.startsWith("$target/") }
                .forEach(createdDirectories::remove)
        }

        override suspend fun createDirectories(directory: FileRef) {
            val path = normalizePath(directory.value)
            val existedBefore = path in createdDirectories
            onCreateDirectoriesCheck?.invoke(path, existedBefore)
            if (failOnConcurrentCreateDirectories && !existedBefore && path in createdDirectories) {
                error("Failed to create directory: $path")
            }
            createdDirectories += path
        }

        override suspend fun moveAtomically(source: FileRef, target: FileRef) {
            val sourcePath = normalizePath(source.value)
            val targetPath = normalizePath(target.value)
            onBeforeMoveAtomically?.invoke(sourcePath, targetPath)
            moves += sourcePath to targetPath
            if (sourcePath in files) {
                files[targetPath] = files.remove(sourcePath)!!
                return
            }
            val matchingFiles = files.keys.filter { it.startsWith("$sourcePath/") }
            val matchingDirs = createdDirectories.filter { it == sourcePath || it.startsWith("$sourcePath/") }
            check(matchingFiles.isNotEmpty() || matchingDirs.isNotEmpty()) {
                "Source path not found: ${source.value}"
            }
            matchingFiles.forEach { oldPath ->
                val bytes = files.remove(oldPath)!!
                files[targetPath + oldPath.removePrefix(sourcePath)] = bytes
            }
            matchingDirs.forEach { oldDir ->
                createdDirectories.remove(oldDir)
                createdDirectories += targetPath + oldDir.removePrefix(sourcePath)
            }
        }

        fun filePaths(): Set<String> = files.keys.toSet()

        fun directoryPaths(): Set<String> = createdDirectories.toSet()

        fun readBytesSync(path: String): ByteArray = files.getValue(normalizePath(path))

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
