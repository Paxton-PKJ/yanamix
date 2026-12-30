package me.paxton.yanamix.domain.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

sealed interface AppDisplayLanguageSelection {
    data object SystemDefault : AppDisplayLanguageSelection
    data class Explicit(val language: AppDisplayLanguage) : AppDisplayLanguageSelection

    fun toStorageValue(): String = when (this) {
        SystemDefault -> SystemDefaultStorageValue
        is Explicit -> language.tag
    }

    companion object {
        const val SystemDefaultStorageValue: String = "system"

        fun fromStorageValue(raw: String?): AppDisplayLanguageSelection {
            if (raw.isNullOrBlank() || raw.equals(SystemDefaultStorageValue, ignoreCase = true)) {
                return SystemDefault
            }
            val match = AppDisplayLanguage.fromTag(raw) ?: return SystemDefault
            return Explicit(match)
        }
    }
}

object AppLanguageSettings {
    private val _currentDisplayLanguage = MutableStateFlow(AppDisplayLanguage.SimplifiedChinese)

    /**
     * Reactive active display language for non-Composable layers (e.g. `shared/data` and state holders).
     * Updated by `SettingsRepository` whenever persisted preferences hydrate or change at runtime.
     */
    val currentDisplayLanguageFlow: StateFlow<AppDisplayLanguage> = _currentDisplayLanguage.asStateFlow()

    val currentDisplayLanguage: AppDisplayLanguage
        get() = _currentDisplayLanguage.value

    fun updateCurrentDisplayLanguage(language: AppDisplayLanguage) {
        _currentDisplayLanguage.value = language
    }

    @Deprecated(
        message = "Use LocalAppDisplayLanguage in Composables or AppLanguageSettings.currentDisplayLanguage / SettingsRepository.resolvedDisplayLanguage instead.",
        replaceWith = ReplaceWith("AppLanguageSettings.currentDisplayLanguage"),
    )
    val lockedDisplayLanguage: AppDisplayLanguage
        get() = _currentDisplayLanguage.value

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
