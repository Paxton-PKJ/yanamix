package me.paxton.yanamix.danmaku.api

import kotlin.time.Duration

data class DanmakuSearchQuery(
    val title: String,
    val season: Int? = null,
    val episode: Int? = null,
    val duration: Duration? = null,
    val externalIds: Map<String, String> = emptyMap(),
)
