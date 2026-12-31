package me.paxton.yanamix.datasource.emby

import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourcePlayback
import me.paxton.yanamix.datasource.api.DatasourcePlaybackRequest
import me.paxton.yanamix.datasource.api.DatasourcePlaybackReporter
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.DatasourceSeekPreviewImageRequest
import me.paxton.yanamix.datasource.api.DatasourceSeekPreviewIndex
import me.paxton.yanamix.datasource.emby.dto.EmbyPlaybackInfoRequestDto
import me.paxton.yanamix.datasource.emby.dto.EmbyPlaybackInfoResponseDto
import me.paxton.yanamix.datasource.emby.dto.EmbyThumbnailSetDto
import me.paxton.yanamix.datasource.emby.http.EmbyEndpoint
import me.paxton.yanamix.datasource.emby.http.EmbyQueryParameter
import me.paxton.yanamix.datasource.emby.http.EmbyRequest
import me.paxton.yanamix.datasource.emby.http.get
import me.paxton.yanamix.datasource.emby.http.post
import me.paxton.yanamix.datasource.emby.mapper.seekPreviewImageUrl
import me.paxton.yanamix.datasource.emby.mapper.toDatasourceSeekPreviewIndex
import me.paxton.yanamix.datasource.emby.mapper.toDatasourcePlayback
import me.paxton.yanamix.datasource.emby.mapper.toEmbyDeviceProfile
import me.paxton.yanamix.datasource.api.DatasourcePlaybackProfile
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel

internal class EmbyPlaybackResource(private val runtime: EmbyDatasourceRuntime) {
    suspend fun playback(
        session: DatasourceAuthSession,
        request: DatasourcePlaybackRequest,
    ): DatasourceResult<DatasourcePlayback> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            val ref = request.ref
            val playbackInfoQueryParameters = playbackInfoQueryParameters(session.user.id.value)
            runtime.logger?.log(
                LogLevel.Info,
                tag = embyLogTag,
                message = request.profile.playbackInfoRequestSummary(ref.mediaId.value),
                context = embyLogContext(LogDomain.Playback, "请求播放信息", session),
            )
            val result = client.send<EmbyPlaybackInfoRequestDto, EmbyPlaybackInfoResponseDto>(
                request = EmbyRequest.post(
                    endpoint = EmbyEndpoint.itemPlaybackInfo(ref.mediaId.value),
                    queryParameters = playbackInfoQueryParameters,
                ),
                body = EmbyPlaybackInfoRequestDto(
                    id = ref.mediaId.value,
                    userId = session.user.id.value,
                    maxStreamingBitrate = playbackInfoMaxStreamingBitrate,
                    deviceProfile = request.profile.toEmbyDeviceProfile(),
                    subtitleStreamIndex = disableServerSideSubtitleSelection,
                    enableDirectPlay = true,
                    enableDirectStream = true,
                    enableTranscoding = true,
                    // Emby/Jellyfin expose this PlaybackInfo switch for transcode negotiation.
                    // Yanamix keeps server transcoding available for video/audio, but subtitles must stay outside burn-in.
                    alwaysBurnInSubtitleWhenTranscoding = false,
                ),
                authContext = context,
            )
            return when (result) {
                is DatasourceResult.Success -> {
                    runtime.logger?.log(
                        LogLevel.Info,
                        tag = embyLogTag,
                        message = result.value.playbackInfoResponseSummary(),
                        context = embyLogContext(LogDomain.Playback, "请求播放信息", session),
                    )
                    result.value.toDatasourcePlayback(
                        ref = ref,
                        resolveUrl = client::resolveUrl,
                        originUrl = client.originUrl,
                    )
                }
                is DatasourceResult.Failure -> result
            }
        }
    }

    suspend fun seekPreviewIndex(
        session: DatasourceAuthSession,
        ref: MediaRef,
    ): DatasourceResult<DatasourceSeekPreviewIndex> {
        return withEmbyAuth(session) { context ->
            val client = runtime.client(session.serverUrl)
            // Width 是该端点的必填 query，语义为「挑选服务端已生成的哪个宽度档」而非请求缩放：
            // 服务端按库设置在扫描期离线生成固定宽度的帧集，非严格匹配时回落到已有档位。
            val result = client.send<EmbyThumbnailSetDto>(
                request = EmbyRequest.get(
                    endpoint = EmbyEndpoint.itemThumbnailSet(ref.mediaId.value),
                    queryParameters = listOf(EmbyQueryParameter("Width", seekPreviewRequestWidth.toString())),
                ),
                authContext = context,
            )
            return when (result) {
                is DatasourceResult.Success -> {
                    val index = result.value.toDatasourceSeekPreviewIndex()
                    runtime.logger?.log(
                        LogLevel.Info,
                        tag = embyLogTag,
                        message = "预览帧索引 item=${ref.mediaId.value} 帧数=${index.frames.size}",
                        context = embyLogContext(LogDomain.Playback, "请求进度预览缩略图", session),
                    )
                    DatasourceResult.Success(index)
                }
                is DatasourceResult.Failure -> result
            }
        }
    }

    fun seekPreviewImageUrl(
        session: DatasourceAuthSession,
        ref: MediaRef,
        request: DatasourceSeekPreviewImageRequest,
    ): String = runtime.client(session.serverUrl)
        .seekPreviewImageUrl(itemId = ref.mediaId.value, request = request)

    fun playbackReporter(session: DatasourceAuthSession): DatasourcePlaybackReporter = EmbyPlaybackReporter(
        session = session,
        client = runtime.client(session.serverUrl),
        logger = runtime.logger,
    )

    private fun playbackInfoQueryParameters(userId: String): List<EmbyQueryParameter> = listOf(
        EmbyQueryParameter("UserId", userId),
        EmbyQueryParameter("MaxStreamingBitrate", playbackInfoMaxStreamingBitrate.toString()),
        EmbyQueryParameter("SubtitleStreamIndex", disableServerSideSubtitleSelection.toString()),
        EmbyQueryParameter("EnableDirectPlay", "true"),
        EmbyQueryParameter("EnableDirectStream", "true"),
        EmbyQueryParameter("EnableTranscoding", "true"),
        EmbyQueryParameter("AlwaysBurnInSubtitleWhenTranscoding", "false"),
    )

    private fun DatasourcePlaybackProfile.playbackInfoRequestSummary(mediaId: String): String = buildString {
        append("playback_info_request mediaId=").append(mediaId)
        append(" maxStreamingBitrate=").append(playbackInfoMaxStreamingBitrate)
        append(" subtitleStreamIndex=").append(disableServerSideSubtitleSelection)
        append(" enableDirectPlay=true enableDirectStream=true enableTranscoding=true")
        append(" alwaysBurnInSubtitleWhenTranscoding=false")
        append(" containers=").append(containers.joinToString("|") { it.name })
        append(" videoDecoders=").append(video.decoders.joinToString("|") { it.name })
        append(" audioDecoders=").append(audio.decoders.joinToString("|") { it.name })
        append(" subtitleProfiles=").append(
            subtitles.profiles.joinToString("|") { profile ->
                "${profile.format.name}:${profile.deliveries.joinToString("+") { it.name }}"
            },
        )
    }

    private fun EmbyPlaybackInfoResponseDto.playbackInfoResponseSummary(): String = buildString {
        append("playback_info_response playSessionIdPresent=").append(!playSessionId.isNullOrBlank())
        append(" errorCode=").append(errorCode ?: "none")
        append(" mediaSources=").append(mediaSources.joinToString(";") { it.playbackInfoMediaSourceSummary() })
    }

    private fun me.paxton.yanamix.datasource.emby.dto.EmbyMediaSourceInfoDto.playbackInfoMediaSourceSummary(): String {
        val videoCount = mediaStreams.count { it.type == "Video" }
        val audioCount = mediaStreams.count { it.type == "Audio" }
        val subtitleStreams = mediaStreams.filter { it.type == "Subtitle" }
        val subtitleSummary = subtitleStreams.joinToString("|") { stream ->
            "#${stream.index}:${stream.codec}:${stream.deliveryMethod}:external=${stream.isExternal}"
        }.ifBlank { "none" }
        val headerNames = requiredHttpHeaders.keys.sorted().joinToString("|").ifBlank { "none" }
        return buildString {
            append("id=").append(id ?: "<null>")
            append(",container=").append(container ?: "<null>")
            append(",directPlay=").append(supportsDirectPlay)
            append(",directStream=").append(supportsDirectStream)
            append(",transcoding=").append(supportsTranscoding)
            append(",hasDirectStreamUrl=").append(!directStreamUrl.isNullOrBlank())
            append(",hasTranscodingUrl=").append(!transcodingUrl.isNullOrBlank())
            append(",directPlayError=").append(directPlayErrorCode ?: "none")
            append(",transcodeContainer=").append(transcodingContainer ?: "none")
            append(",transcodeSubProtocol=").append(transcodingSubProtocol ?: "none")
            append(",transcodingReasons=").append(transcodingReasons.joinToString("|").ifBlank { "none" })
            append(",streams=video:").append(videoCount)
            append("/audio:").append(audioCount)
            append("/subtitle:").append(subtitleStreams.size)
            append("[").append(subtitleSummary).append("]")
            append(",requiredHeaderNames=").append(headerNames)
        }
    }
}

// Emby/Jellyfin use -1 to mean "no server-side subtitle stream selected".
// Yanamix lets mpv render subtitles natively; selecting a subtitle in PlaybackInfo can make the server burn PGS into video.
private const val disableServerSideSubtitleSelection = -1

// Emby PlaybackInfo documents MaxStreamingBitrate as int64. When this field is absent, the server can apply
// its own streaming bitrate default; the current regression evidence is a forced 9.6 Mbps H.264/AAC transcode
// with no subtitle track. Long.MAX_VALUE tells Emby that Yanamix/mpv is not imposing a client bitrate ceiling,
// so direct/direct-stream sources are not rejected by an omitted client capability.
private const val playbackInfoMaxStreamingBitrate = Long.MAX_VALUE

// `GET /Items/{Id}/ThumbnailSet` 的 Width 是**必填** query（SDK 4.9.5.0：required，无默认值），
// 语义是「挑选服务端已生成的哪个宽度档」，不是请求服务端缩放：帧集在扫描期按库设置离线生成，
// 非严格匹配时服务端回落到已有档位。这里取 320 —— 进度条悬停卡片的实际显示宽度量级，
// 既够清晰又不会拉取原图。该值只影响索引查询挑档，不限制取图时的 MaxWidth。
private const val seekPreviewRequestWidth = 320
