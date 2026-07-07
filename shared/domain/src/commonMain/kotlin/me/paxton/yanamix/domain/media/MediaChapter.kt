package me.paxton.yanamix.domain.media

import kotlin.time.Duration

/**
 * 媒体章节（Emby BaseItemDto.Chapters）。
 *
 * @property title 章节标题；Emby ChapterInfo.Name 可能缺失，缺失时为 null。
 * @property startPosition 章节起始位置（由 StartPositionTicks 换算）。
 * @property imageUrl 章节缩略图 URL（Items/{id}/Images/Chapter/{index}）；无 ImageTag 时为 null。
 */
data class MediaChapter(
    val title: String? = null,
    val startPosition: Duration,
    val imageUrl: String? = null,
)
