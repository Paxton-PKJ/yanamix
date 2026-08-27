package me.paxton.yanamix.ui.mediaselect

import me.paxton.yanamix.videoplayer.api.MediaSourceInfo

/**
 * 「版本」（Emby MediaSource＝一个具体文件）的展示口径，供详情页与播放器 overlay 共用，
 * 保证两处对同一版本显示同样的标题与标签，改动只需一处。
 *
 * 领域说明：Emby 的一集可能有多个版本文件，每个文件各自带一到多条音轨/字幕轨，而视频轨通常只有一条。
 * 因此「换版本」＝换文件（画质/容器/编码随之变化），与「换视频轨」（同一文件内换流）是两件事。
 *
 * 接收者取 [MediaSourceInfo] 而非 `PlayerMediaSource`（ADR-0057）：本文件两个函数读的全是
 * 文件固有字段（tracks / container / mimeType / id），从不碰 `uri` 或 delivery，故本地缓存还原的
 * [me.paxton.yanamix.videoplayer.api.CachedPlaybackSource] 能走**同一套**渲染，
 * 不产生第二条 UI 代码路径。
 */

/** 版本标题：优先用视频轨的 title/displayName（Emby 常写成「1080p HEVC 国语内嵌」这类版本名）。 */
fun MediaSourceInfo.versionTitle(): String {
    val video = tracks.video.firstOrNull()
    return video?.title ?: video?.displayName ?: container?.uppercase() ?: mimeType ?: id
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
