package me.paxton.yanamix.ui.mediaselect

import me.paxton.yanamix.videoplayer.api.MediaSourceInfo

/**
 * 「版本」（Emby MediaSource＝一个具体文件）的展示口径，供详情页与播放器 overlay 共用，
 * 保证两处对同一版本显示同样的标题与标签，改动只需一处。
 *
 * 领域说明：Emby 的一集可能有多个版本文件，每个文件各自带一到多条音轨/字幕轨，而视频轨通常只有一条。
 * 因此「换版本」＝换文件（画质/容器/编码随之变化），与「换视频轨」（同一文件内换流）是两件事。
 *
 * 接收者取 [MediaSourceInfo] 而非 `PlayerMediaSource`（ADR-0057）：展示函数读的全是
 * 文件固有字段（path / tracks / container / mimeType / id），从不碰 `uri` 或 delivery，故本地缓存还原的
 * [me.paxton.yanamix.videoplayer.api.CachedPlaybackSource] 能走**同一套**渲染，
 * 不产生第二条 UI 代码路径。
 */

/**
 * 版本标题回退链：视频轨 title / displayName → 容器 → mimeType → id。
 * 有文件路径时，版本选择器应改用 [versionDisplayNames] 的清洗结果，而不是这条回退链。
 */
fun MediaSourceInfo.versionTitle(): String {
    val video = tracks.video.firstOrNull()
    return video?.title ?: video?.displayName ?: container?.uppercase() ?: mimeType ?: id
}

fun MediaSourceInfo.versionTitle(displayNames: Map<String, String>): String =
    displayNames[id] ?: versionTitle()

/**
 * 为一组媒体版本生成选择器 displayName。
 *
 * 有路径时基于原始文件名做减法清洗；没有路径时回退到 [versionTitle]。
 * 多版本洗成同名时，冲突项会保守回退，保证每条仍可区分。
 */
fun versionDisplayNames(
    sources: List<MediaSourceInfo>,
    context: MediaVersionNameContext,
): Map<String, String> {
    if (sources.isEmpty()) return emptyMap()
    val originals = sources.associate { source ->
        source.id to originalFileNameFromPath(source.path)
    }
    val fallbacks = sources.associate { source ->
        source.id to source.versionTitle()
    }
    return resolveVersionDisplayNames(
        originalFileNamesById = originals,
        context = context,
        fallbackById = fallbacks,
    )
}

/**
 * 版本标签行：分辨率 / 容器 / 码率 / 编码 / HDR 制式。仅列出该版本真实具备的字段，
 * 缺失项直接不出现（不显示「未知」占位）。
 */
fun MediaSourceInfo.versionTags(): List<String> = buildList {
    val video = tracks.video.firstOrNull()
    video?.let { v ->
        if (v.width != null && v.height != null) add("${v.width}x${v.height}")
    }
    container?.let { add(it) }
    video?.bitrate?.let { add("${it / 1000} kbps") }
    video?.codec?.let { add(it) }
    video?.videoRange?.let { add(it) }
}
