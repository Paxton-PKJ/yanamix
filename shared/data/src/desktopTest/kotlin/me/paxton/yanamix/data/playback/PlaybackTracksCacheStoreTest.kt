package me.paxton.yanamix.data.playback

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import me.paxton.yanamix.data.cache.CachedPlaybackTracksPayload
import me.paxton.yanamix.data.cache.YanamixCache
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.videoplayer.api.PlayerAudioTrack
import me.paxton.yanamix.videoplayer.api.PlayerMedia
import me.paxton.yanamix.videoplayer.api.PlayerMediaDelivery
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerSubtitleTrack
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack
import me.paxton.yanamix.videoplayer.api.SelectedTrackState

/**
 * 播放信息「文件固有部分」缓存的读写（ADR-0057）。
 *
 * 本类最重要的一组断言不是「能存能取」，而是**哪些字段绝不能落盘**：uri / requiredHttpHeaders /
 * delivery / selectedTracks / 字幕 url。它们是会话或设备协商的产物，缓存下来就会在下次读出时
 * 变成一份「看着能播、一播就错」的假凭据。
 */
class PlaybackTracksCacheStoreTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { YanamixCache.Schema.create(it) }
    private val cache = YanamixCache(driver)
    private val store = PlaybackTracksCacheStore(cache = cache, clock = { 1_000L })

    private val serverId = ServerId("server-1")
    private val userId = UserId("user-1")
    private val ref = MediaRef(serverId, MediaId("episode-1"))

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    @Test
    fun roundTripsEveryFieldTheTrackCapsuleAndMediaInfoRowsActuallyRender() {
        store.write(ref, userId, media())

        val sources = assertNotNull(store.read(ref, userId))
        val source = sources.single()
        // 文件级：媒体信息栏的文本表逐行读这些。
        assertEquals("source-1", source.id)
        assertEquals("mkv", source.container)
        assertEquals("video/x-matroska", source.mimeType)
        assertEquals("/media/movies/example.mkv", source.path)
        assertEquals(8_589_934_592L, source.sizeBytes)
        // 视频轨：媒体信息栏逐轨卡片 + 选轨胶囊「版本」段的标题都来自这里。
        val video = source.tracks.video.single()
        assertEquals("v1", video.id)
        assertEquals("hevc", video.codec)
        assertEquals(3840, video.width)
        assertEquals(2160, video.height)
        assertEquals(10, video.bitDepth)
        assertEquals("HDR10", video.videoRangeType)
        assertEquals(23.976, video.frameRate)
        assertEquals("1080p HEVC 国语内嵌", video.title)
        // 音轨 / 字幕：选轨胶囊后两段的下拉项。
        val audio = source.tracks.audio.single()
        assertEquals("a1", audio.id)
        assertEquals("truehd", audio.codec)
        assertEquals(8, audio.channels)
        assertEquals("7.1", audio.channelLayout)
        val subtitle = source.tracks.subtitles.single()
        assertEquals("s1", subtitle.id)
        assertEquals("chi", subtitle.language)
        assertTrue(subtitle.isExternal)
    }

    @Test
    fun neverPersistsSessionBoundFieldsBecauseTheyExpireWithTheSession() {
        // 本轮最关键的一条：会话性字段**在磁盘上根本不存在**，而不是「存了但读的时候记得别用」。
        // 断言直接打在原始 JSON 上——这样即便以后有人给 CachedPlaybackSource 补上 uri 字段，
        // 只要 payload 里没写，这条仍然守得住。
        store.write(ref, userId, media())

        val row = assertNotNull(
            cache.cachedPlaybackTracksQueries
                .selectById(serverId.value, userId.value, ref.mediaId.value)
                .executeAsOneOrNull(),
        )
        val payload = row.payload
        // 这些是本次会话签发的流地址 / 凭据，过期即废。
        assertFalse(payload.contains("https://stream.example.test"), "落盘 payload 不得含 uri: $payload")
        assertFalse(payload.contains("X-Emby-Token"), "落盘 payload 不得含会话 header: $payload")
        assertFalse(payload.contains("secret-token"), "落盘 payload 不得含 token 值: $payload")
        assertFalse(payload.contains("subtitle-delivery"), "落盘 payload 不得含字幕下发地址: $payload")
        // delivery 不是文件属性，而是服务器拿本机 DeviceProfile 协商出的结论，换设备就变。
        // 查 JSON **键**而不是查 "Direct"/"Transcoded" 这两个词：后者会被将来某个 codec 或
        // displayName 里出现的同名子串误判成失败，那种红灯与本条要守的东西无关。
        assertFalse(payload.contains("\"delivery\""), "落盘 payload 不得含 delivery: $payload")
        // selectedTracks 由本地 resolver 依用户偏好算出，不该由缓存冒充。
        assertFalse(payload.contains("selectedTracks"), "落盘 payload 不得含选轨结论: $payload")
        // uri / headers 同理用键判定，与上面按值判定互为双保险（值可能变，键不会）。
        assertFalse(payload.contains("\"uri\""), "落盘 payload 不得含 uri 键: $payload")
        assertFalse(payload.contains("requiredHttpHeaders"), "落盘 payload 不得含 header 键: $payload")
    }

    @Test
    fun readMissIsNullSoTheCallerFallsBackToARealNegotiation() {
        assertNull(store.read(MediaRef(serverId, MediaId("never-played")), userId))
    }

    @Test
    fun payloadVersionMismatchReadsAsMissRatherThanCorruption() {
        // 版本不等 = 旧版本写的行本身没错，只是结构已经不认了 ⇒ 未命中，回源重建。
        store.write(ref, userId, media())
        val original = assertNotNull(
            cache.cachedPlaybackTracksQueries
                .selectById(serverId.value, userId.value, ref.mediaId.value)
                .executeAsOneOrNull(),
        )
        // 只改版本号、payload 保持**合法**：这样「删掉版本判定」会让本例读出 Hit 而不是继续 miss，
        // 红灯才真的能亮（换成非法 JSON 会被解码失败那条路挡住，测不到版本这一关）。
        cache.cachedPlaybackTracksQueries.insertOrReplace(
            server_id = serverId.value,
            user_id = userId.value,
            media_id = ref.mediaId.value,
            payload = original.payload,
            payload_version = CachedPlaybackTracksPayload.VERSION + 1,
            cached_at_epoch_ms = 0L,
        )

        assertNull(store.read(ref, userId))
    }

    @Test
    fun undecodablePayloadReadsAsMissInsteadOfHalfASource() {
        cache.cachedPlaybackTracksQueries.insertOrReplace(
            server_id = serverId.value,
            user_id = userId.value,
            media_id = ref.mediaId.value,
            payload = "{ this is not json",
            payload_version = CachedPlaybackTracksPayload.VERSION,
            cached_at_epoch_ms = 0L,
        )

        assertNull(store.read(ref, userId))
    }

    @Test
    fun cacheIsScopedPerUserSoASecondAccountNeverSeesTheFirstOnesTracks() {
        store.write(ref, userId, media())

        assertNull(store.read(ref, UserId("someone-else")))
        assertNotNull(store.read(ref, userId))
    }

    @Test
    fun writingTheSameItemTwiceReplacesRatherThanAccumulates() {
        store.write(ref, userId, media())
        store.write(ref, userId, media(sourceId = "source-2", container = "mp4"))

        val sources = assertNotNull(store.read(ref, userId))
        assertEquals(1, sources.size, "同一条目只该有一行，实际: $sources")
        assertEquals("source-2", sources.single().id)
        assertEquals("mp4", sources.single().container)
    }

    @Test
    fun emptySourceListIsNotWrittenAtAll() {
        // 空来源还原不出任何可显示内容。写一个空行只会让下次读出「这个文件没有轨道」——那是假话。
        store.write(ref, userId, PlayerMedia(id = "media-1", sources = emptyList()))

        assertNull(store.read(ref, userId))
    }

    private fun media(
        sourceId: String = "source-1",
        container: String = "mkv",
    ): PlayerMedia = PlayerMedia(
        id = "media-1",
        duration = 42.minutes,
        sources = listOf(
            PlayerMediaSource(
                id = sourceId,
                // 会话性字段：全部刻意填上可识别的值，好让上面那条「不得落盘」的断言真的有东西可查。
                uri = "https://stream.example.test/videos/1/stream.mkv?token=secret-token",
                delivery = PlayerMediaDelivery.Direct,
                requiredHttpHeaders = mapOf("X-Emby-Token" to "secret-token"),
                selectedTracks = SelectedTrackState(sourceId = sourceId, audioTrackId = "a1"),
                // 文件固有字段：这些才该落盘。
                container = container,
                mimeType = if (container == "mkv") "video/x-matroska" else "video/mp4",
                path = "/media/movies/example.mkv",
                sizeBytes = 8_589_934_592L,
                tracks = PlayerTracks(
                    video = listOf(
                        PlayerVideoTrack(
                            id = "v1",
                            codec = "hevc",
                            width = 3840,
                            height = 2160,
                            bitrate = 15_000_000L,
                            bitDepth = 10,
                            videoRange = "HDR",
                            videoRangeType = "HDR10",
                            frameRate = 23.976,
                            title = "1080p HEVC 国语内嵌",
                        ),
                    ),
                    audio = listOf(
                        PlayerAudioTrack(
                            id = "a1",
                            codec = "truehd",
                            language = "chi",
                            channels = 8,
                            channelLayout = "7.1",
                            isDefault = true,
                        ),
                    ),
                    subtitles = listOf(
                        PlayerSubtitleTrack(
                            id = "s1",
                            codec = "ass",
                            language = "chi",
                            // 会话性：字幕下发地址，同样不得落盘。
                            url = "https://stream.example.test/subtitle-delivery/1.ass",
                            isExternal = true,
                        ),
                    ),
                ),
            ),
        ),
    )

}
