package me.paxton.yanamix.ui.foundation.i18n

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import org.jetbrains.compose.resources.StringResource

/**
 * Reads a Compose Multiplatform [StringResource] from the shared `composeResources` bundle
 * (`values/strings.xml`, `values-zh-rCN/strings.xml`, `values-zh-rTW/strings.xml`) using
 * [language] (defaults to [AppLanguageSettings.lockedDisplayLanguage]).
 */
@Composable
fun appStringResource(
    resource: StringResource,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String = remember(resource, language) {
    resolveAppString(resource, language = language)
}

/**
 * Reads and formats a parameterized Compose Multiplatform [StringResource] using [language]
 * (defaults to [AppLanguageSettings.lockedDisplayLanguage]).
 */
@Composable
fun appStringResource(
    resource: StringResource,
    vararg formatArgs: Any,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String = remember(resource, language, formatArgs.contentHashCode()) {
    resolveAppString(resource, *formatArgs, language = language)
}

/**
 * Synchronously resolves a [StringResource] from the compiled Compose Multiplatform resource
 * bundle for non-Composable callers (such as pure UI state mappers, route metadata, and
 * diagnostics factories).
 */
expect fun resolveAppString(
    resource: StringResource,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String

/**
 * Synchronously resolves and formats a parameterized [StringResource] from the compiled Compose
 * Multiplatform resource bundle for non-Composable callers.
 */
fun resolveAppString(
    resource: StringResource,
    vararg formatArgs: Any,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
): String = formatAppStringTemplate(
    template = resolveAppString(resource, language = language),
    args = formatArgs,
)

internal const val DefaultStringsCvrPath = "values/strings.commonMain.cvr"
internal const val SimplifiedChineseStringsCvrPath = "values-zh-rCN/strings.commonMain.cvr"
internal const val TraditionalChineseStringsCvrPath = "values-zh-rTW/strings.commonMain.cvr"

@OptIn(ExperimentalEncodingApi::class)
internal fun parseCvrStringBundle(rawBytes: ByteArray): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    rawBytes.decodeToString().lineSequence().forEach { line ->
        if (!line.startsWith("string|")) return@forEach
        val firstSep = line.indexOf('|')
        val secondSep = line.indexOf('|', firstSep + 1)
        if (secondSep <= firstSep + 1) return@forEach
        val key = line.substring(firstSep + 1, secondSep)
        val encoded = line.substring(secondSep + 1)
        result[key] = Base64.decode(encoded).decodeToString()
    }
    return result
}

private val PositionalArgRegex = Regex("""%(\d+)\$[sd]|%%""")

internal fun formatAppStringTemplate(template: String, args: Array<out Any>): String {
    if (args.isEmpty() && !template.contains("%%")) return template
    return PositionalArgRegex.replace(template) { match ->
        if (match.value == "%%") {
            "%"
        } else {
            val index = match.groupValues[1].toInt() - 1
            args.getOrNull(index)?.toString() ?: match.value
        }
    }
}
