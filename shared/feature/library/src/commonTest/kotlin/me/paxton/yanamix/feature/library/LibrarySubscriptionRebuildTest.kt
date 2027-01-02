package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import me.paxton.yanamix.domain.repository.DataChangeBus
import me.paxton.yanamix.domain.repository.DataChangeEvent
import me.paxton.yanamix.domain.repository.LibraryCategoryPreferenceRepository
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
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
import me.paxton.yanamix.domain.media.MediaQuery
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.media.PersonDetail
import me.paxton.yanamix.domain.media.SearchQuery
import me.paxton.yanamix.domain.repository.MediaRepository
import me.paxton.yanamix.domain.repository.Resource

/**
 * 钉住「一次长期观察周期内，每库的分区订阅不随外层库清单发射而重建」这条**生命周期**性质。
 *
 * ## 为什么需要这条测试
 *
 * 1593 个既有测试全绿，而重发环存在了五个提交——因为断言全是「读出来的值对不对」，
 * **没有一条断言「一个生命周期内订阅/读取了几次」**。本测试补上这个缺口。
 *
 * ## 缺陷机制（2026-09-01 实测确认；2026-10-13 于新基线保留）
 *
 * `LibraryStateHolder.startCacheObservation` 内层订阅若建在外层 `collectLatest` 的一次发射
 * lambda 里（`coroutineScope { forEach { launch { collect } } }`），`coroutineScope` 要等全部
 * 子协程结束，而 `collect` 是无限循环故该 lambda 永不完成；`collectLatest` 于是在**每一次**
 * 上游发射时取消并重跑整个 lambda、**重建全部约 10 个 `observeBrowse` 订阅**。而
 * `observeCachedResource` 返回的 Flow **没有 shareIn**：每次重订阅都重新激活建立段——重读
 * session、重跑首帧查询、重打一条日志、**并重新发起一次后台刷新**。刷新写缓存 ⇒ `CacheMetadata`
 * 变更 ⇒ 表级 listener 让 libraries 再发射 ⇒ 又一轮重建：**读触发写、写触发读的闭环**，实测一次
 * 媒体库首页加载打出 4021 条「获取媒体库列表」日志（每条 traceId 不同 ⇒ 确为重订阅）。
 *
 * ## 断言形状（本版加强）
 *
 * 1. **真的发射**：三次再发射用不同 `lastLoadedAt`，否则 `MutableStateFlow` 的相等值会被合流，
 *    无法证明「发生了三次上游发射」。`observeLibraries.onEach` 记录实际到达 collector 的版本，
 *    逐轮断言该版本确实到达——避免把「赋值」当「发射」。
 * 2. **在不增长之外区分结束语义**：fake 的计数发生在 flow 的**实际 collection 入口**（不是
 *    `observeBrowse()` 方法调用处），并在 `finally` 里区分「有限 Flow 正常结束」
 *    与「长期观察被取消」，同时记录当前活跃数。
 * 3. **名称变化不换订阅**：同成员、仅名称改变时，Holder 的分区与分类数据源名称应更新，但订阅
 *    不增长（名称不是订阅身份，身份是 `LibraryId`）。
 * 4. **成员变化仍换订阅**：B→C 后断言被移除库活跃归零、A 保持 1、C 建立 1，且 A 的累计入口不增长；
 *    再重新加入 B 建立**新生产者**，并验证 B 的新 items 送达当前 Holder。
 * 5. **owner 结束归零**：owner 作用域取消后所有活跃 collector 归零、长期观察记为取消，且测试
 *    自己取消该作用域，不依赖测试框架收尾。
 *
 * 首载与长期观察现在由同一个 producer 连续供给：每库首次一次入口，并且同成员再发射不增长。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibrarySubscriptionRebuildTest {
    private val serverId = ServerId("server-1")

    @Test
    fun finiteSectionProducerEndsNormallyAndIsNotRestartedByUnchangedMembership() = runTest {
        val ownerScope = TestScope(StandardTestDispatcher(testScheduler))
        val library = lib("lib-a", "电影")
        val repo = CountingReactiveRepository(
            libraries = resource(listOf(library)),
            sections = mutableMapOf(library.id to MutableStateFlow(resource(listOf(movie("finite", library.id.value))))),
            finiteSections = true,
        )
        try {
            val holder = LibraryStateHolder(repo, MemoryPrefRepo(), serverId, ownerScope, NoopBus())
            ownerScope.advanceUntilIdle()
            assertIs<LibraryUiState.Content>(holder.state.value)
            assertEquals(mapOf(library.id to 1), repo.browseStarts)
            assertEquals(mapOf(library.id to 1), repo.browseNormalEnds)
            assertEquals(mapOf(library.id to 0), repo.browseActive)
            assertTrue(repo.browseCancels.isEmpty())
            repo.libraries.value = resource(listOf(library), loadedAt = 2_000L)
            ownerScope.advanceUntilIdle()
            assertEquals(mapOf(library.id to 1), repo.browseStarts)
            holder.forceRefresh()
            ownerScope.advanceUntilIdle()
            assertEquals(mapOf(library.id to 2), repo.browseStarts)
            assertEquals(mapOf(library.id to 2), repo.browseNormalEnds)
            assertTrue(repo.browseCancels.isEmpty())
        } finally {
            ownerScope.coroutineContext[Job]?.cancel()
            ownerScope.advanceUntilIdle()
        }
    }

    @Test
    fun librariesReEmissionWithSameMembershipDoesNotRebuildSectionSubscriptions() = runTest {
        val ownerScope = TestScope(StandardTestDispatcher(testScheduler))
        val libA = lib("lib-a", "电影")
        val libB = lib("lib-b", "剧集")
        val repo = CountingReactiveRepository(
            libraries = resource(listOf(libA, libB)),
            sections = mutableMapOf(
                libA.id to MutableStateFlow(resource(emptyList())),
                libB.id to MutableStateFlow(resource(emptyList())),
            ),
        )

        try {
            val holder = LibraryStateHolder(repo, MemoryPrefRepo(), serverId, ownerScope, NoopBus())
            ownerScope.advanceUntilIdle()

            // 首份快照与提交后的更新来自同一次 collection，不再有 first 预读的正常结束。
            val afterFirstLoad = repo.browseStarts.toMap()
            assertEquals(
                mapOf(libA.id to 1, libB.id to 1),
                afterFirstLoad,
                "首载与长期观察必须共用每库一次 collection 入口",
            )
            // 无限源仍在同一个 collector 内活跃，没有人为 first 截断。
            assertEquals(
                emptyMap(),
                repo.browseNormalEnds.toMap(),
                "首值不应结束无限源的 producer",
            )
            assertEquals(
                mapOf(libA.id to 1, libB.id to 1),
                repo.browseActive.toMap(),
                "每库应各有一个活跃的长期观察 collector",
            )
            assertTrue(repo.browseCancels.isEmpty(), "首次加载期间不应有任何长期观察被取消")

            // 库清单再发射三次：成员身份完全相同，只是数据层重新供了一次值
            // （真实环境里这由后台刷新写缓存 ⇒ CacheMetadata 表级 listener 触发）。
            // 用不同 lastLoadedAt 保证 StateFlow 真的发射（相等值会被合流），并逐轮断言
            // 该版本确实到达 collector——「赋值」不等于「发射」。
            repeat(3) { index ->
                val sentAt = 2_000L + index
                repo.libraries.value = resource(listOf(libA, libB), loadedAt = sentAt)
                ownerScope.advanceUntilIdle()
                assertTrue(
                    repo.observedLibraryLoadedAt.contains(sentAt),
                    "第 ${index + 1} 轮发射的版本（lastLoadedAt=$sentAt）必须实际到达 collector",
                )
            }

            // 关键断言：三次再发射之后 collection 入口次数**与首次加载完全相同**。
            // 缺陷存在时每次发射都重建全部内层订阅，此处会变成 4（1 + 3）。
            assertEquals(
                afterFirstLoad,
                repo.browseStarts.toMap(),
                "库成员身份未变时不得重建内层订阅（缺陷存在时 collectLatest 每次发射都重建全部订阅）",
            )

            // 同成员、仅名称改变：Holder 的分区与分类数据源都应呈现新名称，且订阅不增长
            // （订阅身份是 LibraryId，不是显示名）。
            val renamedA = lib("lib-a", "电影（已改名）")
            val beforeRename = repo.browseStarts.toMap()
            repo.libraries.value = resource(listOf(renamedA, libB), loadedAt = 3_000L)
            ownerScope.advanceUntilIdle()
            val renamedContent = assertIs<LibraryUiState.Content>(holder.state.value)
            assertEquals(
                "电影（已改名）",
                renamedContent.sections.first { it.library.id == libA.id }.library.name,
                "成员身份未变、仅名称变化时，Holder 的分区必须呈现新名称",
            )
            assertEquals(
                "电影（已改名）",
                holder.categories.value.first { it.library.id == libA.id }.library.name,
                "分类管理数据源同样必须呈现新名称",
            )
            assertEquals(
                beforeRename,
                repo.browseStarts.toMap(),
                "仅名称变化不得重建内层订阅",
            )
            assertEquals(
                mapOf(libA.id to 1, libB.id to 1),
                repo.browseActive.toMap(),
                "名称变化后每库长期观察仍各一个",
            )

            // owner 结束（页面离开 / 作用域销毁）：所有活跃 collector 必须归零，且记为取消。
            // 由测试自己取消该作用域并观察断言，不依赖测试框架收尾。
            ownerScope.coroutineContext[Job]?.cancel()
            ownerScope.advanceUntilIdle()
            assertEquals(
                mapOf(libA.id to 0, libB.id to 0),
                repo.browseActive,
                "owner 结束后每库活跃 collector 必须归零",
            )
            assertEquals(0, repo.browseActive.values.sum(), "owner 结束后不得残留任何活跃 collector")
            assertEquals(
                mapOf(libA.id to 1, libB.id to 1),
                repo.browseCancels.toMap(),
                "被 owner 取消的长期观察应各记一次取消（CancellationException 路径）",
            )
        } finally {
            ownerScope.coroutineContext[Job]?.cancel()
            ownerScope.advanceUntilIdle()
        }
    }

    @Test
    fun librariesMembershipChangeStillReplacesSectionSubscriptions() = runTest {
        val ownerScope = TestScope(StandardTestDispatcher(testScheduler))
        val libA = lib("lib-a", "电影")
        val libB = lib("lib-b", "剧集")
        val libC = lib("lib-c", "音乐")
        val repo = CountingReactiveRepository(
            libraries = resource(listOf(libA, libB)),
            sections = mutableMapOf(
                libA.id to MutableStateFlow(resource(emptyList())),
                libB.id to MutableStateFlow(resource(emptyList())),
                libC.id to MutableStateFlow(resource(emptyList())),
            ),
        )

        try {
            val holder = LibraryStateHolder(repo, MemoryPrefRepo(), serverId, ownerScope, NoopBus())
            ownerScope.advanceUntilIdle()
            assertEquals(
                setOf(libA.id, libB.id),
                repo.browseActive.filterValues { it > 0 }.keys,
                "首次加载每库一个活跃的长期观察",
            )
            val aStartsAfterFirstLoad = repo.browseStarts.getValue(libA.id)

            // 库清单真的变了：B 消失、C 出现 ⇒ C 必须被订阅、B 必须被取消。
            repo.libraries.value = resource(listOf(libA, libC), loadedAt = 2_000L)
            ownerScope.advanceUntilIdle()

            assertTrue(
                repo.browseActive.getValue(libC.id) == 1,
                "新出现的媒体库必须建立活跃订阅（修复不得让内层订阅对库变更失去响应）",
            )
            assertEquals(
                0,
                repo.browseActive[libB.id] ?: 0,
                "被移除的媒体库其长期观察必须已取消",
            )
            assertEquals(
                1,
                repo.browseActive.getValue(libA.id),
                "仍在清单里的媒体库保持恰好一个活跃长期观察",
            )
            assertTrue(
                (repo.browseCancels[libB.id] ?: 0) >= 1,
                "被移除媒体库的长期观察应以取消结束",
            )
            // A 仍在清单里 ⇒ 它的订阅必须被**复用**，不得因 B→C 的变化被连带重建。
            assertEquals(
                aStartsAfterFirstLoad,
                repo.browseStarts.getValue(libA.id),
                "A 的 collection 入口次数不得因 B→C 变化增长",
            )

            // 重新加入 B：必须建立**新生产者**（新 collection 入口），活跃数回到 1。
            val bStartsAfterRemoval = repo.browseStarts[libB.id] ?: 0
            repo.libraries.value = resource(listOf(libA, libB, libC), loadedAt = 3_000L)
            ownerScope.advanceUntilIdle()
            assertTrue(
                repo.browseStarts.getValue(libB.id) > bStartsAfterRemoval,
                "重新加入的媒体库必须建立新的 collection 入口（新生产者）",
            )
            assertEquals(
                1,
                repo.browseActive.getValue(libB.id),
                "重新加入的媒体库应有一个活跃长期观察",
            )

            // 发 B 的新 items，确认内容到达当前 Holder。
            val newItem = movie("movie-b-new", libB.id.value)
            repo.sections.getValue(libB.id).value = resource(listOf(newItem), loadedAt = 4_000L)
            ownerScope.advanceUntilIdle()
            val content = assertIs<LibraryUiState.Content>(holder.state.value)
            assertEquals(
                listOf(newItem),
                content.sections.first { it.library.id == libB.id }.items,
                "重新建立的生产者必须把 B 的新 items 送达当前 Holder",
            )

            ownerScope.coroutineContext[Job]?.cancel()
            ownerScope.advanceUntilIdle()
            assertEquals(0, repo.browseActive.values.sum(), "owner 结束后所有活跃 collector 归零")
        } finally {
            ownerScope.coroutineContext[Job]?.cancel()
            ownerScope.advanceUntilIdle()
        }
    }

    /**
     * 钉住「同名成员改名后，该库的分区再发射一次不得回退为旧名称」这条**展示身份**性质。
     *
     * ## 缺陷（2026-10-13 探索红，本批修复并固化）
     *
     * `LibraryStateHolder.syncSectionSubscriptions` 在建 job 时把当时的 [LibrarySummary]
     * 捕获进内层 collector。库成员身份不变时 job 被复用、**不会重建**，故这个捕获的
     * `library` 快照会过期：库改名后外层 `collectLatest` 已把新名写进 `allSections`（本条前段
     * 「即时更新」因此通过），但只要该库**随后再发射一次 section**（后台刷新写缓存 ⇒
     * CacheMetadata 变更 ⇒ rail 重发），内层 collector 就用旧快照重建 `LibrarySection(library = 旧名)`，
     * 把分区名与失败项 `libraryName` 一起回退成旧名。
     *
     * ## 断言形状
     *
     * 1. 改名（同 [LibraryId]、同成员）后，订阅入口数不增长（身份不是显示名）。
     * 2. 改名后该库再发射新 items：Holder 分区名仍是**新名**，且 items 已更新。
     * 3. 再发射一个**同时带 value 与 lastFailure** 的 Resource：分区 Degraded 并保留 value，
     *    其失败项 `libraryName` 用**当前**库名、`libraryId` 保持 A。
     *    （`lastFailure` 是 [Resource] 的失败轴，与抛异常无关；判据见 request-ownership.md §订阅身份。）
     */
    @Test
    fun renamedLibrarySectionEmissionKeepsCurrentNameAndFailureIdentity() = runTest {
        val ownerScope = TestScope(StandardTestDispatcher(testScheduler))
        val libA = lib("lib-a", "电影")
        val libB = lib("lib-b", "剧集")
        val repo = CountingReactiveRepository(
            libraries = resource(listOf(libA, libB)),
            sections = mutableMapOf(
                libA.id to MutableStateFlow(resource(emptyList())),
                libB.id to MutableStateFlow(resource(emptyList())),
            ),
        )

        try {
            val holder = LibraryStateHolder(repo, MemoryPrefRepo(), serverId, ownerScope, NoopBus())
            ownerScope.advanceUntilIdle()
            val startsAfterFirstLoad = repo.browseStarts.toMap()

            // 改名：同 LibraryId、同成员，仅显示名变化。
            val renamedA = lib("lib-a", "电影（已改名）")
            repo.libraries.value = resource(listOf(renamedA, libB), loadedAt = 2_000L)
            ownerScope.advanceUntilIdle()

            // 展示身份不是订阅身份：改名不重建内层订阅。
            assertEquals(startsAfterFirstLoad, repo.browseStarts.toMap(), "改名不得重建内层订阅")
            assertEquals(
                "电影（已改名）",
                assertIs<LibraryUiState.Content>(holder.state.value)
                    .sections.first { it.library.id == libA.id }.library.name,
                "改名后 Holder 分区应即时呈现新名",
            )
            assertEquals(
                "电影（已改名）",
                holder.categories.value.first { it.library.id == libA.id }.library.name,
                "改名后分类数据源应即时呈现新名",
            )

            // 改名后该库再发射一次 section：内层 collector 若用建 job 时的旧快照重建分区，
            // 会把名称回退成旧名（缺陷）；修复后必须保持新名。
            repo.sections.getValue(libA.id).value = resource(
                listOf(movie("a-new", libA.id.value)),
                loadedAt = 3_000L,
            )
            ownerScope.advanceUntilIdle()
            val content = assertIs<LibraryUiState.Content>(holder.state.value)
            val sectionA = content.sections.first { it.library.id == libA.id }
            assertEquals("电影（已改名）", sectionA.library.name, "改名后分区再发射不得回退为旧名称")
            assertEquals(listOf("a-new"), sectionA.items.map { it.ref.mediaId.value }, "分区 items 应更新为新发射值")
            assertEquals(
                startsAfterFirstLoad,
                repo.browseStarts.toMap(),
                "section 逐次发射同样不得重建内层订阅",
            )

            // 再发一个同时带 value 与 lastFailure 的 Resource：失败项的 libraryName 也必须用当前名。
            repo.sections.getValue(libA.id).value = Resource(
                value = listOf(movie("a-new", libA.id.value)),
                origin = Resource.Origin.Cache,
                lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(4_000L),
                isRevalidating = false,
                lastFailure = DomainError.ExternalFailure("section refresh failed"),
            )
            ownerScope.advanceUntilIdle()
            val partial = assertIs<LibraryUiState.Partial>(holder.state.value)
            val failureA = partial.errors.single { it.libraryId == libA.id }
            assertEquals(
                "电影（已改名）",
                failureA.libraryName,
                "失败项应使用当前库名，而非建 job 时捕获的旧快照",
            )
            assertEquals(LibraryLoadFailureSource.LibrarySection, failureA.source)
            val sectionAAfterFailure = partial.sections.first { it.library.id == libA.id }
            assertEquals("电影（已改名）", sectionAAfterFailure.library.name, "Degraded 分区仍应呈现当前名")
            assertIs<SectionStatus.Degraded>(sectionAAfterFailure.status)
            assertEquals(listOf("a-new"), sectionAAfterFailure.items.map { it.ref.mediaId.value }, "失败保留旧内容")
        } finally {
            ownerScope.coroutineContext[Job]?.cancel()
            ownerScope.advanceUntilIdle()
        }
    }

    /**
     * 钉住「同一 [LibraryId] 的库失败项改名后仍是一条」这条**失败身份**性质。
     *
     * ## 缺陷（2026-10-13 审查复现，本批修复）
     *
     * [LibraryStateHolder.setReactiveFailure] 原先以 `source + libraryId + libraryName` **三项**判同：
     * 库 A 先失败（旧名）→ 库改名（id 不变）→ A 再失败（新名）时，旧错误因 `libraryName` 已不同而
     * **不会被替换**，`Partial.errors` 于是留下**同 id 两条**失败项（一条旧名、一条新名）。
     * 改名不改变失败身份——身份是 [LibraryId]。修复后：有稳定 `libraryId` 时按 `source + id` 判同
     * （名称不再参与）；无 id 的失败（继续观看、库清单骨架）保留原 `source + name` 语义。
     *
     * ## 断言形状
     *
     * 1. A、B 各发一次带 `lastFailure` 的 section → Partial 有两条独立失败（A、B 各一）。
     * 2. 改名后 A 再发带**新消息**的 `lastFailure` → A **仍只有一条**失败：当前名 + 最新消息；
     *    B 的独立失败保留；订阅数不增长。（缺陷下 A 的库失败数会从 1 变 2。）
     * 3. A 成功恢复（`isRevalidating` true→false，无失败）→ 按 id 清掉 A 的失败，B 的保留。
     *
     * 计数断言先于 `.single`：红轮须以「同 id 错误数 expected 1 实际 2」为目标，不能先在 `.single`
     * 抛一般异常而掩盖真实差异。
     */
    @Test
    fun renamedLibraryReactiveFailureKeepsSingleIdentityAndClearsByLibraryId() = runTest {
        val ownerScope = TestScope(StandardTestDispatcher(testScheduler))
        val libA = lib("lib-a", "电影")
        val libB = lib("lib-b", "剧集")
        val repo = CountingReactiveRepository(
            libraries = resource(listOf(libA, libB)),
            sections = mutableMapOf(
                libA.id to MutableStateFlow(resource(emptyList())),
                libB.id to MutableStateFlow(resource(emptyList())),
            ),
        )

        try {
            val holder = LibraryStateHolder(repo, MemoryPrefRepo(), serverId, ownerScope, NoopBus())
            ownerScope.advanceUntilIdle()
            val startsAfterFirstLoad = repo.browseStarts.toMap()

            // A、B 各失败一次：两条独立库失败。
            repo.sections.getValue(libA.id).value = failedSectionResource("a-1", libA.id, 2_000L, "A 首次失败")
            repo.sections.getValue(libB.id).value = failedSectionResource("b-1", libB.id, 2_000L, "B 独立失败")
            ownerScope.advanceUntilIdle()
            val firstFailures = assertIs<LibraryUiState.Partial>(holder.state.value)
            assertEquals(1, firstFailures.errors.count { it.libraryId == libA.id }, "A 首次失败应恰好一条")
            assertEquals(1, firstFailures.errors.count { it.libraryId == libB.id }, "B 失败应恰好一条")
            assertEquals(
                "电影",
                firstFailures.errors.single { it.libraryId == libA.id }.libraryName,
                "A 首次失败携带当时的旧名",
            )

            // 改名：同 LibraryId、同成员，仅显示名变化。失败身份不是显示名，订阅不得重建。
            repo.libraries.value = resource(listOf(lib("lib-a", "电影（已改名）"), libB), loadedAt = 3_000L)
            ownerScope.advanceUntilIdle()
            assertEquals(startsAfterFirstLoad, repo.browseStarts.toMap(), "改名不得重建内层订阅")

            // 改名后 A 再失败（新消息）：失败身份按 id 判同 → A 仍只有一条，用当前名 + 最新消息。
            repo.sections.getValue(libA.id).value =
                failedSectionResource("a-2", libA.id, 4_000L, "A 再次失败（新消息）")
            ownerScope.advanceUntilIdle()
            val partial = assertIs<LibraryUiState.Partial>(holder.state.value)
            assertEquals(
                1,
                partial.errors.count { it.libraryId == libA.id },
                "同 id 的库失败项应只有一条：改名不改变失败身份（缺陷下同 id 会有两条旧名/新名）",
            )
            val failureA = partial.errors.single { it.libraryId == libA.id }
            assertEquals("电影（已改名）", failureA.libraryName, "失败项应携带当前库名")
            assertEquals("A 再次失败（新消息）", failureA.error?.message, "失败项应是最新消息")
            assertEquals(1, partial.errors.count { it.libraryId == libB.id }, "B 的独立失败不得被 A 的替换波及")
            assertEquals(startsAfterFirstLoad, repo.browseStarts.toMap(), "section 再发射不得重建内层订阅")

            // A 成功恢复：isRevalidating true→false 且无失败 → 按 id 清掉 A 的失败，B 的保留。
            repo.sections.getValue(libA.id).value =
                resource(listOf(movie("a-3", libA.id.value)), loadedAt = 5_000L).copy(isRevalidating = true)
            ownerScope.advanceUntilIdle()
            repo.sections.getValue(libA.id).value =
                resource(listOf(movie("a-3", libA.id.value)), loadedAt = 5_001L)
            ownerScope.advanceUntilIdle()
            val recovered = assertIs<LibraryUiState.Partial>(holder.state.value)
            assertEquals(0, recovered.errors.count { it.libraryId == libA.id }, "成功发射应按 id 清掉 A 的失败")
            assertEquals(1, recovered.errors.count { it.libraryId == libB.id }, "B 的独立失败不受 A 恢复影响")
            assertEquals(startsAfterFirstLoad, repo.browseStarts.toMap(), "恢复不得重建内层订阅")
        } finally {
            ownerScope.coroutineContext[Job]?.cancel()
            ownerScope.advanceUntilIdle()
        }
    }

    /** 构造一条「带 value 且带 lastFailure」的分区 Resource（失败轴，非抛异常）。 */
    private fun failedSectionResource(id: String, libraryId: LibraryId, loadedAt: Long, message: String) = Resource(
        value = listOf(movie(id, libraryId.value)),
        origin = Resource.Origin.Cache,
        lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(loadedAt),
        isRevalidating = false,
        lastFailure = DomainError.ExternalFailure(message),
    )

    // ── 测试替身 ──

    /**
     * 记录每个 libraryId 的**实际 collection 生命周期**（不是 `observeBrowse()` 方法调用次数）：
     * - [browseStarts]：flow 建立段的实际进入次数（cumulative）。
     * - [browseActive]：当前仍活跃、尚未结束的 collector 数。
     * - [browseNormalEnds]：有限 Flow 正常结束的次数（无限 StateFlow 预期为零）。
     * - [browseCancels]：以 CancellationException（长期观察被取消）结束的次数。
     */
    private class CountingReactiveRepository(
        libraries: Resource<List<LibrarySummary>>,
        val sections: MutableMap<LibraryId, MutableStateFlow<Resource<List<MediaItem>>>>,
        private val finiteSections: Boolean = false,
    ) : MediaRepository {
        val libraries = MutableStateFlow(libraries)
        val watchHistory = MutableStateFlow(
            Resource(
                value = emptyList<MediaItem>(),
                origin = Resource.Origin.Cache,
                lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(1_000L),
                isRevalidating = false,
                lastFailure = null,
            ),
        )
        val browseStarts = mutableMapOf<LibraryId, Int>()
        val browseActive = mutableMapOf<LibraryId, Int>()
        val browseNormalEnds = mutableMapOf<LibraryId, Int>()
        val browseCancels = mutableMapOf<LibraryId, Int>()

        /** 实际到达 collector 的 libraries 版本（用 lastLoadedAt 的 epoch 毫秒标识），用于「真的发射」断言。 */
        val observedLibraryLoadedAt = mutableListOf<Long?>()

        override fun observeLibraries(query: LibraryQuery): Flow<Resource<List<LibrarySummary>>> =
            libraries.onEach { observedLibraryLoadedAt += it.lastLoadedAt?.toEpochMilliseconds() }

        override fun observeWatchHistory(query: MediaQuery): Flow<Resource<List<MediaItem>>> = watchHistory

        override fun observeBrowse(query: MediaQuery): Flow<Resource<List<MediaItem>>> {
            val id = requireNotNull(query.libraryId)
            val source = sections.getValue(id)
            // 计数在 flow 的实际建立段（collection 入口）内，而非 observeBrowse() 被调用的时刻：
            // 方法调用只返回一个冷 Flow，真正「订阅建立」发生在这里。
            return flow {
                browseStarts[id] = (browseStarts[id] ?: 0) + 1
                browseActive[id] = (browseActive[id] ?: 0) + 1
                try {
                    if (finiteSections) emit(source.value) else emitAll(source)
                } finally {
                    browseActive[id] = (browseActive[id] ?: 0) - 1
                    // 有限 Flow 正常返回与 owner/成员移除引起的取消分别记账。
                    if (currentCoroutineContext()[Job]?.isCancelled == true) {
                        browseCancels[id] = (browseCancels[id] ?: 0) + 1
                    } else {
                        browseNormalEnds[id] = (browseNormalEnds[id] ?: 0) + 1
                    }
                }
            }
        }

        override suspend fun libraries(query: LibraryQuery): DomainResult<List<LibrarySummary>> = error("not used")
        override suspend fun genres(query: GenreQuery): DomainResult<List<Genre>> = error("not used")
        override suspend fun search(query: SearchQuery): DomainResult<List<MediaItem>> = error("not used")
        override suspend fun details(ref: MediaRef): DomainResult<MediaDetail> = error("not used")
        override suspend fun personDetails(ref: PersonRef): DomainResult<PersonDetail> = error("not used")
        override suspend fun setFavorite(ref: MediaRef, favorite: Boolean): DomainResult<Unit> = error("not used")
    }

    private fun <T> resource(value: T, loadedAt: Long = 1_000L): Resource<T> = Resource(
        value = value,
        origin = Resource.Origin.Cache,
        lastLoadedAt = kotlin.time.Instant.fromEpochMilliseconds(loadedAt),
        isRevalidating = false,
        lastFailure = null,
    )

    private fun lib(id: String, name: String) = LibrarySummary(
        id = LibraryId(id),
        serverId = serverId,
        name = name,
    )

    private fun movie(id: String, libraryId: String) = MediaItem(
        ref = MediaRef(serverId, MediaId(id)),
        title = id,
        type = MediaType.Movie,
        libraryId = LibraryId(libraryId),
    )

    private class MemoryPrefRepo : LibraryCategoryPreferenceRepository {
        private val store = mutableMapOf<ServerId, LibraryCategoryPreference>()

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

    /** 本套用例不发事件，仅满足 Holder 构造依赖。缓冲容量与生产一致（ADR-0041 §2）。 */
    private class NoopBus : DataChangeBus {
        private val _events = MutableSharedFlow<DataChangeEvent>(extraBufferCapacity = 64)
        override val events: SharedFlow<DataChangeEvent> = _events
        override fun emit(event: DataChangeEvent) {
            _events.tryEmit(event)
        }
    }
}
