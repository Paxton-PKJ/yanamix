package me.paxton.yanamix.data.aggregation

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import me.paxton.yanamix.domain.aggregation.ServerPartition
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

    override fun search(
        keyword: String,
        mediaTypes: Set<MediaType>,
        includePeople: Boolean,
    ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>> = withParticipatingServers { servers ->
        fanOutByServer(servers) { server ->
            searchOnServer(server, keyword, mediaTypes, includePeople)
        }
    }

    override suspend fun searchPartition(
        server: ServerProfile,
        keyword: String,
        mediaTypes: Set<MediaType>,
        includePeople: Boolean,
    ): ServerPartition<SearchResult> = loadServerPartition(server) {
        searchOnServer(it, keyword, mediaTypes, includePeople)
    }

    override fun favorites(
        mediaTypes: Set<MediaType>,
        favoritePeople: Boolean,
    ): Flow<DomainResult<ServerPartitionUpdate<SearchResult>>> = withParticipatingServers { servers ->
        fanOutByServer(servers) { server ->
            favoritesOnServer(server, mediaTypes, favoritePeople)
        }
    }

    override suspend fun favoritesPartition(
        server: ServerProfile,
        mediaTypes: Set<MediaType>,
        favoritePeople: Boolean,
    ): ServerPartition<SearchResult> = loadServerPartition(server) {
        favoritesOnServer(it, mediaTypes, favoritePeople)
    }

    override fun continueWatching(): Flow<DomainResult<ServerPartitionUpdate<MediaItem>>> =
        withParticipatingServers { servers ->
            fanOutByServer(servers) { server ->
                continueWatchingOnServer(server)
            }
        }

    override suspend fun continueWatchingPartition(server: ServerProfile): ServerPartition<MediaItem> =
        loadServerPartition(server) { continueWatchingOnServer(it) }

    private suspend fun searchOnServer(
        server: ServerProfile,
        keyword: String,
        mediaTypes: Set<MediaType>,
        includePeople: Boolean,
    ): DomainResult<List<SearchResult>> = mediaRepository.searchResults(
        SearchQuery(
            serverId = server.id,
            keyword = keyword,
            mediaTypes = mediaTypes,
            includePeople = includePeople,
        ),
    )

    private suspend fun favoritesOnServer(
        server: ServerProfile,
        mediaTypes: Set<MediaType>,
        favoritePeople: Boolean,
    ): DomainResult<List<SearchResult>> = mediaRepository.favorites(
        MediaQuery(
            serverId = server.id,
            mediaTypes = mediaTypes,
            favoritePeople = favoritePeople,
        ),
    )

    private suspend fun continueWatchingOnServer(
        server: ServerProfile,
    ): DomainResult<List<MediaItem>> = mediaRepository.watchHistory(
        MediaQuery(
            serverId = server.id,
            mediaTypes = setOf(MediaType.Movie, MediaType.Episode),
        ),
    )

    /**
     * 取参与聚合的服务器清单再执行 [block]。取不到服务器清单（连分区依据都没有）时整体失败，
     * 显式暴露 [ServerRepository.servers] 的错误，不伪造空结果（AGENTS.md 错误处理原则）。
     * 无参与服务器时 [block] 收到空列表，最终得到空分区结果，由上层呈现空态。
     */
    private fun <T> withParticipatingServers(
        block: (List<ServerProfile>) -> Flow<ServerPartitionUpdate<T>>,
    ): Flow<DomainResult<ServerPartitionUpdate<T>>> = flow {
        when (val servers = serverRepository.servers()) {
            is DomainResult.Success -> block(servers.value.filter { it.participatesInAggregation })
                .collect { update -> emit(DomainResult.Success(update)) }
            is DomainResult.Failure -> emit(DomainResult.Failure(servers.error))
        }
    }
}
