package me.paxton.yanamix.ui.strings

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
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
    val locale = remember(language) { language.toJavaLocale() }
    val baseContext = LocalContext.current
    val baseConfiguration = LocalConfiguration.current
    val localizedConfiguration = remember(baseConfiguration, locale) {
        Configuration(baseConfiguration).apply {
            setLocale(locale)
        }
    }
    val localizedContext = remember(baseContext, localizedConfiguration) {
        baseContext.createConfigurationContext(localizedConfiguration)
    }
    CompositionLocalProvider(
        LocalConfiguration provides localizedConfiguration,
        LocalContext provides localizedContext,
        content = content,
    )
}
