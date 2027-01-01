package me.paxton.yanamix.feature.iconmanagement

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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.data.icon.RealIconPackRepository
import me.paxton.yanamix.data.fake.FakeServerRepository
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.icon.IconPack
import me.paxton.yanamix.platform.api.file.AppDirectories
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.storage.SettingsStore

@OptIn(ExperimentalCoroutinesApi::class)
class IconManagementStateHolderTest {
    @Test
    fun staleImportFailureAfterDeleteAndReimportPreservesLatestUiListSelectionCacheAndInFlightOperation() = runTest {
        val manifestA = packJson(name = "Pack A", iconName = "first", iconUrl = firstIconUrl)
        val manifestB = packJson(name = "Pack B", iconName = "replacement", iconUrl = replacementIconUrl)
        val manifestBUpdated = packJson(name = "Pack B v2", iconName = "replacement", iconUrl = replacementIconUrl)
        val replacementBytes = byteArrayOf(7, 8, 9, 10)

        val staleImportReached = CompletableDeferred<Unit>()
        val releaseStaleImport = CompletableDeferred<Unit>()
        val activeUpdateReached = CompletableDeferred<Unit>()
        val releaseActiveUpdate = CompletableDeferred<Unit>()

        var packRequests = 0
        val requestMutex = Mutex()
        val fileSystem = MemoryFileSystem()
        val httpClient = HttpClient(
            MockEngine { request ->
                when (request.url.toString()) {
                    rawPackUrl -> {
                        val callIndex = requestMutex.withLock { ++packRequests }
                        when (callIndex) {
                            // 1: initial seed import of pack A
                            1 -> respond(
                                content = manifestA,
                                headers = headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                            // 2: stale holder.importPack(rawPackUrl) request A (suspended)
                            2 -> {
                                staleImportReached.complete(Unit)
                                releaseStaleImport.await()
                                respond(
                                    content = manifestA,
                                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            }
                            // 3: new holder.importPack(rawPackUrl) request B after delete
                            3 -> respond(
                                content = manifestB,
                                headers = headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                            // 4: active holder.updatePack(packB.id) in flight when stale A fails
                            else -> {
                                activeUpdateReached.complete(Unit)
                                releaseActiveUpdate.await()
                                respond(
                                    content = manifestBUpdated,
                                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            }
                        }
                    }
                    replacementIconUrl -> respond(
                        content = replacementBytes,
                        headers = headersOf(HttpHeaders.ContentType, "image/png"),
                    )
                    else -> respondError(HttpStatusCode.NotFound)
                }
            },
        )

        try {
            val repository = RealIconPackRepository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                serverRepository = FakeServerRepository(),
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )

            // Seed pack A before constructing production holder.
            val initialPackA = assertIs<DomainResult.Success<IconPack>>(repository.importOrUpdate(rawPackUrl)).value
            val holder = IconManagementStateHolder(
                iconPackRepository = repository,
                mode = IconManagementMode.ManageOnly,
                scope = this,
            )
            val loadedState = holder.state.first { it is IconManagementUiState.Content } as IconManagementUiState.Content
            assertEquals(listOf("Pack A"), loadedState.packs.map { it.name })
            assertEquals(initialPackA.id.value, loadedState.selectedPackId)

            // 1. Trigger stale import A via production holder and suspend it in MockEngine.
            holder.importPack(rawPackUrl)
            staleImportReached.await()

            // 2. Delete pack A, import pack B from same source, and cache B's icon via production holder.
            holder.deleteSelectedPack(confirmClearServerIcons = false)
            holder.state.first { state ->
                state is IconManagementUiState.Content &&
                    state.packs.isEmpty() &&
                    state.operation == IconManagementOperation.Idle
            }

            holder.importPack(rawPackUrl)
            val afterImportBState = holder.state.first { state ->
                state is IconManagementUiState.Content &&
                    state.packs.singleOrNull()?.name == "Pack B" &&
                    state.operation == IconManagementOperation.Idle
            } as IconManagementUiState.Content
            val packB = afterImportBState.packs.single()
            assertEquals(packB.id.value, afterImportBState.selectedPackId)

            holder.cacheVisibleIcons(packB, listOf(replacementIconUrl))
            val afterCacheBState = holder.state.first { state ->
                state is IconManagementUiState.Content &&
                    state.packs.singleOrNull()?.icons?.singleOrNull()?.localFilePath?.isNotBlank() == true
            } as IconManagementUiState.Content
            val cachedBPath = afterCacheBState.packs.single().icons.single().localFilePath
            assertTrue(cachedBPath.isNotBlank())
            assertContentEquals(replacementBytes, fileSystem.readBytes(FileRef(cachedBPath)))

            // 3. Start a new in-flight updatePack operation on pack B before releasing stale A.
            holder.updatePack(packB.id.value)
            activeUpdateReached.await()
            val inFlightState = holder.state.first { state ->
                state is IconManagementUiState.Content &&
                    state.operation == IconManagementOperation.Updating &&
                    state.updatingPackId == packB.id.value
            } as IconManagementUiState.Content
            assertEquals(IconManagementOperation.Updating, inFlightState.operation)
            assertEquals(packB.id.value, inFlightState.updatingPackId)

            // 4. Release stale import A (which fails with Validation) and wait for its error message to arrive.
            releaseStaleImport.complete(Unit)
            val uiAfterStaleFailure = holder.state.first { state ->
                state is IconManagementUiState.Content &&
                    state.message != inFlightState.message
            } as IconManagementUiState.Content

            val persistedPacks = assertIs<DomainResult.Success<List<IconPack>>>(repository.iconPacks()).value
            assertEquals(1, persistedPacks.size)
            assertEquals("Pack B", persistedPacks.single().name)
            assertEquals(listOf("replacement"), persistedPacks.single().icons.map { it.name })
            assertEquals(cachedBPath, persistedPacks.single().icons.single().localFilePath)
            assertContentEquals(replacementBytes, fileSystem.readBytes(FileRef(cachedBPath)))

            assertEquals(
                listOf("Pack B"),
                uiAfterStaleFailure.packs.map { it.name },
                "Expected stale import failure not to resurrect old pack A in UI",
            )
            assertEquals(
                listOf("replacement"),
                uiAfterStaleFailure.packs.single().icons.map { it.name },
            )
            assertEquals(
                packB.id.value,
                uiAfterStaleFailure.selectedPackId,
                "Expected latest selectedPackId to be preserved",
            )
            assertEquals(
                cachedBPath,
                uiAfterStaleFailure.packs.single().icons.single().localFilePath,
                "Expected cached icon path in UI to be preserved",
            )
            assertEquals(
                IconManagementOperation.Updating,
                uiAfterStaleFailure.operation,
                "Expected in-flight Updating operation not to be cleared by stale failure",
            )
            assertEquals(
                packB.id.value,
                uiAfterStaleFailure.updatingPackId,
                "Expected in-flight updatingPackId not to be cleared by stale failure",
            )

            // 5. Complete the active updatePack and verify clean Idle transition.
            releaseActiveUpdate.complete(Unit)
            val finalUi = holder.state.first { state ->
                state is IconManagementUiState.Content &&
                    state.operation == IconManagementOperation.Idle &&
                    state.packs.singleOrNull()?.name == "Pack B v2"
            } as IconManagementUiState.Content
            advanceUntilIdle()
            assertEquals(IconManagementOperation.Idle, finalUi.operation)
            assertEquals(null, finalUi.updatingPackId)
            assertEquals(listOf("Pack B v2"), finalUi.packs.map { it.name })
            assertEquals(cachedBPath, finalUi.packs.single().icons.single().localFilePath)
        } finally {
            httpClient.close()
        }
    }

    @Test
    fun staleFirstImportFailureAfterCreateAndDeleteDoesNotResurrectPackInRepositoryOrUi() = runTest {
        val manifestA = packJson(name = "Pack A", iconName = "first", iconUrl = firstIconUrl)
        val manifestB = packJson(name = "Pack B", iconName = "replacement", iconUrl = replacementIconUrl)

        val staleImportReached = CompletableDeferred<Unit>()
        val releaseStaleImport = CompletableDeferred<Unit>()
        var packRequests = 0
        val requestMutex = Mutex()
        val httpClient = HttpClient(
            MockEngine { request ->
                when (request.url.toString()) {
                    rawPackUrl -> {
                        val callIndex = requestMutex.withLock { ++packRequests }
                        when (callIndex) {
                            1 -> {
                                staleImportReached.complete(Unit)
                                releaseStaleImport.await()
                                respond(
                                    content = manifestA,
                                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            }
                            else -> respond(
                                content = manifestB,
                                headers = headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        }
                    }
                    else -> respondError(HttpStatusCode.NotFound)
                }
            },
        )

        try {
            val repository = RealIconPackRepository(
                settingsStore = MemorySettingsStore(),
                fileSystem = MemoryFileSystem(),
                serverRepository = FakeServerRepository(),
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )
            val holder = IconManagementStateHolder(
                iconPackRepository = repository,
                mode = IconManagementMode.ManageOnly,
                scope = this,
            )
            val initialUi = holder.state.first { it is IconManagementUiState.Content } as IconManagementUiState.Content
            assertEquals(emptyList(), initialUi.packs)

            // 1. Suspend first-time import A when no pack exists.
            holder.importPack(rawPackUrl)
            staleImportReached.await()

            // 2. Concurrent import B creates the pack, then user deletes B via holder.
            holder.importPack(rawPackUrl)
            holder.state.first { state ->
                state is IconManagementUiState.Content &&
                    state.packs.singleOrNull()?.name == "Pack B" &&
                    state.operation == IconManagementOperation.Idle
            }

            holder.deleteSelectedPack(confirmClearServerIcons = false)
            val afterDelete = holder.state.first { state ->
                state is IconManagementUiState.Content &&
                    state.packs.isEmpty() &&
                    state.selectedPackId == null &&
                    state.operation == IconManagementOperation.Idle
            } as IconManagementUiState.Content

            // 3. Release stale import A and wait for its completion (either failure message or pack change).
            releaseStaleImport.complete(Unit)
            val finalUi = holder.state.first { state ->
                state is IconManagementUiState.Content &&
                    (state.message != afterDelete.message || state.packs.isNotEmpty())
            } as IconManagementUiState.Content
            advanceUntilIdle()

            val persisted = assertIs<DomainResult.Success<List<IconPack>>>(repository.iconPacks()).value
            assertEquals(emptyList(), persisted, "Expected repository to stay empty after stale first import release")

            assertEquals(emptyList(), finalUi.packs, "Expected UI pack list to stay empty after stale first import failure")
            assertEquals(null, finalUi.selectedPackId)
            assertEquals(IconManagementOperation.Idle, finalUi.operation)
        } finally {
            httpClient.close()
        }
    }

    @Test
    fun staleSuccessfulRefreshAfterDeleteDoesNotResurrectDeletedPack() = runTest {
        val manifestA = packJson(name = "Pack A", iconName = "first", iconUrl = firstIconUrl)
        val manifestB = packJson(name = "Pack B", iconName = "replacement", iconUrl = replacementIconUrl)
        val replacementBytes = byteArrayOf(3, 4, 5, 6)

        val settingsStore = MemorySettingsStore()
        val fileSystem = MemoryFileSystem()
        val httpClient = HttpClient(
            MockEngine { request ->
                when (request.url.toString()) {
                    packAUrl -> respond(
                        content = manifestA,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    packBUrl -> respond(
                        content = manifestB,
                        headers = headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                    replacementIconUrl -> respond(
                        content = replacementBytes,
                        headers = headersOf(HttpHeaders.ContentType, "image/png"),
                    )
                    else -> respondError(HttpStatusCode.NotFound)
                }
            },
        )
        try {
            val repository = RealIconPackRepository(
                settingsStore = settingsStore,
                fileSystem = fileSystem,
                serverRepository = FakeServerRepository(),
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )
            val packA = assertIs<DomainResult.Success<IconPack>>(repository.importOrUpdate(packAUrl)).value
            val packB = assertIs<DomainResult.Success<IconPack>>(repository.importOrUpdate(packBUrl)).value
            val cachedPackB = assertIs<DomainResult.Success<IconPack>>(
                repository.cacheIcons(packB.id, listOf(replacementIconUrl)),
            ).value
            val cachedBPath = cachedPackB.icons.single().localFilePath
            assertTrue(cachedBPath.isNotBlank())

            val holder = IconManagementStateHolder(
                iconPackRepository = repository,
                mode = IconManagementMode.ManageOnly,
                scope = this,
            )
            val loaded = holder.state.first { it is IconManagementUiState.Content } as IconManagementUiState.Content
            assertEquals(listOf("Pack A", "Pack B"), loaded.packs.map { it.name })
            assertEquals(packA.id.value, loaded.selectedPackId)

            // Intercept refreshPacks()'s iconPacks() read right after updateAll() succeeds:
            // updateAll() reads records twice (snapshot + commit), then refreshPacks() performs the 3rd read.
            val staleRefreshReadCaptured = CompletableDeferred<Unit>()
            val releaseStaleRefresh = CompletableDeferred<Unit>()
            var readsSinceUpdateAll = 0
            settingsStore.onAfterReadString = { _, value ->
                readsSinceUpdateAll += 1
                if (readsSinceUpdateAll == 3) {
                    assertTrue(value.orEmpty().contains("Pack A"))
                    staleRefreshReadCaptured.complete(Unit)
                    releaseStaleRefresh.await()
                }
            }

            // 1. Trigger updateAll(); its refreshPacks() reads a list containing Pack A and suspends before returning.
            holder.updateAll()
            staleRefreshReadCaptured.await()

            // 2. Delete selected Pack A and wait until the new list without A is displayed and Idle.
            holder.deleteSelectedPack(confirmClearServerIcons = false)
            val afterDeleteUi = holder.state.first { state ->
                state is IconManagementUiState.Content &&
                    state.packs.map { it.name } == listOf("Pack B") &&
                    state.selectedPackId == packB.id.value &&
                    state.operation == IconManagementOperation.Idle
            } as IconManagementUiState.Content
            assertEquals(cachedBPath, afterDeleteUi.packs.single().icons.single().localFilePath)

            // 3. Release the stale successful refreshPacks() read from updateAll().
            releaseStaleRefresh.complete(Unit)
            advanceUntilIdle()

            val persisted = assertIs<DomainResult.Success<List<IconPack>>>(repository.iconPacks()).value
            val finalUi = assertIs<IconManagementUiState.Content>(holder.state.value)
            assertEquals(listOf("Pack B"), persisted.map { it.name })
            assertEquals(
                listOf("Pack B"),
                finalUi.packs.map { it.name },
                "Expected stale successful refreshPacks after delete not to resurrect deleted Pack A",
            )
            assertEquals(packB.id.value, finalUi.selectedPackId)
            assertEquals(cachedBPath, finalUi.packs.single().icons.single().localFilePath)
            assertEquals(IconManagementOperation.Idle, finalUi.operation)
        } finally {
            httpClient.close()
        }
    }

    @Test
    fun concurrentSuccessfulImportIsNotDroppedWhilePreservingInFlightOperationAndCache() = runTest {
        val manifestA = packJson(name = "Pack A", iconName = "first", iconUrl = firstIconUrl)
        val manifestB = packJson(name = "Pack B", iconName = "replacement", iconUrl = replacementIconUrl)
        val manifestBV2 = packJson(name = "Pack B v2", iconName = "replacement", iconUrl = replacementIconUrl)
        val replacementBytes = byteArrayOf(12, 13, 14, 15)

        val importAReached = CompletableDeferred<Unit>()
        val releaseImportA = CompletableDeferred<Unit>()
        val updateBReached = CompletableDeferred<Unit>()
        val releaseUpdateB = CompletableDeferred<Unit>()
        var packBRequests = 0
        val requestMutex = Mutex()

        val fileSystem = MemoryFileSystem()
        val httpClient = HttpClient(
            MockEngine { request ->
                when (request.url.toString()) {
                    packAUrl -> {
                        importAReached.complete(Unit)
                        releaseImportA.await()
                        respond(
                            content = manifestA,
                            headers = headersOf(HttpHeaders.ContentType, "application/json"),
                        )
                    }
                    packBUrl -> {
                        val call = requestMutex.withLock { ++packBRequests }
                        if (call == 1) {
                            respond(
                                content = manifestB,
                                headers = headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        } else {
                            updateBReached.complete(Unit)
                            releaseUpdateB.await()
                            respond(
                                content = manifestBV2,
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
            },
        )
        try {
            val repository = RealIconPackRepository(
                settingsStore = MemorySettingsStore(),
                fileSystem = fileSystem,
                serverRepository = FakeServerRepository(),
                httpClient = httpClient,
                maxConcurrentDownloads = 4,
            )
            val holder = IconManagementStateHolder(
                iconPackRepository = repository,
                mode = IconManagementMode.ManageOnly,
                scope = this,
            )
            holder.state.first { it is IconManagementUiState.Content }

            // 1. Start importPack(A) and suspend its network request.
            holder.importPack(packAUrl)
            importAReached.await()

            // 2. Concurrently import Pack B, cache its icon, and start an in-flight updatePack(B).
            holder.importPack(packBUrl)
            val afterImportB = holder.state.first { state ->
                state is IconManagementUiState.Content &&
                    state.packs.map { it.name } == listOf("Pack B") &&
                    state.operation == IconManagementOperation.Idle
            } as IconManagementUiState.Content
            val packB = afterImportB.packs.single()

            holder.cacheVisibleIcons(packB, listOf(replacementIconUrl))
            val afterCacheB = holder.state.first { state ->
                state is IconManagementUiState.Content &&
                    state.packs.singleOrNull()?.icons?.singleOrNull()?.localFilePath?.isNotBlank() == true
            } as IconManagementUiState.Content
            val cachedBPath = afterCacheB.packs.single().icons.single().localFilePath

            holder.updatePack(packB.id.value)
            updateBReached.await()
            holder.state.first { state ->
                state is IconManagementUiState.Content &&
                    state.operation == IconManagementOperation.Updating &&
                    state.updatingPackId == packB.id.value
            }

            // 3. Release importPack(A) so it genuinely succeeds while updatePack(B) is still in flight.
            releaseImportA.complete(Unit)
            val afterImportA = holder.state.first { state ->
                state is IconManagementUiState.Content &&
                    state.packs.map { it.name }.containsAll(listOf("Pack B", "Pack A"))
            } as IconManagementUiState.Content
            assertEquals(listOf("Pack B", "Pack A"), afterImportA.packs.map { it.name })
            assertEquals(packB.id.value, afterImportA.selectedPackId)
            assertEquals(cachedBPath, afterImportA.packs.first { it.id == packB.id }.icons.single().localFilePath)
            assertEquals(IconManagementOperation.Updating, afterImportA.operation)
            assertEquals(packB.id.value, afterImportA.updatingPackId)

            // 4. Complete updatePack(B) and verify UI matches repository cleanly.
            releaseUpdateB.complete(Unit)
            val finalUi = holder.state.first { state ->
                state is IconManagementUiState.Content &&
                    state.operation == IconManagementOperation.Idle &&
                    state.packs.any { it.name == "Pack B v2" }
            } as IconManagementUiState.Content
            advanceUntilIdle()

            val persisted = assertIs<DomainResult.Success<List<IconPack>>>(repository.iconPacks()).value
            assertEquals(persisted.map { it.name }, finalUi.packs.map { it.name })
            assertEquals(listOf("Pack B v2", "Pack A"), finalUi.packs.map { it.name })
            assertEquals(cachedBPath, finalUi.packs.first { it.id == packB.id }.icons.single().localFilePath)
            assertEquals(IconManagementOperation.Idle, finalUi.operation)
            assertEquals(null, finalUi.updatingPackId)
        } finally {
            httpClient.close()
        }
    }

    private fun packJson(name: String, iconName: String, iconUrl: String): String = """
        {
          "name": "$name",
          "description": "test pack",
          "icons": [
            {"name":"$iconName","url":"$iconUrl"}
          ]
        }
    """.trimIndent()

    private class MemorySettingsStore : SettingsStore {
        private val strings = mutableMapOf<String, String>()
        private val booleans = mutableMapOf<String, Boolean>()
        var onAfterReadString: (suspend (String, String?) -> Unit)? = null

        override suspend fun readString(key: String): String? {
            val value = strings[key]
            onAfterReadString?.invoke(key, value)
            return value
        }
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
            files.keys.filter { it == target || it.startsWith("$target/") }.forEach(files::remove)
            createdDirectories.filter { it == target || it.startsWith("$target/") }.forEach(createdDirectories::remove)
        }

        override suspend fun createDirectories(directory: FileRef) {
            createdDirectories += normalizePath(directory.value)
        }

        override suspend fun moveAtomically(source: FileRef, target: FileRef) {
            val sourcePath = normalizePath(source.value)
            val targetPath = normalizePath(target.value)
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
        const val rawPackUrl = "https://raw.githubusercontent.com/owner/repo/main/icons/pack.json"
        const val packAUrl = "https://raw.githubusercontent.com/owner/repo/main/icons/pack-a.json"
        const val packBUrl = "https://raw.githubusercontent.com/owner/repo/main/icons/pack-b.json"
        const val firstIconUrl = "https://cdn.example.test/first.png"
        const val replacementIconUrl = "https://cdn.example.test/replacement.png"
    }
}
