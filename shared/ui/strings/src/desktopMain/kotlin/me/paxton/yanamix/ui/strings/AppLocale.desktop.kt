package me.paxton.yanamix.ui.strings

import androidx.compose.runtime.Composable
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import java.util.Locale

private fun AppDisplayLanguage.toJavaLocale(): Locale =
    if (regionCode.isNotEmpty()) {
        Locale.Builder().setLanguage(languageCode).setRegion(regionCode).build()
    } else {
        Locale.Builder().setLanguage(languageCode).build()
    }

actual fun applyPlatformLocale(language: AppDisplayLanguage) {
    Locale.setDefault(language.toJavaLocale())
}

@Composable
internal actual fun ProvidePlatformLocale(
    language: AppDisplayLanguage,
    content: @Composable () -> Unit,
) {
    applyPlatformLocale(language)
    content()
}
