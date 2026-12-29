package me.paxton.yanamix.data.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.playback.UserTrackSelection
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.platform.api.storage.SettingsStore

/**
 * Persists per-media track selections in [SettingsStore] as JSON. Storage key is
 * `trackSelection.<serverId>.<userId>` and the value is a map of `mediaId -> UserTrackSelection`
 * (see ADR-0023 / CONTEXT.md). The userId is resolved from the stored Emby session; with no active
 * session the repository reports no selection rather than fabricating one.
 */
class RealTrackSelectionRepository(
    private val settingsStore: SettingsStore,
) : TrackSelectionRepository {
    // Fires the ref of every successful write so observers re-read. extraBufferCapacity keeps emits
    // non-suspending; the repository has no own scope, so it cannot launch a replay cache refill.
    private val writes = MutableSharedFlow<MediaRef>(extraBufferCapacity = 64)

    override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> = withStorageErrorMapping {
        val userId = readUserId(ref.serverId)
            ?: return@withStorageErrorMapping DomainResult.Success(null)
        val selections = readSelections(ref.serverId, userId)
        DomainResult.Success(selections[ref.mediaId.value]?.toDomain())
    }

    override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> = withStorageErrorMapping {
        val userId = readUserId(ref.serverId)
            ?: return@withStorageErrorMapping DomainResult.Failure(
                DomainError.Unauthorized("No active session for server: ${ref.serverId.value}"),
            )
        val selections = readSelections(ref.serverId, userId).toMutableMap()
        selections[ref.mediaId.value] = selection.toDto()
        settingsStore.writeString(selectionKey(ref.serverId, userId), json.encodeToString(selections))
        writes.tryEmit(ref)
        DomainResult.Success(Unit)
    }

    override fun observe(ref: MediaRef): Flow<UserTrackSelection?> {
        val current = flow { emit(readSelectionOrNull(ref)) }
        val onWrite = writes
            .filter { it == ref }
            .map { readSelectionOrNull(ref) }
        return merge(current, onWrite)
    }

    private suspend fun readSelectionOrNull(ref: MediaRef): UserTrackSelection? =
        when (val result = get(ref)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> null
        }

    private suspend fun readSelections(serverId: ServerId, userId: String): Map<String, UserTrackSelectionDto> {
        val raw = settingsStore.readString(selectionKey(serverId, userId)) ?: return emptyMap()
        return json.decodeFromString(raw)
    }

    private suspend fun readUserId(serverId: ServerId): String? {
        val raw = settingsStore.readString(serversKey) ?: return null
        return json.decodeFromString(TrackSelectionServerRecordsDto.serializer(), raw)
            .servers.find { it.id == serverId.value }?.session?.userId
    }

    private fun selectionKey(serverId: ServerId, userId: String): String =
        "trackSelection.${serverId.value}.$userId"

    private suspend inline fun <T> withStorageErrorMapping(block: () -> DomainResult<T>): DomainResult<T> = try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        DomainResult.Failure(DomainError.ExternalFailure("Track selection storage failure.", error.message))
    }

    private fun UserTrackSelectionDto.toDomain(): UserTrackSelection = UserTrackSelection(
        videoTrackId = videoTrackId,
        audioTrackId = audioTrackId,
        subtitleTrackId = subtitleTrackId,
        preferredSourceId = preferredSourceId,
    )

    private fun UserTrackSelection.toDto(): UserTrackSelectionDto = UserTrackSelectionDto(
        videoTrackId = videoTrackId,
        audioTrackId = audioTrackId,
        subtitleTrackId = subtitleTrackId,
        preferredSourceId = preferredSourceId,
    )

    private companion object {
        const val serversKey = "emby.servers"

        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }
    }
}

@Serializable
private data class UserTrackSelectionDto(
    @SerialName("videoTrackId") val videoTrackId: String? = null,
    @SerialName("audioTrackId") val audioTrackId: String? = null,
    @SerialName("subtitleTrackId") val subtitleTrackId: String? = null,
    @SerialName("preferredSourceId") val preferredSourceId: String? = null,
)

@Serializable
private data class TrackSelectionServerRecordsDto(
    @SerialName("servers") val servers: List<TrackSelectionServerRecordDto> = emptyList(),
)

@Serializable
private data class TrackSelectionServerRecordDto(
    @SerialName("id") val id: String,
    @SerialName("session") val session: TrackSelectionSessionRecordDto? = null,
)

@Serializable
private data class TrackSelectionSessionRecordDto(
    @SerialName("userId") val userId: String,
)
