package me.paxton.yanamix.ui.strings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import kotlin.concurrent.Volatile
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

@Volatile
private var activeAppDisplayLanguage: AppDisplayLanguage = AppLanguageSettings.defaultDisplayLanguage

/** Returns the most recently applied [AppDisplayLanguage] for non-Composable helpers. */
fun currentAppDisplayLanguage(): AppDisplayLanguage = activeAppDisplayLanguage

/** Current active display language in the Compose tree. */
val LocalAppDisplayLanguage = compositionLocalOf { AppLanguageSettings.defaultDisplayLanguage }

/** Tracks whether an enclosing [ProvideAppLocale] has already installed the locale environment. */
val LocalAppLocaleProvided = compositionLocalOf { false }

/**
 * Applies [language] to the platform default locale so non-Composable resource lookups
 * (`getString`, `getPluralString`) resolve the same locale as the Compose tree.
 */
expect fun applyPlatformLocale(language: AppDisplayLanguage)

@Composable
internal expect fun ProvidePlatformLocale(
    language: AppDisplayLanguage,
    content: @Composable () -> Unit,
)

/**
 * Wires [language] into the platform locale environment so Compose Multiplatform
 * `stringResource()` and `pluralStringResource()` resolve the selected locale dynamically
 * across Android mobile, Android TV, and Desktop.
 */
@Composable
fun ProvideAppLocale(
    language: AppDisplayLanguage,
    content: @Composable () -> Unit,
) {
    activeAppDisplayLanguage = language
    applyPlatformLocale(language)
    ProvidePlatformLocale(language) {
        CompositionLocalProvider(
            LocalAppDisplayLanguage provides language,
            LocalAppLocaleProvided provides true,
        ) {
            // Re-key the subtree when the language changes so remembered resource environments
            // re-read the updated platform locale immediately without restarting the app.
            key(language) {
                content()
            }
        }
    }
}
