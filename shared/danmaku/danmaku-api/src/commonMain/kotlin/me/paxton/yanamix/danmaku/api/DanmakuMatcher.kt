package me.paxton.yanamix.danmaku.api

import kotlin.math.max
import kotlin.math.min

/**
 * 弹幕番剧/集匹配打分。集中所有打分逻辑，让多个 provider（dandanplay 官方 + 兼容自部署源）共用
 * 同一套规则，避免各自实现导致选番发散。
 *
 * 打分维度（见 docs/stages/changes/danmaku-overlay-and-match-rework.md Q-A3 与 ADR-0033 §13）：
 * - 标题相似度：归一化后比较（剥离 `(年份)`/`【类型】`/`from 源`/季号后缀/标点空白）。
 * - 季号一致：从标题解析「第N季 / season N」得有效季号，回退到 query/candidate 的季字段。
 * - 集号精确一致：候选 [DanmakuMatch.episodeNumber] 与 query 集号相等。
 * - 年份一致：候选 [DanmakuMatch.animeYear]（provider 从 `(YYYY)` 解析）与 query 年份相等。
 *   年份是即时可得的结构化信号（无额外 fetch），可安全入分；相等=1.0、一方未知=0.5、不等=0.0。
 *
 * 不引入「时长接近度」维度：兼容源候选侧无逐集时长字段，加它只会是恒为中性的空权重（违反
 * 「禁止无依据的埋雷逻辑」）。query.duration 字段保留，待将来有候选时长来源时再启用。
 * 不把「弹幕数量」放进快速分：search 不返回逐集弹幕数，入分需搜索时逐候选 fetch，会重新引入
 * 手动选集切换卡顿（任务4）。数量改在 UI 层惰性二次排序，见 ADR-0033 §13。
 */
object DanmakuMatcher {

    // 权重（ADR-0033 §13）：标题主导定位「哪部番」，季/集定位「哪一季哪一集」，年份辅助区分同名
    // 不同年（如翻拍/不同制作）。标题完全相同但季/集/年均未知时综合分 = 0.45+0.2*0.5+0.2*0.5+0.15*0.5
    // = 0.725，仍高于 MATCH_ACCEPT_THRESHOLD(0.5)，不误伤「信息缺失的合理命中」。
    private const val TITLE_WEIGHT = 0.45
    private const val SEASON_WEIGHT = 0.2
    private const val EPISODE_WEIGHT = 0.2
    private const val YEAR_WEIGHT = 0.15

    /**
     * 对一个候选（番剧 + 集）综合打分 [0,1]。番剧层用标题 + 季号 + 年份定位「哪部」，集号定位「哪一集」。
     */
    fun scoreMatch(query: DanmakuSearchQuery, match: DanmakuMatch): Double {
        val candidateTitle = match.animeTitle ?: match.title
        val titleScore = titleSimilarity(query.title, candidateTitle)

        val querySeason = effectiveSeason(query.title, query.season)
        val candidateSeason = parseSeasonFromTitle(candidateTitle)
        val seasonScore = when {
            querySeason == null || candidateSeason == null -> 0.5 // 一方未知：不奖不罚
            querySeason == candidateSeason -> 1.0
            else -> 0.0
        }

        val episodeScore = when {
            query.episode == null || match.episodeNumber == null -> 0.5
            query.episode == match.episodeNumber -> 1.0
            else -> 0.0
        }

        // 年份：query.year 来自播放媒体 series productionYear；match.animeYear 由 provider 从标题 (YYYY) 解析。
        val yearScore = when {
            query.year == null || match.animeYear == null -> 0.5
            query.year == match.animeYear -> 1.0
            else -> 0.0
        }

        return TITLE_WEIGHT * titleScore +
            SEASON_WEIGHT * seasonScore +
            EPISODE_WEIGHT * episodeScore +
            YEAR_WEIGHT * yearScore
    }

    /**
     * 仅按标题相似度打分，供手动选集列表排序（用户自行挑选，集号未知）。
     */
    fun score(query: DanmakuSearchQuery, candidate: DanmakuMatch): Double =
        titleSimilarity(query.title, candidate.animeTitle ?: candidate.title)

    fun titleSimilarity(a: String, b: String): Double {
        if (a.isBlank() || b.isBlank()) return 0.0
        if (a == b) return 1.0

        val normA = normalizeTitle(a)
        val normB = normalizeTitle(b)
        if (normA.isEmpty() || normB.isEmpty()) return 0.0
        if (normA == normB) return 1.0

        val distance = levenshteinDistance(normA, normB)
        val maxLen = max(normA.length, normB.length)
        return max(0.0, 1.0 - distance.toDouble() / maxLen)
    }

    /**
     * 归一化标题：小写、剥离括号修饰、`from 源`、季号后缀、标点与空白，让 "剑来 第二季(2025)【动漫】
     * from tencent" 与 "剑来" 归一到同一可比形式。季号信息单独由 [effectiveSeason] 提取，不靠标题。
     */
    fun normalizeTitle(raw: String): String {
        var s = raw.lowercase()
        s = BRACKET_REGEX.replace(s, " ")
        s = FROM_SOURCE_REGEX.replace(s, " ")
        s = SEASON_TOKEN_REGEX.replace(s, " ")
        s = NON_WORD_REGEX.replace(s, "")
        return s.trim()
    }

    /**
     * 有效季号：优先解析标题中的「第N季 / season N」，否则回退到显式季字段。无任何信息返回 null。
     */
    internal fun effectiveSeason(title: String, explicitSeason: Int?): Int? =
        parseSeasonFromTitle(title) ?: explicitSeason

    internal fun parseSeasonFromTitle(title: String): Int? {
        val lower = title.lowercase()
        CHINESE_SEASON_REGEX.find(title)?.let { m ->
            parseChineseOrArabicNumber(m.groupValues[1])?.let { return it }
        }
        SEASON_WORD_REGEX.find(lower)?.let { m ->
            m.groupValues[1].toIntOrNull()?.let { return it }
        }
        return null
    }

    /**
     * 从标题的 `(YYYY)` 括号中解析首播年份。animeTitle 常带 `(2025)` 修饰（[normalizeTitle] 会剥离
     * 括号，此处先于剥离取用）。兼容 ASCII `()` 与全角 `（）`。仅接受 plausible 年份范围，过滤
     * 非年份的 4 位括号数字（如版本号 `(1024)` / 集 `(0123)`），避免污染 yearScore。无 `(YYYY)` 返回
     * null（打分取中性分）。public 供其它模块的 provider 调用以统一解析口径。
     */
    fun parseYearFromTitle(title: String): Int? {
        YEAR_REGEX.find(title)?.let { m ->
            val year = m.groupValues[1].toIntOrNull()
            if (year != null && year in MIN_PLAUSIBLE_YEAR..MAX_PLAUSIBLE_YEAR) return year
        }
        return null
    }

    internal fun parseChineseOrArabicNumber(token: String): Int? {
        token.toIntOrNull()?.let { return it }
        var total = 0
        var current = 0
        var sawDigit = false
        for (ch in token) {
            val digit = CHINESE_DIGITS[ch]
            when {
                ch == '十' -> {
                    current = if (current == 0) 1 else current
                    total += current * 10
                    current = 0
                    sawDigit = true
                }
                digit != null -> {
                    current = digit
                    sawDigit = true
                }
                else -> return null
            }
        }
        total += current
        return if (sawDigit) total else null
    }

    internal fun levenshteinDistance(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        if (m == 0) return n
        if (n == 0) return m

        val prev = IntArray(n + 1) { it }
        val curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            prev.indices.forEach { prev[it] = curr[it] }
        }
        return curr[n]
    }

    private val BRACKET_REGEX = Regex("""[【\[(（][^】\])）]*[】\])）]""")
    private val FROM_SOURCE_REGEX = Regex("""from\s+\S+""")
    private val SEASON_TOKEN_REGEX = Regex(
        """第[0-9零一二三四五六七八九十百两]+[季期]|season\s*\d+|\bs\d+\b|\d+(?:st|nd|rd|th)\s+season""",
    )
    private val NON_WORD_REGEX = Regex("""[\s\p{Punct}·、，。！？：；「」『』～]+""")
    private val CHINESE_SEASON_REGEX = Regex("""第([0-9零一二三四五六七八九十百两]+)[季期]""")
    private val SEASON_WORD_REGEX = Regex("""season\s*(\d+)|\b(\d+)(?:st|nd|rd|th)\s+season""")
    private val CHINESE_DIGITS: Map<Char, Int> = mapOf(
        '零' to 0, '一' to 1, '两' to 2, '二' to 2, '三' to 3, '四' to 4,
        '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9,
    )

    // 年份解析的合理上下界（首播年份 plausible 范围），用于过滤 `(YYYY)` 中非年份的 4 位数字
    // （如版本号/编号 `(1024)`），避免把非年份当年份污染 yearScore。仅对解析结果做有效性过滤，
    // 不是内容截断，不影响任何正常成功路径。
    private const val MIN_PLAUSIBLE_YEAR = 1900
    private const val MAX_PLAUSIBLE_YEAR = 2100
    private val YEAR_REGEX = Regex("""[（(](\d{4})[)）]""")
}
