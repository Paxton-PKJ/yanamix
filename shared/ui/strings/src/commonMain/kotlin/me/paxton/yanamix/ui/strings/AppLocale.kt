package me.paxton.yanamix.ui.strings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

/** Languages with actual checked-in translation catalogs in `:shared:ui:strings`. */
val AvailableAppStringLanguages: Set<AppDisplayLanguage> = setOf(
    AppDisplayLanguage.English,
    AppDisplayLanguage.SimplifiedChinese,
    AppDisplayLanguage.TraditionalChinese,
)

/**
 * Resolves [requested] to an actually translated language in [AvailableAppStringLanguages].
 * Untranslated languages deterministically fall back to [AppDisplayLanguage.English]
 * for both string lookup and plural rule selection.
 */
fun resolveAvailableStringLanguage(requested: AppDisplayLanguage): AppDisplayLanguage =
    if (requested in AvailableAppStringLanguages) requested else AppDisplayLanguage.English

/**
 * Single read-only local display language provider for UI composition.
 * Defaults to [AppLanguageSettings.lockedDisplayLanguage] (Simplified Chinese) and never
 * mutates process-global JVM/Android Locale.
 */
val LocalAppDisplayLanguage: ProvidableCompositionLocal<AppDisplayLanguage> =
    compositionLocalOf { AppLanguageSettings.lockedDisplayLanguage }

/**
 * Provides [language] to the composition subtree without mutating process-global Locale
 * and without `key(language)` subtree recreation.
 */
@Composable
fun ProvideAppDisplayLanguage(
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalAppDisplayLanguage provides language, content = content)
}
