package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.PersonRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.CachePolicy
import me.paxton.yanamix.domain.media.Genre
import me.paxton.yanamix.domain.media.GenreQuery
import me.paxton.yanamix.domain.media.LibraryQuery
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaDetail
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import me.paxton.yanamix.domain.repository.CachedContentKind
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference

/**
 * [LibraryStateHolder] 的延迟应用 + 本地重组 + 按可见性过滤（ADR-0035）测试。
 *
 * 推荐区（本提案 / Stage Change Proposal「本地推算 + 定稿池」）覆盖：
 * - 无继续观看 → 伪随机精选（确定性，同集合多次加载结果稳定）
 * - 有继续观看 → 完全由继续观看推算：聚焦候选（在看库 + 命中在看题材）优先入选
 * - 屏蔽某库 → 该库推荐条目就地剔除并从定稿池补满 10，不重新推算
 * - 同一加载后续屏蔽切换不重算（推荐序列不因屏蔽而洗牌重排）
 * - 推荐不含正在继续观看项，页数硬上限 10
 * - 推荐过滤权威键为分区 browse 的 sourceLibraryId：item.libraryId 缺失/子文件夹时仍按所属分区屏蔽
 *
 * 继续观看过滤：电影按自身 libraryId（平库可信）或经 Ancestors 归属（parentId 不可靠时）、剧集经 seriesId 归属映射；未解析保留
 */
class LibraryStateHolderTest {
    private val serverId = ServerId("s1")

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun cachedContentRefreshedSilentlyReplacesRailsWithoutLoadingOrNetwork() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val bus = TestDataChangeBus()
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            sectionsByLibrary = mapOf(LibraryId("lib-a") to listOf(movie("m-old", "lib-a"))),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, bus)
        scope.advanceUntilIdle()

        val before = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(listOf("m-old"), before.sections.single().items.map { it.ref.mediaId.value })
        val watchHistoryCallsBefore = repo.watchHistoryCallCount

        // 后台 SWR 刷新把新快照写进了本地缓存，并广播事件。
        repo.sectionsOverride = mapOf(LibraryId("lib-a") to listOf(movie("m-new", "lib-a")))
        bus.emit(DataChangeEvent.CachedContentRefreshed(serverId, CachedContentKind.Browse))
        scope.advanceUntilIdle()

        // 内容换成了新快照，且全程停在 Content——没有回到 Loading、没有置 isRefreshing。
        val after = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(listOf("m-new"), after.sections.single().items.map { it.ref.mediaId.value })
        assertEquals(false, after.isRefreshing)
        // 零网络：重读走 CacheOnly，且完全没碰实时端点 watchHistory（它忽略 cachePolicy、必发网络）。
        assertEquals(CachePolicy.CacheOnly, repo.lastBrowseCachePolicy)
        assertEquals(watchHistoryCallsBefore, repo.watchHistoryCallCount)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun dismissWithNetChangePersistsOnceAndReflowsLocally() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(movie("m-a", "lib-a")),
                LibraryId("lib-b") to listOf(series("se-b", "lib-b")),
            ),
        )
        val prefRepo = MemoryCategoryPreferenceRepository()
        val holder = LibraryStateHolder(repo, prefRepo, serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        // 初始两库都可见。
        val before = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(listOf("lib-a", "lib-b"), before.sections.map { it.library.id.value })
        val loadsAfterInitial = repo.browseCallCount

        // 打开弹窗、隐藏 lib-a、退出。
        holder.onCategorySheetOpen()
        holder.setCategoryVisible(LibraryId("lib-a"), visible = false)
        advanceUntilIdle()
        // 弹窗内勾选期间不重组页面：仍显示两个分区。
        assertEquals(
            listOf("lib-a", "lib-b"),
            assertIs<LibraryUiState.Content>(holder.state.value).sections.map { it.library.id.value },
        )

        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        // 退出后本地重组：仅剩 lib-b。
        val after = assertIs<LibraryUiState.Content>(holder.state.value)
        assertEquals(listOf("lib-b"), after.sections.map { it.library.id.value })
        // 未触发任何新的 browse 网络加载（纯本地重组）。
        assertEquals(loadsAfterInitial, repo.browseCallCount)
        // 持久化一次。
        val persisted = assertIs<DomainResult.Success<LibraryCategoryPreference>>(prefRepo.get(serverId)).value
        assertEquals(false, persisted.isVisible(LibraryId("lib-a")))
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun dismissWithoutNetChangeSkipsEverything() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            sectionsByLibrary = mapOf(LibraryId("lib-a") to listOf(movie("m-a", "lib-a"))),
        )
        val prefRepo = RecordingCategoryPreferenceRepository()
        val holder = LibraryStateHolder(repo, prefRepo, serverId, scope, TestDataChangeBus())
        advanceUntilIdle()
        val setCountAfterInitial = prefRepo.setCount
        val loadsAfterInitial = repo.browseCallCount

        // 打开弹窗但不做任何改动，直接退出。
        holder.onCategorySheetOpen()
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        // 无净变化：不持久化、不重组（无新增 browse）。
        assertEquals(setCountAfterInitial, prefRepo.setCount)
        assertEquals(loadsAfterInitial, repo.browseCallCount)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun toggleThenToggleBackIsNoNetChange() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(movie("m-a", "lib-a")),
                LibraryId("lib-b") to listOf(series("se-b", "lib-b")),
            ),
        )
        val prefRepo = RecordingCategoryPreferenceRepository()
        val holder = LibraryStateHolder(repo, prefRepo, serverId, scope, TestDataChangeBus())
        advanceUntilIdle()
        val setCountAfterInitial = prefRepo.setCount

        holder.onCategorySheetOpen()
        holder.setCategoryVisible(LibraryId("lib-a"), visible = false)
        holder.setCategoryVisible(LibraryId("lib-a"), visible = true)
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        // 净效果为零：不应持久化。
        assertEquals(setCountAfterInitial, prefRepo.setCount)
        assertEquals(
            listOf("lib-a", "lib-b"),
            assertIs<LibraryUiState.Content>(holder.state.value).sections.map { it.library.id.value },
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun reorderOnDismissReflowsSectionsInNewOrder() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集"), lib("lib-c", "音乐")),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(movie("m-a", "lib-a")),
                LibraryId("lib-b") to listOf(series("se-b", "lib-b")),
                LibraryId("lib-c") to listOf(movie("m-c", "lib-c")),
            ),
        )
        val prefRepo = MemoryCategoryPreferenceRepository()
        val holder = LibraryStateHolder(repo, prefRepo, serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        holder.onCategorySheetOpen()
        holder.reorderCategories(listOf(LibraryId("lib-c"), LibraryId("lib-a"), LibraryId("lib-b")))
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        assertEquals(
            listOf("lib-c", "lib-a", "lib-b"),
            assertIs<LibraryUiState.Content>(holder.state.value).sections.map { it.library.id.value },
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendationFiltersBySectionSourceLibraryEvenWhenItemLibraryIdMissing() = runTest {
        // 推荐候选取自分区 browse：过滤权威键是 section.library.id，不是 item.libraryId。
        // 真实 Emby 条目 libraryId 可能缺失/指向子文件夹；若仍用 isItemVisible 的「无归属保留」，
        // 被屏蔽库分区里的内容会漏进推荐区——本测锁定该回归。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            watchHistory = emptyList(),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(
                    movie("m-a", "lib-a"),
                    // 可见库分区内 libraryId 缺失：仍应按 section 归属保留。
                    movie("m-a-null", libraryId = null),
                ),
                LibraryId("lib-b") to listOf(
                    series("se-b", "lib-b"),
                    // 被屏蔽库分区内 libraryId 缺失 / 指向非顶层：必须剔除，不得因「无归属保留」漏出。
                    movie("m-b-null", libraryId = null),
                    movie("m-b-sub", "sub-x"),
                ),
            ),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        holder.onCategorySheetOpen()
        holder.setCategoryVisible(LibraryId("lib-b"), visible = false)
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        val content = assertIs<LibraryUiState.Content>(holder.state.value)
        val latestIds = content.latestItems.map { it.ref.mediaId.value }
        assertTrue("m-a" in latestIds, "可见库的推荐项应保留")
        assertTrue("m-a-null" in latestIds, "可见库分区内 libraryId 缺失项应按 section 归属保留")
        assertFalse("se-b" in latestIds, "隐藏库的推荐项应就地剔除")
        assertFalse("m-b-null" in latestIds, "隐藏库分区内 libraryId 缺失项不得漏进推荐")
        assertFalse("m-b-sub" in latestIds, "隐藏库分区内 libraryId 指向子文件夹的项不得漏进推荐")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendationInferByAffinityWhenWatchHistoryHasSignal() = runTest {
        // 有继续观看 -> 完全由继续观看推算：命中在看题材的候选即使评分更低也应排前。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            watchHistory = listOf(
                movieWith("w-1", "lib-a", genres = listOf("科幻"), rating = null),
            ),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(
                    movieWith("c-drama", "lib-a", genres = listOf("剧情"), rating = 9.0),
                    movieWith("c-scifi", "lib-a", genres = listOf("科幻"), rating = 5.0),
                ),
            ),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        val content = assertIs<LibraryUiState.Content>(holder.state.value)
        val ids = content.latestItems.map { it.ref.mediaId.value }
        // 尽管 c-drama 评分更高，但在看题材是「科幻」，c-scifi 命中题材权重应排前。
        assertEquals(listOf("c-scifi", "c-drama"), ids, "亲和度：命中在看题材的候选应优先")
        // 在看条目本身不应出现在推荐中（已从候选剔除）。
        assertFalse("w-1" in ids, "正在继续观看的条目不应重复出现在推荐区")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendationPseudoRandomWhenNoWatchHistory() = runTest {
        // 无继续观看 -> 伪随机精选：结果集等于全部可见候选（去重）、不重复，且确定性复现。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val candidates = listOf(
            movieWith("a-hi", "lib-a", rating = 9.0),
            movieWith("a-lo", "lib-a", rating = 1.0),
            movieWith("b-hi", "lib-b", rating = 8.0),
        )
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            watchHistory = emptyList(),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(candidates[0], candidates[1]),
                LibraryId("lib-b") to listOf(candidates[2]),
            ),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        val ids = assertIs<LibraryUiState.Content>(holder.state.value).latestItems.map { it.ref.mediaId.value }
        // 伪随机只换顺序，候选全集不变、不重复。
        assertEquals(setOf("a-hi", "a-lo", "b-hi"), ids.toSet(), "伪随机应覆盖全部候选且不重复")

        // 确定性：同一候选集合再次真加载（forceRefresh）后序列必须与上次一致。
        holder.forceRefresh()
        advanceUntilIdle()
        val ids2 = assertIs<LibraryUiState.Content>(holder.state.value).latestItems.map { it.ref.mediaId.value }
        assertEquals(ids, ids2, "伪随机为确定性：同集合多次加载结果稳定")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendationCapsAtTenPagesAcrossSources() = runTest {
        // 页数硬上限：即便可见分区候选很多，推荐区也不超过 10 页。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val many = (1..25).map { movieWith("c-$it", "lib-a", rating = it.toDouble()) }
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            watchHistory = emptyList(),
            sectionsByLibrary = mapOf(LibraryId("lib-a") to many),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        val count = assertIs<LibraryUiState.Content>(holder.state.value).latestItems.size
        assertEquals(10, count, "推荐区页数硬上限为 10")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendationEmptyWhenNoCandidates() = runTest {
        // 可见分区无可推荐媒体：推荐列表为空（UI 侧渲染空态占位，推荐区仍存在）。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            watchHistory = emptyList(),
            sectionsByLibrary = mapOf(
                // lib-a 有分区但无条目；lib-b 隐藏后不参与候选。
                LibraryId("lib-a") to emptyList(),
                LibraryId("lib-b") to listOf(series("se-b", "lib-b")),
            ),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        holder.onCategorySheetOpen()
        holder.setCategoryVisible(LibraryId("lib-b"), visible = false)
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        val content = assertIs<LibraryUiState.Content>(holder.state.value)
        assertTrue(content.latestItems.isEmpty(), "无候选时推荐列表为空")
        // 分区 lib-a 仍可见（有分区节点，只是无条目）——推荐空不影响分区展示。
        assertTrue(content.sections.any { it.library.id.value == "lib-a" })
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendationBlockRemovesFromListAndBackfillsFromPoolWithoutRecompute() = runTest {
        // 屏蔽某库：被屏蔽库条目就地从推荐剔除，并从定稿池剩余可见项补满 10，不重新推算（定稿池不重生）。
        // 关键不变式：屏蔽切换不重算。证法——记录初始序列，屏蔽 lib-b 后剔除其条目并从 lib-a 剩余项补满 10；
        // 再把 lib-b 切回可见，恢复后序列必须**逐项等于**初始序列（若屏蔽时重算了，恢复后的序列就会变化）。
        // lib-a 给 ≥10 项使「剔除 lib-b 后仍能从 lib-a 补满 10」真正发生；lib-b 给若干项确保初始序列中混有 b- 项。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val libA = (1..12).map { movieWith("a-$it", "lib-a", rating = (13 - it).toDouble()) }
        val libB = (1..6).map { movieWith("b-$it", "lib-b", rating = (6 - it).toDouble()) }
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "电影")),
            watchHistory = emptyList(),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to libA,
                LibraryId("lib-b") to libB,
            ),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        val before = assertIs<LibraryUiState.Content>(holder.state.value)
        val beforeIds = before.latestItems.map { it.ref.mediaId.value }
        assertEquals(10, beforeIds.size, "初始推荐补满 10")
        // 初始应由两库混合（伪随机定稿后取前 10）；若全为 a- 则无法验证剔除路径，断言混合以使测试有效。
        assertTrue(beforeIds.any { it.startsWith("a-") } && beforeIds.any { it.startsWith("b-") },
            "初始应含两库条目以验证剔除路径")

        // 屏蔽 lib-b：剔除 lib-b 条目，从 lib-a 剩余项按定稿序补满 10。
        holder.onCategorySheetOpen()
        holder.setCategoryVisible(LibraryId("lib-b"), visible = false)
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        val after = assertIs<LibraryUiState.Content>(holder.state.value)
        val afterIds = after.latestItems.map { it.ref.mediaId.value }
        assertEquals(10, afterIds.size, "屏蔽后仍从定稿池补满 10")
        assertTrue(afterIds.all { it.startsWith("a-") }, "被屏蔽库条目应全部从推荐剔除")

        // 把 lib-b 切回可见、关闭弹窗并推进——若屏蔽时未重算定稿池，恢复后必须与初始序列逐项一致。
        holder.onCategorySheetOpen()
        holder.setCategoryVisible(LibraryId("lib-b"), visible = true)
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        val restored = assertIs<LibraryUiState.Content>(holder.state.value)
        val restoredIds = restored.latestItems.map { it.ref.mediaId.value }
        assertEquals(beforeIds, restoredIds, "屏蔽切换不重算：恢复可见后序列与初始一致")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recommendationPrefersWatchHistoryLibraryAndSignalMatchesBeforeOthers() = runTest {
        // 有口味信号：聚焦候选（继续观看所属库分类 + 命中在看 genres/tags）应先于其他可见分区候选入选。
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "电影")),
            watchHistory = listOf(
                movieWith("w-1", "lib-a", genres = listOf("科幻")),
            ),
            sectionsByLibrary = mapOf(
                // lib-a 内：c-focal 命中题材（聚焦），c-other 不命中（全量回退才到）。
                LibraryId("lib-a") to listOf(
                    movieWith("c-other", "lib-a", genres = listOf("剧情"), rating = 9.0),
                    movieWith("c-focal", "lib-a", genres = listOf("科幻"), rating = 1.0),
                ),
                // lib-b 不属在看库：c-b-hi 评分更高，但应排在聚焦候选之后。
                LibraryId("lib-b") to listOf(
                    movieWith("c-b-hi", "lib-b", genres = listOf("科幻"), rating = 10.0),
                ),
            ),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        val ids = assertIs<LibraryUiState.Content>(holder.state.value).latestItems.map { it.ref.mediaId.value }
        // 聚焦候选 c-focal 命中 lib-a+科幻 → 必先入选；其他两项随后（全量亲和排序补齐）。
        assertEquals("c-focal", ids.first(), "聚焦候选（在看库 + 命中题材）应最先入选")
        assertFalse("w-1" in ids, "正在继续观看的条目不应重复出现在推荐区")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun continueWatchingFiltersMoviesAndEpisodesAndPreservesUnresolved() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val episodeInB = episode("ep-b", seriesId = "se-b")
        val episodeUnresolved = episode("ep-u", seriesId = "se-u")
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            watchHistory = listOf(
                movie("m-a", "lib-a"),
                movie("m-b", "lib-b"),
                episodeInB,
                episodeUnresolved,
            ),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(movie("m-a", "lib-a")),
                LibraryId("lib-b") to listOf(series("se-b", "lib-b")),
            ),
            // se-b 归属 lib-b；se-u 无归属（返回 null）-> 保留。
            itemLibrary = mapOf(MediaId("se-b") to LibraryId("lib-b")),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        holder.onCategorySheetOpen()
        holder.setCategoryVisible(LibraryId("lib-b"), visible = false)
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        val watch = assertIs<LibraryUiState.Content>(holder.state.value).watchHistoryItems
            .map { it.ref.mediaId.value }
        assertTrue("m-a" in watch, "可见库电影应保留")
        assertFalse("m-b" in watch, "隐藏库电影应过滤")
        assertFalse("ep-b" in watch, "隐藏库剧集应过滤")
        assertTrue("ep-u" in watch, "未解析归属的剧集应保留（不误伤）")
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun continueWatchingResolvesMovieWithUnreliableParentViaAttribution() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        // 真实 Emby 电影的 parentId(→libraryId) 不可靠：可能指向子文件夹（非顶层库）或缺失。
        // 此时不能直接采信自身 libraryId，须经归属解析（Ancestors 兜底，此处由 fake 提供）归到顶层库。
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影"), lib("lib-b", "剧集")),
            watchHistory = listOf(
                movie("m-a", "lib-a"),           // 平库可信：libraryId 即已知顶层库
                movie("m-sub", "sub-x"),          // libraryId 指向非顶层库节点 -> 走归属解析
                movie("m-null", libraryId = null), // libraryId 缺失 -> 走归属解析
            ),
            sectionsByLibrary = mapOf(
                LibraryId("lib-a") to listOf(movie("m-a", "lib-a")),
                LibraryId("lib-b") to listOf(series("se-b", "lib-b")),
            ),
            // m-sub 经归属解析归到 lib-b（将被隐藏）；m-null 无归属（返回 null）-> 保留。
            itemLibrary = mapOf(MediaId("m-sub") to LibraryId("lib-b")),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()

        holder.onCategorySheetOpen()
        holder.setCategoryVisible(LibraryId("lib-b"), visible = false)
        holder.onCategorySheetDismiss()
        advanceUntilIdle()

        val watch = assertIs<LibraryUiState.Content>(holder.state.value).watchHistoryItems
            .map { it.ref.mediaId.value }
        assertTrue("m-a" in watch, "可见库电影应保留")
        assertFalse("m-sub" in watch, "parentId 不可靠、经 Ancestors 归属到隐藏库的电影应过滤")
        assertTrue("m-null" in watch, "归属无法解析的电影应保留（不误伤）")
    }

    // region forceRefresh 手动刷新（ADR-0043 / ADR-0041 §5）

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun forceRefreshShowsRefreshingWhileReloadingThenClearsOnSuccessWithForceCachePolicy() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            sectionsByLibrary = mapOf(LibraryId("lib-a") to listOf(movie("m-a", "lib-a"))),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()
        assertIs<LibraryUiState.Content>(holder.state.value)

        // 门闩挂住重读，观察刷新进行中：Content 保留、isRefreshing 置真、不闪 Loading。
        val gate = CompletableDeferred<Unit>()
        repo.gate = gate
        holder.forceRefresh()
        advanceUntilIdle()

        val mid = assertIs<LibraryUiState.Content>(holder.state.value)
        assertTrue(mid.isRefreshing)

        gate.complete(Unit)
        advanceUntilIdle()

        val done = assertIs<LibraryUiState.Content>(holder.state.value)
        assertFalse(done.isRefreshing)
        // 缓存端点手动刷新须走 ForceRefresh 绕过缓存（区别于 onVisible 的 Default）。
        assertEquals(CachePolicy.ForceRefresh, repo.lastLibrariesCachePolicy)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun forceRefreshFailureKeepsOldContentAndClearsRefreshing() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            sectionsByLibrary = mapOf(LibraryId("lib-a") to listOf(movie("m-a", "lib-a"))),
        )
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()
        val before = assertIs<LibraryUiState.Content>(holder.state.value)

        // ADR-0041 §4.5：重读失败保留旧内容、仅清 isRefreshing，不覆盖为 Error、不伪造成功。
        repo.failNext = true
        holder.forceRefresh()
        advanceUntilIdle()

        val after = assertIs<LibraryUiState.Content>(holder.state.value)
        assertFalse(after.isRefreshing)
        assertEquals(
            before.sections.map { it.library.id.value },
            after.sections.map { it.library.id.value },
        )
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun forceRefreshFromErrorStateFallsBackToFullLoad() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val repo = FakeMediaRepository(
            libraries = listOf(lib("lib-a", "电影")),
            sectionsByLibrary = mapOf(LibraryId("lib-a") to listOf(movie("m-a", "lib-a"))),
        )
        repo.failNext = true
        val holder = LibraryStateHolder(repo, MemoryCategoryPreferenceRepository(), serverId, scope, TestDataChangeBus())
        advanceUntilIdle()
        assertIs<LibraryUiState.Error>(holder.state.value)

        // 非 Content 态（Error）退化为整页 load，可从错误恢复到 Content。
        repo.failNext = false
        holder.forceRefresh()
        advanceUntilIdle()

        assertIs<LibraryUiState.Content>(holder.state.value)
    }

    // endregion

    // region test doubles / helpers

    private fun lib(id: String, name: String) = LibrarySummary(
        id = LibraryId(id),
        serverId = serverId,
        name = name,
    )

    private fun movie(id: String, libraryId: String?) = MediaItem(
        ref = MediaRef(serverId, MediaId(id)),
        title = id,
        type = MediaType.Movie,
        libraryId = libraryId?.let { LibraryId(it) },
    )

    private fun movieWith(
        id: String,
        libraryId: String?,
        genres: List<String> = emptyList(),
        tags: List<String> = emptyList(),
        rating: Double? = null,
    ) = MediaItem(
        ref = MediaRef(serverId, MediaId(id)),
        title = id,
        type = MediaType.Movie,
        libraryId = libraryId?.let { LibraryId(it) },
        genres = genres,
        tags = tags,
        communityRating = rating,
    )

    private fun series(id: String, libraryId: String) = MediaItem(
        ref = MediaRef(serverId, MediaId(id)),
        title = id,
        type = MediaType.Series,
        libraryId = LibraryId(libraryId),
    )

    private fun episode(id: String, seriesId: String) = MediaItem(
        ref = MediaRef(serverId, MediaId(id)),
        title = id,
        type = MediaType.Episode,
        seriesRef = MediaRef(serverId, MediaId(seriesId)),
    )

    private class FakeMediaRepository(
        private val libraries: List<LibrarySummary>,
        private val latest: List<MediaItem> = emptyList(),
        private val watchHistory: List<MediaItem> = emptyList(),
        private val sectionsByLibrary: Map<LibraryId, List<MediaItem>> = emptyMap(),
        private val itemLibrary: Map<MediaId, LibraryId> = emptyMap(),
    ) : MediaRepository {
        var browseCallCount: Int = 0
            private set

        // 模拟「后台 SWR 刷新已把新快照写进本地缓存」：置上它，后续 browse 就返回新内容。
        var sectionsOverride: Map<LibraryId, List<MediaItem>>? = null
        var lastBrowseCachePolicy: CachePolicy? = null
            private set
        var watchHistoryCallCount: Int = 0
            private set

        // forceRefresh 手动刷新用（ADR-0043）：
        // - gate 非空时 libraries() 挂起等待，暴露刷新进行中的中间态（isRefreshing==true）。
        // - failNext 为真时下一次 libraries() 返回失败，验证「保留旧内容、仅清刷新态」（ADR-0041 §4.5）。
        // - lastLibrariesCachePolicy 记录最近一次 libraries() 携带的缓存策略，验证 forceRefresh 走 ForceRefresh。
        var gate: CompletableDeferred<Unit>? = null
        var failNext: Boolean = false
        var lastLibrariesCachePolicy: CachePolicy? = null
            private set

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> {
            lastLibrariesCachePolicy = query.cachePolicy
            gate?.await()
            return if (failNext) {
                DomainResult.Failure(me.paxton.yanamix.domain.error.DomainError.ExternalFailure("refresh failed"))
            } else {
                DomainResult.Success(libraries)
            }
        }

        override suspend fun latest(query: MediaQuery): DomainResult<List<MediaItem>> =
            DomainResult.Success(latest)

        override suspend fun watchHistory(query: MediaQuery): DomainResult<List<MediaItem>> {
            watchHistoryCallCount++
            return DomainResult.Success(watchHistory)
        }

        override suspend fun browse(query: MediaQuery): DomainResult<List<MediaItem>> {
            browseCallCount++
            lastBrowseCachePolicy = query.cachePolicy
            val source = sectionsOverride ?: sectionsByLibrary
            return DomainResult.Success(source[query.libraryId].orEmpty())
        }

        override suspend fun resolveItemLibraryId(ref: MediaRef): DomainResult<LibraryId?> =
            DomainResult.Success(itemLibrary[ref.mediaId])

        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = unsupported()
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = unsupported()
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = unsupported()
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = unsupported()
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = unsupported()

        private fun unsupported(): Nothing = error("not needed for this test")
    }

    private open class MemoryCategoryPreferenceRepository(
        initial: Map<ServerId, LibraryCategoryPreference> = emptyMap(),
    ) : LibraryCategoryPreferenceRepository {
        private val store = initial.toMutableMap()

        override suspend fun get(serverId: ServerId): DomainResult<LibraryCategoryPreference> =
            DomainResult.Success(store[serverId] ?: LibraryCategoryPreference.Empty)

        override suspend fun set(
            serverId: ServerId,
            preference: LibraryCategoryPreference,
        ): DomainResult<Unit> {
            store[serverId] = preference
            return DomainResult.Success(Unit)
        }
    }

    /** 记录 [set] 调用次数，用于验证「无净变化 -> 不持久化」。 */
    private class RecordingCategoryPreferenceRepository :
        MemoryCategoryPreferenceRepository() {
        var setCount: Int = 0
            private set

        override suspend fun set(
            serverId: ServerId,
            preference: LibraryCategoryPreference,
        ): DomainResult<Unit> {
            setCount++
            return super.set(serverId, preference)
        }
    }

    /** 测试用数据变更总线：本套用例不发事件，仅满足 Holder 构造依赖。 */
    private class TestDataChangeBus : DataChangeBus {
        // extraBufferCapacity 与生产 RealDataChangeBus 一致（ADR-0041 §2）：0 缓冲时 tryEmit 会静默丢事件，
        // 订阅方永远收不到，测试会假绿。
        private val _events = MutableSharedFlow<DataChangeEvent>(extraBufferCapacity = 64)
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }

    // endregion
}
