package me.paxton.yanamix.domain.settings

data class AppDisplayLanguageOption(
    val language: AppDisplayLanguage,
    val label: String,
)

enum class AppDisplayLanguage(
    val tag: String,
    val languageCode: String,
    val regionCode: String = "",
) {
    SimplifiedChinese("zh-Hans", "zh", "CN"),
    TraditionalChinese("zh-Hant", "zh", "TW"),
    English("en", "en"),
    Japanese("ja", "ja"),
    Korean("ko", "ko"),
    French("fr", "fr"),
    German("de", "de"),
    Spanish("es", "es"),
    Portuguese("pt", "pt"),
    Russian("ru", "ru"),
    Italian("it", "it"),
    ;

    companion object {
        fun fromTag(tag: String?): AppDisplayLanguage =
            entries.firstOrNull { it.tag.equals(tag, ignoreCase = true) }
                ?: SimplifiedChinese
    }
}

object AppLanguageSettings {
    val defaultDisplayLanguage: AppDisplayLanguage = AppDisplayLanguage.SimplifiedChinese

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
