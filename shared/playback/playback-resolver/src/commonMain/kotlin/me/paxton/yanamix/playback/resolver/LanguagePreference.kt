package me.paxton.yanamix.playback.resolver

fun String?.matchesLanguagePreference(preferred: String?): Boolean = languagePreferenceRank(preferred) != null

/**
 * 轨道语言与偏好的接近程度：null＝不命中；数值越小越接近。调用方在命中的轨道里取最小值（同值保持轨道顺序）。
 *
 * 同一语言族（别名集合有交集）内再按书写脚本分三档：
 * - [EXACT]：双方脚本相同，或双方都不带脚本（chi/zho/zh、eng/en 等）；
 * - [SCRIPT_UNSPECIFIED]：只有一方带脚本（偏好 zh-Hans 对轨道 chi）；
 * - [OTHER_SCRIPT]：简繁互配。仍算命中，保证修复前能命中的轨道不会变成不命中，只是排在最后。
 *
 * 修复前只有「命中/不命中」：简繁两个别名集合都含 zh/zho/chi/cmn，偏好 zh-Hans 会选中排在前面的 zh-Hant 轨。
 */
fun String?.languagePreferenceRank(preferred: String?): Int? {
    if (this == null || preferred == null) return null
    val current = normalizedLanguage(this) ?: return null
    val target = normalizedLanguage(preferred) ?: return null
    if (current.codes.none { it in target.codes }) return null
    return when {
        current.script == target.script -> EXACT
        current.script == null || target.script == null -> SCRIPT_UNSPECIFIED
        else -> OTHER_SCRIPT
    }
}

private const val EXACT = 0
private const val SCRIPT_UNSPECIFIED = 1
private const val OTHER_SCRIPT = 2

private class NormalizedLanguage(val codes: Set<String>, val script: String?)

private fun normalizedLanguage(language: String): NormalizedLanguage? {
    val normalized = language.trim().lowercase().replace('_', '-')
    val base = normalized.substringBefore('-')
    if (base.isBlank()) return null
    val codes = languageAliases[normalized] ?: languageAliases[base] ?: setOf(normalized, base)
    // 表外的带脚本子标签（如 zh-hans-cn）按 BCP 47 脚本子标签识别。
    val script = languageScripts[normalized]
        ?: normalized.split('-').drop(1).firstOrNull { it == "hans" || it == "hant" }
    return NormalizedLanguage(codes, script)
}

/**
 * 中文标签的书写脚本。只收录别名表已认识的地区/脚本标签；不在表中的标签视为未指明脚本。
 * 地区到脚本沿用别名表已有的归类（zh-cn/zh-sg→简体，zh-tw/zh-hk/zh-mo→繁体）。
 */
private val languageScripts: Map<String, String> = mapOf(
    "zh-cn" to "hans",
    "zh-sg" to "hans",
    "zh-hans" to "hans",
    "cmn-hans" to "hans",
    "chs" to "hans",
    "zh-tw" to "hant",
    "zh-hk" to "hant",
    "zh-mo" to "hant",
    "zh-hant" to "hant",
    "cmn-hant" to "hant",
    "cht" to "hant",
)

private val languageAliases: Map<String, Set<String>> = mapOf(
    "zh" to setOf("zh", "zho", "chi", "cmn", "zh-hans", "zh-hant"),
    "zh-cn" to setOf("zh", "zho", "chi", "cmn", "zh-hans"),
    "zh-sg" to setOf("zh", "zho", "chi", "cmn", "zh-hans"),
    "zh-hans" to setOf("zh", "zho", "chi", "cmn", "zh-hans"),
    "cmn-hans" to setOf("zh", "zho", "chi", "cmn", "zh-hans"),
    "chs" to setOf("zh", "zho", "chi", "cmn", "zh-hans"),
    "zh-tw" to setOf("zh", "zho", "chi", "cmn", "zh-hant"),
    "zh-hk" to setOf("zh", "zho", "chi", "cmn", "zh-hant"),
    "zh-mo" to setOf("zh", "zho", "chi", "cmn", "zh-hant"),
    "zh-hant" to setOf("zh", "zho", "chi", "cmn", "zh-hant"),
    "cmn-hant" to setOf("zh", "zho", "chi", "cmn", "zh-hant"),
    "cht" to setOf("zh", "zho", "chi", "cmn", "zh-hant"),
    "zho" to setOf("zh", "zho", "chi", "cmn", "zh-hans", "zh-hant"),
    "chi" to setOf("zh", "zho", "chi", "cmn", "zh-hans", "zh-hant"),
    "cmn" to setOf("zh", "zho", "chi", "cmn", "zh-hans", "zh-hant"),
    "en" to setOf("en", "eng"),
    "eng" to setOf("en", "eng"),
    "ja" to setOf("ja", "jpn", "jp"),
    "jpn" to setOf("ja", "jpn", "jp"),
    "jp" to setOf("ja", "jpn", "jp"),
    "ko" to setOf("ko", "kor"),
    "kor" to setOf("ko", "kor"),
    "fr" to setOf("fr", "fra", "fre"),
    "fra" to setOf("fr", "fra", "fre"),
    "fre" to setOf("fr", "fra", "fre"),
    "de" to setOf("de", "deu", "ger"),
    "deu" to setOf("de", "deu", "ger"),
    "ger" to setOf("de", "deu", "ger"),
    "es" to setOf("es", "spa"),
    "spa" to setOf("es", "spa"),
    "pt" to setOf("pt", "por"),
    "por" to setOf("pt", "por"),
    "ru" to setOf("ru", "rus"),
    "rus" to setOf("ru", "rus"),
    "it" to setOf("it", "ita"),
    "ita" to setOf("it", "ita"),
)
