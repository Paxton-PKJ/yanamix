package me.paxton.yanamix.datasource.emby

import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceError
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.PlaybackProgressReport
import me.paxton.yanamix.datasource.api.PlaybackStartReport
import me.paxton.yanamix.datasource.api.PlaybackStopReport
import me.paxton.yanamix.datasource.api.WatchStateReport
import me.paxton.yanamix.datasource.emby.dto.EmbyPlaybackProgressInfoDto
import me.paxton.yanamix.datasource.emby.dto.EmbyPlaybackStartInfoDto
import me.paxton.yanamix.datasource.emby.dto.EmbyPlaybackStopInfoDto
import me.paxton.yanamix.datasource.emby.http.EmbyAuthContext
import me.paxton.yanamix.datasource.emby.http.EmbyEndpoint
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.EmbyRequest
import me.paxton.yanamix.datasource.emby.http.delete
import me.paxton.yanamix.datasource.emby.http.post
import me.paxton.yanamix.datasource.emby.mapper.toEmbyTicks
import me.paxton.yanamix.domain.playback.WatchStatus
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.withNewTrace

private const val embyLogTag = "EmbyPlaybackReporter"

internal class EmbyPlaybackReporter(
    private val session: DatasourceAuthSession,
    private val client: EmbyHttpClient,
    private val logger: AppLogger?,
) : DatasourcePlaybackReporter {
    override suspend fun reportStart(report: PlaybackStartReport): DatasourceResult<Unit> = withNewTrace {
        val context = authContext() ?: return@withNewTrace missingTokenFailure()
        logger?.log(
            LogLevel.Info,
            tag = embyLogTag,
            message = "上报播放开始: mediaId=${report.mediaId.value}, sessionId=${report.playSessionId}",
            context = LogContext(
                component = "EmbyPlaybackReporter",
                operation = "上报播放开始",
            ),
        )
        client.sendUnit(
            request = EmbyRequest.post(EmbyEndpoint.sessionsPlaying),
            body = EmbyPlaybackStartInfoDto(
                itemId = report.mediaId.value,
                playSessionId = report.playSessionId,
                mediaSourceId = report.mediaSourceId,
                positionTicks = report.position.toEmbyTicks(),
            ),
            authContext = context,
        )
    }

    override suspend fun reportProgress(report: PlaybackProgressReport): DatasourceResult<Unit> = withNewTrace {
        val context = authContext() ?: return@withNewTrace missingTokenFailure()
        logger?.log(
            LogLevel.Debug,
            tag = embyLogTag,
            message = "上报播放进度: mediaId=${report.mediaId.value}, position=${report.position.inWholeSeconds}s, paused=${report.isPaused}",
            context = LogContext(
                component = "EmbyPlaybackReporter",
                operation = "上报播放进度",
            ),
        )
        client.sendUnit(
            request = EmbyRequest.post(EmbyEndpoint.sessionsPlayingProgress),
            body = EmbyPlaybackProgressInfoDto(
                itemId = report.mediaId.value,
                playSessionId = report.playSessionId,
                mediaSourceId = report.mediaSourceId,
                positionTicks = report.position.toEmbyTicks(),
                runTimeTicks = report.duration?.toEmbyTicks(),
                isPaused = report.isPaused,
            ),
            authContext = context,
        )
    }

    override suspend fun reportStop(report: PlaybackStopReport): DatasourceResult<Unit> = withNewTrace {
        val context = authContext() ?: return@withNewTrace missingTokenFailure()
        logger?.log(
            LogLevel.Info,
            tag = embyLogTag,
            message = "上报播放停止: mediaId=${report.mediaId.value}, position=${report.position.inWholeSeconds}s",
            context = LogContext(
                component = "EmbyPlaybackReporter",
                operation = "上报播放停止",
            ),
        )
        client.sendUnit(
            request = EmbyRequest.post(EmbyEndpoint.sessionsPlayingStopped),
            body = EmbyPlaybackStopInfoDto(
                itemId = report.mediaId.value,
                playSessionId = report.playSessionId,
                mediaSourceId = report.mediaSourceId,
                positionTicks = report.position.toEmbyTicks(),
                runTimeTicks = report.duration?.toEmbyTicks(),
            ),
            authContext = context,
        )
    }

    override suspend fun reportWatchState(report: WatchStateReport): DatasourceResult<Unit> = withNewTrace {
        val context = authContext() ?: return@withNewTrace missingTokenFailure()
        logger?.log(
            LogLevel.Info,
            tag = embyLogTag,
            message = "上报观看状态: mediaId=${report.mediaId.value}, status=${report.status}",
            context = LogContext(
                component = "EmbyPlaybackReporter",
                operation = "上报观看状态",
            ),
        )
        val endpoint = EmbyEndpoint.userPlayedItem(report.userId.value, report.mediaId.value)
        when (report.status) {
            WatchStatus.Watched -> client.sendUnit(
                request = EmbyRequest.post(endpoint),
                authContext = context,
            )
            WatchStatus.Unwatched -> client.sendUnit(
                request = EmbyRequest.delete(endpoint),
                authContext = context,
            )
            WatchStatus.InProgress -> DatasourceResult.Failure(
                DatasourceError.Unsupported("Emby PlayedItems only supports manual watched or unwatched writes."),
            )
        }
    }

    private fun authContext(): EmbyAuthContext? {
        val token = session.accessToken ?: return null
        return EmbyAuthContext(
            userId = session.user.id,
            accessToken = token,
        )
    }

    private fun missingTokenFailure(): DatasourceResult<Unit> = DatasourceResult.Failure(
        DatasourceError.InvalidSession("Missing Emby access token."),
    )
}
