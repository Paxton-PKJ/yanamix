package me.paxton.yanamix.data.media

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.time.Clock
import me.paxton.yanamix.data.mapStorageErrors
import me.paxton.yanamix.data.toDomainError
import me.paxton.yanamix.datasource.api.DatasourceAuthSession
import me.paxton.yanamix.datasource.api.DatasourceResult
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.id.UserId
import me.paxton.yanamix.domain.media.ExternalIdSource
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaCollectionCounts
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchFilterOptions
import me.paxton.yanamix.domain.media.SearchFilterOptionsQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.media.SearchSuggestion
import me.paxton.yanamix.domain.media.SearchSuggestionQuery
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.platform.api.storage.SettingsStore
import me.paxton.yanamix.platform.api.storage.TokenStore

class RealMediaRepository(
    private val datasource: MediaDatasource,
    private val settingsStore: SettingsStore,
    private val tokenStore: TokenStore,
) : MediaRepository {
    override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.libraries(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override fun observeLibraries(query: LibraryQuery): Flow<Resource<List<LibrarySummary>>> =
        observeServerResult { libraries(query) }

    override suspend fun collectionCounts(serverId: ServerId): DomainResult<MediaCollectionCounts> = withStorageErrorMapping {
        val session = readSession(serverId) ?: return@withStorageErrorMapping unauthorized(serverId)
        when (val result = datasource.collectionCounts(session)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun lastPlayedDate(serverId: ServerId): DomainResult<kotlin.time.Instant?> = withStorageErrorMapping {
        val session = readSession(serverId) ?: return@withStorageErrorMapping unauthorized(serverId)
        when (val result = datasource.lastPlayedDate(session)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    // P7.1b（ADR-0070 §6 判据 1）：接口的 suspend watchHistory 已删除；本实现只服务
    // observeWatchHistory 的 observeServerResult { watchHistory(query) }，随之下沉为 private。
    private suspend fun watchHistory(query: MediaQuery): DomainResult<List<MediaItem>> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.watchHistory(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
        observeServerResult { watchHistory(query) }

    // P7.1（ADR-0070 §6 判据 1）：接口的 suspend browse 已删除；本实现只服务
    // observeBrowse（observeServerResult 单发射），随之下沉为 private。
    private suspend fun browse(query: MediaQuery): DomainResult<List<MediaItem>> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.browse(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> =
        observeServerResult { browse(query) }

    override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.genres(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun tags(query: me.paxton.yanamix.domain.media.TagQuery): DomainResult<List<me.paxton.yanamix.domain.media.Tag>> =
        withStorageErrorMapping {
            val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
            when (val result = datasource.tags(session, query)) {
                is DatasourceResult.Success -> DomainResult.Success(result.value)
                is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
            }
        }

    override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.search(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun findByExternalIds(
        serverId: ServerId,
        externalIds: Map<ExternalIdSource, String>,
        mediaTypes: Set<MediaType>,
    ): DomainResult<List<MediaItem>> = withStorageErrorMapping {
        val session = readSession(serverId) ?: return@withStorageErrorMapping unauthorized(serverId)
        when (val result = datasource.findByExternalIds(session, externalIds, mediaTypes)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun searchResults(query: SearchQuery): DomainResult<List<SearchResult>> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.searchResults(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    // P7.1b：同 watchHistory，下沉 private 只服务 observeFavorites。
    private suspend fun favorites(query: MediaQuery): DomainResult<List<SearchResult>> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.favorites(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value.items)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override fun observeFavorites(query: MediaQuery): Flow<Resource<List<SearchResult>>> =
        observeServerResult { favorites(query) }

    override suspend fun searchSuggestions(query: SearchSuggestionQuery): DomainResult<List<SearchSuggestion>> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.searchSuggestions(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun searchFilterOptions(query: SearchFilterOptionsQuery): DomainResult<SearchFilterOptions> = withStorageErrorMapping {
        val session = readSession(query.serverId) ?: return@withStorageErrorMapping unauthorized(query.serverId)
        when (val result = datasource.searchFilterOptions(session, query)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = withStorageErrorMapping {
        val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        when (val result = datasource.details(session, ref)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override fun observeDetails(ref: MediaRef): Flow<Resource<MediaDetail>> =
        observeServerResult { details(ref) }

    override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = withStorageErrorMapping {
        val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        when (val result = datasource.personDetails(session, ref)) {
            is DatasourceResult.Success -> DomainResult.Success(result.value)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    override fun observePersonDetails(ref: PersonRef): Flow<Resource<PersonDetail>> =
        observeServerResult { personDetails(ref) }

    override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = withStorageErrorMapping {
        val session = readSession(ref.serverId) ?: return@withStorageErrorMapping unauthorized(ref.serverId)
        when (val result = datasource.setFavorite(session, ref, favorite)) {
            is DatasourceResult.Success -> DomainResult.Success(Unit)
            is DatasourceResult.Failure -> DomainResult.Failure(result.error.toDomainError())
        }
    }

    // 统一走 readStoredSession（含 serverInfo 服务器名填充），不再各自复制读取逻辑与 DTO。见 StoredSessionReader。
    private suspend fun readSession(serverId: ServerId): DatasourceAuthSession? =
        readStoredSession(serverId, settingsStore, tokenStore)

    private suspend inline fun <T> withStorageErrorMapping(block: suspend () -> DomainResult<T>): DomainResult<T> =
        mapStorageErrors({ error ->
            DomainResult.Failure(DomainError.ExternalFailure("Media repository storage failure.", error.message))
        }) { block() }

    private fun <T> unauthorized(serverId: ServerId): DomainResult<T> =
        DomainResult.Failure(DomainError.Unauthorized("No active Emby session for server: ${serverId.value}"))

    private fun <T> observeServerResult(load: suspend () -> DomainResult<T>): Flow<Resource<T>> = flow {
        emit(
            when (val result = load()) {
                is DomainResult.Success -> Resource(
                    value = result.value,
                    origin = Resource.Origin.Server,
                    lastLoadedAt = Clock.System.now(),
                    isRevalidating = false,
                    lastFailure = null,
                )
                is DomainResult.Failure -> Resource(
                    value = null,
                    origin = Resource.Origin.None,
                    lastLoadedAt = null,
                    isRevalidating = false,
                    lastFailure = result.error,
                )
            },
        )
    }
}
