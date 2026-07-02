package me.paxton.yanamix.danmaku.api

/**
 * 一个「番剧 + 集」候选匹配结果。
 *
 * [title] 是给用户看的组合显示名（通常 `animeTitle - episodeTitle`）。
 * [animeTitle] / [episodeNumber] / [animeType] / [animeEpisodeCount] / [animeYear] 是结构化匹配信号，由
 * [DanmakuMatcher] 打分使用（标题相似度 + 季号 + 集号 + 年份），让两个 provider 共用同一套
 * 打分逻辑而不各自发散。
 */
data class DanmakuMatch(
    val episodeId: String,
    val title: String,
    val score: Double,
    val providerId: String,
    val animeTitle: String? = null,
    val episodeNumber: Int? = null,
    val animeType: String? = null,
    val animeEpisodeCount: Int? = null,
    // 番剧首播年份，由 provider 从 animeTitle 的 (YYYY) 括号解析（DanmakuMatcher.parseYearFromTitle）。
    // 供打分的「年份」维度使用；null=未知，打分取中性分。
    val animeYear: Int? = null,
)
