package me.paxton.yanamix.data.aggregation

import me.paxton.yanamix.domain.aggregation.ServerPartitioned
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.ServerRepository
import me.paxton.yanamix.domain.server.ServerProfile

/**
 * [AggregateContentUseCase] 的实现（ADR-0042）：组合既有单服务器 [MediaRepository] 方法与
 * [ServerRepository] 的服务器清单，经 [fanOutByServer] 并发扇出并按服务器分区收敛。
 *
 * 不新增任何数据源能力：聚合完全由 data 层「多次调用既有单服务器方法」组合而成，DTO 不上浮、
 * 领域契约不变（ADR-0042 决策）。参与聚合的服务器 = [ServerProfile.participatesInAggregation] 为真者，
 * 顺序沿用 [ServerRepository.servers] 返回顺序（即服务器管理页顺序）。
 */
class RealAggregateContentUseCase(
    private val mediaRepository: MediaRepository,
    private val serverRepository: ServerRepository,
) : AggregateContentUseCase {

    override suspend fun search(
        keyword: String,
        mediaTypes: Set<MediaType>,
        includePeople: Boolean,
    ): DomainResult<ServerPartitioned<SearchResult>> = withParticipatingServers { servers ->
        fanOutByServer(servers) { server ->
            mediaRepository.searchResults(
                SearchQuery(
                    serverId = server.id,
                    keyword = keyword,
                    mediaTypes = mediaTypes,
                    includePeople = includePeople,
                ),
            )
        }
    }

    override suspend fun favorites(
        mediaTypes: Set<MediaType>,
        favoritePeople: Boolean,
    ): DomainResult<ServerPartitioned<SearchResult>> = withParticipatingServers { servers ->
        fanOutByServer(servers) { server ->
            mediaRepository.favorites(
                MediaQuery(
                    serverId = server.id,
                    mediaTypes = mediaTypes,
                    favoritePeople = favoritePeople,
                ),
            )
        }
    }

    override suspend fun continueWatching(): DomainResult<ServerPartitioned<MediaItem>> =
        withParticipatingServers { servers ->
            fanOutByServer(servers) { server ->
                mediaRepository.watchHistory(
                    MediaQuery(
                        serverId = server.id,
                        mediaTypes = setOf(MediaType.Movie, MediaType.Episode),
                    ),
                )
            }
        }

    /**
     * 取参与聚合的服务器清单再执行 [block]。取不到服务器清单（连分区依据都没有）时整体失败，
     * 显式暴露 [ServerRepository.servers] 的错误，不伪造空结果（AGENTS.md 错误处理原则）。
     * 无参与服务器时 [block] 收到空列表，最终得到空分区结果，由上层呈现空态。
     */
    private suspend fun <T> withParticipatingServers(
        block: suspend (List<ServerProfile>) -> ServerPartitioned<T>,
    ): DomainResult<ServerPartitioned<T>> = when (val servers = serverRepository.servers()) {
        is DomainResult.Success -> DomainResult.Success(
            block(servers.value.filter { it.participatesInAggregation }),
        )
        is DomainResult.Failure -> servers
    }
}
