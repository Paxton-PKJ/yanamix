package me.paxton.yanamix.data.icon

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.cancel
import io.ktor.utils.io.readAvailable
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
import me.paxton.yanamix.domain.error.DomainErrorCode
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.runSuspendCatching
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
    private val resolveHostAddresses: suspend (String) -> List<ByteArray> = ::resolveIconPackHostAddresses,
) : IconPackRepository {
    init {
        require(maxConcurrentDownloads > 0) { "maxConcurrentDownloads must be positive" }
    }

    private val ownsHttpClient = httpClient == null
    internal val httpClient = httpClient?.config { followRedirects = false } ?: createDefaultIconPackHttpClient()

    fun close() {
        if (ownsHttpClient) httpClient.close()
    }

    // 保护元数据短临界区、在途提升路径计数、已失去所有权目录与回滚未落盘文件的原子改名退场，绝不跨网络下载、文件提升或删除持锁，避免滚动缓存阻塞重排与选图标，同时防止删除/更新/回滚清理误删并发重建或后续批次的新缓存。
    private val cacheMutationMutex = Mutex()
    private var nextBatchId: Long = 0L
    private var nextRetireId: Long = 0L
    private val inFlightPromotedPaths = mutableMapOf<String, Int>()
    // 单调递增的包/来源生命周期版本号（仅在 cacheMutationMutex 内读写）：
    // 按 packId 与 normalized sourceUrl 同步推进，并在创建、元数据变更及删除时递增（删除不移除条目），
    // 以拦截首次导入期间「创建→删除」后的 null->null 复活、删除后重建以及清单 A->B->A 边界，同时不影响无关包更新、重排或失败导入。
    private var nextPackRevision: Long = 0L
    private val packRevisions = mutableMapOf<String, Long>()
    private val sourceRevisions = mutableMapOf<String, Long>()

    override suspend fun iconPacks(): DomainResult<List<IconPack>> = withStorageErrorMapping {
        DomainResult.Success(readRecords().map { it.toDomain() })
    }

    override suspend fun importOrUpdate(sourceUrl: String): DomainResult<IconPack> {
        val normalizedUrl = normalizeSourceUrl(sourceUrl)
            ?: return DomainResult.Failure(
                DomainError.Validation(
                    message = "Icon pack URL cannot be blank.",
                    code = DomainErrorCode.IconPackBlankSourceUrl,
                ),
            )
        when (val validation = validateRemoteIconPackUrl(normalizedUrl, resolveHostAddresses)) {
            is RemoteUrlValidationResult.Valid -> Unit
            is RemoteUrlValidationResult.Invalid -> {
                logDiagnostic(LogLevel.Warning, "validate_source_url", "status=blocked; reason=${validation.reason}")
                return DomainResult.Failure(
                    DomainError.Validation(
                        message = "Icon pack URL must be a valid public http(s) URL.",
                        code = DomainErrorCode.IconPackInvalidSourceUrl,
                    ),
                )
            }
        }
        val snapshot = when (
            val result = cacheMutationMutex.withLock {
                withStorageErrorMapping {
                    val existing = readRecords().firstOrNull { it.sourceUrl == normalizedUrl }
                    DomainResult.Success(
                        ImportOrUpdateSnapshot(
                            existingPackId = existing?.id,
                            existingPackRevision = existing?.let { currentPackRevisionLocked(it.id) },
                            sourceRevision = currentSourceRevisionLocked(normalizedUrl),
                        ),
                    )
                }
            }
        ) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val remotePack = when (val fetched = fetchRemotePack(normalizedUrl)) {
            is DomainResult.Success -> fetched.value
            is DomainResult.Failure -> return fetched
        }
        val (domainPack, retiredPaths) = when (
            val result = cacheMutationMutex.withLock {
                withStorageErrorMapping {
                    val current = readRecords()
                    val existing = current.firstOrNull { it.sourceUrl == normalizedUrl }
                    val lifecycleChanged =
                        currentSourceRevisionLocked(normalizedUrl) != snapshot.sourceRevision ||
                            when (val expectedPackId = snapshot.existingPackId) {
                                null -> existing != null
                                else -> existing == null ||
                                    existing.id != expectedPackId ||
                                    currentPackRevisionLocked(existing.id) != snapshot.existingPackRevision
                            }
                    if (lifecycleChanged) {
                        return@withStorageErrorMapping DomainResult.Failure(
                            DomainError.Validation(
                                message = "Icon pack changed while updating. Please try again.",
                                code = DomainErrorCode.IconPackChangedDuringUpdate,
                            ),
                        )
                    }
                    val next = buildPackRecord(normalizedUrl, remotePack, existing)
                    val staleGenerations = unreferencedGenerationDirectories(existing, next)
                    val updated = replaceRecordInList(current, next)
                    val packsToBump = if (existing == null || packMetadataChanged(existing, next)) {
                        listOf(next.id to next.sourceUrl)
                    } else {
                        emptyList()
                    }
                    persistRecordsWithLifecycleBumpLocked(updated, packsToBump)
                    val retired = retireGenerationDirectoriesLocked(staleGenerations)
                    DomainResult.Success(next.toDomain() to retired)
                }
            }
        ) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        return when (val cleanup = deleteRetiredDirectories(retiredPaths)) {
            is DomainResult.Success -> DomainResult.Success(domainPack)
            is DomainResult.Failure -> cleanup
        }
    }

    override suspend fun update(packId: IconPackId): DomainResult<IconPack> {
        val snapshot = when (
            val result = cacheMutationMutex.withLock {
                withStorageErrorMapping {
                    val existing = readRecords().find { it.id == packId.value }
                        ?: return@withStorageErrorMapping DomainResult.Failure(
                            DomainError.NotFound(
                                message = "Icon pack not found: ${packId.value}",
                                code = DomainErrorCode.IconPackNotFound(packId.value),
                            ),
                        )
                    DomainResult.Success(
                        PackUpdateSnapshot(
                            packId = existing.id,
                            sourceUrl = existing.sourceUrl,
                            packRevision = currentPackRevisionLocked(existing.id),
                        ),
                    )
                }
            }
        ) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val remotePack = when (val fetched = fetchRemotePack(snapshot.sourceUrl)) {
            is DomainResult.Success -> fetched.value
            is DomainResult.Failure -> return fetched
        }
        val (domainPack, retiredPaths) = when (
            val result = cacheMutationMutex.withLock {
                withStorageErrorMapping {
                    val current = readRecords()
                    val existing = current.find { it.id == packId.value }
                        ?: return@withStorageErrorMapping DomainResult.Failure(
                            DomainError.NotFound(
                                message = "Icon pack not found: ${packId.value}",
                                code = DomainErrorCode.IconPackNotFound(packId.value),
                            ),
                        )
                    if (
                        currentPackRevisionLocked(existing.id) != snapshot.packRevision ||
                        existing.sourceUrl != snapshot.sourceUrl
                    ) {
                        return@withStorageErrorMapping DomainResult.Failure(
                            DomainError.Validation(
                                message = "Icon pack changed while updating. Please try again.",
                                code = DomainErrorCode.IconPackChangedDuringUpdate,
                            ),
                        )
                    }
                    val next = buildPackRecord(existing.sourceUrl, remotePack, existing)
                    val staleGenerations = unreferencedGenerationDirectories(existing, next)
                    val updated = replaceRecordInList(current, next)
                    val packsToBump = if (packMetadataChanged(existing, next)) {
                        listOf(next.id to next.sourceUrl)
                    } else {
                        emptyList()
                    }
                    persistRecordsWithLifecycleBumpLocked(updated, packsToBump)
                    val retired = retireGenerationDirectoriesLocked(staleGenerations)
                    DomainResult.Success(next.toDomain() to retired)
                }
            }
        ) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        return when (val cleanup = deleteRetiredDirectories(retiredPaths)) {
            is DomainResult.Success -> DomainResult.Success(domainPack)
            is DomainResult.Failure -> cleanup
        }
    }

    override suspend fun updateAll(): DomainResult<List<IconPack>> {
        val snapshots = when (
            val result = cacheMutationMutex.withLock {
                withStorageErrorMapping {
                    DomainResult.Success(
                        readRecords().map { record ->
                            PackUpdateSnapshot(
                                packId = record.id,
                                sourceUrl = record.sourceUrl,
                                packRevision = currentPackRevisionLocked(record.id),
                            )
                        },
                    )
                }
            }
        ) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        if (snapshots.isEmpty()) {
            return DomainResult.Success(emptyList())
        }
        val fetchedById = linkedMapOf<String, FetchedPackUpdate>()
        snapshots.forEach { snapshot ->
            when (val fetched = fetchRemotePack(snapshot.sourceUrl)) {
                is DomainResult.Success -> fetchedById[snapshot.packId] = FetchedPackUpdate(
                    snapshot = snapshot,
                    remotePack = fetched.value,
                )
                is DomainResult.Failure -> return DomainResult.Failure(fetched.error)
            }
        }
        val (domainPacks, retiredPaths) = when (
            val result = cacheMutationMutex.withLock {
                withStorageErrorMapping {
                    val current = readRecords()
                    val staleGenerations = linkedSetOf<String>()
                    val changedPacks = linkedMapOf<String, String>()
                    val next = current.map { record ->
                        val fetched = fetchedById[record.id] ?: return@map record
                        if (
                            currentPackRevisionLocked(record.id) != fetched.snapshot.packRevision ||
                            record.sourceUrl != fetched.snapshot.sourceUrl
                        ) {
                            return@map record
                        }
                        val updated = buildPackRecord(record.sourceUrl, fetched.remotePack, record)
                        if (packMetadataChanged(record, updated)) {
                            changedPacks[updated.id] = updated.sourceUrl
                        }
                        staleGenerations += unreferencedGenerationDirectories(record, updated)
                        updated
                    }
                    persistRecordsWithLifecycleBumpLocked(next, changedPacks.entries.map { it.key to it.value })
                    val retired = retireGenerationDirectoriesLocked(staleGenerations)
                    DomainResult.Success(next.map { it.toDomain() } to retired)
                }
            }
        ) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        return when (val cleanup = deleteRetiredDirectories(retiredPaths)) {
            is DomainResult.Success -> DomainResult.Success(domainPacks)
            is DomainResult.Failure -> cleanup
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
        val record = readRecords().find { it.id == packId.value }
            ?: return@withStorageErrorMapping DomainResult.Failure(
                DomainError.NotFound(
                    message = "Icon pack not found: ${packId.value}",
                    code = DomainErrorCode.IconPackNotFound(packId.value),
                ),
            )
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
        val retiredPath = when (
            val result = cacheMutationMutex.withLock {
                withStorageErrorMapping {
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
                            DomainError.Validation(
                                message = "This icon pack is used by ${affected.size} servers.",
                                code = DomainErrorCode.IconPackOccupiedByServers(affected.size),
                            ),
                        )
                    }
                    val packDirectory = packCacheDirectory(target.id)
                    affected.forEach { server ->
                        when (val result = serverRepository.updateServerCustomIcon(server.id, null)) {
                            is DomainResult.Success -> Unit
                            is DomainResult.Failure -> return@withStorageErrorMapping DomainResult.Failure(result.error)
                        }
                    }
                    persistRecordsWithLifecycleBumpLocked(
                        records = records.filterNot { it.id == target.id },
                        packsToBump = listOf(target.id to target.sourceUrl),
                    )
                    DomainResult.Success(retireDirectoryLocked(packDirectory))
                }
            }
        ) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        return deleteRetiredDirectories(listOfNotNull(retiredPath))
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
        // Phase 1: Locked snapshot — read metadata and allocate an isolated per-batch staging dir under short lock.
        val snapshot = when (val result = cacheMutationMutex.withLock { snapshotCacheBatch(packId, iconUrls) }) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        if (snapshot.uncachedIcons.isEmpty()) {
            return DomainResult.Success(snapshot.record.toDomain())
        }

        // Phase 2: Lock-free bounded-parallel download — fetch & write into this batch's isolated staging dir.
        val stagedMutex = Mutex()
        val stagingDirMutex = Mutex()
        var stagingDirPrepared = false
        var stagingDirTouched = false
        val stagedPaths = linkedSetOf<String>()
        suspend fun currentStagedPaths(): Set<String> = stagedMutex.withLock { stagedPaths.toSet() }
        suspend fun ensureStagingDir() {
            stagingDirMutex.withLock {
                if (!stagingDirPrepared) {
                    stagingDirTouched = true
                    try {
                        fileSystem.createDirectories(FileRef(snapshot.stagingDir))
                        stagingDirPrepared = true
                    } catch (error: Throwable) {
                        if (error !is CancellationException) {
                            stagingDirTouched = false
                        }
                        throw error
                    }
                }
            }
        }

        val stagedByUrl = try {
            coroutineScope {
                val semaphore = Semaphore(maxConcurrentDownloads)
                snapshot.uncachedIcons.map { icon ->
                    async {
                        semaphore.withPermit {
                            when (
                                val result = stageIcon(
                                    stagingDir = snapshot.stagingDir,
                                    cacheDir = snapshot.cacheDir,
                                    icon = icon,
                                    ensureStagingDir = ::ensureStagingDir,
                                    onBeforeWrite = { path ->
                                        stagedMutex.withLock { stagedPaths += path }
                                    },
                                )
                            ) {
                                is DomainResult.Success -> result.value
                                is DomainResult.Failure -> throw BatchDownloadFailureException(result.error)
                            }
                        }
                    }
                }.awaitAll().associateBy { it.remoteUrl }
            }
        } catch (failure: BatchDownloadFailureException) {
            return rollbackBatch(
                stagedPaths = currentStagedPaths(),
                stagingDir = snapshot.stagingDir,
                committedFinalPaths = emptySet(),
                originalError = failure.error,
                deleteStagingDir = stagingDirTouched,
            )
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                cleanupBatchStaging(
                    stagedPaths = currentStagedPaths(),
                    stagingDir = snapshot.stagingDir,
                    deleteStagingDir = stagingDirTouched,
                )
            }
            throw cancelled
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                cleanupBatchStaging(
                    stagedPaths = currentStagedPaths(),
                    stagingDir = snapshot.stagingDir,
                    deleteStagingDir = stagingDirTouched,
                )
            }
            throw error
        }

        // Phase 2.5 + Phase 3:
        // 1) Short lock to verify lifecycle and register in-flight promoted final paths.
        // 2) Lock-free atomic move of staged files into cacheDir (no rewrite or second fsync).
        // 3) Short lock to verify lifecycle again, persist metadata, release in-flight claims,
        //    and atomically isolate any unreferenced rollback files to batch-unique retiring paths.
        // 4) Lock-free cleanup of staging files/directory and any isolated rollback paths.
        val remainingStagedPaths = currentStagedPaths().toMutableSet()
        val deleteStagingDir = stagingDirTouched || remainingStagedPaths.isNotEmpty()
        val promotedFinalPaths = linkedSetOf<String>()
        val isolatedRollbackPaths = linkedSetOf<String>()
        var registeredInFlightPaths: Set<String> = emptySet()
        var inFlightReleased = false
        var metadataPersisted = false

        fun releaseInFlightLocked() {
            if (!inFlightReleased && registeredInFlightPaths.isNotEmpty()) {
                unregisterInFlightPromotedPathsLocked(registeredInFlightPaths)
                inFlightReleased = true
            }
        }

        suspend fun releaseInFlightAndIsolateRollbackLocked(): DomainResult<Unit> {
            releaseInFlightLocked()
            return retireUnreferencedPromotedPathsLocked(
                promotedFinalPaths = promotedFinalPaths,
                isolatedRollbackPaths = isolatedRollbackPaths,
                metadataPersisted = metadataPersisted,
            )
        }

        return try {
            val preparation = cacheMutationMutex.withLock {
                preparePromotionLocked(
                    packId = packId,
                    snapshot = snapshot,
                    stagedByUrl = stagedByUrl,
                    onInFlightRegistered = { paths -> registeredInFlightPaths = paths },
                )
            }
            val iconsToPromote = when (preparation) {
                is PromotionPreparation.Ready -> preparation.iconsToPromote
                is PromotionPreparation.AlreadyCached -> {
                    return when (val cleaned = cleanupBatchStaging(remainingStagedPaths, snapshot.stagingDir, deleteStagingDir)) {
                        is DomainResult.Success -> DomainResult.Success(preparation.pack)
                        is DomainResult.Failure -> cleaned
                    }
                }
                is PromotionPreparation.Rejected -> {
                    return rollbackBatch(
                        stagedPaths = remainingStagedPaths,
                        stagingDir = snapshot.stagingDir,
                        committedFinalPaths = emptySet(),
                        originalError = preparation.error,
                        deleteStagingDir = deleteStagingDir,
                    )
                }
            }

            val promoted = withStorageErrorMapping {
                fileSystem.createDirectories(FileRef(snapshot.cacheDir))
                iconsToPromote.forEach { staged ->
                    promotedFinalPaths += staged.finalFilePath
                    fileSystem.moveAtomically(
                        source = FileRef(staged.stagedFilePath),
                        target = FileRef(staged.finalFilePath),
                    )
                    remainingStagedPaths -= staged.stagedFilePath
                }
                DomainResult.Success(Unit)
            }
            if (promoted is DomainResult.Failure) {
                val (errorToReport, isolationResult) = cacheMutationMutex.withLock {
                    val lifecycleError = verifyPackLifecycleErrorLocked(packId, snapshot)
                    val isolated = releaseInFlightAndIsolateRollbackLocked()
                    (lifecycleError ?: promoted.error) to isolated
                }
                return rollbackBatch(
                    stagedPaths = remainingStagedPaths,
                    stagingDir = snapshot.stagingDir,
                    committedFinalPaths = isolatedRollbackPaths,
                    originalError = (isolationResult as? DomainResult.Failure)?.error ?: errorToReport,
                    deleteStagingDir = deleteStagingDir,
                )
            }

            val commitOutcome = cacheMutationMutex.withLock {
                commitCachedIconsLocked(
                    packId = packId,
                    snapshot = snapshot,
                    stagedByUrl = stagedByUrl,
                    onMetadataPersisted = { metadataPersisted = true },
                    releaseInFlight = ::releaseInFlightLocked,
                    releaseInFlightAndIsolateRollback = ::releaseInFlightAndIsolateRollbackLocked,
                )
            }
            when (commitOutcome) {
                is CommitOutcome.Committed -> when (
                    val cleaned = cleanupBatchStaging(remainingStagedPaths, snapshot.stagingDir, deleteStagingDir)
                ) {
                    is DomainResult.Success -> DomainResult.Success(commitOutcome.pack)
                    is DomainResult.Failure -> cleaned
                }
                is CommitOutcome.Rollback -> rollbackBatch(
                    stagedPaths = remainingStagedPaths,
                    stagingDir = snapshot.stagingDir,
                    committedFinalPaths = isolatedRollbackPaths,
                    originalError = commitOutcome.error,
                    deleteStagingDir = deleteStagingDir,
                )
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                if ((!inFlightReleased && registeredInFlightPaths.isNotEmpty()) || promotedFinalPaths.isNotEmpty()) {
                    cacheMutationMutex.withLock { releaseInFlightAndIsolateRollbackLocked() }
                }
                cleanupBatchFiles(
                    stagedPaths = remainingStagedPaths,
                    stagingDir = snapshot.stagingDir,
                    committedFinalPaths = isolatedRollbackPaths,
                    deleteStagingDir = deleteStagingDir,
                )
            }
            throw cancelled
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                if ((!inFlightReleased && registeredInFlightPaths.isNotEmpty()) || promotedFinalPaths.isNotEmpty()) {
                    cacheMutationMutex.withLock { releaseInFlightAndIsolateRollbackLocked() }
                }
                cleanupBatchFiles(
                    stagedPaths = remainingStagedPaths,
                    stagingDir = snapshot.stagingDir,
                    committedFinalPaths = isolatedRollbackPaths,
                    deleteStagingDir = deleteStagingDir,
                )
            }
            throw error
        }
    }

    private suspend fun snapshotCacheBatch(
        packId: IconPackId,
        iconUrls: List<String>,
    ): DomainResult<CacheBatchSnapshot> {
        val records = when (val result = readRecordsResult()) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val record = records.find { it.id == packId.value }
            ?: return DomainResult.Failure(
                DomainError.NotFound(
                    message = "Icon pack not found: ${packId.value}",
                    code = DomainErrorCode.IconPackNotFound(packId.value),
                ),
            )
        val uncachedIcons = iconUrls.mapNotNull { remoteUrl ->
            record.icons.find { it.remoteUrl == remoteUrl && it.localFilePath.isBlank() }
        }
        val generation = cacheGeneration(record)
        val packRevision = currentPackRevisionLocked(record.id)
        val (cacheDir, stagingDir) = if (uncachedIcons.isEmpty()) {
            "" to ""
        } else {
            val batchId = ++nextBatchId
            when (
                val dirs = withStorageErrorMapping {
                    val packDir = packCacheDirectory(record.id)
                    DomainResult.Success(
                        joinPath(packDir, generation) to joinPath(packDir, "staging-$batchId"),
                    )
                }
            ) {
                is DomainResult.Success -> dirs.value
                is DomainResult.Failure -> return dirs
            }
        }
        return DomainResult.Success(
            CacheBatchSnapshot(
                record = record,
                packRevision = packRevision,
                cacheGeneration = generation,
                cacheDir = cacheDir,
                stagingDir = stagingDir,
                uncachedIcons = uncachedIcons,
            ),
        )
    }

    private suspend fun preparePromotionLocked(
        packId: IconPackId,
        snapshot: CacheBatchSnapshot,
        stagedByUrl: Map<String, StagedIcon>,
        onInFlightRegistered: (Set<String>) -> Unit,
    ): PromotionPreparation {
        val records = when (val result = readRecordsResult()) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return PromotionPreparation.Rejected(result.error)
        }
        val latest = records.find { it.id == packId.value }
            ?: return PromotionPreparation.Rejected(
                DomainError.NotFound(
                    message = "Icon pack not found: ${packId.value}",
                    code = DomainErrorCode.IconPackNotFound(packId.value),
                ),
            )
        if (currentPackRevisionLocked(latest.id) != snapshot.packRevision || cacheGeneration(latest) != snapshot.cacheGeneration) {
            return PromotionPreparation.Rejected(
                DomainError.Validation(
                    message = "Icon pack changed while caching icons. Please try again.",
                    code = DomainErrorCode.IconPackChangedDuringCaching,
                ),
            )
        }
        val iconsToPromoteByUrl = linkedMapOf<String, StagedIcon>()
        latest.icons.forEach { existing ->
            val staged = stagedByUrl[existing.remoteUrl]
            if (staged != null && existing.localFilePath.isBlank() && existing.remoteUrl !in iconsToPromoteByUrl) {
                iconsToPromoteByUrl[existing.remoteUrl] = staged
            }
        }
        if (iconsToPromoteByUrl.isEmpty()) {
            return PromotionPreparation.AlreadyCached(latest.toDomain())
        }
        val iconsToPromote = iconsToPromoteByUrl.values.toList()
        val registeredPaths = iconsToPromote.mapTo(linkedSetOf()) { it.finalFilePath }
        registerInFlightPromotedPathsLocked(registeredPaths)
        onInFlightRegistered(registeredPaths)
        return PromotionPreparation.Ready(iconsToPromote)
    }

    private suspend fun verifyPackLifecycleErrorLocked(
        packId: IconPackId,
        snapshot: CacheBatchSnapshot,
    ): DomainError? {
        val records = runSuspendCatching { readRecords() }.getOrElse { error ->
            return localStorageError("verify_pack_lifecycle_read", error)
        }
        val latest = records.find { it.id == packId.value }
            ?: return DomainError.NotFound(
                message = "Icon pack not found: ${packId.value}",
                code = DomainErrorCode.IconPackNotFound(packId.value),
            )
        if (currentPackRevisionLocked(latest.id) != snapshot.packRevision || cacheGeneration(latest) != snapshot.cacheGeneration) {
            return DomainError.Validation(
                message = "Icon pack changed while caching icons. Please try again.",
                code = DomainErrorCode.IconPackChangedDuringCaching,
            )
        }
        return null
    }

    private suspend fun commitCachedIconsLocked(
        packId: IconPackId,
        snapshot: CacheBatchSnapshot,
        stagedByUrl: Map<String, StagedIcon>,
        onMetadataPersisted: () -> Unit,
        releaseInFlight: () -> Unit,
        releaseInFlightAndIsolateRollback: suspend () -> DomainResult<Unit>,
    ): CommitOutcome {
        suspend fun rollback(originalError: DomainError): CommitOutcome.Rollback {
            val isolationResult = releaseInFlightAndIsolateRollback()
            return CommitOutcome.Rollback(
                error = (isolationResult as? DomainResult.Failure)?.error ?: originalError,
            )
        }

        val records = when (val result = readRecordsResult()) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return rollback(result.error)
        }
        val latest = records.find { it.id == packId.value }
            ?: return rollback(
                DomainError.NotFound(
                    message = "Icon pack not found: ${packId.value}",
                    code = DomainErrorCode.IconPackNotFound(packId.value),
                ),
            )
        if (currentPackRevisionLocked(latest.id) != snapshot.packRevision || cacheGeneration(latest) != snapshot.cacheGeneration) {
            return rollback(
                DomainError.Validation(
                    message = "Icon pack changed while caching icons. Please try again.",
                    code = DomainErrorCode.IconPackChangedDuringCaching,
                ),
            )
        }
        var anyMerged = false
        val mergedIcons = latest.icons.map { existing ->
            val staged = stagedByUrl[existing.remoteUrl]
            if (staged != null && existing.localFilePath.isBlank()) {
                anyMerged = true
                existing.copy(localFilePath = staged.finalFilePath)
            } else {
                existing
            }
        }
        if (!anyMerged) {
            releaseInFlight()
            return CommitOutcome.Committed(latest.toDomain())
        }

        val mergedRecord = latest.copy(icons = mergedIcons)
        val updatedRecords = records.map { if (it.id == mergedRecord.id) mergedRecord else it }
        val persisted = withStorageErrorMapping {
            writeRecords(updatedRecords)
            onMetadataPersisted()
            DomainResult.Success(Unit)
        }
        return when (persisted) {
            is DomainResult.Success -> {
                releaseInFlight()
                CommitOutcome.Committed(mergedRecord.toDomain())
            }
            is DomainResult.Failure -> rollback(persisted.error)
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
                    found ?: return DomainResult.Failure(
                        DomainError.NotFound(
                            message = "Icon not found in icon pack (pack=${icon.packId.value}, icon_hash=${stableHash(icon.remoteUrl)}).",
                            code = DomainErrorCode.IconPackIconNotFound(
                                packId = icon.packId.value,
                                iconFingerprint = stableHash(icon.remoteUrl),
                            ),
                        ),
                    )
                }
                is DomainResult.Failure -> return DomainResult.Failure(result.error)
            }
        } else {
            icon
        }
        return cacheMutationMutex.withLock {
            withStorageErrorMapping {
                val pack = readRecords().find { it.id == cachedIcon.packId.value }
                    ?: return@withStorageErrorMapping DomainResult.Failure(
                        DomainError.NotFound(
                            message = "Icon pack not found: ${cachedIcon.packId.value}",
                            code = DomainErrorCode.IconPackNotFound(cachedIcon.packId.value),
                        ),
                    )
                val matchedIcon = pack.icons.find { candidate ->
                    candidate.name == cachedIcon.name &&
                        candidate.remoteUrl == cachedIcon.remoteUrl &&
                        candidate.localFilePath.isNotBlank() &&
                        candidate.localFilePath == cachedIcon.localFilePath
                } ?: pack.icons.find { candidate ->
                    candidate.name == cachedIcon.name &&
                        candidate.remoteUrl == cachedIcon.remoteUrl &&
                        candidate.localFilePath.isNotBlank()
                } ?: return@withStorageErrorMapping DomainResult.Failure(
                    DomainError.NotFound(
                        message = "Icon not found in icon pack (pack=${cachedIcon.packId.value}, icon_hash=${stableHash(cachedIcon.remoteUrl)}).",
                        code = DomainErrorCode.IconPackIconNotFound(
                            packId = cachedIcon.packId.value,
                            iconFingerprint = stableHash(cachedIcon.remoteUrl),
                        ),
                    ),
                )
                serverRepository.updateServerCustomIcon(
                    serverId = serverId,
                    icon = ServerCustomIcon(
                        packId = cachedIcon.packId,
                        iconName = matchedIcon.name,
                        localFilePath = matchedIcon.localFilePath,
                    ),
                )
            }
        }
    }

    private suspend fun stageIcon(
        stagingDir: String,
        cacheDir: String,
        icon: IconPackIconRecordDto,
        ensureStagingDir: suspend () -> Unit,
        onBeforeWrite: suspend (String) -> Unit,
    ): DomainResult<StagedIcon> {
        val bytes = when (val result = getBytes(icon.remoteUrl)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return DomainResult.Failure(result.error)
        }
        return withStorageErrorMapping {
            val fileName = stableHash(icon.remoteUrl)
            val stagedFilePath = joinPath(stagingDir, fileName)
            val finalFilePath = joinPath(cacheDir, fileName)
            ensureStagingDir()
            onBeforeWrite(stagedFilePath)
            fileSystem.writeBytes(FileRef(stagedFilePath), bytes)
            DomainResult.Success(
                StagedIcon(
                    remoteUrl = icon.remoteUrl,
                    stagedFilePath = stagedFilePath,
                    finalFilePath = finalFilePath,
                ),
            )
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

    private fun packMetadataChanged(
        previous: IconPackRecordDto,
        next: IconPackRecordDto,
    ): Boolean = cacheGeneration(previous) != cacheGeneration(next) ||
        previous.name != next.name ||
        previous.description != next.description

    private fun currentPackRevisionLocked(packId: String): Long =
        packRevisions[packId] ?: 0L

    private fun currentSourceRevisionLocked(sourceUrl: String): Long =
        sourceRevisions[sourceUrl] ?: 0L

    private fun bumpPackLifecycleRevisionLocked(packId: String, sourceUrl: String): Long {
        val nextRevision = ++nextPackRevision
        packRevisions[packId] = nextRevision
        sourceRevisions[sourceUrl] = nextRevision
        return nextRevision
    }

    private suspend fun fetchRemotePack(sourceUrl: String): DomainResult<ParsedRemotePack> {
        when (val validation = validateRemoteIconPackUrl(sourceUrl, resolveHostAddresses)) {
            is RemoteUrlValidationResult.Valid -> Unit
            is RemoteUrlValidationResult.Invalid -> {
                logDiagnostic(LogLevel.Warning, "validate_source_url", "status=blocked; reason=${validation.reason}")
                return DomainResult.Failure(
                    DomainError.Validation(
                        message = "Icon pack URL must be a valid public http(s) URL.",
                        code = DomainErrorCode.IconPackInvalidSourceUrl,
                    ),
                )
            }
        }
        val packText = when (val result = getText(sourceUrl)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return DomainResult.Failure(result.error)
        }
        val remotePack = try {
            DataJson.protocol.decodeFromString(RemoteIconPackDto.serializer(), packText)
        } catch (error: SerializationException) {
            logFailure("parse_pack", error)
            return DomainResult.Failure(
                DomainError.ExternalFailure(
                    message = "Failed to parse icon pack JSON.",
                    cause = error.message,
                    code = DomainErrorCode.IconPackJsonParseFailed,
                ),
            )
        } catch (error: IllegalArgumentException) {
            logFailure("parse_pack", error)
            return DomainResult.Failure(
                DomainError.ExternalFailure(
                    message = "Failed to parse icon pack JSON.",
                    cause = error.message,
                    code = DomainErrorCode.IconPackJsonParseFailed,
                ),
            )
        }
        val packName = remotePack.name.trim().ifBlank {
            return DomainResult.Failure(
                DomainError.Validation(
                    message = "Icon pack name cannot be blank.",
                    code = DomainErrorCode.IconPackBlankName,
                ),
            )
        }
        val icons = remotePack.icons.map { remoteIcon ->
            val iconName = remoteIcon.name.trim().ifBlank {
                return DomainResult.Failure(
                    DomainError.Validation(
                        message = "Icon pack contains a blank icon name.",
                        code = DomainErrorCode.IconPackBlankIconName,
                    ),
                )
            }
            val remoteUrl = remoteIcon.url.trim().ifBlank {
                return DomainResult.Failure(
                    DomainError.Validation(
                        message = "Icon \"$iconName\" is missing an image URL.",
                        code = DomainErrorCode.IconPackMissingIconUrl(iconName),
                    ),
                )
            }
            when (val validation = validateRemoteIconPackUrl(remoteUrl, resolveHostAddresses)) {
                is RemoteUrlValidationResult.Valid -> Unit
                is RemoteUrlValidationResult.Invalid -> {
                    logDiagnostic(LogLevel.Warning, "validate_icon_url", "status=blocked; reason=${validation.reason}")
                    return DomainResult.Failure(
                        DomainError.Validation(
                            message = "Icon \"$iconName\" has an invalid image URL.",
                            code = DomainErrorCode.IconPackInvalidIconUrl(iconName),
                        ),
                    )
                }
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

    private suspend fun getText(url: String): DomainResult<String> =
        when (
            val result = fetchBoundedBytes(
                initialUrl = url,
                maxBytes = MAX_MANIFEST_BYTES,
                stage = "fetch_pack",
                isIcon = false,
            )
        ) {
            is DomainResult.Success -> DomainResult.Success(result.value.decodeToString())
            is DomainResult.Failure -> result
        }

    private suspend fun getBytes(url: String): DomainResult<ByteArray> =
        fetchBoundedBytes(
            initialUrl = url,
            maxBytes = MAX_ICON_BYTES,
            stage = "download_icon",
            isIcon = true,
        )

    private suspend fun fetchBoundedBytes(
        initialUrl: String,
        maxBytes: Long,
        stage: String,
        isIcon: Boolean,
    ): DomainResult<ByteArray> {
        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECT_HOPS) {
            when (val validation = validateRemoteIconPackUrl(currentUrl, resolveHostAddresses)) {
                is RemoteUrlValidationResult.Valid -> currentUrl = validation.url
                is RemoteUrlValidationResult.Invalid -> {
                    logDiagnostic(LogLevel.Warning, stage, "status=blocked; reason=${validation.reason}; hop=$hop")
                    return DomainResult.Failure(
                        DomainError.Validation(
                            message = if (isIcon) {
                                "Icon image URL must be a valid public http(s) URL."
                            } else {
                                "Icon pack URL must be a valid public http(s) URL."
                            },
                            code = if (isIcon) {
                                DomainErrorCode.IconPackInvalidIconUrl()
                            } else {
                                DomainErrorCode.IconPackInvalidSourceUrl
                            },
                        ),
                    )
                }
            }

            val stepOutcome: FetchStepOutcome = try {
                httpClient.prepareGet(currentUrl).execute { response ->
                    val statusCode = response.status.value
                    if (statusCode in 300..399) {
                        val location = response.headers[HttpHeaders.Location]
                        if (location.isNullOrBlank()) {
                            logDiagnostic(LogLevel.Warning, stage, "status=failed; http_status=$statusCode; reason=missing_redirect_location")
                            FetchStepOutcome.Done(
                                DomainResult.Failure(
                                    DomainError.ExternalFailure(
                                        message = if (isIcon) "Failed to download icon image." else "Failed to fetch icon pack.",
                                        cause = if (isIcon) "$initialUrl HTTP $statusCode" else "HTTP $statusCode",
                                        code = if (isIcon) {
                                            DomainErrorCode.IconPackIconDownloadFailed(httpStatusCode = statusCode)
                                        } else {
                                            DomainErrorCode.IconPackRequestFailed(httpStatusCode = statusCode)
                                        },
                                    ),
                                ),
                            )
                        } else if (hop >= MAX_REDIRECT_HOPS) {
                            logDiagnostic(LogLevel.Warning, stage, "status=failed; reason=too_many_redirects; max_hops=$MAX_REDIRECT_HOPS")
                            FetchStepOutcome.Done(
                                DomainResult.Failure(
                                    DomainError.ExternalFailure(
                                        message = if (isIcon) "Failed to download icon image." else "Failed to fetch icon pack.",
                                        cause = "Too many redirects (max $MAX_REDIRECT_HOPS)",
                                        code = if (isIcon) {
                                            DomainErrorCode.IconPackIconDownloadFailed()
                                        } else {
                                            DomainErrorCode.IconPackRequestFailed()
                                        },
                                    ),
                                ),
                            )
                        } else {
                            val resolvedTarget = resolveRedirectLocation(currentUrl, location)
                            if (resolvedTarget == null) {
                                logDiagnostic(LogLevel.Warning, stage, "status=blocked; reason=invalid_redirect_location; hop=$hop")
                                FetchStepOutcome.Done(
                                    DomainResult.Failure(
                                        DomainError.Validation(
                                            message = if (isIcon) {
                                                "Icon image URL must be a valid public http(s) URL."
                                            } else {
                                                "Icon pack URL must be a valid public http(s) URL."
                                            },
                                            code = if (isIcon) {
                                                DomainErrorCode.IconPackInvalidIconUrl()
                                            } else {
                                                DomainErrorCode.IconPackInvalidSourceUrl
                                            },
                                        ),
                                    ),
                                )
                            } else {
                                FetchStepOutcome.Redirect(resolvedTarget)
                            }
                        }
                    } else if (!response.status.isSuccess()) {
                        logDiagnostic(LogLevel.Warning, stage, "status=failed; http_status=$statusCode")
                        FetchStepOutcome.Done(
                            DomainResult.Failure(
                                DomainError.ExternalFailure(
                                    message = if (isIcon) "Failed to download icon image." else "Failed to fetch icon pack.",
                                    cause = if (isIcon) "$initialUrl HTTP $statusCode" else "HTTP $statusCode",
                                    code = if (isIcon) {
                                        DomainErrorCode.IconPackIconDownloadFailed(httpStatusCode = statusCode)
                                    } else {
                                        DomainErrorCode.IconPackRequestFailed(httpStatusCode = statusCode)
                                    },
                                ),
                            ),
                        )
                    } else {
                        val contentLength = response.contentLength()
                        if (contentLength != null && contentLength > maxBytes) {
                            logDiagnostic(LogLevel.Warning, stage, "status=failed; reason=payload_too_large; max_bytes=$maxBytes")
                            FetchStepOutcome.Done(
                                DomainResult.Failure(
                                    DomainError.ExternalFailure(
                                        message = if (isIcon) {
                                            "Icon image exceeds the maximum allowed size."
                                        } else {
                                            "Icon pack manifest exceeds the maximum allowed size."
                                        },
                                        cause = "Payload exceeds limit of $maxBytes bytes",
                                        code = DomainErrorCode.IconPackPayloadTooLarge(maxBytes),
                                    ),
                                ),
                            )
                        } else {
                            val bytes = readChannelBounded(response.bodyAsChannel(), maxBytes)
                            if (bytes == null) {
                                logDiagnostic(LogLevel.Warning, stage, "status=failed; reason=payload_too_large; max_bytes=$maxBytes")
                                FetchStepOutcome.Done(
                                    DomainResult.Failure(
                                        DomainError.ExternalFailure(
                                            message = if (isIcon) {
                                                "Icon image exceeds the maximum allowed size."
                                            } else {
                                                "Icon pack manifest exceeds the maximum allowed size."
                                            },
                                            cause = "Payload exceeds limit of $maxBytes bytes",
                                            code = DomainErrorCode.IconPackPayloadTooLarge(maxBytes),
                                        ),
                                    ),
                                )
                            } else {
                                FetchStepOutcome.Done(DomainResult.Success(bytes))
                            }
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                logFailure(stage, error)
                return DomainResult.Failure(
                    DomainError.NetworkFailure(
                        message = if (isIcon) "Failed to download icon image." else "Failed to fetch icon pack.",
                        cause = if (isIcon) "$initialUrl ${error.toErrorCause()}" else error.toErrorCause(),
                        code = if (isIcon) {
                            DomainErrorCode.IconPackIconDownloadFailed()
                        } else {
                            DomainErrorCode.IconPackRequestFailed()
                        },
                    ),
                )
            }

            when (stepOutcome) {
                is FetchStepOutcome.Done -> return stepOutcome.result
                is FetchStepOutcome.Redirect -> currentUrl = stepOutcome.targetUrl
            }
        }
        return DomainResult.Failure(
            DomainError.ExternalFailure(
                message = if (isIcon) "Failed to download icon image." else "Failed to fetch icon pack.",
                cause = "Too many redirects (max $MAX_REDIRECT_HOPS)",
                code = if (isIcon) {
                    DomainErrorCode.IconPackIconDownloadFailed()
                } else {
                    DomainErrorCode.IconPackRequestFailed()
                },
            ),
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

    private suspend fun retireGenerationDirectoriesLocked(directories: Set<String>): List<String> =
        directories.mapNotNull { directory -> retireDirectoryLocked(directory) }

    private suspend fun retireDirectoryLocked(directory: String): String? {
        val source = FileRef(directory)
        if (!fileSystem.exists(source)) return null
        val retiredPath = joinPath(iconPackCacheRoot(), ".retiring-${++nextRetireId}")
        fileSystem.moveAtomically(source, FileRef(retiredPath))
        return retiredPath
    }

    private suspend fun deleteRetiredDirectories(retiredPaths: Collection<String>): DomainResult<Unit> {
        if (retiredPaths.isEmpty()) return DomainResult.Success(Unit)
        return withStorageErrorMapping {
            val allowedRoot = FileRef(iconPackCacheRoot())
            retiredPaths.forEach { retiredPath ->
                fileSystem.deleteRecursively(
                    directory = FileRef(retiredPath),
                    allowedRoot = allowedRoot,
                )
            }
            DomainResult.Success(Unit)
        }
    }

    private fun registerInFlightPromotedPathsLocked(paths: Collection<String>) {
        paths.forEach { path ->
            inFlightPromotedPaths[path] = (inFlightPromotedPaths[path] ?: 0) + 1
        }
    }

    private fun unregisterInFlightPromotedPathsLocked(paths: Collection<String>) {
        paths.forEach { path ->
            val current = inFlightPromotedPaths[path] ?: return@forEach
            if (current <= 1) {
                inFlightPromotedPaths.remove(path)
            } else {
                inFlightPromotedPaths[path] = current - 1
            }
        }
    }

    private suspend fun persistRecordsWithLifecycleBumpLocked(
        records: List<IconPackRecordDto>,
        packsToBump: Collection<Pair<String, String>>,
    ) {
        try {
            writeRecords(records)
            packsToBump.forEach { (id, sourceUrl) -> bumpPackLifecycleRevisionLocked(id, sourceUrl) }
        } catch (error: Throwable) {
            if (packsToBump.isNotEmpty()) {
                // writeRecords 可能在 Dispatchers.IO 上已落盘，但在切回调用方调度器时被取消或写后抛错；
                // 回读确认已落盘（或无法确认）时立即推进内存生命周期版本号，避免旧快照绕过校验。
                val persisted = withContext(NonCancellable) {
                    runSuspendCatching { readRecords() }
                }.onFailure { readError ->
                    logFailure("persist_records_verify_read", readError)
                }.getOrNull()
                if (persisted == null || persisted == records) {
                    packsToBump.forEach { (id, sourceUrl) -> bumpPackLifecycleRevisionLocked(id, sourceUrl) }
                }
            }
            throw error
        }
    }

    private suspend fun retireUnreferencedPromotedPathsLocked(
        promotedFinalPaths: MutableSet<String>,
        isolatedRollbackPaths: MutableSet<String>,
        metadataPersisted: Boolean,
    ): DomainResult<Unit> {
        if (promotedFinalPaths.isEmpty() || metadataPersisted) return DomainResult.Success(Unit)
        // 回读已持久化元数据，仅隔离可确定未被任何已持久化记录引用且未被其他并发批次在途提交的最终文件；
        // 在锁内将其原子改名到本批次独有的退场路径，再在锁外删除隔离路径，避免回滚误删后续复用同一路径的批次文件；
        // 若回读失败则保守不删最终文件，并显式记录与返回本地存储失败而非伪装成功。
        val persistedRecords = withContext(NonCancellable) {
            runSuspendCatching { readRecords() }
        }.getOrElse { error ->
            return DomainResult.Failure(localStorageError("retire_unreferenced_promoted_paths_read", error))
        }
        val unreferencedPaths = promotedFinalPaths - allOwnedPaths(persistedRecords) - inFlightPromotedPaths.keys
        if (unreferencedPaths.isEmpty()) return DomainResult.Success(Unit)
        return withStorageErrorMapping {
            unreferencedPaths.forEach { path ->
                val source = FileRef(path)
                if (!fileSystem.exists(source)) {
                    promotedFinalPaths -= path
                    return@forEach
                }
                val retiredPath = joinPath(iconPackCacheRoot(), ".retiring-file-${++nextRetireId}")
                fileSystem.moveAtomically(source, FileRef(retiredPath))
                promotedFinalPaths -= path
                isolatedRollbackPaths += retiredPath
            }
            DomainResult.Success(Unit)
        }
    }

    private suspend fun <T> rollbackBatch(
        stagedPaths: Set<String>,
        stagingDir: String,
        committedFinalPaths: Set<String>,
        originalError: DomainError,
        deleteStagingDir: Boolean = stagedPaths.isNotEmpty(),
    ): DomainResult<T> = when (
        val cleanup = cleanupBatchFiles(
            stagedPaths = stagedPaths,
            stagingDir = stagingDir,
            committedFinalPaths = committedFinalPaths,
            deleteStagingDir = deleteStagingDir,
        )
    ) {
        is DomainResult.Success -> DomainResult.Failure(originalError)
        is DomainResult.Failure -> DomainResult.Failure(cleanup.error)
    }

    private suspend fun cleanupBatchStaging(
        stagedPaths: Set<String>,
        stagingDir: String,
        deleteStagingDir: Boolean = stagedPaths.isNotEmpty(),
    ): DomainResult<Unit> = cleanupBatchFiles(
        stagedPaths = stagedPaths,
        stagingDir = stagingDir,
        committedFinalPaths = emptySet(),
        deleteStagingDir = deleteStagingDir,
    )

    private suspend fun cleanupBatchFiles(
        stagedPaths: Set<String>,
        stagingDir: String,
        committedFinalPaths: Set<String>,
        deleteStagingDir: Boolean = stagedPaths.isNotEmpty(),
    ): DomainResult<Unit> {
        if (stagedPaths.isEmpty() && committedFinalPaths.isEmpty() && !deleteStagingDir) return DomainResult.Success(Unit)
        return withStorageErrorMapping {
            // 仅删除当前批次自己的暂存文件与已隔离到独有退场路径的未落盘文件，绝不按共享最终路径删除或递归删除共享 generation 目录。
            committedFinalPaths.forEach { path -> fileSystem.delete(FileRef(path)) }
            stagedPaths.forEach { path -> fileSystem.delete(FileRef(path)) }
            if ((stagedPaths.isNotEmpty() || deleteStagingDir) && stagingDir.isNotBlank()) {
                fileSystem.delete(FileRef(stagingDir))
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
            DomainResult.Failure(localStorageError("local_storage", error))
        }) { block() }

    private fun localStorageError(event: String, error: Throwable): DomainError.ExternalFailure {
        logFailure(event, error)
        return DomainError.ExternalFailure(
            message = "Failed to store icon pack locally.",
            cause = error.toErrorCause(),
            code = DomainErrorCode.IconPackLocalStorageFailed,
        )
    }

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
        // Security bounds for untrusted remote icon packs (SSRF & unbounded download DoS mitigation):
        // cap manifest size (1 MiB), individual icon image size (5 MiB), and redirect hops (5).
        const val MAX_MANIFEST_BYTES: Long = 1L * 1024L * 1024L
        const val MAX_ICON_BYTES: Long = 5L * 1024L * 1024L
        const val MAX_REDIRECT_HOPS: Int = 5
        // 图标包清单与图标下载默认 HTTP 超时（毫秒）：显式覆盖 OkHttp 隐式 10s 默认值；
        // 不设 requestTimeoutMillis，避免大图标包/慢速连接在持续收字节时因总时长上限失败。
        const val DEFAULT_CONNECT_TIMEOUT_MS: Long = 10_000L
        const val DEFAULT_SOCKET_TIMEOUT_MS: Long = 30_000L
        private val json = DataJson.preferences

        internal fun HttpClientConfig<*>.configureDefaultHttpClient() {
            followRedirects = false
            install(HttpTimeout) {
                connectTimeoutMillis = DEFAULT_CONNECT_TIMEOUT_MS
                socketTimeoutMillis = DEFAULT_SOCKET_TIMEOUT_MS
            }
        }

        fun iconPackIdFor(sourceUrl: String): IconPackId = IconPackId("icon-pack-${stableHash(sourceUrl)}")
    }
}

private const val READ_BUFFER_SIZE: Int = 8 * 1024

private sealed interface FetchStepOutcome {
    data class Done(val result: DomainResult<ByteArray>) : FetchStepOutcome
    data class Redirect(val targetUrl: String) : FetchStepOutcome
}

private suspend fun readChannelBounded(channel: ByteReadChannel, maxBytes: Long): ByteArray? {
    val limit = maxBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    val chunks = ArrayList<ByteArray>()
    var total = 0
    val buffer = ByteArray(READ_BUFFER_SIZE)
    while (true) {
        val read = channel.readAvailable(buffer, 0, buffer.size)
        if (read == -1) break
        if (read == 0) continue
        if (total + read > limit) {
            channel.cancel()
            return null
        }
        chunks += buffer.copyOf(read)
        total += read
    }
    val combined = ByteArray(total)
    var offset = 0
    for (chunk in chunks) {
        chunk.copyInto(combined, destinationOffset = offset)
        offset += chunk.size
    }
    return combined
}

private data class ImportOrUpdateSnapshot(
    val existingPackId: String?,
    val existingPackRevision: Long?,
    val sourceRevision: Long,
)

private data class PackUpdateSnapshot(
    val packId: String,
    val sourceUrl: String,
    val packRevision: Long,
)

private data class FetchedPackUpdate(
    val snapshot: PackUpdateSnapshot,
    val remotePack: ParsedRemotePack,
)

private data class CacheBatchSnapshot(
    val record: IconPackRecordDto,
    val packRevision: Long,
    val cacheGeneration: String,
    val cacheDir: String,
    val stagingDir: String,
    val uncachedIcons: List<IconPackIconRecordDto>,
)

private sealed interface PromotionPreparation {
    data class Ready(val iconsToPromote: List<StagedIcon>) : PromotionPreparation
    data class AlreadyCached(val pack: IconPack) : PromotionPreparation
    data class Rejected(val error: DomainError) : PromotionPreparation
}

private sealed interface CommitOutcome {
    data class Committed(val pack: IconPack) : CommitOutcome
    data class Rollback(val error: DomainError) : CommitOutcome
}

private data class StagedIcon(
    val remoteUrl: String,
    val stagedFilePath: String,
    val finalFilePath: String,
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
