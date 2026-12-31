package me.paxton.yanamix.domain.settings

data class AppDisplayLanguageOption(
    val language: AppDisplayLanguage,
    val label: String,
)

enum class AppDisplayLanguage(
    val tag: String,
) {
    SimplifiedChinese("zh-Hans"),
    TraditionalChinese("zh-Hant"),
    English("en"),
    Japanese("ja"),
    Korean("ko"),
    French("fr"),
    German("de"),
    Spanish("es"),
    Portuguese("pt"),
    Russian("ru"),
    Italian("it"),
    ;

    companion object {
        val DefaultFallback: AppDisplayLanguage = English

        fun fromTag(tag: String?): AppDisplayLanguage? {
            if (tag.isNullOrBlank()) return null
            val normalized = tag.trim().replace('_', '-')
            return entries.firstOrNull { it.tag.equals(normalized, ignoreCase = true) }
        }

        /**
         * Maps a BCP-47 system language tag (for example `zh-CN`, `zh-Hant-TW`, `en-US`, `pt-BR`)
         * to the closest supported [AppDisplayLanguage], falling back deterministically to [fallback].
         */
        fun resolveFromLanguageTag(
            tag: String?,
            fallback: AppDisplayLanguage = DefaultFallback,
        ): AppDisplayLanguage {
            if (tag.isNullOrBlank()) return fallback
            val normalized = tag.trim().replace('_', '-')
            fromTag(normalized)?.let { return it }

            val subtags = normalized.split('-').filter { it.isNotBlank() }
            val primary = subtags.firstOrNull()?.lowercase() ?: return fallback
            val secondarySubtags = subtags.drop(1).map { it.lowercase() }

            return when (primary) {
                "zh" -> when {
                    secondarySubtags.any { it == "hant" || it == "tw" || it == "hk" || it == "mo" } -> TraditionalChinese
                    else -> SimplifiedChinese
                }
                "en" -> English
                "ja" -> Japanese
                "ko" -> Korean
                "fr" -> French
                "de" -> German
                "es" -> Spanish
                "pt" -> Portuguese
                "ru" -> Russian
                "it" -> Italian
                else -> fallback
            }
        }
    }
}

object AppLanguageSettings {
    val lockedDisplayLanguage: AppDisplayLanguage = AppDisplayLanguage.SimplifiedChinese

    val commonDisplayLanguageOptions: List<AppDisplayLanguageOption> = listOf(
        AppDisplayLanguageOption(AppDisplayLanguage.SimplifiedChinese, "简体中文"),
        AppDisplayLanguageOption(AppDisplayLanguage.TraditionalChinese, "繁体中文"),
        AppDisplayLanguageOption(AppDisplayLanguage.English, "English"),
        AppDisplayLanguageOption(AppDisplayLanguage.Japanese, "日本語"),
        AppDisplayLanguageOption(AppDisplayLanguage.Korean, "한국어"),
        AppDisplayLanguageOption(AppDisplayLanguage.French, "Français"),
        AppDisplayLanguageOption(AppDisplayLanguage.German, "Deutsch"),
        AppDisplayLanguageOption(AppDisplayLanguage.Spanish, "Español"),
        AppDisplayLanguageOption(AppDisplayLanguage.Portuguese, "Português"),
        AppDisplayLanguageOption(AppDisplayLanguage.Russian, "Русский"),
        AppDisplayLanguageOption(AppDisplayLanguage.Italian, "Italiano"),
    )
}
