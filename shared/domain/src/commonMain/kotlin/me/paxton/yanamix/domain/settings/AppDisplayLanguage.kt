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
