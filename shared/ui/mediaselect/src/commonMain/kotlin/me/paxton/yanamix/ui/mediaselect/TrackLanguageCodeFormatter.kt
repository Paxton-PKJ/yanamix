package me.paxton.yanamix.ui.mediaselect

internal fun trackLanguageCodeSummary(
    language: String?,
    displayText: String?,
): String? {
    val codes = linkedSetOf<String>()
    language?.normalizedLanguageCode()?.let { codes += it }

    val text = displayText?.lowercase().orEmpty()
    when {
        text.hasTraditionalChineseSignal() -> codes += "zh-Hant"
        text.hasSimplifiedChineseSignal() -> codes += "zh-Hans"
        language.hasChineseSignal() || text.hasGenericChineseSignal() -> {
            if (codes.none { it.isChineseCode() }) codes += "zh-Hans"
        }
    }
    if (language.hasLanguageEnglishSignal() || text.hasTextEnglishSignal()) codes += "eng"

    return codes
        .normalizeChineseCodes()
        .takeIf { it.isNotEmpty() }
        ?.joinToString(" / ")
}

internal fun subtitleLanguageCodeSummary(
    language: String?,
    displayName: String?,
): String? = trackLanguageCodeSummary(language, displayName)

private fun String.normalizedLanguageCode(): String? {
    val normalized = trim().lowercase().replace('_', '-')
    if (normalized.isBlank()) return null
    return when (normalized) {
        "zh", "zho", "chi", "cmn" -> "zh"
        "chs", "zh-cn", "zh-sg", "zh-hans", "cmn-hans" -> "zh-Hans"
        "cht", "zh-tw", "zh-hk", "zh-mo", "zh-hant", "cmn-hant" -> "zh-Hant"
        "en" -> "eng"
        "ja", "jp" -> "jpn"
        "ko" -> "kor"
        "fr" -> "fra"
        "de" -> "deu"
        "es" -> "spa"
        "pt" -> "por"
        "ru" -> "rus"
        "it" -> "ita"
        else -> normalized
    }
}

private fun LinkedHashSet<String>.normalizeChineseCodes(): List<String> {
    val hasScriptedChinese = any { it == "zh-Hans" || it == "zh-Hant" }
    return filterNot { hasScriptedChinese && it == "zh" }
        .map { if (it == "zh") "zh-Hans" else it }
}

private fun String?.hasChineseSignal(): Boolean {
    val value = this?.lowercase().orEmpty()
    return value.normalizedLanguageCode()?.isChineseCode() == true || value.hasGenericChineseSignal()
}

private fun String?.hasLanguageEnglishSignal(): Boolean {
    val value = this?.lowercase().orEmpty()
    return value.normalizedLanguageCode() == "eng" || value.hasTextEnglishSignal()
}

private fun String.isChineseCode(): Boolean = this == "zh" || this == "zh-Hans" || this == "zh-Hant"

private fun String.hasSimplifiedChineseSignal(): Boolean =
    simplifiedChineseNameSignals.any { it in this }

private fun String.hasTraditionalChineseSignal(): Boolean =
    traditionalChineseNameSignals.any { it in this }

private fun String.hasGenericChineseSignal(): Boolean =
    genericChineseNameSignals.any { it in this } || hasSimplifiedChineseSignal() || hasTraditionalChineseSignal()

private fun String.hasTextEnglishSignal(): Boolean =
    englishNameSignals.any { it in this }

private val simplifiedChineseNameSignals = listOf(
    "zh-hans",
    "chs",
    "simplified",
    "简体",
    "簡體",
    "简中",
    "簡中",
    "简英",
    "簡英",
)

private val traditionalChineseNameSignals = listOf(
    "zh-hant",
    "cht",
    "traditional",
    "繁体",
    "繁體",
    "繁中",
    "繁英",
)

private val genericChineseNameSignals = listOf(
    "chinese",
    "中文",
    "中字",
    "中英",
)

private val englishNameSignals = listOf(
    "english",
    " eng",
    "[eng]",
    "(eng)",
    ".eng",
    "_eng",
    "-eng",
    "英文",
    "英字",
    "中英",
    "简英",
    "簡英",
    "繁英",
)
