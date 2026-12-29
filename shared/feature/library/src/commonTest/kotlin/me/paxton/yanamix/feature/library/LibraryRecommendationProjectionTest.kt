package me.paxton.yanamix.feature.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.LibrarySummary
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference
import me.paxton.yanamix.domain.settings.LibraryCategoryVisibility

/**
 * [buildLibraryRecommendationDraft] 纯入口的**算法等价性**与**确定性**测试。
 *
 * ## 与其它测试的分工
 *
 * - 本类证明「算法本身」：完整 mediaId 序列 + sourceLibraryId 的等价、确定性洗牌、各信号/归属分支。
 * - `LibraryStateHolderTest` 证明「Holder 接线」：Holder 用当前字段组成输入、屏蔽切换只过滤不重算等。
 * - `LibrarySubscriptionRebuildTest` 证明「分区订阅生命周期」。
 *
 * ## 差分 oracle（冻结基线，**不与被测实现同源**）
 *
 * 排序优化（把 comparator 内的 `score` 提到 `mapIndexed` 预计算）理论上改变的不止性能，也可能因
 * 比较器调用次数/顺序不同而改变结果。为钉住"行为等价"，本类内置 [referenceLibraryRecommendationDraft]：
 * 它是 HEAD `b4faf669cacc22196ad99d3eb82924a57323b065` 上 `LibraryStateHolder.buildRecommendationDraft`
 * /`rankByAffinity`/`pseudoRandomDraft` 的逐行快照（仅把 Holder 字段访问换成 [LibraryRecommendationInput] 输入），
 * **保留旧比较器（score 在 comparator 内重算）**。它**不得**改写成调用生产 helper——否则 oracle 与被测
 * 实现同源，差分失去意义。所有场景的期望都用它独立推导。
 */
class LibraryRecommendationProjectionTest {
    private val serverId = ServerId("s1")

    // ── 确定性洗牌 ──────────────────────────────────────────────────────────────

    @Test
    fun deterministicShuffleIsStableAndMatchesFrozenReference() {
        val input = input(
            sections = listOf(
                section("lib-a", listOf(movie("a-1", "lib-a"), movie("a-2", "lib-a"), movie("a-3", "lib-a"))),
                section("lib-b", listOf(movie("b-1", "lib-b"), movie("b-2", "lib-b"))),
            ),
            watchHistory = emptyList(),
        )
        // 精确期望序列：由冻结 reference（同算法）与独立 Python 复算双重核对后钉死。
        // 若洗牌算法（种子哈希 / xorshift / 取模次序）被改动，此字面量必须变——故意不"自动对齐"。
        val expected = listOf(
            "a-2" to "lib-a",
            "b-1" to "lib-b",
            "a-3" to "lib-a",
            "b-2" to "lib-b",
            "a-1" to "lib-a",
        )
        val first = seqOf(buildLibraryRecommendationDraft(input))
        assertEquals(expected, first, "确定性洗牌的精确期望序列")
        // 重复调用稳定：同输入两次结果一致（不每次可见就变）。
        assertEquals(first, seqOf(buildLibraryRecommendationDraft(input)), "同输入重复调用序列必须稳定")
        // 与冻结 reference 一致。
        assertEquals(seqOf(referenceLibraryRecommendationDraft(input)), first, "洗牌结果应与冻结基线 reference 一致")
        // 覆盖全集、不重复、不丢失。
        assertEquals(expected.map { it.first }.toSet(), first.map { it.first }.toSet(), "洗牌是同一候选集合的置换")
        assertEquals(first.size, first.map { it.first }.toSet().size, "洗牌不得产生重复项")
    }

    // ── 单一候选取值与空候选 ────────────────────────────────────────────────────

    @Test
    fun emptyCandidatesReturnEmptyAndSingleCandidateReturnsItself() {
        val empty = input(sections = listOf(section("lib-a", emptyList())))
        assertTrue(buildLibraryRecommendationDraft(empty).isEmpty(), "无候选应返回空池")

        val single = input(sections = listOf(section("lib-a", listOf(movie("only", "lib-a")))))
        assertEquals(
            listOf("only" to "lib-a"),
            seqOf(buildLibraryRecommendationDraft(single)),
            "单项候选原样返回（洗牌 size<=1 提前返回）",
        )
        assertEquals(seqOf(referenceLibraryRecommendationDraft(single)), seqOf(buildLibraryRecommendationDraft(single)))
    }

    // ── 亲和排序与聚焦 ──────────────────────────────────────────────────────────

    @Test
    fun affinityRankingMatchesFrozenReference() {
        val input = input(
            sections = listOf(
                section(
                    "lib-a",
                    listOf(
                        movie("c-drama", "lib-a", genres = listOf("剧情"), rating = 9.0),
                        movie("c-scifi", "lib-a", genres = listOf("科幻"), rating = 5.0),
                    ),
                ),
            ),
            watchHistory = listOf(movie("w-1", "lib-a", genres = listOf("科幻"))),
        )
        val actual = seqOf(buildLibraryRecommendationDraft(input))
        // 命中在看题材的候选即使评分更低也排前。
        assertEquals(listOf("c-scifi" to "lib-a", "c-drama" to "lib-a"), actual)
        assertEquals(seqOf(referenceLibraryRecommendationDraft(input)), actual)
    }

    @Test
    fun focusedCandidatesRankBeforeRemainingAcrossLibraries() {
        val input = input(
            sections = listOf(
                section(
                    "lib-a",
                    listOf(
                        movie("c-other", "lib-a", genres = listOf("剧情"), rating = 9.0),
                        movie("c-focal", "lib-a", genres = listOf("科幻"), rating = 1.0),
                    ),
                ),
                section("lib-b", listOf(movie("c-b-hi", "lib-b", genres = listOf("科幻"), rating = 10.0))),
            ),
            watchHistory = listOf(movie("w-1", "lib-a", genres = listOf("科幻"))),
        )
        val seq = seqOf(buildLibraryRecommendationDraft(input))
        assertEquals("c-focal", seq.first().first, "聚焦候选（在看库 + 命中题材）应最先入选")
        assertEquals(seqOf(referenceLibraryRecommendationDraft(input)), seq, "完整序列应与冻结 reference 一致")
    }

    @Test
    fun tagsContributeToFocusedLikeGenres() {
        val input = input(
            sections = listOf(
                section(
                    "lib-a",
                    listOf(
                        movie("c-other", "lib-a", tags = listOf("其他")),
                        movie("c-tag", "lib-a", tags = listOf("太空")),
                    ),
                ),
            ),
            watchHistory = listOf(movie("w-1", "lib-a", tags = listOf("太空"))),
        )
        val seq = seqOf(buildLibraryRecommendationDraft(input))
        assertEquals("c-tag", seq.first().first, "在看 tag 命中同样构成聚焦信号")
        assertEquals(seqOf(referenceLibraryRecommendationDraft(input)), seq)
    }

    @Test
    fun recencyDecayWeightsNearestWatchGenreMost() {
        // 两条在看：越靠前越近期，题材权重 1/(1+i)。更近期的题材应排前。
        val input = input(
            sections = listOf(
                section(
                    "lib-a",
                    listOf(
                        movie("c-drama", "lib-a", genres = listOf("剧情")),
                        movie("c-scifi", "lib-a", genres = listOf("科幻")),
                    ),
                ),
            ),
            watchHistory = listOf(
                movie("w-near", "lib-a", genres = listOf("科幻")),
                movie("w-far", "lib-a", genres = listOf("剧情")),
            ),
        )
        val seq = seqOf(buildLibraryRecommendationDraft(input))
        assertEquals("c-scifi", seq.first().first, "近期在看题材权重更大，应排前")
        assertEquals(seqOf(referenceLibraryRecommendationDraft(input)), seq)
    }

    @Test
    fun equalScoreThenRatingThenOriginalOrderIsStable() {
        // 三个候选同题材：score 全相等 → 按 rating 降序，rating 缺失视为 NEGATIVE_INFINITY 垫底，再按原序。
        val input = input(
            sections = listOf(
                section(
                    "lib-a",
                    listOf(
                        movie("c-1", "lib-a", genres = listOf("科幻"), rating = 5.0),
                        movie("c-2", "lib-a", genres = listOf("科幻"), rating = 5.0),
                        movie("c-3", "lib-a", genres = listOf("科幻"), rating = null),
                    ),
                ),
            ),
            watchHistory = listOf(movie("w-1", "lib-a", genres = listOf("科幻"))),
        )
        val seq = seqOf(buildLibraryRecommendationDraft(input))
        assertEquals(
            listOf("c-1" to "lib-a", "c-2" to "lib-a", "c-3" to "lib-a"),
            seq,
            "同分同评分保持原序；缺 rating 垫底",
        )
        assertEquals(seqOf(referenceLibraryRecommendationDraft(input)), seq)
    }

    @Test
    fun noSignalFallsBackToRatingThenOriginalOrder() {
        // 有在看但无题材、归属不可解析（无口味信号）→ 退化为亲和度全量排序（score 全 0）。
        val input = input(
            sections = listOf(
                section(
                    "lib-a",
                    listOf(
                        movie("c-lo", "lib-a", rating = 1.0),
                        movie("c-hi", "lib-a", rating = 9.0),
                        movie("c-none", "lib-a", rating = null),
                    ),
                ),
            ),
            // libraryId 指向未知库且无 attribution → resolvedLibraryIdFor 返回 null → 无 libraryWeight。
            watchHistory = listOf(movie("w-x", "lib-unknown")),
            knownLibraryIds = setOf(LibraryId("lib-a")),
        )
        val seq = seqOf(buildLibraryRecommendationDraft(input))
        assertEquals(
            listOf("c-hi" to "lib-a", "c-lo" to "lib-a", "c-none" to "lib-a"),
            seq,
            "无信号回退：按 rating 降序、缺 rating 垫底",
        )
        assertEquals(seqOf(referenceLibraryRecommendationDraft(input)), seq)
    }

    // ── 屏蔽 / 排除 / 归属 ──────────────────────────────────────────────────────

    @Test
    fun hiddenWatchDoesNotContributeSignalButFullWatchStillExcludesItems() {
        // lib-b 被屏蔽：w-b（lib-b 的在看）不参与口味信号；但完整 watchHistory 仍排除 w-b 这条候选。
        val input = input(
            sections = listOf(
                section(
                    "lib-a",
                    listOf(
                        movie("c-x", "lib-a", tags = listOf("A"), rating = 1.0),
                        movie("c-y", "lib-a", tags = listOf("B"), rating = 9.0),
                    ),
                ),
                // lib-b 分区内含与在看 w-b 同 mediaId 的条目：必须被排除。
                section("lib-b", listOf(movie("w-b", "lib-b", tags = listOf("B")))),
            ),
            watchHistory = listOf(
                movie("w-a", "lib-a", tags = listOf("A")),
                movie("w-b", "lib-b", tags = listOf("B")),
            ),
            preference = preferenceOf("lib-a" to true, "lib-b" to false),
        )
        val seq = seqOf(buildLibraryRecommendationDraft(input))
        // 若屏蔽库的 w-b 参与了信号，"B" 会成为信号 → c-y 也被聚焦 → 同分下 rating 9 会排到 c-x 之前。
        // 观测到 c-x 在前，证明屏蔽库在看被排除出信号；w-b 候选不出现，证明完整在看仍参与排除。
        assertEquals(listOf("c-x" to "lib-a", "c-y" to "lib-a"), seq, "屏蔽库在看不构成信号")
        assertFalse("w-b" in seq.map { it.first }, "完整 watchHistory 仍排除在看条目（即便其属屏蔽库）")
        assertEquals(seqOf(referenceLibraryRecommendationDraft(input)), seq)
    }

    @Test
    fun episodesExcludeTheirSeriesBySeriesRefDedup() {
        // 剧集按 seriesRef 去重：同 series 的多集只映射到一个 seriesId，对应 series 顶层项被排除。
        val input = input(
            sections = listOf(
                section(
                    "lib-a",
                    listOf(
                        series("S1", "lib-a"),
                        series("S2", "lib-a"),
                    ),
                ),
            ),
            watchHistory = listOf(
                episode("ep1", seriesId = "S1"),
                episode("ep2", seriesId = "S1"),
            ),
        )
        val seq = seqOf(buildLibraryRecommendationDraft(input))
        assertEquals(listOf("S2" to "lib-a"), seq, "在看剧集所属 series 应被排除，其余 series 保留")
        assertEquals(seqOf(referenceLibraryRecommendationDraft(input)), seq)
    }

    @Test
    fun crossLibraryDuplicateMediaIdPrefersFirstSectionSource() {
        // 跨库同 MediaId：去重保留首次出现者，sourceLibraryId 取该分区（第一个分区）。
        val input = input(
            sections = listOf(
                section("lib-a", listOf(movie("dup", "lib-a"))),
                section("lib-b", listOf(movie("dup", "lib-b"))),
            ),
            watchHistory = emptyList(),
        )
        val seq = seqOf(buildLibraryRecommendationDraft(input))
        assertEquals(listOf("dup" to "lib-a"), seq, "同 MediaId 去重保留首个来源分区")
        assertEquals(seqOf(referenceLibraryRecommendationDraft(input)), seq)
    }

    @Test
    fun sourceIsSectionLibraryEvenWhenItemLibraryIdMissingOrSubfolder() {
        // item.libraryId 缺失 / 指向子文件夹时，sourceLibraryId 仍取分区权威，绝不退化为 item.libraryId。
        val input = input(
            sections = listOf(
                section(
                    "lib-a",
                    listOf(
                        movie("m-null", libraryId = null),
                        movie("m-sub", libraryId = "sub-x"),
                    ),
                ),
            ),
            watchHistory = emptyList(),
        )
        val seq = seqOf(buildLibraryRecommendationDraft(input))
        assertTrue(seq.all { it.second == "lib-a" }, "sourceLibraryId 必须是分区归属 lib-a，不信 item.libraryId")
        assertEquals(seqOf(referenceLibraryRecommendationDraft(input)), seq)
    }

    @Test
    fun unknownAttributionWatchStillContributesSignal() {
        // 在看条目归属无法解析（libraryId=null 且无 attribution）→ 保留（不误伤），其题材仍作信号。
        val input = input(
            sections = listOf(
                section(
                    "lib-a",
                    listOf(
                        movie("c-scifi", "lib-a", genres = listOf("科幻"), rating = 1.0),
                        movie("c-drama", "lib-a", genres = listOf("剧情"), rating = 9.0),
                    ),
                ),
            ),
            watchHistory = listOf(movie("w-u", libraryId = null, genres = listOf("科幻"))),
        )
        val seq = seqOf(buildLibraryRecommendationDraft(input))
        // 若 w-u 被错误过滤，effectiveWatchHistory 为空 → 会走确定性洗牌（该两元素洗牌结果为
        // [c-drama, c-scifi]）。观测到 c-scifi 在前，证明未解析归属的在看被保留且其题材参与了信号。
        assertEquals(listOf("c-scifi" to "lib-a", "c-drama" to "lib-a"), seq, "未解析归属的在看应保留并贡献信号")
        assertEquals(seqOf(referenceLibraryRecommendationDraft(input)), seq)
    }

    // ── 更大规模的差分网格 ──────────────────────────────────────────────────────

    @Test
    fun differentialAgainstFrozenReferenceOverSyntheticGrid() {
        for (scenario in syntheticScenarios()) {
            assertEquals(
                seqOf(referenceLibraryRecommendationDraft(scenario)),
                seqOf(buildLibraryRecommendationDraft(scenario)),
                "合成场景差分应与冻结 reference 完全一致",
            )
        }
    }

    // ── 亲和处理次数（一次评分上界）─────────────────────────────────────────────

    /**
     * 钉住「每候选只评分一次」：用计数 Map 观测 `genreWeight`/`libraryWeight` 的 `get` 次数。
     *
     * 旧 comparator 实现（`score` 在 comparator 内、每次比较重算两侧）会因 `O(N log N)` 次比较把题材
     * 扫描成倍放大——这正是 [该断言] 的负对照红点（B3 变异：临时还原旧 comparator）。
     * 顺序断言不受影响：只改「算几次」，不改「怎么比」。
     */
    @Test
    fun affinityRankingScoresEachCandidateExactlyOnce() {
        val candidates = listOf(
            entry("a", listOf("g1", "g2"), libraryId = "lib-a", rating = 5.0),
            entry("b", listOf("g2", "g3"), libraryId = "lib-a", rating = null),
            entry("c", listOf("g1", "g4"), libraryId = "lib-b", rating = 9.0),
            entry("d", listOf("g5"), libraryId = "lib-b", rating = 3.0),
            entry("e", listOf("g1", "g2", "g3"), libraryId = "lib-a", rating = 7.0),
            entry("f", listOf("g4"), libraryId = "lib-b", rating = 1.0),
        )
        val genreGetCounts = mutableMapOf<String, Int>()
        val libraryGetCounts = mutableMapOf<LibraryId, Int>()
        val genreWeight = CountingMap(
            mapOf("g1" to 1.0, "g2" to 0.5, "g3" to 0.25, "g4" to 0.75, "g5" to 0.1),
            genreGetCounts,
        )
        val libraryWeight = CountingMap(
            mapOf(LibraryId("lib-a") to 1.0, LibraryId("lib-b") to 0.5),
            libraryGetCounts,
        )
        val totalGenres = candidates.sumOf { it.item.genres.size }

        val ranked = rankByAffinity(candidates, genreWeight, libraryWeight)

        // 计数断言先于顺序断言：referenceRank 也会读同一计数 Map，故先取本轮 rankByAffinity 的 get 次数。
        assertEquals(
            totalGenres,
            genreGetCounts.values.sum(),
            "每候选 genres 只应扫描一轮（旧 comparator 实现会成倍重扫；此断言即负对照红点）",
        )
        assertEquals(candidates.size, libraryGetCounts.values.sum(), "每候选库权重只应 get 一次")

        // 顺序断言：次数优化不得改变结果顺序（与冻结 reference 的旧 comparator 一致）。
        assertEquals(
            seqOf(referenceRank(candidates, genreWeight, libraryWeight)),
            seqOf(ranked),
            "次数优化不得改变排序结果",
        )
    }

    /**
     * 确定性合成场景网格：覆盖多库、多在看、混合 Movie/Series、缺/有归属、显隐组合、
     * 题材/tag/评分交错。按真实每 rail ≤15 条构造（不新增产品上限），并额外放更多库/在看数量。
     */
    private fun syntheticScenarios(): List<LibraryRecommendationInput> {
        val scenarios = mutableListOf<LibraryRecommendationInput>()

        // 3 库 × 最多 15 条，混合有无 rating / genres / tags。
        val libs = listOf("L1", "L2", "L3")
        val sections = libs.mapIndexed { li, libId ->
            section(
                libId,
                (1..15).map { i ->
                    movie(
                        id = "$libId-m$i",
                        libraryId = if (i % 4 == 0) null else libId,
                        genres = listOfNotNull(
                            listOf("科幻", "剧情", "喜剧").getOrNull(i % 3),
                            if (i % 5 == 0) "悬疑" else null,
                        ),
                        tags = if (i % 7 == 0) listOf("tag-$li") else emptyList(),
                        rating = if (i % 3 == 0) null else (i % 10).toDouble(),
                    )
                },
            )
        }
        val watchPool = listOf(
            movie("L1-m1", "L1", genres = listOf("科幻"), tags = listOf("tag-0")),
            episode("ep-1", seriesId = "L2-m2"),
            movie("L2-m2", "L2", genres = listOf("剧情")),
            movie("L3-m3", "L3", genres = listOf("喜剧")),
            movie("unknown-w", libraryId = null, genres = listOf("悬疑")),
        )
        val attributions = mapOf(MediaId("L2-m2") to LibraryId("L2"))

        for (visible in listOf(
            listOf("L1" to true, "L2" to true, "L3" to true),
            listOf("L1" to true, "L2" to false, "L3" to true),
            listOf("L1" to false, "L2" to false, "L3" to true),
        )) {
            for (watchCount in listOf(0, 2, watchPool.size)) {
                scenarios += input(
                    sections = sections,
                    watchHistory = watchPool.take(watchCount),
                    preference = preferenceOf(*visible.toTypedArray()),
                    knownLibraryIds = libs.mapTo(mutableSetOf()) { LibraryId(it) },
                    attribution = attributions,
                )
            }
        }

        // 6 库（更多库，不新增产品上限）× 每条 rail 15 条。
        val manyLibs = (1..6).map { "B$it" }
        scenarios += input(
            sections = manyLibs.map { libId ->
                section(libId, (1..15).map { i -> movie("$libId-$i", libId, genres = listOf("科幻", "剧情")) })
            },
            watchHistory = (1..4).map { i -> movie("watch-$i", "B$i", genres = listOf("科幻")) },
            knownLibraryIds = manyLibs.mapTo(mutableSetOf()) { LibraryId(it) },
        )

        return scenarios
    }

    // ── 冻结基线 reference（HEAD b4faf669，不得改写成调用生产 helper）────────────────

    private fun referenceLibraryRecommendationDraft(input: LibraryRecommendationInput): List<RecommendationDraftEntry> {
        val sections = input.sections
        val watchHistory = input.watchHistory
        val preference = input.preference
        val knownLibraryIds = input.knownLibraryIds
        val attribution = input.attribution

        fun resolved(item: MediaItem): LibraryId? = when (item.type) {
            MediaType.Episode -> {
                val seriesId = item.seriesRef?.mediaId ?: return null
                attribution[seriesId]
            }
            else -> {
                val own = item.libraryId
                if (own != null && own in knownLibraryIds) own else attribution[item.ref.mediaId]
            }
        }

        fun visible(item: MediaItem, visibleIds: Set<LibraryId>): Boolean {
            val libraryId = resolved(item) ?: return true
            return libraryId in visibleIds
        }

        val visibleIds = preference.entries.filter { it.visible }.mapTo(mutableSetOf()) { it.libraryId }
        val effectiveWatchHistory = watchHistory.filter { visible(it, visibleIds) }
        val watchingRefs: Set<MediaId> = watchHistory.mapNotNullTo(mutableSetOf()) { item ->
            when (item.type) {
                MediaType.Episode -> item.seriesRef?.mediaId
                else -> item.ref.mediaId
            }
        }
        val candidates = buildList {
            val seen = mutableSetOf<MediaId>()
            for (section in sections) {
                val sourceLibraryId = section.library.id
                for (item in section.items) {
                    val id = item.ref.mediaId
                    if (id in watchingRefs) continue
                    if (seen.add(id)) add(RecommendationDraftEntry(item = item, sourceLibraryId = sourceLibraryId))
                }
            }
        }
        if (candidates.isEmpty()) return emptyList()
        if (effectiveWatchHistory.isEmpty()) return referencePseudoRandomDraft(candidates)

        val genreWeight = mutableMapOf<String, Double>()
        val libraryWeight = mutableMapOf<LibraryId, Double>()
        effectiveWatchHistory.forEachIndexed { index, item ->
            val w = 1.0 / (1.0 + index)
            for (genre in item.genres) {
                genreWeight[genre] = (genreWeight[genre] ?: 0.0) + w
            }
            resolved(item)?.let { libId -> libraryWeight[libId] = (libraryWeight[libId] ?: 0.0) + w }
        }
        val watchingLibs = effectiveWatchHistory.mapNotNullTo(mutableSetOf()) { resolved(it) }
        val watchingSignals = effectiveWatchHistory.flatMapTo(mutableSetOf()) { it.genres + it.tags }
        val hasSignal = genreWeight.isNotEmpty() || libraryWeight.isNotEmpty()
        if (!hasSignal) return referenceRank(candidates, genreWeight, libraryWeight)
        val focused = candidates.filter { entry ->
            entry.sourceLibraryId in watchingLibs &&
                ((entry.item.genres + entry.item.tags).any { it in watchingSignals })
        }
        if (focused.isEmpty()) return referenceRank(candidates, genreWeight, libraryWeight)
        val focusedRank = referenceRank(focused, genreWeight, libraryWeight)
        val focusedIds = focusedRank.mapTo(mutableSetOf()) { it.item.ref.mediaId }
        val remaining = candidates.filter { it.item.ref.mediaId !in focusedIds }
        return focusedRank + referenceRank(remaining, genreWeight, libraryWeight)
    }

    /** 旧比较器：score 在 comparator 内每次重算（未做预计算优化）。 */
    private fun referenceRank(
        candidates: List<RecommendationDraftEntry>,
        genreWeight: Map<String, Double>,
        libraryWeight: Map<LibraryId, Double>,
    ): List<RecommendationDraftEntry> {
        fun score(entry: RecommendationDraftEntry): Double =
            entry.item.genres.sumOf { genreWeight[it] ?: 0.0 } +
                0.5 * (libraryWeight[entry.sourceLibraryId] ?: 0.0)
        return candidates.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<RecommendationDraftEntry>> { score(it.value) }
                    .thenByDescending { it.value.item.communityRating ?: Double.NEGATIVE_INFINITY }
                    .thenBy { it.index },
            )
            .map { it.value }
    }

    private fun referencePseudoRandomDraft(candidates: List<RecommendationDraftEntry>): List<RecommendationDraftEntry> {
        if (candidates.size <= 1) return candidates
        val list = candidates.toMutableList()
        var seed = 0L
        for (entry in list) {
            seed = seed * 31L + entry.item.ref.mediaId.value.hashCode()
        }
        for (i in list.lastIndex downTo 1) {
            seed = seed xor (seed shl 13)
            seed = seed xor (seed.ushr(7))
            seed = seed xor (seed shl 17)
            val j = (seed and Long.MAX_VALUE).toInt().let { pos ->
                if (pos < 0) 0 else pos % (i + 1)
            }
            list[i] = list[j].also { list[j] = list[i] }
        }
        return list
    }

    // ── 夹具 ────────────────────────────────────────────────────────────────────

    private fun seqOf(entries: List<RecommendationDraftEntry>): List<Pair<String, String>> =
        entries.map { it.item.ref.mediaId.value to it.sourceLibraryId.value }

    private fun entry(
        id: String,
        genres: List<String>,
        libraryId: String = "lib-a",
        rating: Double? = null,
    ) = RecommendationDraftEntry(
        item = movie(id, libraryId, genres = genres, rating = rating),
        sourceLibraryId = LibraryId(libraryId),
    )

    /** 计数 Map：委托底层 Map，并记录每个 key 的 `get` 次数（用于证明「每候选一次评分」）。 */
    private class CountingMap<K, V>(
        private val delegate: Map<K, V>,
        private val getCounts: MutableMap<K, Int>,
    ) : Map<K, V> by delegate {
        override fun get(key: K): V? {
            getCounts[key] = (getCounts[key] ?: 0) + 1
            return delegate[key]
        }
    }

    private fun input(
        sections: List<LibrarySection>,
        watchHistory: List<MediaItem> = emptyList(),
        preference: LibraryCategoryPreference = LibraryCategoryPreference(
            sections.map { LibraryCategoryVisibility(it.library.id, visible = true) },
        ),
        knownLibraryIds: Set<LibraryId> = sections.mapTo(mutableSetOf()) { it.library.id },
        attribution: Map<MediaId, LibraryId> = emptyMap(),
    ) = LibraryRecommendationInput(
        sections = sections,
        watchHistory = watchHistory,
        preference = preference,
        knownLibraryIds = knownLibraryIds,
        attribution = attribution,
    )

    private fun preferenceOf(vararg entries: Pair<String, Boolean>) =
        LibraryCategoryPreference(entries.map { LibraryCategoryVisibility(LibraryId(it.first), it.second) })

    private fun section(id: String, items: List<MediaItem>, name: String = id) =
        LibrarySection(library = lib(id, name), items = items)

    private fun lib(id: String, name: String = id) =
        LibrarySummary(id = LibraryId(id), serverId = serverId, name = name)

    private fun movie(
        id: String,
        libraryId: String? = null,
        genres: List<String> = emptyList(),
        tags: List<String> = emptyList(),
        rating: Double? = null,
    ) = MediaItem(
        ref = MediaRef(serverId, MediaId(id)),
        title = id,
        type = MediaType.Movie,
        libraryId = libraryId?.let(::LibraryId),
        genres = genres,
        tags = tags,
        communityRating = rating,
    )

    private fun series(id: String, libraryId: String? = null) = MediaItem(
        ref = MediaRef(serverId, MediaId(id)),
        title = id,
        type = MediaType.Series,
        libraryId = libraryId?.let(::LibraryId),
    )

    private fun episode(id: String, seriesId: String) = MediaItem(
        ref = MediaRef(serverId, MediaId(id)),
        title = id,
        type = MediaType.Episode,
        seriesRef = MediaRef(serverId, MediaId(seriesId)),
    )
}
