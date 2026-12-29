package me.paxton.yanamix.feature.details

import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.media.EpisodeSummary

/**
 * 详情页剧集定位胶囊的纯函数：集数展示、输入解析与范围修正。
 *
 * 当前季 [episodes] 是唯一列表真源；选中集仍由页面的 [selectedEpisodeRef] 持有，
 * 本文件不引入第二套“当前集数”状态。
 */

internal enum class EpisodeJumpMode {
    Collapsed,
    Picker,
    Input,
}

/** 选择器可见条目数。奇数才能有真正的中央槽位；5 与播放器倍速轮盘同口径。 */
internal const val EpisodeJumpVisibleCount = 5

/**
 * 胶囊 / 选择器展示用的集数。
 *
 * 优先用条目自身的 [EpisodeSummary.episodeNumber]；缺失时退回 1-based 列表下标。
 * 这是给用户看和输入的数字，不是独立状态。
 */
internal fun episodeJumpNumber(episode: EpisodeSummary, index: Int): Int =
    episode.episodeNumber ?: (index + 1)

internal fun episodeJumpIndex(
    episodes: List<EpisodeSummary>,
    selectedEpisodeRef: MediaRef?,
    playbackTargetRef: MediaRef?,
): Int {
    val targetId = selectedEpisodeRef?.mediaId ?: playbackTargetRef?.mediaId
    val index = episodes.indexOfFirst { episode -> episode.id == targetId }
    return index.coerceAtLeast(0)
}

/**
 * 当前列表的合法输入上界 N。
 *
 * 需求把范围定义为 `1..N`。N 取「列表长度」与「展示集数最大值」中较大者，
 * 这样连续 1..12 与「展示号大于条数」的列表都能把过大输入修到最后一集。
 */
internal fun episodeJumpMaxNumber(episodes: List<EpisodeSummary>): Int {
    if (episodes.isEmpty()) return 1
    val maxDisplayed = episodes.mapIndexed { index, episode ->
        episodeJumpNumber(episode, index)
    }.maxOrNull() ?: episodes.size
    return maxOf(episodes.size, maxDisplayed)
}

internal fun filterEpisodeJumpInput(raw: String): String = buildString {
    raw.forEach { char ->
        when {
            char.isDigit() -> append(char)
            char == '-' && isEmpty() -> append(char)
        }
    }
}

/**
 * 解析用户输入的集数。
 *
 * - 空、单独的 `-`、无法解析：无效，调用方必须保持当前选中不变。
 * - 超出 [Int] 的纯数字串按符号视为小于 1 或大于 N，交给 [resolveEpisodeJumpInput] 夹取。
 */
internal fun parseEpisodeJumpInput(raw: String): Int? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed == "-") return null
    trimmed.toIntOrNull()?.let { return it }
    val digits = trimmed.removePrefix("-")
    if (digits.isEmpty() || digits.any { !it.isDigit() }) return null
    return if (trimmed.startsWith("-")) Int.MIN_VALUE else Int.MAX_VALUE
}

/**
 * 把输入修正到当前季的 `1..N`，再映射到具体剧集。
 *
 * 返回 `null` 表示输入无效，不得改变当前选中。
 * 夹取后优先匹配展示集数；没有精确匹配时取展示集数最接近的条目
 * （列表有空号时仍能落到真实存在的一集，而不是越界）。
 */
internal fun resolveEpisodeJumpInput(
    episodes: List<EpisodeSummary>,
    raw: String,
): EpisodeSummary? {
    if (episodes.isEmpty()) return null
    val parsed = parseEpisodeJumpInput(raw) ?: return null
    val clamped = parsed.coerceIn(1, episodeJumpMaxNumber(episodes))
    return episodes.withIndex().minBy { (index, episode) ->
        kotlin.math.abs(episodeJumpNumber(episode, index) - clamped)
    }.value
}
