package me.paxton.yanamix.ui.strings

import androidx.compose.runtime.Composable
import kotlin.jvm.JvmInline
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

/** Typed key for a `<string>` entry generated from `strings.xml`. */
@JvmInline
value class AppStringKey internal constructor(internal val index: Int) {
    val resourceName: String
        get() = AppStringCatalog.stringKeyName(index)
}

/** Typed key for a `<plurals>` entry generated from `strings.xml`. */
@JvmInline
value class AppPluralKey internal constructor(internal val index: Int) {
    val resourceName: String
        get() = AppStringCatalog.pluralKeyName(index)
}

@Composable
fun appStringResource(
    key: AppStringKey,
    language: AppDisplayLanguage = LocalAppDisplayLanguage.current,
): String = resolveAppString(language, key)

@Composable
fun appStringResource(
    key: AppStringKey,
    vararg formatArgs: Any,
    language: AppDisplayLanguage = LocalAppDisplayLanguage.current,
): String = resolveAppString(language, key, *formatArgs)

@Composable
fun appPluralStringResource(
    key: AppPluralKey,
    quantity: Int,
    language: AppDisplayLanguage = LocalAppDisplayLanguage.current,
): String = resolveAppPluralString(language, key, quantity)

@Composable
fun appPluralStringResource(
    key: AppPluralKey,
    quantity: Int,
    vararg formatArgs: Any,
    language: AppDisplayLanguage = LocalAppDisplayLanguage.current,
): String = resolveAppPluralString(language, key, quantity, *formatArgs)

/**
 * Pure non-Composable string lookup. Requires explicit [language]; performs no I/O,
 * no reflection, no `runBlocking`, and never reads or mutates process-global Locale.
 */
fun resolveAppString(
    language: AppDisplayLanguage,
    key: AppStringKey,
    vararg formatArgs: Any,
): String {
    val template = AppStringCatalog.stringTemplate(language, key.index)
    return if (formatArgs.isEmpty()) template else formatAppStringTemplate(template, formatArgs)
}

/**
 * Pure non-Composable plural lookup. Requires explicit [language]; selects both translation
 * and plural rule using [resolveAvailableStringLanguage].
 */
fun resolveAppPluralString(
    language: AppDisplayLanguage,
    key: AppPluralKey,
    quantity: Int,
    vararg formatArgs: Any,
): String {
    val template = AppStringCatalog.pluralTemplate(language, key.index, quantity)
    return if (formatArgs.isEmpty()) template else formatAppStringTemplate(template, formatArgs)
}

internal fun formatAppStringTemplate(template: String, args: Array<out Any>): String {
    if ('%' !in template) return template
    val out = StringBuilder(template.length + args.size * 8)
    var i = 0
    var sequentialIndex = 0
    val len = template.length
    while (i < len) {
        val ch = template[i]
        if (ch != '%' || i + 1 >= len) {
            out.append(ch)
            i++
            continue
        }
        val next = template[i + 1]
        if (next == '%') {
            out.append('%')
            i += 2
            continue
        }
        if (next == 's' || next == 'd') {
            val arg = args.getOrNull(sequentialIndex)
            sequentialIndex++
            if (arg != null) {
                out.append(arg.toString())
            } else {
                out.append('%').append(next)
            }
            i += 2
            continue
        }
        // Check positional specifier: %<digits>$<s|d>
        if (next in '1'..'9') {
            var j = i + 1
            var position = 0
            while (j < len && template[j] in '0'..'9') {
                position = position * 10 + (template[j] - '0')
                j++
            }
            if (j + 1 < len && template[j] == '$' && (template[j + 1] == 's' || template[j + 1] == 'd')) {
                val arg = args.getOrNull(position - 1)
                if (arg != null) {
                    out.append(arg.toString())
                } else {
                    out.append(template, i, j + 2)
                }
                i = j + 2
                continue
            }
        }
        out.append(ch)
        i++
    }
    return out.toString()
}
