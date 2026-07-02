package me.paxton.yanamix.videoplayer.api

import kotlin.time.Duration

data class PlayerMedia(
    val id: String,
    val sources: List<PlayerMediaSource>,
    val title: String? = null,
    val logoUrl: String? = null,
    val duration: Duration? = null,
    val tracks: PlayerTracks = PlayerTracks(),
    val metadata: Map<String, String> = emptyMap(),
    // Sibling-episode context for a series episode. Null for movies or when the series list is
    // unavailable. Drives the overlay's prev/next buttons and the SxxExx episode label, and is the
    // single data source a future in-overlay episode picker reuses.
    val episodeContext: PlayerEpisodeContext? = null,
)

/**
 * The full sibling-episode list plus the index of the one currently playing. The player stays free of
 * domain ids: [PlayerEpisode.id] is an opaque media id string the host (PlayerRoute) maps back to a
 * MediaRef when the user navigates.
 *
 * [seriesTitle] is the parent series name (e.g. "剑来 第二季"), distinct from the per-episode
 * [PlayerEpisode.title]. Danmaku auto-match keys on the series name, not the single-episode title.
 */
data class PlayerEpisodeContext(
    val episodes: List<PlayerEpisode>,
    val currentIndex: Int,
    val seriesTitle: String? = null,
    // 父剧首播年份（Emby ProductionYear，经 RealPlaybackUseCase 从 series MediaDetail 透传），供弹幕
    // 匹配的「年份」打分维度使用。null=未知，打分取中性分。与 seriesTitle 同为 series 级属性，故
    // 放在 context 而非每集 PlayerEpisode。
    val seriesYear: Int? = null,
) {
    val current: PlayerEpisode? get() = episodes.getOrNull(currentIndex)
    val previous: PlayerEpisode? get() = episodes.getOrNull(currentIndex - 1)
    val next: PlayerEpisode? get() = episodes.getOrNull(currentIndex + 1)
}

data class PlayerEpisode(
    val id: String,
    val title: String,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
)
