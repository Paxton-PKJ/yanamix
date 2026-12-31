package me.paxton.yanamix.ui.mediaselect

/**
 * 版本选择器用来匹配文件名的结构化媒体信息。
 *
 * 只使用调用方已经从 Emby / domain 拿到的字段，不在清洗器里重新猜测文件名语义。
 * [mediaTitle] 对剧集应是作品名（SeriesName），对电影应是影片名（Name）；
 * 不要把可能与版本信息撞车的 Episode 标题填进来。
 */
data class MediaVersionNameContext(
    val mediaTitle: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val isEpisode: Boolean = false,
)

/**
 * 从 [MediaSourceInfo.path] 取出原始文件名并去掉已知容器扩展名。
 * 路径缺失或只剩分隔符时返回 null，由调用方回退到其它展示字段。
 */
fun originalFileNameFromPath(path: String?): String? {
    if (path.isNullOrBlank()) return null
    val lastSegment = path.substringAfterLast('/').substringAfterLast('\\').trim()
    if (lastSegment.isEmpty()) return null
    return stripKnownContainerExtension(lastSegment).takeIf { it.isNotBlank() }
}

/**
 * 对单个原始文件名做减法清洗：只删除高置信度的媒体名 / 季集 / 清晰度。
 * 结果为空或只剩分隔符时返回去扩展名后的原始文件名，不把版本变成无法辨认的空串。
 */
fun cleanVersionFileName(
    originalFileName: String,
    context: MediaVersionNameContext,
    stripResolution: Boolean = true,
): String {
    val compiled = compileVersionNameContext(context)
    val withoutExtension = stripKnownContainerExtension(originalFileName)
    val preResolution = compiled.stripCommonTokens(withoutExtension)
    return finalizeVersionName(preResolution, withoutExtension, stripResolution)
}

/**
 * 为一组版本生成可区分的 displayName。
 *
 * 优先用完整清洗结果；若多个版本洗成同一个名字，冲突项先退回「保留清晰度」的较弱清洗，
 * 仍冲突则用原始文件名；原始文件名仍撞车时用 source id，保证选择器里每条都能分开。
 */
fun resolveVersionDisplayNames(
    originalFileNamesById: Map<String, String?>,
    context: MediaVersionNameContext,
    fallbackById: Map<String, String> = emptyMap(),
): Map<String, String> = resolveVersionDisplayNamesInternal(
    originalFileNamesById = originalFileNamesById,
    context = context,
    fallbackById = fallbackById,
    onKeepResolutionComputed = null,
)

internal fun resolveVersionDisplayNamesInternal(
    originalFileNamesById: Map<String, String?>,
    context: MediaVersionNameContext,
    fallbackById: Map<String, String> = emptyMap(),
    onKeepResolutionComputed: ((String) -> Unit)? = null,
): Map<String, String> {
    if (originalFileNamesById.isEmpty()) return emptyMap()

    class Candidate(
        val id: String,
        val withoutExtension: String?,
        val preResolution: String?,
        val fullClean: String?,
        val fallback: String,
    ) {
        private var keepResolutionComputed = false
        private var cachedKeepResolution: String? = null

        fun keepResolution(): String? {
            if (!keepResolutionComputed) {
                if (preResolution != null && withoutExtension != null) {
                    onKeepResolutionComputed?.invoke(id)
                    cachedKeepResolution = finalizeVersionName(
                        preResolution = preResolution,
                        withoutExtension = withoutExtension,
                        stripResolution = false,
                    ).takeIf(::isMeaningfulVersionName)
                }
                keepResolutionComputed = true
            }
            return cachedKeepResolution
        }
    }

    val compiled = if (originalFileNamesById.values.any { it != null }) {
        compileVersionNameContext(context)
    } else {
        null
    }

    val candidates = originalFileNamesById.map { (id, original) ->
        val fallback = original?.takeIf { it.isNotBlank() } ?: fallbackById[id] ?: id
        val withoutExtension = original?.let(::stripKnownContainerExtension)
        val preResolution = withoutExtension?.let { compiled!!.stripCommonTokens(it) }
        val fullClean = if (preResolution != null && withoutExtension != null) {
            finalizeVersionName(
                preResolution = preResolution,
                withoutExtension = withoutExtension,
                stripResolution = true,
            ).takeIf(::isMeaningfulVersionName)
        } else {
            null
        }
        Candidate(
            id = id,
            withoutExtension = withoutExtension,
            preResolution = preResolution,
            fullClean = fullClean,
            fallback = fallback,
        )
    }
    val candidatesById = candidates.associateBy { it.id }

    val assigned = candidates.associate { candidate ->
        candidate.id to (candidate.fullClean ?: candidate.fallback)
    }.toMutableMap()

    fun ladder(candidate: Candidate): List<String> = listOfNotNull(
        candidate.fullClean,
        candidate.keepResolution(),
        candidate.fallback,
        candidate.id,
    ).distinct()

    // 阶梯最多四级（完整清洗 → 保留清晰度 → 原始文件名 → source id），每轮只向前走一级，不是重试上限。
    repeat(4) {
        val collidingIds = assigned.entries
            .groupBy({ it.value }, { it.key })
            .filter { it.value.size > 1 }
            .values
            .flatten()
        if (collidingIds.isEmpty()) return assigned
        for (id in collidingIds) {
            val candidate = candidatesById.getValue(id)
            val options = ladder(candidate)
            val current = assigned.getValue(id)
            val index = options.indexOf(current)
            assigned[id] = options.getOrElse(index + 1) { candidate.id }
        }
    }
    return assigned
}

internal fun isMeaningfulVersionName(value: String): Boolean {
    val stripped = value.replace(MEANINGLESS_CHARS, "")
    return stripped.isNotEmpty()
}

private fun finalizeVersionName(
    preResolution: String,
    withoutExtension: String,
    stripResolution: Boolean,
): String {
    val resolved = if (stripResolution) removeResolution(preResolution) else preResolution
    val tidied = tidySeparators(resolved)
    return if (isMeaningfulVersionName(tidied)) tidied else withoutExtension
}

private class CompiledVersionNameContext(
    private val mediaTitleRegex: Regex?,
    private val isNumericTitle: Boolean,
    private val seasonEpisodeComboPatterns: List<Regex>,
    private val seasonOnlyPatterns: List<Regex>,
    private val episodeStrongPatterns: List<Regex>,
    private val episodeBracketRegex: Regex?,
    private val episodeDashedRegex: Regex?,
    private val episodePaddedRegex: Regex?,
) {
    fun stripCommonTokens(withoutExtension: String): String {
        var current = withoutExtension
        current = removeSeasonEpisodeCombo(current)
        current = removeMediaTitle(current)
        current = removeSeasonOnly(current)
        current = removeEpisode(current)
        return current
    }

    private fun removeMediaTitle(input: String): String {
        val regex = mediaTitleRegex ?: return input
        if (!isNumericTitle) {
            return regex.replace(input, "")
        }
        return regex.replace(input) { match ->
            if (isHighConfidenceNumericTitleMatch(input, match)) "" else match.value
        }
    }

    private fun removeSeasonEpisodeCombo(input: String): String =
        seasonEpisodeComboPatterns.fold(input) { current, pattern -> pattern.replace(current, "") }

    private fun removeSeasonOnly(input: String): String =
        seasonOnlyPatterns.fold(input) { current, pattern -> pattern.replace(current, "") }

    private fun removeEpisode(input: String): String {
        if (episodeStrongPatterns.isEmpty()) return input
        var current = episodeStrongPatterns.fold(input) { value, pattern -> pattern.replace(value, "") }
        if (episodeBracketRegex != null) {
            current = episodeBracketRegex.replace(current, "")
        }
        if (episodeDashedRegex != null) {
            current = episodeDashedRegex.replace(current, "")
        }
        if (episodePaddedRegex != null) {
            val beforePadded = current
            current = episodePaddedRegex.replace(beforePadded) { match ->
                if (isPartOfDecimal(beforePadded, match)) match.value else ""
            }
        }
        return current
    }
}

private fun compileVersionNameContext(context: MediaVersionNameContext): CompiledVersionNameContext {
    val tokens = titleTokens(context.mediaTitle)
    val mediaTitleRegex = tokens?.let {
        val tokenPattern = it.joinToString(TITLE_SEPARATOR_CLASS) { token -> Regex.escape(token) }
        Regex("$NOT_LETTER_OR_DIGIT_BEHIND$tokenPattern$NOT_LETTER_OR_DIGIT_AHEAD", RegexOption.IGNORE_CASE)
    }
    val isNumericTitle = tokens != null && tokens.size == 1 && tokens[0].all { it.isDigit() }

    val season = context.seasonNumber
    val episode = context.episodeNumber

    val seasonEpisodeComboPatterns = if (context.isEpisode && season != null && episode != null && season >= 0 && episode >= 0) {
        val seasonAlt = season.toString()
        val episodeAlt = episode.toString()
        listOf(
            Regex(
                "$NOT_LETTER_OR_DIGIT_BEHIND" +
                    "S0*$seasonAlt(?!\\d)\\.?E0*$episodeAlt(?!\\d)" +
                    NOT_LETTER_OR_DIGIT_AHEAD,
                RegexOption.IGNORE_CASE,
            ),
            Regex(
                "$NOT_LETTER_OR_DIGIT_BEHIND" +
                    "$seasonAlt\\s*[xX]\\s*0*$episodeAlt(?!\\d)" +
                    NOT_LETTER_OR_DIGIT_AHEAD,
            ),
            Regex(
                "$NOT_LETTER_OR_DIGIT_BEHIND" +
                    "Season\\s*0*$seasonAlt\\s*Episode\\s*0*$episodeAlt(?!\\d)" +
                    NOT_LETTER_OR_DIGIT_AHEAD,
                RegexOption.IGNORE_CASE,
            ),
        )
    } else {
        emptyList()
    }

    val seasonOnlyPatterns = if (season != null && season >= 0) {
        val seasonAlt = season.toString()
        listOf(
            Regex(
                "$NOT_LETTER_OR_DIGIT_BEHIND" +
                    "S0*$seasonAlt(?!\\d)(?![Ee])" +
                    NOT_LETTER_OR_DIGIT_AHEAD,
                RegexOption.IGNORE_CASE,
            ),
            Regex(
                "$NOT_LETTER_OR_DIGIT_BEHIND" +
                    "Season\\s*0*$seasonAlt(?!\\d)" +
                    NOT_LETTER_OR_DIGIT_AHEAD,
                RegexOption.IGNORE_CASE,
            ),
        )
    } else {
        emptyList()
    }

    val episodeStrongPatterns: List<Regex>
    val episodeBracketRegex: Regex?
    val episodeDashedRegex: Regex?
    val episodePaddedRegex: Regex?
    if (context.isEpisode && episode != null && episode >= 0) {
        val episodeAlt = episode.toString()
        episodeStrongPatterns = listOf(
            Regex(
                "$NOT_LETTER_OR_DIGIT_BEHIND" +
                    "EP\\.?\\s*0*$episodeAlt(?!\\d)" +
                    NOT_LETTER_OR_DIGIT_AHEAD,
                RegexOption.IGNORE_CASE,
            ),
            Regex(
                "$NOT_LETTER_OR_DIGIT_BEHIND" +
                    "Episode[\\s._]*0*$episodeAlt(?!\\d)" +
                    NOT_LETTER_OR_DIGIT_AHEAD,
                RegexOption.IGNORE_CASE,
            ),
            Regex(
                "$NOT_LETTER_OR_DIGIT_BEHIND" +
                    "E\\.?0*$episodeAlt(?!\\d)" +
                    NOT_LETTER_OR_DIGIT_AHEAD,
                RegexOption.IGNORE_CASE,
            ),
            Regex("第\\s*0*$episodeAlt\\s*集"),
        )
        if (episode in RESOLUTION_HEIGHTS) {
            episodeBracketRegex = null
            episodeDashedRegex = null
            episodePaddedRegex = null
        } else {
            episodeBracketRegex = Regex("\\[0*$episodeAlt\\]|\\(0*$episodeAlt\\)")
            episodeDashedRegex = Regex("(?<=[\\s\\]!.,])-\\s*0*$episodeAlt(?![\\p{L}\\p{N}])")
            // 仅删除带前导零的裸集数（01），不删未补零的 1：后者太容易碰到音频声道、版本号。
            // 四位及以上数字的弱形式更像年份，需求明确不删年份，故不走这条弱规则。
            episodePaddedRegex = if (episodeAlt.length < 4) {
                Regex("$NOT_LETTER_OR_DIGIT_BEHIND" + "0+$episodeAlt" + NOT_LETTER_OR_DIGIT_AHEAD)
            } else {
                null
            }
        }
    } else {
        episodeStrongPatterns = emptyList()
        episodeBracketRegex = null
        episodeDashedRegex = null
        episodePaddedRegex = null
    }

    return CompiledVersionNameContext(
        mediaTitleRegex = mediaTitleRegex,
        isNumericTitle = isNumericTitle,
        seasonEpisodeComboPatterns = seasonEpisodeComboPatterns,
        seasonOnlyPatterns = seasonOnlyPatterns,
        episodeStrongPatterns = episodeStrongPatterns,
        episodeBracketRegex = episodeBracketRegex,
        episodeDashedRegex = episodeDashedRegex,
        episodePaddedRegex = episodePaddedRegex,
    )
}

private fun stripKnownContainerExtension(fileName: String): String {
    val dot = fileName.lastIndexOf('.')
    if (dot <= 0) return fileName
    val extension = fileName.substring(dot + 1).lowercase()
    return if (extension in KNOWN_CONTAINER_EXTENSIONS) fileName.substring(0, dot) else fileName
}

private fun titleTokens(title: String?): List<String>? {
    if (title.isNullOrBlank()) return null
    val tokens = title.trim().split(TITLE_SPLIT_REGEX).filter { it.isNotEmpty() }
    return tokens.takeIf { it.isNotEmpty() }
}

/**
 * 数字标题（如《86》）必须作为完整标题 token 出现，且不能是 `[86]` / `E86` / `EP86` 这种更像集数的形态。
 * 无法高置信度判断时保留，避免把文件名里任意 86 都删掉。
 */
private fun isHighConfidenceNumericTitleMatch(input: String, match: MatchResult): Boolean {
    val start = match.range.first
    val endInclusive = match.range.last
    val before = start.takeIf { it > 0 }?.let { input[it - 1] }
    val after = (endInclusive + 1).takeIf { it < input.length }?.let { input[it] }
    if (before == '[' && after == ']') return false
    if (before == '(' && after == ')') return false
    if (before != null && before.equals('E', ignoreCase = true)) return false
    if (start >= 2 && input.substring(start - 2, start).equals("EP", ignoreCase = true)) return false
    val precededOk = before == null || before in NUMERIC_TITLE_EDGES
    val followedOk = after == null || after in NUMERIC_TITLE_EDGES
    return precededOk && followedOk
}

private fun isPartOfDecimal(input: String, match: MatchResult): Boolean {
    val start = match.range.first
    val endInclusive = match.range.last
    val beforeDotDigit = start >= 2 && input[start - 1] == '.' && input[start - 2].isDigit()
    val afterDotDigit = endInclusive + 2 < input.length &&
        input[endInclusive + 1] == '.' &&
        input[endInclusive + 2].isDigit()
    return beforeDotDigit || afterDotDigit
}

private fun removeResolution(input: String): String {
    var current = TAGGED_RESOLUTION_REGEX.replace(input, "")
    current = DIMENSION_REGEX.replace(current) { match ->
        if (isVideoDimension(match.value)) "" else match.value
    }
    current = BARE_RESOLUTION_REGEX.replace(current) { match ->
        if (isPartOfDecimal(current, match)) match.value else ""
    }
    return current
}

private fun isVideoDimension(raw: String): Boolean {
    val parts = raw.lowercase().split('x', '×')
    if (parts.size != 2) return false
    val width = parts[0].filter { it.isDigit() }.toIntOrNull() ?: return false
    val height = parts[1].filter { it.isDigit() }.toIntOrNull() ?: return false
    return width in RESOLUTION_WIDTHS || height in RESOLUTION_HEIGHTS
}

internal fun tidySeparators(input: String): String {
    var current = input
    current = current.replace(TIDY_HORIZONTAL_SPACE_REGEX, " ")
    current = current.replace(TIDY_REPEATED_DOT_REGEX, ".")
    current = current.replace(TIDY_REPEATED_UNDERSCORE_REGEX, "_")
    current = current.replace(TIDY_SPACED_HYPHEN_REGEX, " ")
    current = current.replace(TIDY_BETWEEN_BRACKETS_REGEX, " ")
    current = current.replace(TIDY_BEFORE_CLOSE_BRACKET_REGEX, "]")
    current = current.replace(TIDY_AFTER_OPEN_BRACKET_REGEX, "[")
    current = current.replace(TIDY_BEFORE_CLOSE_PAREN_REGEX, ")")
    current = current.replace(TIDY_AFTER_OPEN_PAREN_REGEX, "(")
    current = current.replace("[]", "")
    current = current.replace("()", "")
    current = current.replace(TIDY_SPACE_BEFORE_CLOSING_REGEX, "$1")
    current = current.replace(TIDY_SPACE_AFTER_OPENING_REGEX, "$1")
    current = current.replace(TIDY_SPACE_BEFORE_DOT_REGEX, ".")
    current = current.replace(TIDY_SPACE_AFTER_DOT_REGEX, ".")
    current = current.replace(TIDY_LEADING_SEPARATORS_REGEX, "")
    current = current.replace(TIDY_TRAILING_SEPARATORS_REGEX, "")
    current = current.replace(TIDY_REPEATED_SPACE_REGEX, " ").trim()
    return current
}

private val TIDY_HORIZONTAL_SPACE_REGEX = Regex("[ \\t]+")
private val TIDY_REPEATED_DOT_REGEX = Regex("\\.{2,}")
private val TIDY_REPEATED_UNDERSCORE_REGEX = Regex("_{2,}")
private val TIDY_SPACED_HYPHEN_REGEX = Regex("\\s+-\\s+")
private val TIDY_BETWEEN_BRACKETS_REGEX = Regex("(?<=\\])\\s*[._\\-]+\\s*(?=\\[)")
private val TIDY_BEFORE_CLOSE_BRACKET_REGEX = Regex("[._\\-]+]")
private val TIDY_AFTER_OPEN_BRACKET_REGEX = Regex("\\[[._\\-]+")
private val TIDY_BEFORE_CLOSE_PAREN_REGEX = Regex("[._\\-]+\\)")
private val TIDY_AFTER_OPEN_PAREN_REGEX = Regex("\\([._\\-]+")
private val TIDY_SPACE_BEFORE_CLOSING_REGEX = Regex("\\s+([\\]\\)])")
private val TIDY_SPACE_AFTER_OPENING_REGEX = Regex("([\\[\\(])\\s+")
private val TIDY_SPACE_BEFORE_DOT_REGEX = Regex("\\s+\\.")
private val TIDY_SPACE_AFTER_DOT_REGEX = Regex("\\.\\s+")
private val TIDY_LEADING_SEPARATORS_REGEX = Regex("^[\\s._\\-]+")
private val TIDY_TRAILING_SEPARATORS_REGEX = Regex("[\\s._\\-]+$")
private val TIDY_REPEATED_SPACE_REGEX = Regex(" +")

private val TITLE_SPLIT_REGEX = Regex("""[\s._\-]+""")
private const val TITLE_SEPARATOR_CLASS = """[\s._\-]+"""
private const val NOT_LETTER_OR_DIGIT_BEHIND = """(?<![\p{L}\p{N}])"""
private const val NOT_LETTER_OR_DIGIT_AHEAD = """(?![\p{L}\p{N}])"""
private const val NUMERIC_TITLE_EDGES = "]} \t._-["

private val MEANINGLESS_CHARS = Regex("""[\s._\-\[\]()]+""")

private val KNOWN_CONTAINER_EXTENSIONS = setOf(
    "mkv", "mp4", "m4v", "avi", "mov", "wmv", "flv", "webm",
    "ts", "m2ts", "mts", "mpg", "mpeg", "iso", "rmvb", "rm",
    "asf", "ogm", "ogv", "vob",
)

private val RESOLUTION_HEIGHTS = setOf(360, 480, 576, 720, 800, 900, 1080, 1440, 1600, 2160, 4320)
private val RESOLUTION_WIDTHS = setOf(640, 720, 1280, 1920, 2560, 3840, 7680)

private val TAGGED_RESOLUTION_REGEX = Regex(
    "$NOT_LETTER_OR_DIGIT_BEHIND" +
        "(?:480p|576p|720p|900p|1080p|1440p|2160p|4320p|4k|8k|fhd|fullhd|full\\s*hd|uhd)" +
        NOT_LETTER_OR_DIGIT_AHEAD,
    RegexOption.IGNORE_CASE,
)

private val DIMENSION_REGEX = Regex(
    """$NOT_LETTER_OR_DIGIT_BEHIND\d{3,4}\s*[xX×]\s*\d{3,4}$NOT_LETTER_OR_DIGIT_AHEAD""",
)

private val BARE_RESOLUTION_REGEX = Regex(
    """$NOT_LETTER_OR_DIGIT_BEHIND(?:480|576|720|900|1080|1440|2160|4320)$NOT_LETTER_OR_DIGIT_AHEAD""",
)
