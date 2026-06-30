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
                        val score = DanmakuMatcher.scoreWithEpisode(
                            query = query,
                            candidateTitle = anime.animeTitle,
                            candidateEpisode = extractEpisodeNumber(episode.episodeTitle),
                            candidateDuration = null,
                        )
                        DanmakuMatch(
                            episodeId = episode.episodeId.toString(),
                            title = "${anime.animeTitle} - ${episode.episodeTitle}",
                            score = score,
                            providerId = PROVIDER_ID,
                        )
                    }
                }.sortedByDescending { it.score }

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
        val match = EPISODE_NUMBER_REGEX.find(episodeTitle)
        return match?.groupValues?.get(1)?.toIntOrNull()
    }

    companion object {
        const val PROVIDER_ID = "dandanplay"
        private val EPISODE_NUMBER_REGEX = Regex("""(\d+)""")
    }
}
