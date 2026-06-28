package me.paxton.yanamix.data.playback

import kotlin.time.Duration
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.paxton.yanamix.data.server.RealServerRepository
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceAuthState
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceUser
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.error.PlaybackError
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaImageKind
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.repository.TrackSelectionRepository
import me.paxton.yanamix.playback.resolver.PlaybackPreference
import me.paxton.yanamix.playback.resolver.PlaybackResolver
import me.paxton.yanamix.playback.session.PlaybackProgressReportReason
import me.paxton.yanamix.playback.session.PlaybackSessionManager
import me.paxton.yanamix.playback.session.PlaybackSessionPrepareRequest
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore
import me.paxton.yanamix.platform.api.system.SystemLanguageProvider
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerMedia

class RealPlaybackUseCase(
    private val datasource: MediaDatasource,
    private val settingsStore: SettingsStore,
    private val systemLanguageProvider: SystemLanguageProvider,
    private val tokenStore: TokenStore,
    private val resolver: PlaybackResolver,
    private val sessionManager: PlaybackSessionManager,
    private val playerFactory: MediaPlayerFactory,
    private val trackSelectionRepository: TrackSelectionRepository,
) : PlaybackUseCase {
    override suspend fun prepare(request: PlaybackPrepareRequest): DomainResult<PreparedPlayback> = withStorageErrorMapping {
        val session = readSession(request.ref.serverId) ?: return@withStorageErrorMapping unauthorized(request.ref.serverId)
        val playbackRequest = DatasourcePlaybackRequest(
            ref = request.ref,
            profile = playerFactory.capabilities.toDatasourcePlaybackProfile(),
        )
        val playback = when (val result = datasource.playback(session, playbackRequest)) {
            is DatasourceResult.Success -> result.value
            is DatasourceResult.Failure -> return@withStorageErrorMapping DomainResult.Failure(result.error.toPlaybackError())
        }
        val userSelection = when (val result = trackSelectionRepository.get(request.ref)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return@withStorageErrorMapping DomainResult.Failure(result.error.toResolverPlaybackError())
        }
        val media = when (
            val result = resolver.resolve(
                playback = playback,
                preference = readPlaybackPreference().copy(preferredSourceId = userSelection?.preferredSourceId),
                capabilities = playerFactory.capabilities,
                userSelection = userSelection,
            )
        ) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return@withStorageErrorMapping DomainResult.Failure(result.error.toResolverPlaybackError())
        }
        // One detail fetch serves both the resume position and the overlay logo. A failure aborts only
        // when resuming (the position is load-critical); for the logo it degrades to no logo.
        val detail = when (val result = datasource.details(session, request.ref)) {
            is DatasourceResult.Success -> result.value
            is DatasourceResult.Failure -> if (request.resume) {
                return@withStorageErrorMapping DomainResult.Failure(result.error.toPlaybackError())
            } else {
                null
            }
        }
        val resumePosition = if (request.resume) detail?.watchedState?.position else null
        val mediaWithLogo = media.copy(logoUrl = detail?.logoUrl())
        val prepared = sessionManager.prepare(
            PlaybackSessionPrepareRequest(
                ref = request.ref,
                userId = session.user.id,
                media = mediaWithLogo,
                reporter = datasource.playbackReporter(session),
                playSessionId = playback.playSessionId,
                mediaSourceId = playback.selectedMediaSourceId(mediaWithLogo),
                resumePosition = resumePosition,
            )
        )
        when (prepared) {
            is DomainResult.Success -> DomainResult.Success(
                PreparedPlayback(
                    media = prepared.value.media,
                    session = prepared.value.ref,
                    resumePosition = prepared.value.resumePosition,
                )
            )
            is DomainResult.Failure -> DomainResult.Failure(prepared.error)
        }
    }

    override suspend fun resolvePlayback(ref: MediaRef): DomainResult<PlayerMedia> = withStorageErrorMapping {
        val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        val playbackRequest = DatasourcePlaybackRequest(
            ref = ref,
            profile = playerFactory.capabilities.toDatasourcePlaybackProfile(),
        )
        val playback = when (val result = datasource.playback(session, playbackRequest)) {
            is DatasourceResult.Success -> result.value
            is DatasourceResult.Failure -> return@withStorageErrorMapping DomainResult.Failure(result.error.toPlaybackError())
        }
        val userSelection = when (val result = trackSelectionRepository.get(ref)) {
            is DomainResult.Success -> result.value
            is DomainResult.Failure -> return@withStorageErrorMapping DomainResult.Failure(result.error.toResolverPlaybackError())
        }
        when (
            val result = resolver.resolve(
                playback = playback,
                preference = readPlaybackPreference().copy(preferredSourceId = userSelection?.preferredSourceId),
                capabilities = playerFactory.capabilities,
                userSelection = userSelection,
            )
        ) {
            is DomainResult.Success -> DomainResult.Success(result.value)
            is DomainResult.Failure -> DomainResult.Failure(result.error.toResolverPlaybackError())
        }
    }

    override suspend fun reportStarted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
        sessionManager.reportStarted(session, position)

    override suspend fun reportProgress(
        session: PlaybackSessionRef,
        position: Duration,
        reason: PlaybackProgressReason,
        isPaused: Boolean,
    ): DomainResult<Unit> = sessionManager.reportProgress(session, position, reason.toSessionReason(), isPaused)

    override suspend fun reportCompleted(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
        sessionManager.reportCompleted(session, position)

    override suspend fun reportStopped(session: PlaybackSessionRef, position: Duration): DomainResult<Unit> =
        sessionManager.reportStopped(session, position)

    override suspend fun close(session: PlaybackSessionRef): DomainResult<Unit> =
        sessionManager.close(session)

    private suspend fun readSession(serverId: ServerId): DatasourceAuthSession? {
        val raw = settingsStore.readString(serversKey) ?: return null
        val record = json.decodeFromString(ServerRecordsDto.serializer(), raw).servers.find { it.id == serverId.value } ?: return null
        val session = record.session ?: return null
        val token = tokenStore.read(RealServerRepository.tokenKey(serverId)) ?: return null
        return DatasourceAuthSession(
            sessionId = session.sessionId,
            serverId = serverId,
            serverUrl = record.baseUrl,
            user = DatasourceUser(
                id = UserId(session.userId),
                displayName = session.userName,
            ),
            authState = DatasourceAuthState.Authenticated,
            accessToken = token,
        )
    }

    private suspend fun readPlaybackPreference(): PlaybackPreference {
        val systemLanguage = systemLanguageProvider.currentLanguageTag()?.takeIf { it.isNotBlank() }
        val preferredAudioLanguage = settingsStore.readString(PlaybackLanguageSettings.preferredAudioLanguageKey)
            ?.takeIf { it.isNotBlank() }
            ?: systemLanguage
        val preferredSubtitleLanguage = settingsStore.readString(PlaybackLanguageSettings.preferredSubtitleLanguageKey)
            ?.takeIf { it.isNotBlank() }
            ?: systemLanguage
        return PlaybackPreference(
            preferredAudioLanguage = preferredAudioLanguage,
            preferredSubtitleLanguage = preferredSubtitleLanguage,
        )
    }

    private suspend inline fun <T> withStorageErrorMapping(block: suspend () -> DomainResult<T>): DomainResult<T> = try {
        block()
    } catch (error: Throwable) {
        DomainResult.Failure(PlaybackError.StorageFailure("Playback storage failure.", error.message))
    }

    private fun <T> unauthorized(serverId: ServerId): DomainResult<T> = DomainResult.Failure(
        PlaybackError.AuthenticationExpired("No active Emby session for server: ${serverId.value}"),
    )

    private fun DatasourceError.toPlaybackError(): PlaybackError = when (this) {
        is DatasourceError.AuthenticationFailed,
        is DatasourceError.InvalidSession,
        is DatasourceError.PermissionDenied,
        -> PlaybackError.AuthenticationExpired(message)
        is DatasourceError.NetworkFailure -> PlaybackError.NetworkFailure(message, cause)
        is DatasourceError.ResponseFailure -> PlaybackError.ResponseFailure(message)
        is DatasourceError.Unsupported -> PlaybackError.ReporterUnsupported(message)
    }

    private fun DomainError.toResolverPlaybackError(): PlaybackError = when (this) {
        is PlaybackError -> this
        else -> PlaybackError.ResolverFailure(message)
    }

    private fun DatasourcePlayback.selectedMediaSourceId(media: PlayerMedia): String? {
        val selectedSourceId = media.sources.firstOrNull()?.id
        return sources.firstOrNull { it.id == selectedSourceId }?.mediaSourceId
            ?: sources.firstOrNull()?.mediaSourceId
    }

    private fun PlaybackProgressReason.toSessionReason(): PlaybackProgressReportReason = when (this) {
        PlaybackProgressReason.Periodic -> PlaybackProgressReportReason.Periodic
        PlaybackProgressReason.Checkpoint -> PlaybackProgressReportReason.Checkpoint
    }

    private companion object {
        const val serversKey = "emby.servers"

        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = false
        }
    }
}

// Overlay logo for the player top-left. Prefers the standard (dark) logo, falling back to the light
// variant so a media with only one variant still shows one. Null when neither exists.
private fun MediaDetail.logoUrl(): String? =
    images.firstOrNull { it.kind == MediaImageKind.Logo }?.url
        ?: images.firstOrNull { it.kind == MediaImageKind.LogoLight }?.url

@Serializable
private data class ServerRecordsDto(
    @SerialName("servers") val servers: List<ServerRecordDto> = emptyList(),
)

@Serializable
private data class ServerRecordDto(
    @SerialName("id") val id: String,
    @SerialName("baseUrl") val baseUrl: String,
    @SerialName("session") val session: SessionRecordDto? = null,
)

@Serializable
private data class SessionRecordDto(
    @SerialName("sessionId") val sessionId: String,
    @SerialName("userId") val userId: String,
    @SerialName("userName") val userName: String,
)
