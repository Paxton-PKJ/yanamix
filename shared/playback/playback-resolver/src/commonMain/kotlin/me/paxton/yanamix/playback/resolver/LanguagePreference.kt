package me.paxton.yanamix.playback.resolver

fun String?.matchesLanguagePreference(preferred: String?): Boolean {
    if (this == null || preferred == null) return false
    val current = normalizedLanguageCodes(this)
    val preferredCodes = normalizedLanguageCodes(preferred)
    return current.any { it in preferredCodes }
}

private fun normalizedLanguageCodes(language: String): Set<String> {
    val normalized = language.trim().lowercase().replace('_', '-')
    val base = normalized.substringBefore('-')
    if (base.isBlank()) return emptySet()
    return languageAliases[normalized] ?: languageAliases[base] ?: setOf(normalized, base)
}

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
