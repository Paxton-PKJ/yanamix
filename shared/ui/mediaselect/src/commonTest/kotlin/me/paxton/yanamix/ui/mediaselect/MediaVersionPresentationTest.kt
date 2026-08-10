package me.paxton.yanamix.ui.mediaselect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack

/**
 * 版本（Emby MediaSource＝一个具体文件）展示口径。详情页与播放器 overlay 共用这两个函数，
 * 因此它们的输出直接决定两处「版本」列表看到的内容，必须一致。
 */
class MediaVersionPresentationTest {
    private fun source(
        id: String = "src-1",
        container: String? = null,
        mimeType: String? = null,
        video: PlayerVideoTrack? = null,
    ) = PlayerMediaSource(
        id = id,
        uri = "https://example.com/$id",
        container = container,
        mimeType = mimeType,
        tracks = PlayerTracks(video = listOfNotNull(video)),
    )

    @Test
    fun titlePrefersVideoTrackTitle() {
        val version = source(
            container = "mkv",
            video = PlayerVideoTrack(id = "1", title = "1080p HEVC 国语内嵌", displayName = "ignored"),
        )
        assertEquals("1080p HEVC 国语内嵌", version.versionTitle())
    }

    @Test
    fun titleFallsBackThroughDisplayNameContainerThenId() {
        assertEquals(
            "备用名",
            source(container = "mkv", video = PlayerVideoTrack(id = "1", displayName = "备用名")).versionTitle(),
        )
        // 无视频轨标题时退到容器名（大写，与原「清晰度」展示一致），再退到 mimeType，最后 id。
        assertEquals("MKV", source(container = "mkv").versionTitle())
        assertEquals("video/x-matroska", source(mimeType = "video/x-matroska").versionTitle())
        assertEquals("src-9", source(id = "src-9").versionTitle())
    }

    @Test
    fun tagsListResolutionContainerBitrateCodecAndRangeInOrder() {
        val version = source(
            container = "mkv",
            video = PlayerVideoTrack(
                id = "1",
                width = 1920,
                height = 1080,
                bitrate = 8_000_000,
                codec = "hevc",
                videoRange = "HDR10",
            ),
        )
        assertEquals(listOf("1920x1080", "mkv", "8000 kbps", "hevc", "HDR10"), version.versionTags())
    }

    @Test
    fun tagsOmitMissingFieldsRatherThanShowingPlaceholders() {
        // 只有容器已知：其余字段缺失时不得出现「未知」之类的占位标签。
        assertEquals(listOf("mp4"), source(container = "mp4").versionTags())
        // 宽高必须成对才产生分辨率标签（只有 height 不足以判断分辨率）。
        val heightOnly = source(video = PlayerVideoTrack(id = "1", height = 1080))
        assertTrue(heightOnly.versionTags().isEmpty(), "got ${heightOnly.versionTags()}")
    }
}
