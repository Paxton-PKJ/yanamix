package me.paxton.yanamix.danmaku.api

import kotlin.time.Duration

data class DanmakuSearchQuery(
    val title: String,
    val season: Int? = null,
    val episode: Int? = null,
    // 父剧首播年份（来自播放媒体 series 的 productionYear），供打分的「年份」维度使用。null=未知。
    val year: Int? = null,
    val duration: Duration? = null,
    val externalIds: Map<String, String> = emptyMap(),
)
