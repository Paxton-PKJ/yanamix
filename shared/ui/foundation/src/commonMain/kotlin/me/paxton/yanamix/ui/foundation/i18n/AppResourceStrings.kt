package me.paxton.yanamix.ui.foundation.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.staticCompositionLocalOf
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.ResourceEnvironment
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * 当前组合子树使用的应用展示语言，默认遵循 [AppLanguageSettings.lockedDisplayLanguage]。
 * 后续开放运行时多语言切换时，只需在应用根部通过 [ProvideAppDisplayLanguage] 覆盖即可。
 */
val LocalAppDisplayLanguage = staticCompositionLocalOf { AppLanguageSettings.lockedDisplayLanguage }

internal expect fun pushPlatformLocale(language: AppDisplayLanguage): Any?

internal expect fun popPlatformLocale(previous: Any?)

internal expect fun resourceEnvironmentFor(language: AppDisplayLanguage): ResourceEnvironment

@Composable
fun ProvideAppDisplayLanguage(
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalAppDisplayLanguage provides language) {
        key(language) {
            content()
        }
    }
}

@Composable
fun appStringResource(
    resource: StringResource,
    vararg formatArgs: Any,
    language: AppDisplayLanguage = LocalAppDisplayLanguage.current,
): String {
    val previous = pushPlatformLocale(language)
    val resolved = if (formatArgs.isEmpty()) {
        stringResource(resource)
    } else {
        stringResource(resource, *formatArgs)
    }
    popPlatformLocale(previous)
    return resolved
}

@Composable
fun appPluralStringResource(
    resource: PluralStringResource,
    quantity: Int,
    vararg formatArgs: Any,
    language: AppDisplayLanguage = LocalAppDisplayLanguage.current,
): String {
    val previous = pushPlatformLocale(language)
    val resolved = if (formatArgs.isEmpty()) {
        pluralStringResource(resource, quantity)
    } else {
        pluralStringResource(resource, quantity, *formatArgs)
    }
    popPlatformLocale(previous)
    return resolved
}

suspend fun getAppString(
    resource: StringResource,
    vararg formatArgs: Any,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String {
    val environment = resourceEnvironmentFor(language)
    return if (formatArgs.isEmpty()) {
        getString(environment, resource)
    } else {
        getString(environment, resource, *formatArgs)
    }
}

suspend fun getAppPluralString(
    resource: PluralStringResource,
    quantity: Int,
    vararg formatArgs: Any,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String {
    val environment = resourceEnvironmentFor(language)
    return if (formatArgs.isEmpty()) {
        getPluralString(environment, resource, quantity)
    } else {
        getPluralString(environment, resource, quantity, *formatArgs)
    }
}
