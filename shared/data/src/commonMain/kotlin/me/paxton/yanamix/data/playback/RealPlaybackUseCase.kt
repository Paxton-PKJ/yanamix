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
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.playback.PlaybackPosition
import me.paxton.yanamix.domain.playback.PlaybackSessionRef
import me.paxton.yanamix.domain.playback.WatchStatus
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
import me.paxton.yanamix.videoplayer.api.PlayerEpisode
import me.paxton.yanamix.videoplayer.api.PlayerEpisodeContext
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
        // One detail fetch serves the resume position, the overlay logo, the episode label and (for an
        // episode) the series id used to load the sibling list. A failure aborts only when resuming (the
        // position is load-critical); otherwise it degrades to no logo / no episode context.
        val detail = when (val result = datasource.details(session, request.ref)) {
            is DatasourceResult.Success -> result.value
            is DatasourceResult.Failure -> if (request.resume) {
                return@withStorageErrorMapping DomainResult.Failure(result.error.toPlaybackError())
            } else {
                null
            }
        }
        val resumePosition = if (request.resume) detail?.watchedState?.position else null
        val episodeContext = detail?.let { resolveEpisodeContext(session, request.ref, it) }
        val mediaWithMetadata = media.copy(
            title = detail?.title,
            logoUrl = detail?.logoUrl(),
            episodeContext = episodeContext,
        )
        val prepared = sessionManager.prepare(
            PlaybackSessionPrepareRequest(
                ref = request.ref,
                userId = session.user.id,
                media = mediaWithMetadata,
                reporter = datasource.playbackReporter(session),
                playSessionId = playback.playSessionId,
                mediaSourceId = playback.selectedMediaSourceId(mediaWithMetadata),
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

    // Builds the sibling-episode context for an episode by fetching its series detail (one extra call,
    // only for episodes). Returns null for movies, when the series id is unknown, or when the series
    // fetch fails — episode navigation degrades to absent rather than blocking playback.
    private suspend fun resolveEpisodeContext(
        session: DatasourceAuthSession,
        ref: MediaRef,
        detail: MediaDetail,
    ): PlayerEpisodeContext? {
        if (detail.type != MediaType.Episode) return null
        val seriesId = detail.seriesId ?: return null
        val seriesRef = MediaRef(ref.serverId, seriesId)
        val seriesDetail = when (val result = datasource.details(session, seriesRef)) {
            is DatasourceResult.Success -> result.value
            is DatasourceResult.Failure -> return null
        }
        val episodes = seriesDetail.episodes
        if (episodes.isEmpty()) return null
        val currentIndex = episodes.indexOfFirst { it.id == ref.mediaId }
        if (currentIndex < 0) return null
        // 季号→季名映射，供选集抽屉的季分隔标题使用。season list 已在上方 series detail fetch 中带回，
        // 无额外请求。缺季号的季（Emby indexNumber 为空）不入表，对应集退化为无季名。
        val seasonNames = seriesDetail.seasons
            .mapNotNull { season -> season.seasonNumber?.let { it to season.title } }
            .toMap()
        return PlayerEpisodeContext(
            episodes = episodes.map { episode ->
                PlayerEpisode(
                    id = episode.id.value,
                    title = episode.title,
                    seasonNumber = episode.seasonNumber,
                    episodeNumber = episode.episodeNumber,
                    seasonName = episode.seasonNumber?.let { seasonNames[it] },
                    thumbnailUrl = episode.images.firstOrNull { it.kind == MediaImageKind.Thumbnail }?.url
                        ?: episode.images.firstOrNull { it.kind == MediaImageKind.Primary }?.url,
                    watched = episode.watchedState?.status == WatchStatus.Watched,
                    // 进度条仅在 InProgress 时提供，与媒体详情页集卡片同口径：Watched 由 watched 角标表达、
                    // 不画进度条；无观看记录则 progress 为 null，行内不画。避免已看整片同时显示 ~100% 进度条 + 角标。
                    progress = episode.watchedState
                        ?.takeIf { it.status == WatchStatus.InProgress }
                        ?.position
                        ?.watchedFraction(),
                )
            },
            currentIndex = currentIndex,
            // Series name (e.g. "剑来 第二季") for danmaku auto-match; distinct from the episode title.
            seriesTitle = seriesDetail.title,
            // Series 首播年份（Emby ProductionYear，seriesDetail 已在上方 fetch，无额外请求）供弹幕
            // 匹配「年份」打分维度使用（ADR-0033 §13）。null=未知，打分取中性分。
            seriesYear = seriesDetail.productionYear,
        )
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
    } catch (cancellation: kotlinx.coroutines.CancellationException) {
        // Cancellation is structured-concurrency control flow, not a storage failure. PlayerRoute
        // cancels an in-flight prepare() when its media LaunchedEffect re-keys (player init, episode
        // switch); swallowing it here surfaced a false "Playback storage failure." to the user.
        throw cancellation
    } catch (error: Throwable) {
        // Surface the real cause in the message: the UI only shows DomainError.message, so an opaque
        // "Playback storage failure." with the cause hidden in a dropped field gives the user (and us)
        // nothing to act on. Keep the typed StorageFailure for callers that branch on it.
        DomainResult.Failure(
            PlaybackError.StorageFailure(
                message = "Playback storage failure." + (error.message?.let { ": $it" } ?: ""),
                cause = error.message,
            ),
        )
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

// 选集行进度条比例 [0,1]。duration 未知（Emby 未回 runtime）时返回 null——无从计算比例，行内不画
// 进度条，而非伪造一个 0；已看整片由 watched 角标单独表达。
private fun PlaybackPosition.watchedFraction(): Float? {
    val total = duration ?: return null
    if (total <= Duration.ZERO) return null
    return (position / total).toFloat().coerceIn(0f, 1f)
}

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
