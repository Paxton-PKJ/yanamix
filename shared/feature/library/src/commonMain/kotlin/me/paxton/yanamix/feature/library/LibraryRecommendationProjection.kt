package me.paxton.yanamix.feature.library

import me.paxton.yanamix.domain.id.LibraryId
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.media.MediaItem
import me.paxton.yanamix.domain.media.MediaType
import me.paxton.yanamix.domain.settings.LibraryCategoryPreference

// 本地合成亲和度打分中「库亲和」相对「题材命中」的权重系数（纯排序权重，非硬阈值）。
// <1：题材相似优先于同库，库亲和作次要加成。可调；此默认值使同题材内容优先浮出、同库内容其次。
internal const val RecommendationLibraryAffinityFactor: Double = 0.5

/**
 * 推荐定稿池条目：保留分区 browse 时的顶层库归属（[sourceLibraryId]）。
 *
 * 真实 Emby 条目的 `MediaItem.libraryId` 可能缺失或指向子文件夹（非顶层库），
 * 若仅靠 [resolvedLibraryIdFor] 判定可见性，无归属时会「保留不误伤」
 * 而把被屏蔽库分区里的内容漏进推荐区。分区 browse 的 [LibrarySection.library] 才是权威来源。
 *
 * 自 2026-10-13 起本类型由 [LibraryStateHolder] 内的 private 提升为同包 internal，随推荐算法一起
 * 迁到本文件，供纯入口 [buildLibraryRecommendationDraft] 与测试共享。
 */
internal data class RecommendationDraftEntry(
    val item: MediaItem,
    val sourceLibraryId: LibraryId,
)

/**
 * [buildLibraryRecommendationDraft] 的输入。
 *
 * Holder 在自身同步上下文（无挂起）把当前字段组成该输入；纯函数不得回读 Holder 字段、也不得写
 * StateFlow。**边界须准确理解**：Holder 传入的是 `allSections`/`allWatchHistory`/`itemLibraryById`
 * 等**可变集合的引用**（alias），纯函数只在入口对**顶层集合**做一次只读拷贝
 * （`toList/toSet/toMap`，**浅拷贝**，元素按现有不可变数据类共享）。当前调用点全在 Holder 同步
 * 上下文、拷贝与消费之间无挂起点，故该浅拷贝足以不把 Holder 可变集合 alias 到函数局部；这**不是**
 * 深不可变，也**不**代表将来把纯计算移出主线程后仍安全。若未来后台化（Task 3 Step 4），须先在
 * Holder 自身上下文捕获完整输入快照（含偏好输入），再跨越 dispatcher，不能依赖本函数的入口浅拷贝。
 *
 * @property sections 全部分区（含被屏蔽库），分区的 [LibrarySection.library] 是条目归属的权威键。
 * @property watchHistory 完整继续观看（含被屏蔽库），既用于口味信号、也用于「排除在看项」。
 * @property preference 当前分类偏好（显隐 + 顺序），用于推导可见库集合。
 * @property knownLibraryIds 本服务器全部顶层库 id（含隐藏），判断条目自身 libraryId 是否可信。
 * @property attribution 条目 id -> 顶层库归属映射（ADR-0035 的祖先链归属缓存）。
 */
internal data class LibraryRecommendationInput(
    val sections: List<LibrarySection>,
    val watchHistory: List<MediaItem>,
    val preference: LibraryCategoryPreference,
    val knownLibraryIds: Set<LibraryId>,
    val attribution: Map<MediaId, LibraryId>,
)

/**
 * 生成推荐定稿池（Stage Change Proposal「推荐由继续观看推算 + 无记录时随机精选」）。
 *
 * ## 调用时机（2026-10-13 更正）
 *
 * 本函数的 Holder 侧调用点**不止真加载**：除 [LibraryStateHolder.load] / `forceRefresh` /
 * `reloadWatchHistory` 三条真加载路径外，`startCacheObservation` 里 watchHistory、libraries、
 * 分区 browse 三条长期 collector 的**每一次**发射也会重新调用并覆盖 `recommendationDraft`。
 * 旧 KDoc 的「只在真加载时调用一次」与源码不符，此处更正；与惰性/后台化无关，调用时机本身未变
 * （详见 `docs/development/ui/request-ownership.md`「Resource collector、完整度与订阅身份」一节的
 * rail 订阅身份约束）。
 *
 * ## 输入与纯度
 *
 * 输入为 [LibraryRecommendationInput]，不读 [LibraryStateHolder] 任何字段、无挂起、无全局 memo，
 * 可单测复现。归属判定用输入里的 [LibraryRecommendationInput.knownLibraryIds]
 * 与 [LibraryRecommendationInput.attribution]，可见性过滤只使用 [LibraryRecommendationInput.preference]。
 * 「输入是 Holder 可变集合的 alias，仅在同步上下文做顶层浅拷贝」这一边界见 [LibraryRecommendationInput]
 * 的 KDoc；本函数**不**声称深不可变或异步安全。
 *
 * ## 候选来源与排列策略
 *
 * 候选来源：**全部分区**（含被屏蔽库）的全部条目（已 Movie/Series、CreatedAt 降序），
 * 按 ref 去重、剔除正在继续观看项（剧集按 seriesRef）。此处**刻意包含被屏蔽库的条目**——
 * 屏蔽库触发的是「过滤剔除」而非「重算」：屏蔽某库后 [LibraryStateHolder.buildContentState]
 * 按 [RecommendationDraftEntry.sourceLibraryId] 立刻剔除该库条目并从池内其他可见项补满 10；
 * 下次「真加载」该库时才按当前可见集合重生本池。
 *
 * 继续观看信号：**仅使用当前未被屏蔽库的继续观看**（用户要求「存在观看记录时不含被本地屏蔽内容」）。
 *
 * 排列策略：
 * - **有有效继续观看**：**完全由继续观看推算**。按近期衰减 `w=1/(1+i)` 累积题材权重 `genreWeight`
 *   与库亲和权重 `libraryWeight`，候选按亲和度
 *   `score = Σ命中题材权重 + [RecommendationLibraryAffinityFactor]×归属库权重` 排序。
 *   **聚焦候选优先**——继续观看所属媒体库分类中、命中任一在看 `genres`/`tags` 的条目按亲和度排序在前，
 *   其后接其他候选按亲和度排序继续补齐（聚焦项不重复入选），无需端点打底。
 * - **无有效继续观看**：从候选池中**伪随机精选**（确定性 Fisher-Yates，见 [pseudoRandomDraft]）。
 *
 * 返回**完整定稿池**（不截断）；由调用方 [LibraryStateHolder.buildContentState] 按可见集合过滤后
 * `take(RecommendationMaxPages)`。候选数本就不足时有多少给多少（极端场景，不重复填充、不伪造）。
 */
internal fun buildLibraryRecommendationDraft(input: LibraryRecommendationInput): List<RecommendationDraftEntry> {
    // 只做顶层浅拷贝，避免把 Holder 的可变集合 alias 到本函数局部。当前调用点全在同步上下文、
    // 消费前无挂起，故已足够；这不是深不可变，也不保证未来异步安全——若后台化须先在 Holder 上下文
    // 捕获完整输入快照再跨 dispatcher（见 [LibraryRecommendationInput] KDoc）。
    val sections = input.sections.toList()
    val watchHistory = input.watchHistory.toList()
    val preference = input.preference
    val knownLibraryIds = input.knownLibraryIds.toSet()
    val attribution = input.attribution.toMap()

    val visibleIds = preference.entries
        .filter { it.visible }
        .mapTo(mutableSetOf()) { it.libraryId }

    // 口味信号只采信当前可见库的继续观看（屏蔽库内的在看不参与推算）。
    val effectiveWatchHistory = watchHistory.filter { item ->
        isItemVisibleFor(item, visibleIds, knownLibraryIds, attribution)
    }

    // 排除已在继续观看中的条目（按 ref / 剧集按 seriesRef），避免推荐区与继续观看行重复。
    // 这里用完整 watchHistory：即使在看项属于被屏蔽库，也不应出现在推荐区造成重复感。
    val watchingRefs: Set<MediaId> = watchHistory.mapNotNullTo(mutableSetOf()) { item ->
        when (item.type) {
            MediaType.Episode -> item.seriesRef?.mediaId
            else -> item.ref.mediaId
        }
    }
    // 全量候选：全部分区全部条目（含被屏蔽库；已 Movie/Series、CreatedAt 降序），按 ref 去重、剔除正在继续观看项。
    // sourceLibraryId = 分区顶层库 id，是后续屏蔽过滤的权威键。
    val candidates = buildList {
        val seen = mutableSetOf<MediaId>()
        for (section in sections) {
            val sourceLibraryId = section.library.id
            for (item in section.items) {
                val id = item.ref.mediaId
                if (id in watchingRefs) continue
                if (seen.add(id)) {
                    add(RecommendationDraftEntry(item = item, sourceLibraryId = sourceLibraryId))
                }
            }
        }
    }
    if (candidates.isEmpty()) return emptyList()

    if (effectiveWatchHistory.isEmpty()) {
        // 无有效继续观看 → 伪随机精选（确定性洗牌，见 [pseudoRandomDraft]）。
        return pseudoRandomDraft(candidates)
    }

    // 有有效继续观看 → 完全由继续观看推算：亲和度排序，聚焦候选优先。
    // 题材权重 + 库亲和权重，按列表顺序近期衰减（越近期权重越大）。
    val genreWeight = mutableMapOf<String, Double>()
    val libraryWeight = mutableMapOf<LibraryId, Double>()
    effectiveWatchHistory.forEachIndexed { index, item ->
        val w = 1.0 / (1.0 + index) // 近期衰减权重（排序权重，非硬阈值），越靠前越近期、权重越大
        for (genre in item.genres) {
            genreWeight[genre] = (genreWeight[genre] ?: 0.0) + w
        }
        resolvedLibraryIdFor(item, knownLibraryIds, attribution)?.let { libId ->
            libraryWeight[libId] = (libraryWeight[libId] ?: 0.0) + w
        }
    }
    // 聚焦候选 = 继续观看所属媒体库分类条目中、命中任一在看 genres/tags 者。
    // 库判定用 sourceLibraryId（分区权威），不用 item.libraryId。
    val watchingLibs = effectiveWatchHistory.mapNotNullTo(mutableSetOf()) {
        resolvedLibraryIdFor(it, knownLibraryIds, attribution)
    }
    val watchingSignals = effectiveWatchHistory.flatMapTo(mutableSetOf()) { it.genres + it.tags }
    val hasSignal = genreWeight.isNotEmpty() || libraryWeight.isNotEmpty()
    if (!hasSignal) {
        // 有继续观看但无题材且归属未解析（无口味信号）→ 退化为亲和度全量排序（等价于按 communityRating/原序兜底）。
        return rankByAffinity(candidates, genreWeight, libraryWeight)
    }
    val focused = candidates.filter { entry ->
        entry.sourceLibraryId in watchingLibs &&
            ((entry.item.genres + entry.item.tags).any { it in watchingSignals })
    }
    if (focused.isEmpty()) return rankByAffinity(candidates, genreWeight, libraryWeight)
    val focusedRank = rankByAffinity(focused, genreWeight, libraryWeight)
    val focusedIds = focusedRank.mapTo(mutableSetOf()) { it.item.ref.mediaId }
    val remaining = candidates.filter { it.item.ref.mediaId !in focusedIds }
    return focusedRank + rankByAffinity(remaining, genreWeight, libraryWeight)
}

/**
 * 确定性伪随机洗牌生成定稿池（无继续观看时使用）。以 `MediaId.value` 的稳定 String hashCode 为种子，
 * 对候选集做 Fisher-Yates 洗牌：同一候选集合结果在多次加载间稳定（不每次可见就变）且可单测复现；
 * 不依赖 `Math.random` / 平台时间等不可控、不可复现的随机源。
 */
private fun pseudoRandomDraft(candidates: List<RecommendationDraftEntry>): List<RecommendationDraftEntry> {
    if (candidates.size <= 1) return candidates
    val list = candidates.toMutableList()
    // 种子由候选集各 MediaId 值聚合而成，保证「同一集合 → 同一序列」，而集合变化时序列也随之改变。
    var seed = 0L
    for (entry in list) {
        seed = seed * 31L + entry.item.ref.mediaId.value.hashCode()
    }
    for (i in list.lastIndex downTo 1) {
        // xorshift 风格从 seed 推进，避免引入平台随机；i+1 保证取模后落到 [0, i]。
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

/**
 * 亲和度排序的中间项：把候选、原始索引与**一次性算好的** score 绑在一起。
 *
 * 存在的唯一理由：旧比较器把 `score` 放在 `sortedWith` 的 comparator 里，每次比较都重算两遍，
 * 实际扫描题材 `O(N log N × G)`。改为先 `mapIndexed` 逐项算一次 score（`O(NG)`），再按 score 排序。
 *
 * 仅 [rankByAffinity] 内部使用，无测试/API 用途，故为文件私有。
 */
private data class RankedRecommendation(
    val entry: RecommendationDraftEntry,
    val index: Int,
    val score: Double,
)

/**
 * 亲和度打分排序：score = Σ 命中题材权重 + 库亲和系数 × 归属库权重。
 * 排序 score 降序 → communityRating 降序 → 保持候选原序（分区 CreatedAt 降序）稳定兜底。
 * 库亲和用 [RecommendationDraftEntry.sourceLibraryId]（分区权威），不用 item.libraryId。
 *
 * 顶层 internal：真实生产排名（[buildLibraryRecommendationDraft]）与公式单测共用同一条路径。
 *
 * ## 唯一优化：每候选只评分一次
 *
 * 旧实现把 `score` 放在 comparator 内（`compareByDescending { score(it.value) }`），一次完整排序会
 * 触发 `O(N log N)` 次比较、每次重算两侧 score，题材扫描量放大到 `O(N log N × G)`。现改为
 * `mapIndexed` 预计算 `(entry, index, score)` 后排序：每候选恰好评分一次（`O(NG)`）。
 *
 * 比较语义**逐项保留**，故序列不变：score 降序 → communityRating 降序（缺失 = `NEGATIVE_INFINITY`）
 * → 原索引升序。Double 求和次序（`genres` 迭代序 + 库亲和项）也未改动，含可构造的 NaN/Infinity 评分。
 * 由于聚焦/其余候选互斥，对同一次完整亲和排名每个候选至多被评分一次。
 */
internal fun rankByAffinity(
    candidates: List<RecommendationDraftEntry>,
    genreWeight: Map<String, Double>,
    libraryWeight: Map<LibraryId, Double>,
): List<RecommendationDraftEntry> {
    fun score(entry: RecommendationDraftEntry): Double {
        val genreScore = entry.item.genres.sumOf { genreWeight[it] ?: 0.0 }
        val libScore = libraryWeight[entry.sourceLibraryId] ?: 0.0
        return genreScore + RecommendationLibraryAffinityFactor * libScore
    }
    return candidates.mapIndexed { index, entry ->
        RankedRecommendation(entry = entry, index = index, score = score(entry))
    }.sortedWith(
        compareByDescending<RankedRecommendation> { it.score }
            .thenByDescending { it.entry.item.communityRating ?: Double.NEGATIVE_INFINITY }
            .thenBy { it.index },
    ).map { it.entry }
}

/**
 * 条目是否在可见集合内（ADR-0035，推荐与继续观看共用）：
 * 经 [resolvedLibraryIdFor] 取得顶层库归属；解析不出（无 seriesRef / 未命中归属）-> 保留（不误伤）。
 */
internal fun isItemVisibleFor(
    item: MediaItem,
    visibleIds: Set<LibraryId>,
    knownLibraryIds: Set<LibraryId>,
    attribution: Map<MediaId, LibraryId>,
): Boolean {
    val libraryId = resolvedLibraryIdFor(item, knownLibraryIds, attribution) ?: return true
    return libraryId in visibleIds
}

/**
 * 解析条目所属顶层库 id（ADR-0035）：
 * - 剧集：经 seriesId -> 顶层库归属映射（[attribution]）判定；无 seriesRef 或未解析 -> null。
 * - 其他（电影/剧集顶层项）：自身 libraryId 若是已知顶层库则直接采信；否则查归属映射；仍无 -> null。
 */
internal fun resolvedLibraryIdFor(
    item: MediaItem,
    knownLibraryIds: Set<LibraryId>,
    attribution: Map<MediaId, LibraryId>,
): LibraryId? =
    when (item.type) {
        MediaType.Episode -> {
            val seriesId = item.seriesRef?.mediaId ?: return null
            attribution[seriesId]
        }
        else -> {
            val own = item.libraryId
            if (own != null && own in knownLibraryIds) own else attribution[item.ref.mediaId]
        }
    }
