package me.paxton.yanamix.danmaku.testing

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

fun danmakuFixture(
    id: String = "danmaku-1",
    providerId: String = "fake-provider",
    playTimeMs: Long = 5000L,
    color: Int = 0xFFFFFF,
    text: String = "test danmaku",
    location: DanmakuLocation = DanmakuLocation.ROLLING,
): Danmaku = Danmaku(
    id = id,
    providerId = providerId,
    playTimeMs = playTimeMs,
    color = color,
    text = text,
    location = location,
)

fun rollingDanmakuList(
    count: Int = 10,
    providerId: String = "fake-provider",
    intervalMs: Long = 1000L,
    startMs: Long = 0L,
): List<Danmaku> = List(count) { i ->
    Danmaku(
        id = "rolling-$i",
        providerId = providerId,
        playTimeMs = startMs + i * intervalMs,
        color = 0xFFFFFF,
        text = "Rolling danmaku $i",
        location = DanmakuLocation.ROLLING,
    )
}

fun mixedLocationDanmakuList(
    providerId: String = "fake-provider",
): List<Danmaku> = listOf(
    danmakuFixture(id = "roll-1", providerId = providerId, playTimeMs = 1000, location = DanmakuLocation.ROLLING),
    danmakuFixture(id = "top-1", providerId = providerId, playTimeMs = 2000, location = DanmakuLocation.TOP),
    danmakuFixture(id = "bottom-1", providerId = providerId, playTimeMs = 3000, location = DanmakuLocation.BOTTOM),
    danmakuFixture(id = "roll-2", providerId = providerId, playTimeMs = 4000, location = DanmakuLocation.ROLLING),
    danmakuFixture(id = "top-2", providerId = providerId, playTimeMs = 5000, location = DanmakuLocation.TOP),
)

fun coloredDanmakuList(
    providerId: String = "fake-provider",
): List<Danmaku> = listOf(
    danmakuFixture(id = "white", providerId = providerId, playTimeMs = 1000, color = 0xFFFFFF),
    danmakuFixture(id = "red", providerId = providerId, playTimeMs = 2000, color = 0xFF0000),
    danmakuFixture(id = "green", providerId = providerId, playTimeMs = 3000, color = 0x00FF00),
    danmakuFixture(id = "blue", providerId = providerId, playTimeMs = 4000, color = 0x0000FF),
    danmakuFixture(id = "yellow", providerId = providerId, playTimeMs = 5000, color = 0xFFFF00),
)

fun danmakuMatchFixture(
    episodeId: String = "episode-1",
    title: String = "Test Episode 01",
    score: Double = 0.85,
    providerId: String = "fake-provider",
): DanmakuMatch = DanmakuMatch(
    episodeId = episodeId,
    title = title,
    score = score,
    providerId = providerId,
)

fun danmakuSearchQueryFixture(
    title: String = "Test Anime",
    season: Int? = 1,
    episode: Int? = 1,
    duration: Duration? = 24.minutes,
    externalIds: Map<String, String> = emptyMap(),
): DanmakuSearchQuery = DanmakuSearchQuery(
    title = title,
    season = season,
    episode = episode,
    duration = duration,
    externalIds = externalIds,
)
