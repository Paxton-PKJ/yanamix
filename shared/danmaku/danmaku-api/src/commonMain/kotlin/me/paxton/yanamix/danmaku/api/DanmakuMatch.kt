package me.paxton.yanamix.danmaku.api

data class DanmakuMatch(
    val episodeId: String,
    val title: String,
    val score: Double,
    val providerId: String,
)
