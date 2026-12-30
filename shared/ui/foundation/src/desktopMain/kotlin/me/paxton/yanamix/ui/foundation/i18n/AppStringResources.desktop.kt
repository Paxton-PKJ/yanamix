package me.paxton.yanamix.ui.foundation.i18n

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.runBlocking
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.ui.foundation.resources.Res
import org.jetbrains.compose.resources.StringResource

private val desktopBundleCache = ConcurrentHashMap<String, Map<String, String>>()

private fun loadDesktopBundle(path: String): Map<String, String> =
    desktopBundleCache.computeIfAbsent(path) {
        parseCvrStringBundle(runBlocking { Res.readBytes(path) })
    }

actual fun resolveAppString(
    resource: StringResource,
    language: AppDisplayLanguage,
): String {
    val localized = when (language) {
        AppDisplayLanguage.SimplifiedChinese -> loadDesktopBundle(SimplifiedChineseStringsCvrPath)[resource.key]
        AppDisplayLanguage.TraditionalChinese -> loadDesktopBundle(TraditionalChineseStringsCvrPath)[resource.key]
        else -> null
    }
    return localized
        ?: loadDesktopBundle(DefaultStringsCvrPath)[resource.key]
        ?: error("Missing Compose string resource key: ${resource.key}")
}
