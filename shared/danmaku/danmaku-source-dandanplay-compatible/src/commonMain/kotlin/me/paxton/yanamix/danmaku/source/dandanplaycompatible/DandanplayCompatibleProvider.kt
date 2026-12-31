package me.paxton.yanamix.danmaku.source.dandanplaycompatible

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuMatch
import me.paxton.yanamix.danmaku.api.DanmakuMatcher
import me.paxton.yanamix.danmaku.api.DanmakuProvider
import me.paxton.yanamix.danmaku.api.DanmakuProviderCapabilities
import me.paxton.yanamix.danmaku.api.DanmakuProviderErrorCode
import me.paxton.yanamix.danmaku.api.DanmakuProviderResult
import me.paxton.yanamix.danmaku.api.DanmakuSearchQuery

/**
 * 兼容弹弹play API 规范的自部署弹幕源 provider（如 danmu_api）。
 *
 * 与 [me.paxton.yanamix.danmaku.source.dandanplay.DandanplayProvider] 的差异（ADR-0032）：
 * - baseUrl 由 [search] 的 `address` 参数传入（每个用户添加的源地址不同）。
 * - 无需签名，不发 `X-AppId`/`X-Signature`，不碰 TokenStore。
 * - [search] 返回的 [DanmakuMatch.episodeId] 编码为 `"$address|$realEpisodeId"`，[fetch] 时解析溯源。
 *
 * @param maxBangumiConcurrency 单源 `fetchBangumi` 最大并发数。必须有界限流：自部署 `danmu_api`
 *   实例普遍部署在低配机器或受网关限流，无界并发容易触发 429/连接被拒；设为构造参数（默认 4）便于按需调整与测试。
 */
internal class DandanplayCompatibleProvider(
    private val client: DandanplayCompatibleClient,
    private val maxBangumiConcurrency: Int = DEFAULT_MAX_BANGUMI_CONCURRENCY,
) : DanmakuProvider {

    init {
        require(maxBangumiConcurrency > 0) {
            "maxBangumiConcurrency must be positive, was $maxBangumiConcurrency"
        }
    }

    override val id: String = PROVIDER_ID

    override val capabilities = DanmakuProviderCapabilities(
        supportsHashMatch = false,
        requiresCredentials = false,
        supportsSend = false,
        tagSyntaxSet = emptySet(),
    )

    override suspend fun search(query: DanmakuSearchQuery, address: String?): DanmakuProviderResult<List<DanmakuMatch>> {
        if (address.isNullOrBlank()) {
            return DanmakuProviderResult.Error(
                message = "dandanplay-compatible provider address is not configured",
                code = DanmakuProviderErrorCode.MissingAddress,
            )
        }
        // danmu_api 协议：search/anime 通常只返回 animeId（无 episodes），需对未内联 episodes 的 anime
        // 调 /api/v2/bangumi/{animeId} 拿 episode 列表。详情失败必须快速失败、取消同批在途请求并向上传播，
        // 避免把不完整结果当成成功。
        return when (val result = client.searchAnime(address, query.title)) {
            is DanmakuProviderResult.Error -> result
            is DanmakuProviderResult.Success -> fetchAllAnimes(address, result.data.animes)
        }
    }

    private suspend fun fetchAllAnimes(
        address: String,
        animes: List<DandanplayCompatibleAnime>,
    ): DanmakuProviderResult<List<DanmakuMatch>> {
        if (animes.isEmpty()) {
            return DanmakuProviderResult.Success(emptyList())
        }
        val semaphore = Semaphore(maxBangumiConcurrency)
        return try {
            val groupedMatches = coroutineScope {
                animes.map { anime ->
                    if (anime.episodes.isNotEmpty()) {
                        CompletableDeferred(mapEpisodes(address, anime, anime.episodes))
                    } else {
                        async {
                            semaphore.withPermit {
                                when (val bg = client.fetchBangumi(address, anime.animeId)) {
                                    is DanmakuProviderResult.Error -> throw BangumiFetchFailedException(bg)
                                    is DanmakuProviderResult.Success -> {
                                        mapEpisodes(address, anime, bg.data.bangumi?.episodes.orEmpty())
                                    }
                                }
                            }
                        }
                    }
                }.awaitAll()
            }
            val matches = groupedMatches.flatten()
            DanmakuProviderResult.Success(matches.sortedByDescending { it.score })
        } catch (e: BangumiFetchFailedException) {
            currentCoroutineContext().ensureActive()
            e.error
        }
    }

    private fun mapEpisodes(
        address: String,
        anime: DandanplayCompatibleAnime,
        episodes: List<DandanplayCompatibleEpisode>,
    ): List<DanmakuMatch> {
        return episodes.map { episode ->
            DanmakuMatch(
                // 编码 address|realId 供 fetch 无状态溯源（ADR-0032）。
                episodeId = encodeEpisodeId(address, episode.episodeId.toString()),
                title = "${anime.animeTitle} - ${episode.episodeTitle}",
                // 打分集中到 DanmakuUseCase/DanmakuMatcher；provider 只产结构化候选。
                score = 0.0,
                providerId = PROVIDER_ID,
                animeTitle = anime.animeTitle,
                // 优先用 API 的 episodeNumber 字段，回退到从标题抽集号（排除季号位）。
                episodeNumber = episode.episodeNumber?.trim()?.toIntOrNull()
                    ?: extractEpisodeNumber(episode.episodeTitle),
                animeType = anime.type.takeIf { it.isNotBlank() },
                animeEpisodeCount = episodes.size.takeIf { it > 0 },
                // 兼容源 bangumi DTO 无稳定 year 字段，从 animeTitle 的 (YYYY) 统一解析（ADR-0033 §13）。
                animeYear = DanmakuMatcher.parseYearFromTitle(anime.animeTitle),
            )
        }
    }

    private class BangumiFetchFailedException(
        val error: DanmakuProviderResult.Error,
    ) : Exception(error.message, error.cause)

    override suspend fun fetch(episodeId: String): DanmakuProviderResult<List<Danmaku>> {
        val (address, realId) = decodeEpisodeId(episodeId)
            ?: return DanmakuProviderResult.Error(
                message = "Unable to decode episodeId source address",
                code = DanmakuProviderErrorCode.InvalidEpisodeId,
            )
        return when (val result = client.fetchComments(address, realId)) {
            is DanmakuProviderResult.Error -> result
            is DanmakuProviderResult.Success -> {
                val danmakuList = DandanplayCompatibleCommentMapper.toDanmakuList(
                    comments = result.data.comments,
                    sourceAddress = address,
                )
                DanmakuProviderResult.Success(danmakuList)
            }
        }
    }

    private fun extractEpisodeNumber(episodeTitle: String): Int? {
        // 回退路径：API 无 episodeNumber 时取标题最后一组数字（季号在前、集号在后更稳）。
        return EPISODE_NUMBER_REGEX.findAll(episodeTitle).lastOrNull()?.value?.toIntOrNull()
    }

    private fun encodeEpisodeId(address: String, realId: String): String = "$address|$realId"

    private fun decodeEpisodeId(encoded: String): Pair<String, String>? {
        val idx = encoded.indexOf('|')
        if (idx <= 0 || idx >= encoded.length - 1) return null
        return encoded.substring(0, idx) to encoded.substring(idx + 1)
    }

    companion object {
        const val PROVIDER_ID = "dandanplay-compatible"
        internal const val DEFAULT_MAX_BANGUMI_CONCURRENCY = 4
        private val EPISODE_NUMBER_REGEX = Regex("""\d+""")
    }
}
