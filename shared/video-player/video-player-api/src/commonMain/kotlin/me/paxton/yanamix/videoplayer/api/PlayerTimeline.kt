package me.paxton.yanamix.videoplayer.api

import kotlin.time.Duration

data class PlayerTimeline(
    val duration: Duration?,
    val isSeekable: Boolean = true,
    val isLive: Boolean = false,
    val chapters: List<PlayerChapter> = emptyList(),
)

data class PlayerChapter(
    val title: String?,
    val startPosition: Duration,
    val endPosition: Duration? = null,
)
