package me.paxton.yanamix.data.playback

import me.paxton.yanamix.data.mapStorageErrors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import me.paxton.yanamix.data.serialization.DataJson
import me.paxton.yanamix.data.server.ServerRecordStore
import me.paxton.yanamix.data.server.serverSessionConsistencyGuardFor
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
    private val consistencyGuard = serverSessionConsistencyGuardFor(settingsStore)
    private val writes = Mutex()

    // Per-media revision counters keep observers sequential (a slow initial read cannot overtake a
    // newer write) and avoid dropping updates under burst writes without re-reading unrelated media.
    private val revisions = MutableStateFlow<Map<MediaRef, Long>>(emptyMap())

    // Per-server revision counters force active observers for a server to re-read when the server's
    // session changes (login, logout, account switch, or server deletion) or its selections are cleared.
    private val serverRevisions = MutableStateFlow<Map<ServerId, Long>>(emptyMap())

    override suspend fun get(ref: MediaRef): DomainResult<UserTrackSelection?> = withStorageErrorMapping {
        val userId = readUserId(ref.serverId)
            ?: return@withStorageErrorMapping DomainResult.Success(null)
        val selections = readSelections(ref.serverId, userId)
        DomainResult.Success(selections[ref.mediaId.value]?.toDomain())
    }

    override suspend fun set(ref: MediaRef, selection: UserTrackSelection): DomainResult<Unit> =
        update(ref) { selection }

    override suspend fun update(
        ref: MediaRef,
        transform: (UserTrackSelection?) -> UserTrackSelection,
    ): DomainResult<Unit> = withStorageErrorMapping {
        writes.withLock {
            val userId = readUserId(ref.serverId)
                ?: return@withLock DomainResult.Failure(
                    DomainError.Unauthorized("No active session for server: ${ref.serverId.value}"),
                )
            val indexedUsers = readIndexedUserIds(ref.serverId)
            if (userId !in indexedUsers) {
                settingsStore.writeString(
                    userIndexKey(ref.serverId),
                    json.encodeToString(indexedUsers + userId),
                )
            }
            val selections = readSelections(ref.serverId, userId).toMutableMap()
            val updated = transform(selections[ref.mediaId.value]?.toDomain())
            selections[ref.mediaId.value] = updated.toDto()
            settingsStore.writeString(selectionKey(ref.serverId, userId), json.encodeToString(selections))
            val currentRevision = revisions.value[ref] ?: 0L
            revisions.value = revisions.value + (ref to (currentRevision + 1L))
            DomainResult.Success(Unit)
        }
    }

    suspend fun clearServer(serverId: ServerId) {
        writes.withLock {
            val indexedUsers = readIndexedUserIds(serverId)
            val activeUserId = readUserId(serverId)
            val usersToClear = buildSet {
                addAll(indexedUsers)
                if (activeUserId != null) add(activeUserId)
            }
            for (userId in usersToClear) {
                settingsStore.writeString(selectionKey(serverId, userId), null)
            }
            settingsStore.writeString(userIndexKey(serverId), null)
            bumpServerRevision(serverId)
        }
    }

    fun onSessionChanged(serverId: ServerId) {
        bumpServerRevision(serverId)
    }

    override fun observe(ref: MediaRef): Flow<UserTrackSelection?> =
        combine(
            revisions.map { it[ref] ?: 0L }.distinctUntilChanged(),
            serverRevisions.map { it[ref.serverId] ?: 0L }.distinctUntilChanged(),
        ) { mediaRev, serverRev -> mediaRev to serverRev }
            .distinctUntilChanged()
            .map { readSelectionOrNull(ref) }

    private fun bumpServerRevision(serverId: ServerId) {
        serverRevisions.update { current ->
            current + (serverId to ((current[serverId] ?: 0L) + 1L))
        }
    }

    private suspend fun readSelectionOrNull(ref: MediaRef): UserTrackSelection? =
        when (val result = get(ref)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> null
        }

    private suspend fun readIndexedUserIds(serverId: ServerId): Set<String> {
        val raw = settingsStore.readString(userIndexKey(serverId)) ?: return emptySet()
        return json.decodeFromString(raw)
    }

    private suspend fun readSelections(serverId: ServerId, userId: String): Map<String, UserTrackSelectionDto> {
        val raw = settingsStore.readString(selectionKey(serverId, userId)) ?: return emptyMap()
        return json.decodeFromString(raw)
    }

    // 与服务器仓储共用同一份记录契约（分支 2 第 9 项）：选轨按 (server, user) 分键，userId 与会话读取同源。
    private suspend fun readUserId(serverId: ServerId): String? = consistencyGuard.readConsistent {
        if (consistencyGuard.isSessionUnconfirmed(serverId)) return@readConsistent null
        ServerRecordStore(settingsStore).read().find { it.id == serverId.value }?.session?.userId
    }

    private fun selectionKey(serverId: ServerId, userId: String): String =
        "trackSelection.${serverId.value}.$userId"

    private fun userIndexKey(serverId: ServerId): String =
        "trackSelectionUsers.${serverId.value}"

    private suspend inline fun <T> withStorageErrorMapping(block: () -> DomainResult<T>): DomainResult<T> =
        mapStorageErrors({ error ->
            DomainResult.Failure(DomainError.ExternalFailure("Track selection storage failure.", error.message))
        }) { block() }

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
        val json = DataJson.preferences
    }
}

@Serializable
private data class UserTrackSelectionDto(
    @SerialName("videoTrackId") val videoTrackId: String? = null,
    @SerialName("audioTrackId") val audioTrackId: String? = null,
    @SerialName("subtitleTrackId") val subtitleTrackId: String? = null,
    @SerialName("preferredSourceId") val preferredSourceId: String? = null,
)
