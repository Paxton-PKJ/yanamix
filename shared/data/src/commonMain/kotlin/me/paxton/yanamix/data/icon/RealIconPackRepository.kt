package me.paxton.yanamix.data.icon

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import me.paxton.yanamix.data.serialization.DataJson
import kotlin.text.encodeToByteArray
import me.paxton.yanamix.data.mapStorageErrors
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.icon.IconPack
import me.paxton.yanamix.domain.icon.IconPackDeletePreview
import me.paxton.yanamix.domain.icon.IconPackIcon
import me.paxton.yanamix.domain.icon.IconPackId
import me.paxton.yanamix.domain.icon.ServerCustomIcon
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.IconPackRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.platform.api.file.AppFileSystem
import me.paxton.yanamix.platform.api.file.FileRef
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.storage.SettingsStore

class RealIconPackRepository(
    private val settingsStore: SettingsStore,
    private val fileSystem: AppFileSystem,
    private val serverRepository: ServerRepository,
    httpClient: HttpClient? = null,
    private val logger: AppLogger? = null,
    // 限制单次批量缓存的并发下载数，防止大图标包滚动时产生无界并发 HTTP/磁盘 I/O，同时保持可配置便于测试与调优。
    private val maxConcurrentDownloads: Int = DEFAULT_MAX_CONCURRENT_DOWNLOADS,
) : IconPackRepository {
    init {
        require(maxConcurrentDownloads > 0) { "maxConcurrentDownloads must be positive" }
    }

    private val ownsHttpClient = httpClient == null
    private val httpClient = httpClient ?: HttpClient()

    fun close() {
        if (ownsHttpClient) httpClient.close()
    }

    // 仅保护元数据短临界区（快照读取与合并提交），绝不跨网络下载持锁，避免滚动缓存阻塞重排与选图标。
    private val cacheMutationMutex = Mutex()

    override suspend fun iconPacks(): DomainResult<List<IconPack>> = withStorageErrorMapping {
        DomainResult.Success(readRecords().map { it.toDomain() })
    }

    override suspend fun importOrUpdate(sourceUrl: String): DomainResult<IconPack> {
        val strings = iconPackRepositoryStrings()
        val normalizedUrl = normalizeSourceUrl(sourceUrl)
            ?: return DomainResult.Failure(DomainError.Validation(strings.blankSourceUrl))
        val remotePack = when (val fetched = fetchRemotePack(normalizedUrl)) {
            is DomainResult.Success -> fetched.value
            is DomainResult.Failure -> return fetched
        }
        val committed = when (
            val result = cacheMutationMutex.withLock {
                withStorageErrorMapping {
                    val current = readRecords()
                    val existing = current.firstOrNull { it.sourceUrl == normalizedUrl }
                    val next = buildPackRecord(normalizedUrl, remotePack, existing)
                    val staleGenerations = unreferencedGenerationDirectories(existing, next)
                    val updated = replaceRecordInList(current, next)
                    writeRecords(updated)
                    DomainResult.Success(next to staleGenerations)
                }
            }
        ) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        return when (val cleaned = deleteGenerationDirectories(committed.second)) {
            is DomainResult.Failure -> cleaned
            is DomainResult.Success -> DomainResult.Success(committed.first.toDomain())
        }
    }

    override suspend fun update(packId: IconPackId): DomainResult<IconPack> {
        val strings = iconPackRepositoryStrings()
        val sourceUrl = when (
            val snapshot = cacheMutationMutex.withLock {
                withStorageErrorMapping {
                    val existing = readRecords().find { it.id == packId.value }
                        ?: return@withStorageErrorMapping DomainResult.Failure(
                            DomainError.NotFound(strings.notFound(packId.value)),
                        )
                    DomainResult.Success(existing.sourceUrl)
                }
            }
        ) {
            is DomainResult.Success -> snapshot.value
            is DomainResult.Failure -> return snapshot
        }
        val remotePack = when (val fetched = fetchRemotePack(sourceUrl)) {
            is DomainResult.Success -> fetched.value
            is DomainResult.Failure -> return fetched
        }
        val committed = when (
            val result = cacheMutationMutex.withLock {
                withStorageErrorMapping {
                    val current = readRecords()
                    val existing = current.find { it.id == packId.value }
                        ?: return@withStorageErrorMapping DomainResult.Failure(
                            DomainError.NotFound(strings.notFound(packId.value)),
                        )
                    val next = buildPackRecord(existing.sourceUrl, remotePack, existing)
                    val staleGenerations = unreferencedGenerationDirectories(existing, next)
                    val updated = replaceRecordInList(current, next)
                    writeRecords(updated)
                    DomainResult.Success(next to staleGenerations)
                }
            }
        ) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        return when (val cleaned = deleteGenerationDirectories(committed.second)) {
            is DomainResult.Failure -> cleaned
            is DomainResult.Success -> DomainResult.Success(committed.first.toDomain())
        }
    }

    override suspend fun updateAll(): DomainResult<List<IconPack>> {
        val snapshot = when (val result = cacheMutationMutex.withLock { readRecordsResult() }) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        if (snapshot.isEmpty()) {
            return DomainResult.Success(emptyList())
        }
        val fetchedById = linkedMapOf<String, ParsedRemotePack>()
        snapshot.forEach { record ->
            when (val fetched = fetchRemotePack(record.sourceUrl)) {
                is DomainResult.Success -> fetchedById[record.id] = fetched.value
                is DomainResult.Failure -> return DomainResult.Failure(fetched.error)
            }
        }
        val committed = when (
            val result = cacheMutationMutex.withLock {
                withStorageErrorMapping {
                    val current = readRecords()
                    val staleGenerations = linkedSetOf<String>()
                    val next = current.map { record ->
                        val remotePack = fetchedById[record.id] ?: return@map record
                        val updated = buildPackRecord(record.sourceUrl, remotePack, record)
                        staleGenerations += unreferencedGenerationDirectories(record, updated)
                        updated
                    }
                    writeRecords(next)
                    DomainResult.Success(next to staleGenerations.toSet())
                }
            }
        ) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        return when (val cleaned = deleteGenerationDirectories(committed.second)) {
            is DomainResult.Failure -> cleaned
            is DomainResult.Success -> DomainResult.Success(committed.first.map { it.toDomain() })
        }
    }

    override suspend fun reorder(orderedIds: List<IconPackId>): DomainResult<List<IconPack>> =
        cacheMutationMutex.withLock {
            withStorageErrorMapping {
                val current = readRecords()
                val byId = current.associateBy { it.id }
                val orderedValues = orderedIds.map { it.value }
                val reordered = orderedValues.mapNotNull { byId[it] }
                // 未包含在 orderedIds 中的记录（如并发导入的新包）保持原相对顺序追加末尾，避免丢失。
                val remaining = current.filter { it.id !in orderedValues.toSet() }
                val next = reordered + remaining
                writeRecords(next)
                DomainResult.Success(next.map { it.toDomain() })
            }
        }

    override suspend fun deletePreview(packId: IconPackId): DomainResult<IconPackDeletePreview> = withStorageErrorMapping {
        val strings = iconPackRepositoryStrings()
        val record = readRecords().find { it.id == packId.value }
            ?: return@withStorageErrorMapping DomainResult.Failure(DomainError.NotFound(strings.notFound(packId.value)))
        val servers = when (val result = serverRepository.servers()) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return@withStorageErrorMapping DomainResult.Failure(result.error)
        }
        DomainResult.Success(
            IconPackDeletePreview(
                pack = record.toDomain(),
                affectedServers = servers.count { it.customIcon?.packId == packId },
            ),
        )
    }

    override suspend fun delete(packId: IconPackId, clearServerIcons: Boolean): DomainResult<Unit> {
        val packDirectory = when (
            val removed = cacheMutationMutex.withLock {
                withStorageErrorMapping {
                    val strings = iconPackRepositoryStrings()
                    val records = readRecords()
                    val target = records.find { it.id == packId.value }
                        ?: return@withStorageErrorMapping DomainResult.Success(null)
                    val servers = when (val result = serverRepository.servers()) {
                        is DomainResult.Success -> result.value
                        is DomainResult.Failure -> return@withStorageErrorMapping DomainResult.Failure(result.error)
                    }
                    val affected = servers.filter { it.customIcon?.packId == packId }
                    if (affected.isNotEmpty() && !clearServerIcons) {
                        return@withStorageErrorMapping DomainResult.Failure(
                            DomainError.Validation(strings.occupiedByServers(affected.size)),
                        )
                    }
                    val directory = packCacheDirectory(target.id)
                    affected.forEach { server ->
                        when (val result = serverRepository.updateServerCustomIcon(server.id, null)) {
                            is DomainResult.Success -> Unit
                            is DomainResult.Failure -> return@withStorageErrorMapping DomainResult.Failure(result.error)
                        }
                    }
                    writeRecords(records.filterNot { it.id == target.id })
                    DomainResult.Success(directory)
                }
            }
        ) {
            is DomainResult.Success -> removed.value ?: return DomainResult.Success(Unit)
            is DomainResult.Failure -> return removed
        }
        return withStorageErrorMapping {
            fileSystem.deleteRecursively(
                directory = FileRef(packDirectory),
                allowedRoot = FileRef(iconPackCacheRoot()),
            )
            DomainResult.Success(Unit)
        }
    }

    override suspend fun cacheIcons(packId: IconPackId, iconUrls: List<String>): DomainResult<IconPack> {
        val requested = iconUrls.distinct()
        return logResult(
            event = "cache_icons",
            details = "requested=${requested.size}",
            successDetails = { pack: IconPack ->
                "; pack_icons=${pack.icons.size}; cached_icons=${pack.icons.count { it.localFilePath.isNotBlank() }}"
            },
        ) {
            cacheIconsTransaction(packId, requested)
        }
    }

    private suspend fun cacheIconsTransaction(
        packId: IconPackId,
        iconUrls: List<String>,
    ): DomainResult<IconPack> {
        // Phase 1: Locked snapshot — read metadata and collect uncached target icons under short lock.
        val snapshot = when (val result = cacheMutationMutex.withLock { snapshotCacheBatch(packId, iconUrls) }) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        if (snapshot.uncachedIcons.isEmpty()) {
            return DomainResult.Success(snapshot.record.toDomain())
        }

        // Phase 2: Lock-free bounded-parallel download — fetch & write files concurrently outside mutex.
        val stagedMutex = Mutex()
        val stagedPaths = linkedSetOf<String>()
        suspend fun currentStagedPaths(): Set<String> = stagedMutex.withLock { stagedPaths.toSet() }

        val downloadedByUrl = try {
            coroutineScope {
                val semaphore = Semaphore(maxConcurrentDownloads)
                snapshot.uncachedIcons.map { icon ->
                    async {
                        semaphore.withPermit {
                            when (
                                val result = cacheIcon(
                                    cacheDir = snapshot.cacheDir,
                                    icon = icon,
                                    onBeforeWrite = { path ->
                                        if (path !in snapshot.previouslyOwnedPaths) {
                                            stagedMutex.withLock { stagedPaths += path }
                                        }
                                    },
                                )
                            ) {
                                is DomainResult.Success -> result.value
                                is DomainResult.Failure -> throw BatchDownloadFailureException(result.error)
                            }
                        }
                    }
                }.awaitAll().associate { it.remoteUrl to it.localFilePath }
            }
        } catch (failure: BatchDownloadFailureException) {
            return rollbackStagedFiles(
                stagedPaths = currentStagedPaths(),
                previouslyOwnedPaths = snapshot.previouslyOwnedPaths,
                originalError = failure.error,
            )
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                cleanupStagedFiles(
                    stagedPaths = currentStagedPaths(),
                    previouslyOwnedPaths = snapshot.previouslyOwnedPaths,
                )
            }
            throw cancelled
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                cleanupStagedFiles(
                    stagedPaths = currentStagedPaths(),
                    previouslyOwnedPaths = snapshot.previouslyOwnedPaths,
                )
            }
            throw error
        }

        // Phase 3: Locked merge-commit — verify pack existence/generation, merge paths onto latest record, persist.
        val stagedSnapshot = currentStagedPaths()
        return try {
            cacheMutationMutex.withLock {
                commitCachedIcons(
                    packId = packId,
                    snapshot = snapshot,
                    downloadedByUrl = downloadedByUrl,
                    stagedPaths = stagedSnapshot,
                )
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                cleanupStagedFiles(
                    stagedPaths = stagedSnapshot,
                    previouslyOwnedPaths = snapshot.previouslyOwnedPaths,
                )
            }
            throw cancelled
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                cleanupStagedFiles(
                    stagedPaths = stagedSnapshot,
                    previouslyOwnedPaths = snapshot.previouslyOwnedPaths,
                )
            }
            throw error
        }
    }

    private suspend fun snapshotCacheBatch(
        packId: IconPackId,
        iconUrls: List<String>,
    ): DomainResult<CacheBatchSnapshot> {
        val strings = iconPackRepositoryStrings()
        val records = when (val result = readRecordsResult()) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val record = records.find { it.id == packId.value }
            ?: return DomainResult.Failure(DomainError.NotFound(strings.notFound(packId.value)))
        val uncachedIcons = iconUrls.mapNotNull { remoteUrl ->
            record.icons.find { it.remoteUrl == remoteUrl && it.localFilePath.isBlank() }
        }
        val generation = cacheGeneration(record)
        val cacheDir = if (uncachedIcons.isEmpty()) {
            ""
        } else {
            when (val dir = withStorageErrorMapping { DomainResult.Success(cacheDir(record)) }) {
                is DomainResult.Success -> dir.value
                is DomainResult.Failure -> return dir
            }
        }
        val previouslyOwnedPaths = record.icons.mapNotNull { it.localFilePath.takeIf(String::isNotBlank) }.toSet()
        return DomainResult.Success(
            CacheBatchSnapshot(
                record = record,
                cacheGeneration = generation,
                cacheDir = cacheDir,
                previouslyOwnedPaths = previouslyOwnedPaths,
                uncachedIcons = uncachedIcons,
            ),
        )
    }

    private suspend fun commitCachedIcons(
        packId: IconPackId,
        snapshot: CacheBatchSnapshot,
        downloadedByUrl: Map<String, String>,
        stagedPaths: Set<String>,
    ): DomainResult<IconPack> {
        val strings = iconPackRepositoryStrings()
        val records = when (val result = readRecordsResult()) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return rollbackStagedFiles(
                stagedPaths = stagedPaths,
                previouslyOwnedPaths = snapshot.previouslyOwnedPaths,
                originalError = result.error,
                latestOwnedPaths = emptySet(),
            )
        }
        val latestOwnedPaths = allOwnedPaths(records)
        val latest = records.find { it.id == packId.value }
            ?: return rollbackStagedFiles(
                stagedPaths = stagedPaths,
                previouslyOwnedPaths = snapshot.previouslyOwnedPaths,
                originalError = DomainError.NotFound(strings.notFound(packId.value)),
                latestOwnedPaths = latestOwnedPaths,
            )
        if (cacheGeneration(latest) != snapshot.cacheGeneration) {
            return rollbackStagedFiles(
                stagedPaths = stagedPaths,
                previouslyOwnedPaths = snapshot.previouslyOwnedPaths,
                originalError = DomainError.Validation(strings.packChangedDuringCaching),
                latestOwnedPaths = latestOwnedPaths,
            )
        }
        var changed = false
        val mergedIcons = latest.icons.map { existing ->
            val downloadedPath = downloadedByUrl[existing.remoteUrl]
            if (downloadedPath != null && existing.localFilePath.isBlank()) {
                changed = true
                existing.copy(localFilePath = downloadedPath)
            } else {
                existing
            }
        }
        if (!changed) {
            return DomainResult.Success(latest.toDomain())
        }
        val mergedRecord = latest.copy(icons = mergedIcons)
        val updatedRecords = records.map { if (it.id == mergedRecord.id) mergedRecord else it }
        return when (
            val persisted = withStorageErrorMapping {
                writeRecords(updatedRecords)
                DomainResult.Success(Unit)
            }
        ) {
            is DomainResult.Success -> DomainResult.Success(mergedRecord.toDomain())
            is DomainResult.Failure -> rollbackStagedFiles(
                stagedPaths = stagedPaths,
                previouslyOwnedPaths = snapshot.previouslyOwnedPaths,
                originalError = persisted.error,
                latestOwnedPaths = latestOwnedPaths,
            )
        }
    }

    override suspend fun setServerIcon(serverId: ServerId, icon: IconPackIcon): DomainResult<Unit> =
        logResult("set_server_icon", "cached=${icon.localFilePath.isNotBlank()}") {
            setServerIconTransaction(serverId, icon)
        }

    private suspend fun setServerIconTransaction(serverId: ServerId, icon: IconPackIcon): DomainResult<Unit> {
        val cachedIcon = if (icon.localFilePath.isBlank()) {
            when (val result = cacheIcons(icon.packId, listOf(icon.remoteUrl))) {
                is DomainResult.Success -> {
                    val found = result.value.icons.find { it.remoteUrl == icon.remoteUrl }
                    found ?: return DomainResult.Failure(DomainError.NotFound(iconPackRepositoryStrings().notFound(icon.remoteUrl)))
                }
                is DomainResult.Failure -> return DomainResult.Failure(result.error)
            }
        } else {
            icon
        }
        return serverRepository.updateServerCustomIcon(
            serverId = serverId,
            icon = ServerCustomIcon(
                packId = cachedIcon.packId,
                iconName = cachedIcon.name,
                localFilePath = cachedIcon.localFilePath,
            ),
        )
    }

    private suspend fun cacheIcon(
        cacheDir: String,
        icon: IconPackIconRecordDto,
        onBeforeWrite: suspend (String) -> Unit,
    ): DomainResult<IconPackIconRecordDto> {
        val bytes = when (val result = getBytes(icon.remoteUrl)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return DomainResult.Failure(result.error)
        }
        return withStorageErrorMapping {
            fileSystem.createDirectories(FileRef(cacheDir))
            val localFilePath = joinPath(cacheDir, stableHash(icon.remoteUrl))
            onBeforeWrite(localFilePath)
            fileSystem.writeBytes(FileRef(localFilePath), bytes)
            DomainResult.Success(icon.copy(localFilePath = localFilePath))
        }
    }

    private fun iconPackCacheRoot(): String = joinPath(fileSystem.directories.cache.value, "icon-packs")

    private fun packCacheDirectory(packId: String): String {
        check(packId.isNotBlank() && packId != "." && packId != ".." && '/' !in packId && '\\' !in packId) {
            "Invalid icon pack cache directory id: $packId"
        }
        return joinPath(iconPackCacheRoot(), packId)
    }

    private fun cacheGeneration(record: IconPackRecordDto): String =
        stableHash("${record.sourceUrl}:${record.icons.joinToString("|") { it.name + it.remoteUrl }}")

    private fun cacheDir(record: IconPackRecordDto): String =
        joinPath(packCacheDirectory(record.id), cacheGeneration(record))

    private suspend fun fetchRemotePack(sourceUrl: String): DomainResult<ParsedRemotePack> {
        val strings = iconPackRepositoryStrings()
        val packText = when (val result = getText(sourceUrl)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return DomainResult.Failure(result.error)
        }
        val remotePack = try {
            DataJson.protocol.decodeFromString(RemoteIconPackDto.serializer(), packText)
        } catch (error: SerializationException) {
            logFailure("parse_pack", error)
            return DomainResult.Failure(
                DomainError.ExternalFailure(strings.jsonParseFailed, error.message),
            )
        } catch (error: IllegalArgumentException) {
            logFailure("parse_pack", error)
            return DomainResult.Failure(
                DomainError.ExternalFailure(strings.jsonParseFailed, error.message),
            )
        }
        val packName = remotePack.name.trim().ifBlank {
            return DomainResult.Failure(DomainError.Validation(strings.blankPackName))
        }
        val icons = remotePack.icons.map { remoteIcon ->
            val iconName = remoteIcon.name.trim().ifBlank {
                return DomainResult.Failure(DomainError.Validation(strings.blankIconName))
            }
            val remoteUrl = remoteIcon.url.trim().ifBlank {
                return DomainResult.Failure(DomainError.Validation(strings.missingIconUrl(iconName)))
            }
            ParsedRemoteIcon(name = iconName, remoteUrl = remoteUrl)
        }
        return DomainResult.Success(
            ParsedRemotePack(
                name = packName,
                description = remotePack.description?.trim()?.takeIf { it.isNotBlank() },
                icons = icons,
            ),
        )
    }

    private fun buildPackRecord(
        sourceUrl: String,
        remotePack: ParsedRemotePack,
        existing: IconPackRecordDto?,
    ): IconPackRecordDto {
        val packId = existing?.id ?: iconPackIdFor(sourceUrl).value
        val previousIcons = existing?.icons.orEmpty()
        val icons = remotePack.icons.map { remoteIcon ->
            val previousLocalPath = previousIcons.firstOrNull { previous ->
                previous.name == remoteIcon.name && previous.remoteUrl == remoteIcon.remoteUrl
            }?.localFilePath.orEmpty()
            IconPackIconRecordDto(
                name = remoteIcon.name,
                remoteUrl = remoteIcon.remoteUrl,
                localFilePath = previousLocalPath,
            )
        }
        return IconPackRecordDto(
            id = packId,
            sourceUrl = sourceUrl,
            name = remotePack.name,
            description = remotePack.description,
            icons = icons,
        )
    }

    private suspend fun getText(url: String): DomainResult<String> = try {
        val strings = iconPackRepositoryStrings()
        val response = httpClient.get(url)
        if (!response.status.isSuccess()) {
            logDiagnostic(LogLevel.Warning, "fetch_pack", "status=failed; http_status=${response.status.value}")
            DomainResult.Failure(
                DomainError.ExternalFailure(strings.packRequestFailed, "HTTP ${response.status.value}"),
            )
        } else {
            DomainResult.Success(response.bodyAsText())
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        logFailure("fetch_pack", error)
        DomainResult.Failure(
            DomainError.ExternalFailure(iconPackRepositoryStrings().packRequestFailed, error.toErrorCause()),
        )
    }

    private suspend fun getBytes(url: String): DomainResult<ByteArray> = try {
        val strings = iconPackRepositoryStrings()
        val response = httpClient.get(url)
        if (!response.status.isSuccess()) {
            logDiagnostic(LogLevel.Warning, "download_icon", "status=failed; http_status=${response.status.value}")
            DomainResult.Failure(
                DomainError.ExternalFailure(strings.iconDownloadFailed, "$url HTTP ${response.status.value}"),
            )
        } else {
            DomainResult.Success(response.bodyAsBytes())
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        logFailure("download_icon", error)
        DomainResult.Failure(
            DomainError.ExternalFailure(iconPackRepositoryStrings().iconDownloadFailed, "$url ${error.toErrorCause()}"),
        )
    }

    private fun replaceRecordInList(
        current: List<IconPackRecordDto>,
        record: IconPackRecordDto,
    ): List<IconPackRecordDto> = if (current.any { it.id == record.id }) {
        // 已存在则原地替换以保持标签顺序（R1）；不存在（导入新包）则追加到末尾。
        current.map { if (it.id == record.id) record else it }
    } else {
        current + record
    }

    private fun allOwnedPaths(records: List<IconPackRecordDto>): Set<String> = records
        .asSequence()
        .flatMap { it.icons.asSequence() }
        .mapNotNull { it.localFilePath.takeIf(String::isNotBlank) }
        .toSet()

    private fun unreferencedGenerationDirectories(
        previous: IconPackRecordDto?,
        next: IconPackRecordDto,
    ): Set<String> = generationDirectories(previous) - generationDirectories(next)

    private fun generationDirectories(record: IconPackRecordDto?): Set<String> =
        generationDirectories(record?.icons.orEmpty().map { it.localFilePath })

    private fun generationDirectories(paths: Collection<String>): Set<String> = paths
        .mapNotNull { path -> path.takeIf(String::isNotBlank)?.let(::generationDirectory) }
        .toSet()

    private fun generationDirectory(path: String): String {
        val normalized = path.replace('\\', '/')
        val root = iconPackCacheRoot().replace('\\', '/').trimEnd('/')
        check(normalized.split('/').none { it == "." || it == ".." }) { "Invalid cached icon path: $path" }
        check(normalized.startsWith("$root/") && normalized.count { it == '/' } > root.count { it == '/' } + 2) {
            "Cached icon path is outside its generation directory: $path"
        }
        return normalized.substringBeforeLast('/')
    }

    private suspend fun deleteGenerationDirectories(directories: Set<String>): DomainResult<Unit> = withStorageErrorMapping {
        directories.forEach { directory ->
            fileSystem.deleteRecursively(
                directory = FileRef(directory),
                allowedRoot = FileRef(iconPackCacheRoot()),
            )
        }
        DomainResult.Success(Unit)
    }

    private suspend fun <T> rollbackStagedFiles(
        stagedPaths: Set<String>,
        previouslyOwnedPaths: Set<String>,
        originalError: DomainError,
        latestOwnedPaths: Set<String>? = null,
    ): DomainResult<T> = when (
        val cleanup = cleanupStagedFiles(
            stagedPaths = stagedPaths,
            previouslyOwnedPaths = previouslyOwnedPaths,
            latestOwnedPaths = latestOwnedPaths,
        )
    ) {
        is DomainResult.Success -> DomainResult.Failure(originalError)
        is DomainResult.Failure -> DomainResult.Failure(cleanup.error)
    }

    private suspend fun cleanupStagedFiles(
        stagedPaths: Set<String>,
        previouslyOwnedPaths: Set<String>,
        latestOwnedPaths: Set<String>? = null,
    ): DomainResult<Unit> {
        if (stagedPaths.isEmpty()) return DomainResult.Success(Unit)
        val currentOwnedPaths = latestOwnedPaths ?: cacheMutationMutex.withLock {
            try {
                allOwnedPaths(readRecords())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                emptySet()
            }
        }
        val ownedPaths = previouslyOwnedPaths + currentOwnedPaths
        val pathsToDelete = stagedPaths - ownedPaths
        if (pathsToDelete.isEmpty()) return DomainResult.Success(Unit)
        return withStorageErrorMapping {
            val ownedGenerations = generationDirectories(ownedPaths)
            val stagedByGeneration = pathsToDelete.groupBy(::generationDirectory)
            stagedByGeneration.forEach { (generation, paths) ->
                if (generation in ownedGenerations) {
                    paths.forEach { path -> fileSystem.delete(FileRef(path)) }
                } else {
                    fileSystem.deleteRecursively(
                        directory = FileRef(generation),
                        allowedRoot = FileRef(iconPackCacheRoot()),
                    )
                }
            }
            DomainResult.Success(Unit)
        }
    }

    private suspend fun readRecordsResult(): DomainResult<List<IconPackRecordDto>> = withStorageErrorMapping {
        DomainResult.Success(readRecords())
    }

    private suspend fun readRecords(): List<IconPackRecordDto> {
        val raw = settingsStore.readString(iconPacksKey) ?: return emptyList()
        return json.decodeFromString(IconPackRecordsDto.serializer(), raw).packs
    }

    private suspend fun writeRecords(records: List<IconPackRecordDto>) {
        settingsStore.writeString(iconPacksKey, json.encodeToString(IconPackRecordsDto(records)))
    }

    private suspend inline fun <T> withStorageErrorMapping(block: suspend () -> DomainResult<T>): DomainResult<T> =
        mapStorageErrors({ error ->
            logFailure("local_storage", error)
            DomainResult.Failure(
                DomainError.ExternalFailure(iconPackRepositoryStrings().localStorageFailed, error.toErrorCause()),
            )
        }) { block() }

    private suspend fun <T> logResult(
        event: String,
        details: String,
        successDetails: (T) -> String = { "" },
        block: suspend () -> DomainResult<T>,
    ): DomainResult<T> = try {
        block().also { result ->
            when (result) {
                is DomainResult.Success -> logDiagnostic(LogLevel.Debug, event, "status=success; $details${successDetails(result.value)}")
                is DomainResult.Failure -> {
                    val error = result.error
                    logDiagnostic(
                        LogLevel.Warning,
                        event,
                        "status=failed; $details; error_type=${error::class.simpleName}" +
                            if (error is DomainError.ResponseFailure) "; http_status=${error.statusCode}" else "",
                    )
                }
            }
        }
    } catch (error: CancellationException) {
        logDiagnostic(LogLevel.Verbose, event, "status=cancelled; $details")
        throw error
    } catch (error: Throwable) {
        logFailure(event, error, LogLevel.Error)
        throw error
    }

    private fun logFailure(event: String, error: Throwable, level: LogLevel = LogLevel.Warning) {
        if (logger == null) return
        // Exception messages and causes may contain signed URLs or local paths. Keep the actual
        // exception types and failure stage; never pass the sensitive Throwable to a logger sink.
        logDiagnostic(
            level,
            event,
            "status=failed; exception_type=${error::class.simpleName}; cause_type=${error.firstDistinctCauseType()}",
        )
    }

    // Coroutine stack-trace recovery can copy an exception and attach the original as
    // its cause. Follow same-type wrappers without reading messages or looping on cycles.
    private fun Throwable.firstDistinctCauseType(): String? {
        val seen = mutableSetOf(this)
        var current = cause
        while (current != null && seen.add(current)) {
            if (current::class != this::class) return current::class.simpleName
            current = current.cause
        }
        return null
    }

    private fun logDiagnostic(level: LogLevel, event: String, details: String) {
        logger?.log(
            level = level,
            tag = "RealIconPackRepository",
            message = when (AppLanguageSettings.lockedDisplayLanguage) {
                AppDisplayLanguage.SimplifiedChinese -> "图标包诊断：$event; $details"
                else -> "Icon pack diagnostic: $event; $details"
            },
            context = LogContext(domain = LogDomain.Image),
        )
    }

    companion object {
        private const val iconPacksKey = "iconPacks.v1"
        const val DEFAULT_MAX_CONCURRENT_DOWNLOADS: Int = 4
        private val json = DataJson.preferences

        fun iconPackIdFor(sourceUrl: String): IconPackId = IconPackId("icon-pack-${stableHash(sourceUrl)}")
    }
}

private data class CacheBatchSnapshot(
    val record: IconPackRecordDto,
    val cacheGeneration: String,
    val cacheDir: String,
    val previouslyOwnedPaths: Set<String>,
    val uncachedIcons: List<IconPackIconRecordDto>,
)

private data class ParsedRemotePack(
    val name: String,
    val description: String?,
    val icons: List<ParsedRemoteIcon>,
)

private data class ParsedRemoteIcon(
    val name: String,
    val remoteUrl: String,
)

private class BatchDownloadFailureException(
    val error: DomainError,
) : Exception()

private fun normalizeSourceUrl(sourceUrl: String): String? {
    val trimmed = sourceUrl.trim().ifBlank { return null }
    return normalizeGithubFileUrl(trimmed) ?: trimmed
}

private fun normalizeGithubFileUrl(sourceUrl: String): String? {
    val pathWithQuery = when {
        sourceUrl.startsWith("https://github.com/") -> sourceUrl.removePrefix("https://github.com/")
        sourceUrl.startsWith("http://github.com/") -> sourceUrl.removePrefix("http://github.com/")
        else -> return null
    }
    val path = pathWithQuery.substringBefore('?').substringBefore('#')
    val parts = path.split('/').filter { it.isNotBlank() }
    if (parts.size < 5) return null
    val fileMarker = parts[2]
    if (fileMarker != "blob" && fileMarker != "raw") return null
    val owner = parts[0]
    val repo = parts[1]
    val branch = parts[3]
    val filePath = parts.drop(4).joinToString("/")
    return "https://raw.githubusercontent.com/$owner/$repo/$branch/$filePath"
}

private fun iconPackRepositoryStrings(): IconPackRepositoryStrings = when (AppLanguageSettings.lockedDisplayLanguage) {
    AppDisplayLanguage.SimplifiedChinese -> IconPackRepositoryStrings(
        blankSourceUrl = "图标包链接不能为空。",
        notFound = { packId -> "图标包未找到：$packId" },
        occupiedByServers = { count -> "该图标包正在被 $count 个服务器使用。" },
        jsonParseFailed = "图标包 JSON 解析失败。",
        blankPackName = "图标包名称不能为空。",
        blankIconName = "图标包包含空图标名称。",
        missingIconUrl = { iconName -> "图标「$iconName」缺少图片链接。" },
        packRequestFailed = "图标包请求失败。",
        iconDownloadFailed = "图标图片下载失败。",
        localStorageFailed = "图标包本地存储失败。",
        packChangedDuringCaching = "图标包在缓存期间已更新，请重试。",
    )
    else -> IconPackRepositoryStrings(
        blankSourceUrl = "Icon pack URL cannot be blank.",
        notFound = { packId -> "Icon pack not found: $packId" },
        occupiedByServers = { count -> "This icon pack is used by $count servers." },
        jsonParseFailed = "Failed to parse icon pack JSON.",
        blankPackName = "Icon pack name cannot be blank.",
        blankIconName = "Icon pack contains a blank icon name.",
        missingIconUrl = { iconName -> "Icon \"$iconName\" is missing an image URL." },
        packRequestFailed = "Failed to fetch icon pack.",
        iconDownloadFailed = "Failed to download icon image.",
        localStorageFailed = "Failed to store icon pack locally.",
        packChangedDuringCaching = "Icon pack changed while caching icons. Please try again.",
    )
}

private data class IconPackRepositoryStrings(
    val blankSourceUrl: String,
    val notFound: (String) -> String,
    val occupiedByServers: (Int) -> String,
    val jsonParseFailed: String,
    val blankPackName: String,
    val blankIconName: String,
    val missingIconUrl: (String) -> String,
    val packRequestFailed: String,
    val iconDownloadFailed: String,
    val localStorageFailed: String,
    val packChangedDuringCaching: String,
)

private fun joinPath(first: String, vararg rest: String): String =
    (listOf(first.trimEnd('/', '\\')) + rest.map { it.trim('/', '\\') }).joinToString("/")

private fun stableHash(value: String): String {
    var hash = 0xcbf29ce484222325UL
    value.encodeToByteArray().forEach { byte ->
        hash = hash xor byte.toUByte().toULong()
        hash *= 0x100000001b3UL
    }
    return hash.toString(16)
}

private fun Throwable.toErrorCause(): String {
    val type = this::class.simpleName ?: "Throwable"
    val detail = message?.takeIf { it.isNotBlank() }
    return if (detail == null) type else "$type: $detail"
}

@Serializable
private data class RemoteIconPackDto(
    @SerialName("name") val name: String,
    @SerialName("description") val description: String? = null,
    @SerialName("icons") val icons: List<RemoteIconDto> = emptyList(),
)

@Serializable
private data class RemoteIconDto(
    @SerialName("name") val name: String,
    @SerialName("url") val url: String,
)

@Serializable
private data class IconPackRecordsDto(
    @SerialName("packs") val packs: List<IconPackRecordDto> = emptyList(),
)

@Serializable
private data class IconPackRecordDto(
    @SerialName("id") val id: String,
    @SerialName("sourceUrl") val sourceUrl: String,
    @SerialName("name") val name: String,
    @SerialName("description") val description: String? = null,
    @SerialName("icons") val icons: List<IconPackIconRecordDto> = emptyList(),
) {
    fun toDomain(): IconPack = IconPack(
        id = IconPackId(id),
        sourceUrl = sourceUrl,
        name = name,
        description = description,
        icons = icons.map { it.toDomain(IconPackId(id)) },
    )
}

@Serializable
private data class IconPackIconRecordDto(
    @SerialName("name") val name: String,
    @SerialName("remoteUrl") val remoteUrl: String,
    @SerialName("localFilePath") val localFilePath: String = "",
    @SerialName("errorMessage") val errorMessage: String? = null,
) {
    fun toDomain(packId: IconPackId): IconPackIcon = IconPackIcon(
        packId = packId,
        name = name,
        remoteUrl = remoteUrl,
        localFilePath = localFilePath,
        errorMessage = errorMessage,
    )
}
