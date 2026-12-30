package me.paxton.yanamix.data.icon

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
) : IconPackRepository {
    private val ownsHttpClient = httpClient == null
    private val httpClient = httpClient ?: HttpClient()

    fun close() {
        if (ownsHttpClient) httpClient.close()
    }

    // Visible-window updates may launch disjoint batches concurrently; serialize the full metadata
    // read-modify-write transaction so a stale batch cannot erase paths committed by another batch.
    private val cacheMutationMutex = Mutex()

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
        val existing = when (val result = readRecordsResult()) {
            is DomainResult.Success -> result.value.firstOrNull { it.sourceUrl == normalizedUrl }
            is DomainResult.Failure -> return result
        }
        return when (val result = buildPackRecord(normalizedUrl, existing)) {
            is DomainResult.Success -> when (val persisted = persistUpdatedRecord(existing, result.value)) {
                is DomainResult.Success -> DomainResult.Success(result.value.toDomain())
                is DomainResult.Failure -> persisted
            }
            is DomainResult.Failure -> result
        }
    }

    override suspend fun update(packId: IconPackId): DomainResult<IconPack> {
        val records = when (val result = readRecordsResult()) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val existing = records.find { it.id == packId.value }
            ?: return DomainResult.Failure(
                DomainError.NotFound(
                    message = "Icon pack not found: ${packId.value}",
                    code = DomainErrorCode.IconPackNotFound(packId.value),
                ),
            )
        return when (val result = buildPackRecord(existing.sourceUrl, existing)) {
            is DomainResult.Success -> when (val persisted = persistUpdatedRecord(existing, result.value)) {
                is DomainResult.Success -> DomainResult.Success(result.value.toDomain())
                is DomainResult.Failure -> persisted
            }
            is DomainResult.Failure -> result
        }
    }

    override suspend fun updateAll(): DomainResult<List<IconPack>> {
        val existing = when (val result = readRecordsResult()) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val next = mutableListOf<IconPackRecordDto>()
        existing.forEach { record ->
            when (val result = buildPackRecord(record.sourceUrl, record)) {
                is DomainResult.Success -> next += result.value
                is DomainResult.Failure -> return DomainResult.Failure(result.error)
            }
        }
        val staleGenerations = when (val calculated = withStorageErrorMapping {
            DomainResult.Success(
                existing.zip(next)
                    .flatMap { (previous, updated) -> unreferencedGenerationDirectories(previous, updated) }
                    .toSet(),
            )
        }) {
            is DomainResult.Success -> calculated.value
            is DomainResult.Failure -> return calculated
        }
        return when (val persisted = withStorageErrorMapping {
            writeRecords(next)
            DomainResult.Success(Unit)
        }) {
            is DomainResult.Failure -> persisted
            is DomainResult.Success -> when (val cleaned = deleteGenerationDirectories(staleGenerations)) {
                is DomainResult.Failure -> cleaned
                is DomainResult.Success -> DomainResult.Success(next.map { it.toDomain() })
            }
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

    override suspend fun delete(packId: IconPackId, clearServerIcons: Boolean): DomainResult<Unit> = withStorageErrorMapping {
        val records = readRecords()
        val target = records.find { it.id == packId.value }
            ?: return@withStorageErrorMapping DomainResult.Success(Unit)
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
        writeRecords(records.filterNot { it.id == target.id })
        fileSystem.deleteRecursively(
            directory = FileRef(packDirectory),
            allowedRoot = FileRef(iconPackCacheRoot()),
        )
        DomainResult.Success(Unit)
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
            cacheMutationMutex.withLock {
                cacheIconsTransaction(packId, requested)
            }
        }
    }

    private suspend fun cacheIconsTransaction(
        packId: IconPackId,
        iconUrls: List<String>,
    ): DomainResult<IconPack> {
        val records = when (val result = readRecordsResult()) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val previous = records.find { it.id == packId.value }
            ?: return DomainResult.Failure(
                DomainError.NotFound(
                    message = "Icon pack not found: ${packId.value}",
                    code = DomainErrorCode.IconPackNotFound(packId.value),
                ),
            )
        val previouslyOwnedPaths = previous.icons.mapNotNull { it.localFilePath.takeIf(String::isNotBlank) }.toSet()
        val stagedPaths = linkedSetOf<String>()
        var next = previous
        iconUrls.forEach { remoteUrl ->
            val icon = next.icons.find { it.remoteUrl == remoteUrl }
            if (icon == null) {
                return@forEach
            }
            if (icon.localFilePath.isNotBlank()) {
                return@forEach
            }
            val cached = when (val result = cacheIcon(next, icon)) {
                is DomainResult.Success -> result.value
                is DomainResult.Failure -> return rollbackStagedFiles(
                    stagedPaths = stagedPaths,
                    previouslyOwnedPaths = previouslyOwnedPaths,
                    originalError = result.error,
                )
            }
            if (cached.localFilePath !in previouslyOwnedPaths) stagedPaths += cached.localFilePath
            next = next.copy(
                icons = next.icons.map { existing -> if (existing.remoteUrl == cached.remoteUrl) cached else existing },
            )
        }
        if (stagedPaths.isEmpty()) {
            return DomainResult.Success(next.toDomain())
        }
        return when (val persisted = replaceRecord(next)) {
            is DomainResult.Success -> {
                DomainResult.Success(next.toDomain())
            }
            is DomainResult.Failure -> rollbackStagedFiles(
                stagedPaths = stagedPaths,
                previouslyOwnedPaths = previouslyOwnedPaths,
                originalError = persisted.error,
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
        record: IconPackRecordDto,
        icon: IconPackIconRecordDto,
    ): DomainResult<IconPackIconRecordDto> {
        val bytes = when (val result = getBytes(icon.remoteUrl)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return DomainResult.Failure(result.error)
        }
        return withStorageErrorMapping {
            val cacheDir = cacheDir(record)
            fileSystem.createDirectories(FileRef(cacheDir))
            val localFilePath = joinPath(cacheDir, stableHash(icon.remoteUrl))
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

    private fun cacheDir(record: IconPackRecordDto): String {
        val cacheGeneration = stableHash("${record.sourceUrl}:${record.icons.joinToString("|") { it.name + it.remoteUrl }}")
        return joinPath(packCacheDirectory(record.id), cacheGeneration)
    }

    private suspend fun buildPackRecord(sourceUrl: String, existing: IconPackRecordDto?): DomainResult<IconPackRecordDto> {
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
        val packId = existing?.id ?: iconPackIdFor(sourceUrl).value
        val previousIcons = existing?.icons.orEmpty()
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
            val previousLocalPath = previousIcons.firstOrNull { previous ->
                previous.name == iconName && previous.remoteUrl == remoteUrl
            }?.localFilePath.orEmpty()
            IconPackIconRecordDto(
                name = iconName,
                remoteUrl = remoteUrl,
                localFilePath = previousLocalPath,
            )
        }
        return DomainResult.Success(
            IconPackRecordDto(
                id = packId,
                sourceUrl = sourceUrl,
                name = packName,
                description = remotePack.description?.trim()?.takeIf { it.isNotBlank() },
                icons = icons,
            ),
        )
    }

    private suspend fun getText(url: String): DomainResult<String> = try {
        val response = httpClient.get(url)
        if (!response.status.isSuccess()) {
            logDiagnostic(LogLevel.Warning, "fetch_pack", "status=failed; http_status=${response.status.value}")
            DomainResult.Failure(
                DomainError.ExternalFailure(
                    message = "Failed to fetch icon pack.",
                    cause = "HTTP ${response.status.value}",
                    code = DomainErrorCode.IconPackRequestFailed(httpStatusCode = response.status.value),
                ),
            )
        } else {
            DomainResult.Success(response.bodyAsText())
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        logFailure("fetch_pack", error)
        DomainResult.Failure(
            DomainError.ExternalFailure(
                message = "Failed to fetch icon pack.",
                cause = error.toErrorCause(),
                code = DomainErrorCode.IconPackRequestFailed(),
            ),
        )
    }

    private suspend fun getBytes(url: String): DomainResult<ByteArray> = try {
        val response = httpClient.get(url)
        if (!response.status.isSuccess()) {
            logDiagnostic(LogLevel.Warning, "download_icon", "status=failed; http_status=${response.status.value}")
            DomainResult.Failure(
                DomainError.ExternalFailure(
                    message = "Failed to download icon image.",
                    cause = "$url HTTP ${response.status.value}",
                    code = DomainErrorCode.IconPackIconDownloadFailed(httpStatusCode = response.status.value),
                ),
            )
        } else {
            DomainResult.Success(response.bodyAsBytes())
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        logFailure("download_icon", error)
        DomainResult.Failure(
            DomainError.ExternalFailure(
                message = "Failed to download icon image.",
                cause = "$url ${error.toErrorCause()}",
                code = DomainErrorCode.IconPackIconDownloadFailed(),
            ),
        )
    }

    private suspend fun persistUpdatedRecord(
        previous: IconPackRecordDto?,
        next: IconPackRecordDto,
    ): DomainResult<Unit> {
        val staleGenerations = when (val calculated = withStorageErrorMapping {
            DomainResult.Success(unreferencedGenerationDirectories(previous, next))
        }) {
            is DomainResult.Success -> calculated.value
            is DomainResult.Failure -> return calculated
        }
        return when (val persisted = replaceRecord(next)) {
            is DomainResult.Failure -> persisted
            is DomainResult.Success -> deleteGenerationDirectories(staleGenerations)
        }
    }

    private suspend fun replaceRecord(record: IconPackRecordDto): DomainResult<Unit> = withStorageErrorMapping {
        val current = readRecords()
        // 已存在则原地替换以保持标签顺序（R1）；不存在（导入新包）则追加到末尾。
        val next = if (current.any { it.id == record.id }) {
            current.map { if (it.id == record.id) record else it }
        } else {
            current + record
        }
        writeRecords(next)
        DomainResult.Success(Unit)
    }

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
    ): DomainResult<T> = when (val cleanup = withStorageErrorMapping {
        val previouslyOwnedGenerations = generationDirectories(previouslyOwnedPaths)
        val stagedByGeneration = stagedPaths.groupBy(::generationDirectory)
        stagedByGeneration.forEach { (generation, paths) ->
            if (generation in previouslyOwnedGenerations) {
                paths.forEach { path -> fileSystem.delete(FileRef(path)) }
            } else {
                fileSystem.deleteRecursively(
                    directory = FileRef(generation),
                    allowedRoot = FileRef(iconPackCacheRoot()),
                )
            }
        }
        DomainResult.Success(Unit)
    }) {
        is DomainResult.Success -> DomainResult.Failure(originalError)
        is DomainResult.Failure -> DomainResult.Failure(cleanup.error)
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
                DomainError.ExternalFailure(
                    message = "Failed to store icon pack locally.",
                    cause = error.toErrorCause(),
                    code = DomainErrorCode.IconPackLocalStorageFailed,
                ),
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
        private val json = DataJson.preferences

        fun iconPackIdFor(sourceUrl: String): IconPackId = IconPackId("icon-pack-${stableHash(sourceUrl)}")
    }
}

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
