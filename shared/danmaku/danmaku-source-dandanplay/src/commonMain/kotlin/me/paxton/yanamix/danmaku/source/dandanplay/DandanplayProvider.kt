package me.paxton.yanamix.danmaku.source.dandanplay

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuMatcher
import me.paxton.yanamix.danmaku.api.DanmakuProvider
import me.paxton.yanamix.danmaku.api.DanmakuProviderCapabilities
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery

internal class DandanplayProvider(
    private val client: DandanplayClient,
) : DanmakuProvider {

    override val id: String = PROVIDER_ID

    override val capabilities = DanmakuProviderCapabilities(
        supportsHashMatch = false,
        requiresCredentials = true,
        supportsSend = false,
        tagSyntaxSet = emptySet(),
    )

    override suspend fun search(query: DanmakuSearchQuery, address: String?): DanmakuProviderResult<List<DanmakuMatch>> {
        // dandanplay 官方 provider 固定 baseUrl，忽略 address 参数。
        return when (val result = client.searchAnime(query.title)) {
            is DanmakuProviderResult.Error -> result
            is DanmakuProviderResult.Success -> {
                val matches = result.data.animes.flatMap { anime ->
                    anime.episodes.map { episode ->
                        DanmakuMatch(
                            episodeId = episode.episodeId.toString(),
                            title = "${anime.animeTitle} - ${episode.episodeTitle}",
                            // 打分集中到 DanmakuUseCase/DanmakuMatcher，provider 只产结构化候选。
                            score = 0.0,
                            providerId = PROVIDER_ID,
                            animeTitle = anime.animeTitle,
                            episodeNumber = extractEpisodeNumber(episode.episodeTitle),
                            animeType = anime.type.takeIf { it.isNotBlank() },
                            animeEpisodeCount = anime.episodes.size.takeIf { it > 0 },
                            // 官方源 anime 无独立 year 字段，从 animeTitle 的 (YYYY) 统一解析（ADR-0033 §13）。
                            animeYear = DanmakuMatcher.parseYearFromTitle(anime.animeTitle),
                        )
                    }
                }
                DanmakuProviderResult.Success(matches)
            }
        }
    }

    override suspend fun fetch(episodeId: String): DanmakuProviderResult<List<Danmaku>> {
        return when (val result = client.fetchComments(episodeId)) {
            is DanmakuProviderResult.Error -> result
            is DanmakuProviderResult.Success -> {
                val danmakuList = result.data.comments.mapNotNull { comment ->
                    DandanplayCommentMapper.toDanmaku(comment)
                }
                DanmakuProviderResult.Success(danmakuList)
            }
        }
    }

    private fun extractEpisodeNumber(episodeTitle: String): Int? {
        // 取标题中最后一个数字组作为集号。番剧集标题常形如「剑来2_01」「第01话」「EP12」，
        // 季号/前缀在前、集号在后，取最后一组数字比取第一组更稳（第一组易抽到季号）。
        return EPISODE_NUMBER_REGEX.findAll(episodeTitle).lastOrNull()?.value?.toIntOrNull()
    }

    companion object {
        const val PROVIDER_ID = "dandanplay"
        private val EPISODE_NUMBER_REGEX = Regex("""\d+""")
    }
}
