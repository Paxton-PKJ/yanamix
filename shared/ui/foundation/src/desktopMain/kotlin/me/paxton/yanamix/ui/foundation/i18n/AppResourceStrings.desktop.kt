package me.paxton.yanamix.ui.foundation.i18n

import java.util.Locale
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import org.jetbrains.compose.resources.ResourceEnvironment
import org.jetbrains.compose.resources.getSystemResourceEnvironment

private val LocaleSwapLock = Any()

private fun AppDisplayLanguage.toJvmLocale(): Locale = when (this) {
    AppDisplayLanguage.SimplifiedChinese -> Locale.SIMPLIFIED_CHINESE
    AppDisplayLanguage.TraditionalChinese -> Locale.TRADITIONAL_CHINESE
    AppDisplayLanguage.English -> Locale.ENGLISH
    else -> Locale.forLanguageTag(tag)
}

internal actual fun pushPlatformLocale(language: AppDisplayLanguage): Any? {
    val previous = Locale.getDefault()
    val target = language.toJvmLocale()
    if (previous != target) {
        Locale.setDefault(target)
    }
    return previous
}

internal actual fun popPlatformLocale(previous: Any?) {
    val locale = previous as? Locale ?: return
    if (Locale.getDefault() != locale) {
        Locale.setDefault(locale)
    }
}

internal actual fun resourceEnvironmentFor(language: AppDisplayLanguage): ResourceEnvironment =
    synchronized(LocaleSwapLock) {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(language.toJvmLocale())
            getSystemResourceEnvironment()
        } finally {
            Locale.setDefault(previous)
        }
    }
