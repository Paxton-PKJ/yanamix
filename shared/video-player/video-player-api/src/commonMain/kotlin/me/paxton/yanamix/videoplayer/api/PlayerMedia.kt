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
    // 季名（如「第二季」/「Season 2」），供选集抽屉的季分隔标题使用。由 RealPlaybackUseCase 从
    // series MediaDetail 的 seasons 透传，覆盖全部集（单季也带）。null=无季名，标题退化为季号。
    val seasonName: String? = null,
    // 每集缩略图的最终可加载 url（已在 RealPlaybackUseCase 从 domain MediaImage 挑图拼好），
    // player 层零 domain 依赖，图片组件直接吃。null=无缩略图，行内占位。
    val thumbnailUrl: String? = null,
    // 是否已看（WatchStatus == Watched 拍平而来），选集行显示「已看」角标。
    val watched: Boolean = false,
    // 观看进度比例 [0,1]（position/duration 在 RealPlaybackUseCase 算好）。null=无进度信息或
    // duration 缺失，行内不画进度条。
    val progress: Float? = null,
)
