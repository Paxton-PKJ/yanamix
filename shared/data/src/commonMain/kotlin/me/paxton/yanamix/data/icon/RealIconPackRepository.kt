package me.paxton.yanamix.data.icon

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.text.encodeToByteArray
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
import me.paxton.yanamix.platform.api.storage.SettingsStore

class RealIconPackRepository(
    private val settingsStore: SettingsStore,
    private val fileSystem: AppFileSystem,
    private val serverRepository: ServerRepository,
    private val httpClient: HttpClient = HttpClient(),
) : IconPackRepository {
    override suspend fun iconPacks(): DomainResult<List<IconPack>> = withStorageErrorMapping {
        DomainResult.Success(readRecords().map { it.toDomain() })
    }

    override suspend fun importOrUpdate(sourceUrl: String): DomainResult<IconPack> {
        val strings = iconPackRepositoryStrings()
        val normalizedUrl = normalizeSourceUrl(sourceUrl)
            ?: return DomainResult.Failure(DomainError.Validation(strings.blankSourceUrl))
        val existing = when (val result = readRecordsResult()) {
            is DomainResult.Success -> result.value.firstOrNull { it.sourceUrl == normalizedUrl }
            is DomainResult.Failure -> return result
        }
        return buildPackRecord(normalizedUrl, existing)
            .alsoSuccess { record -> replaceRecord(record) }
            .mapSuccess { it.toDomain() }
    }

    override suspend fun update(packId: IconPackId): DomainResult<IconPack> {
        val strings = iconPackRepositoryStrings()
        val records = when (val result = readRecordsResult()) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        val existing = records.find { it.id == packId.value }
            ?: return DomainResult.Failure(DomainError.NotFound(strings.notFound(packId.value)))
        return buildPackRecord(existing.sourceUrl, existing)
            .alsoSuccess { record -> replaceRecord(record) }
            .mapSuccess { it.toDomain() }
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
        return withStorageErrorMapping {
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

    override suspend fun delete(packId: IconPackId, clearServerIcons: Boolean): DomainResult<Unit> = withStorageErrorMapping {
        val strings = iconPackRepositoryStrings()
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
                DomainError.Validation(strings.occupiedByServers(affected.size)),
            )
        }
        affected.forEach { server ->
            when (val result = serverRepository.updateServerCustomIcon(server.id, null)) {
                is DomainResult.Success -> Unit
                is DomainResult.Failure -> return@withStorageErrorMapping DomainResult.Failure(result.error)
            }
        }
        writeRecords(records.filterNot { it.id == target.id })
        target.icons.filter { it.localFilePath.isNotBlank() }.forEach { icon -> fileSystem.delete(FileRef(icon.localFilePath)) }
        DomainResult.Success(Unit)
    }

    override suspend fun cacheIcons(packId: IconPackId, iconNames: List<String>): DomainResult<IconPack> {
        val strings = iconPackRepositoryStrings()
        val records = when (val result = readRecordsResult()) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return result
        }
        var record = records.find { it.id == packId.value }
            ?: return DomainResult.Failure(DomainError.NotFound(strings.notFound(packId.value)))
        iconNames.distinct().forEach { iconName ->
            val icon = record.icons.find { it.name == iconName } ?: return@forEach
            if (icon.localFilePath.isNotBlank()) return@forEach
            val cached = when (val result = cacheIcon(record, icon)) {
                is DomainResult.Success -> result.value
                is DomainResult.Failure -> return DomainResult.Failure(result.error)
            }
            record = record.copy(
                icons = record.icons.map { existing -> if (existing.name == cached.name) cached else existing },
            )
            when (val result = replaceRecord(record)) {
                is DomainResult.Success -> Unit
                is DomainResult.Failure -> return DomainResult.Failure(result.error)
            }
        }
        return DomainResult.Success(record.toDomain())
    }

    override suspend fun setServerIcon(serverId: ServerId, icon: IconPackIcon): DomainResult<Unit> {
        val cachedIcon = if (icon.localFilePath.isBlank()) {
            when (val result = cacheIcons(icon.packId, listOf(icon.name))) {
                is DomainResult.Success -> result.value.icons.find { it.name == icon.name }
                    ?: return DomainResult.Failure(DomainError.NotFound(iconPackRepositoryStrings().notFound(icon.name)))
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
        val cacheDir = cacheDir(record)
        fileSystem.createDirectories(FileRef(cacheDir))
        val localFilePath = joinPath(cacheDir, stableHash(icon.remoteUrl))
        fileSystem.writeBytes(FileRef(localFilePath), bytes)
        return DomainResult.Success(icon.copy(localFilePath = localFilePath))
    }

    private fun cacheDir(record: IconPackRecordDto): String {
        val cacheGeneration = stableHash("${record.sourceUrl}:${record.icons.joinToString("|") { it.name + it.remoteUrl }}")
        return joinPath(fileSystem.directories.cache.value, "icon-packs", record.id, cacheGeneration)
    }

    private suspend fun buildPackRecord(sourceUrl: String, existing: IconPackRecordDto?): DomainResult<IconPackRecordDto> {
        val strings = iconPackRepositoryStrings()
        val packText = when (val result = getText(sourceUrl)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return DomainResult.Failure(result.error)
        }
        val remotePack = try {
            json.decodeFromString(RemoteIconPackDto.serializer(), packText)
        } catch (error: SerializationException) {
            return DomainResult.Failure(
                DomainError.ExternalFailure(strings.jsonParseFailed, error.message),
            )
        } catch (error: IllegalArgumentException) {
            return DomainResult.Failure(
                DomainError.ExternalFailure(strings.jsonParseFailed, error.message),
            )
        }
        val packName = remotePack.name.trim().ifBlank {
            return DomainResult.Failure(DomainError.Validation(strings.blankPackName))
        }
        val packId = existing?.id ?: iconPackIdFor(sourceUrl).value
        val previousIcons = existing?.icons.orEmpty()
        val icons = remotePack.icons.map { remoteIcon ->
            val iconName = remoteIcon.name.trim().ifBlank {
                return DomainResult.Failure(DomainError.Validation(strings.blankIconName))
            }
            val remoteUrl = remoteIcon.url.trim().ifBlank {
                return DomainResult.Failure(DomainError.Validation(strings.missingIconUrl(iconName)))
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
        val strings = iconPackRepositoryStrings()
        val response = httpClient.get(url)
        if (!response.status.isSuccess()) {
            DomainResult.Failure(
                DomainError.ExternalFailure(strings.packRequestFailed, "HTTP ${response.status.value}"),
            )
        } else {
            DomainResult.Success(response.bodyAsText())
        }
    } catch (error: Throwable) {
        DomainResult.Failure(
            DomainError.ExternalFailure(iconPackRepositoryStrings().packRequestFailed, error.toErrorCause()),
        )
    }

    private suspend fun getBytes(url: String): DomainResult<ByteArray> = try {
        val strings = iconPackRepositoryStrings()
        val response = httpClient.get(url)
        if (!response.status.isSuccess()) {
            DomainResult.Failure(
                DomainError.ExternalFailure(strings.iconDownloadFailed, "$url HTTP ${response.status.value}"),
            )
        } else {
            DomainResult.Success(response.bodyAsBytes())
        }
    } catch (error: Throwable) {
        DomainResult.Failure(
            DomainError.ExternalFailure(iconPackRepositoryStrings().iconDownloadFailed, "$url ${error.toErrorCause()}"),
        )
    }

    private suspend fun replaceRecord(record: IconPackRecordDto): DomainResult<Unit> = withStorageErrorMapping {
        writeRecords(readRecords().filterNot { it.id == record.id } + record)
        DomainResult.Success(Unit)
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

    private suspend inline fun <T> withStorageErrorMapping(block: suspend () -> DomainResult<T>): DomainResult<T> = try {
        block()
    } catch (error: Throwable) {
        DomainResult.Failure(
            DomainError.ExternalFailure(iconPackRepositoryStrings().localStorageFailed, error.toErrorCause()),
        )
    }

    companion object {
        private const val iconPacksKey = "iconPacks.v1"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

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

private inline fun <T> DomainResult<T>.alsoSuccess(block: (T) -> DomainResult<Unit>): DomainResult<T> = when (this) {
    is DomainResult.Success -> when (val sideEffect = block(value)) {
        is DomainResult.Success -> this
        is DomainResult.Failure -> sideEffect
    }
    is DomainResult.Failure -> this
}

private inline fun <T, R> DomainResult<T>.mapSuccess(block: (T) -> R): DomainResult<R> = when (this) {
    is DomainResult.Success -> DomainResult.Success(block(value))
    is DomainResult.Failure -> this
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
