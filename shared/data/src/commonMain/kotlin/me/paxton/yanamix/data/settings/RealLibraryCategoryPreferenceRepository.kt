package me.paxton.yanamix.data.settings

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.LibraryCategoryVisibility
import me.paxton.yanamix.platform.api.storage.SettingsStore

/**
 * 把每服务器的媒体库分类显隐 + 排序偏好以 JSON 持久化到 [SettingsStore]（见 ADR-0034）。
 *
 * 存储键为 `library.categoryPreference.<serverId>`，值是一个有序的
 * `[{libraryId, visible}]` 列表——列表顺序即媒体库页分类展示顺序，`visible` 为勾选状态。
 * 无存储记录时返回空偏好（[LibraryCategoryPreference.Empty]），由调用方 reconcile 时把真实分类
 * 默认勾选落地，而不是在此伪造。
 */
class RealLibraryCategoryPreferenceRepository(
    private val settingsStore: SettingsStore,
    private val dataChangeBus: DataChangeBus,
) : LibraryCategoryPreferenceRepository {
    override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
        withStorageErrorMapping {
            val raw = settingsStore.readString(preferenceKey(serverId))
                ?: return@withStorageErrorMapping DomainResult.Success(LibraryCategoryPreference.Empty)
            val dto = json.decodeFromString(LibraryCategoryPreferenceDto.serializer(), raw)
            DomainResult.Success(dto.toDomain())
        }

    override suspend fun set(
        serverId: ServerId,
        preference: LibraryCategoryPreference,
    ): DomainResult<Unit> {
        val result = withStorageErrorMapping {
            settingsStore.writeString(
                preferenceKey(serverId),
                json.encodeToString(LibraryCategoryPreferenceDto.serializer(), preference.toDto()),
            )
            DomainResult.Success(Unit)
        }
        if (result is DomainResult.Success) {
            dataChangeBus.emit(DataChangeEvent.LibraryCategoryPreferenceChanged(serverId))
        }
        return result
    }

    private fun preferenceKey(serverId: ServerId): String =
        "library.categoryPreference.${serverId.value}"

    private suspend inline fun <T> withStorageErrorMapping(block: () -> DomainResult<T>): DomainResult<T> = try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        DomainResult.Failure(
            DomainError.ExternalFailure("Library category preference storage failure.", error.message),
        )
    }

    private fun LibraryCategoryPreferenceDto.toDomain(): LibraryCategoryPreference =
        LibraryCategoryPreference(
            entries = entries.map {
                LibraryCategoryVisibility(libraryId = LibraryId(it.libraryId), visible = it.visible)
            },
        )

    private fun LibraryCategoryPreference.toDto(): LibraryCategoryPreferenceDto =
        LibraryCategoryPreferenceDto(
            entries = entries.map {
                LibraryCategoryVisibilityDto(libraryId = it.libraryId.value, visible = it.visible)
            },
        )

    private companion object {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}

@Serializable
private data class LibraryCategoryPreferenceDto(
    @SerialName("entries") val entries: List<LibraryCategoryVisibilityDto> = emptyList(),
)

@Serializable
private data class LibraryCategoryVisibilityDto(
    @SerialName("libraryId") val libraryId: String,
    @SerialName("visible") val visible: Boolean,
)
