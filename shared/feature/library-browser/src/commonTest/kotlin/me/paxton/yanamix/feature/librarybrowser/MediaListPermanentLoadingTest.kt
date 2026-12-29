package me.paxton.yanamix.feature.librarybrowser

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainError
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaListFilter
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.media.SearchResult
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource
import me.paxton.yanamix.ui.foundation.component.MediaCardDisplayStyle

/**
 * 钉住目视症状 2 的状态机约束：不可解释的空资源不能被构造。
 *
 * ## 这条测试记录的是类型约束
 *
 * `MediaListStateHolder.applyResource`（`:121-153`）与
 * `LibraryBrowserStateHolder.observeItemTab`（`:181-206`）的 `when` 都以同一顺序取值，
 * 四条分支的**否则**分支（`:151` / `:200-205`）在同一个三元组下进入：
 *
 * ```
 * value == null && lastFailure == null && lastLoadedAt == null
 * ```
 *
 * 此时 `MediaListStateHolder` 落到 `MediaListUiState.Loading`，`LibraryBrowserStateHolder`
 * 落到 `loadingTab = tab`。两者都**没有任何超时或兜底**（AGENTS.md 禁止无依据的时间阈值，
 * 故不应加）。只要上游此后不再发射能改变这三元组的值，页面就**永久**停在加载态。
 *
 * `Resource.init` 现在禁止 `value = null, lastLoadedAt = null, isRevalidating = false,
 * lastFailure = null`。此前 `CacheRead.Corrupt + Idle` 会折成这一不可达三元组；
 * items/genres 的回源后读回异常现已映射为 `DomainError.Validation`，写入修复后正常 hint=0
 * 也会直接恢复为可读 Hit。
 *
 * 修复后的数据层路径由 `CachingMediaRepositoryTest` 中的响应式终态与自愈测试覆盖。
 */
class MediaListPermanentLoadingTest {
    private val serverId = ServerId("server-1")

    @Test
    fun anUnexplainableEmptyResourceCannotBeConstructed() {
        assertFailsWith<IllegalArgumentException> {
            Resource<List<MediaItem>>(
                value = null,
                origin = Resource.Origin.None,
                lastLoadedAt = null,
                isRevalidating = false,
                lastFailure = null,
            )
        }
    }

    @Test
    fun theSameResourceShapeWithAFailureIsNotStuck() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = SingleResourceRepository()

        val holder = MediaListStateHolder(
            mediaRepo = repo,
            serverId = serverId,
            libraryId = LibraryId("library-1"),
            title = "Library",
            filter = MediaListFilter.Folder(MediaRef(serverId, MediaId("folder-1"))),
            scope = scope,
        )
        scope.advanceUntilIdle()

        // 对照组：同样 value == null，但带上 lastFailure ⇒ 走 :135 的失败分支，浮出错误。
        // 两条用例的差别只有 lastFailure 一项，据此确定「卡住」的成因是它为 null，
        // 不是别的什么东西。
        repo.resources.value = Resource(
            value = null,
            origin = Resource.Origin.None,
            lastLoadedAt = null,
            isRevalidating = false,
            lastFailure = DomainError.ExternalFailure("boom"),
        )
        scope.advanceUntilIdle()

        assertIs<MediaListUiState.Error>(
            holder.state.value,
            "带 lastFailure 的同形 Resource 会浮出错误态；卡住的充分条件是它为 null",
        )
    }

    // ── 测试替身 ──

    private class SingleResourceRepository : MediaRepository {
        val resources = MutableStateFlow(
            Resource<List<MediaItem>>(
                value = null,
                origin = Resource.Origin.None,
                lastLoadedAt = null,
                isRevalidating = true,
                lastFailure = null,
            ),
        )

        override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> = resources

        override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> = resources

        override fun observeFavorites(query: MediaQuery): Flow<Resource<List<SearchResult>>> =
            resources.map { resource ->
                Resource(
                    value = resource.value?.map(SearchResult::Media),
                    origin = resource.origin,
                    lastLoadedAt = resource.lastLoadedAt,
                    isRevalidating = resource.isRevalidating,
                    lastFailure = resource.lastFailure,
                )
            }

        override suspend fun cacheItemLibraryAttribution(
            serverId: ServerId,
            entries: Map<MediaId, LibraryId>,
        ) = Unit

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = unsupported()
        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = unsupported()
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = unsupported()
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = unsupported()
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = unsupported()
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = unsupported()

        private fun <T> unsupported(): DomainResult<T> =
            DomainResult.Failure(DomainError.Unsupported("Not used by this test"))
    }

}
