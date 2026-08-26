package me.paxton.yanamix.data.cache

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.videoplayer.api.CachedPlaybackSource
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack

/**
 * 已解析的 [PlayerMedia] → 缓存 payload（ADR-0057）。
 *
 * 这一步就是「只留文件固有部分」的落点：`uri` / `requiredHttpHeaders` / `delivery` /
 * `selectedTracks` / 字幕 `url` 在此**被丢弃**，不进 payload、不进磁盘。
 * 丢弃发生在写入侧而非读取侧是刻意的——磁盘上从一开始就没有这些字段，
 * 而不是「存了但读的时候记得别用」。
 */
internal fun PlayerMedia.toCachedPlaybackPayload(): CachedPlaybackTracksPayload =
    CachedPlaybackTracksPayload(
        sources = sources.map { source ->
            SourcePayload(
                id = source.id,
                container = source.container,
                mimeType = source.mimeType,
                path = source.path,
                sizeBytes = source.sizeBytes,
                video = source.tracks.video.map { it.toPayload() },
                audio = source.tracks.audio.map { it.toPayload() },
                subtitles = source.tracks.subtitles.map { it.toPayload() },
            )
        },
        durationMs = duration?.inWholeMilliseconds,
    )

private fun PlayerVideoTrack.toPayload() = VideoTrackPayload(
    id = id,
    codec = codec,
    language = language,
    width = width,
    height = height,
    bitrate = bitrate,
    videoRange = videoRange,
    profile = profile,
    level = level,
    bitDepth = bitDepth,
    aspectRatio = aspectRatio,
    pixelFormat = pixelFormat,
    colorSpace = colorSpace,
    colorTransfer = colorTransfer,
    colorPrimaries = colorPrimaries,
    videoRangeType = videoRangeType,
    frameRate = frameRate,
    isAvc = isAvc,
    isInterlaced = isInterlaced,
    refFrames = refFrames,
    title = title,
    displayName = displayName,
)

private fun PlayerAudioTrack.toPayload() = AudioTrackPayload(
    id = id,
    codec = codec,
    language = language,
    displayName = displayName,
    channels = channels,
    channelLayout = channelLayout,
    sampleRate = sampleRate,
    bitrate = bitrate,
    profile = profile,
    level = level,
    bitDepth = bitDepth,
    isDefault = isDefault,
)

// url 不进 payload：外挂字幕的下发地址是会话产物（见 SubtitleTrackPayload 的说明）。
private fun PlayerSubtitleTrack.toPayload() = SubtitleTrackPayload(
    id = id,
    codec = codec,
    language = language,
    displayName = displayName,
    isForced = isForced,
    isExternal = isExternal,
    title = title,
    isDefault = isDefault,
)

/**
 * 缓存 payload → 只可展示的源列表（ADR-0057）。
 *
 * 还原成 [CachedPlaybackSource] 而非 `PlayerMediaSource`：那个类型的 `uri` 非空，
 * 而缓存里根本没有地址可填。**不编空串**——见 `MediaSourceInfo` 的类级说明。
 */
internal fun CachedPlaybackTracksPayload.toCachedSources(): List<CachedPlaybackSource> =
    sources.map { source ->
        CachedPlaybackSource(
            id = source.id,
            container = source.container,
            mimeType = source.mimeType,
            path = source.path,
            sizeBytes = source.sizeBytes,
            tracks = PlayerTracks(
                video = source.video.map { it.toDomain() },
                audio = source.audio.map { it.toDomain() },
                subtitles = source.subtitles.map { it.toDomain() },
            ),
        )
    }

/** payload 里的时长（毫秒）还原为 [Duration]；缺失即 null。 */
internal fun CachedPlaybackTracksPayload.cachedDuration(): Duration? = durationMs?.milliseconds

private fun VideoTrackPayload.toDomain() = PlayerVideoTrack(
    id = id,
    codec = codec,
    language = language,
    width = width,
    height = height,
    bitrate = bitrate,
    videoRange = videoRange,
    profile = profile,
    level = level,
    bitDepth = bitDepth,
    aspectRatio = aspectRatio,
    pixelFormat = pixelFormat,
    colorSpace = colorSpace,
    colorTransfer = colorTransfer,
    colorPrimaries = colorPrimaries,
    videoRangeType = videoRangeType,
    frameRate = frameRate,
    isAvc = isAvc,
    isInterlaced = isInterlaced,
    refFrames = refFrames,
    title = title,
    displayName = displayName,
)

private fun AudioTrackPayload.toDomain() = PlayerAudioTrack(
    id = id,
    codec = codec,
    language = language,
    displayName = displayName,
    channels = channels,
    channelLayout = channelLayout,
    sampleRate = sampleRate,
    bitrate = bitrate,
    profile = profile,
    level = level,
    bitDepth = bitDepth,
    isDefault = isDefault,
)

// url 恒为 null：payload 里没有这个字段，故还原时也不可能有（会话产物）。
private fun SubtitleTrackPayload.toDomain() = PlayerSubtitleTrack(
    id = id,
    codec = codec,
    language = language,
    displayName = displayName,
    isForced = isForced,
    isExternal = isExternal,
    title = title,
    isDefault = isDefault,
)
