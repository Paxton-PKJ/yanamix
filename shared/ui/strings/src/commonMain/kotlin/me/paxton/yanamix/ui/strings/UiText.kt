package me.paxton.yanamix.ui.strings

import androidx.compose.runtime.Composable
import me.paxton.yanamix.domain.settings.AppDisplayLanguage

/**
 * Typed representation of user-visible text that can be held in state holders or non-Composable
 * layers and resolved into a localized [String] at the Composable UI boundary or via explicit
 * [AppDisplayLanguage]. Equality compares keys, quantities, and [args] by value.
 */
sealed interface UiText {
    data class Resource(
        val key: AppStringKey,
        val args: List<Any> = emptyList(),
    ) : UiText {
        constructor(key: AppStringKey, vararg args: Any) : this(key, args.toList())
    }

    data class Plural(
        val key: AppPluralKey,
        val quantity: Int,
        val args: List<Any> = emptyList(),
    ) : UiText {
        constructor(key: AppPluralKey, quantity: Int, vararg args: Any) : this(key, quantity, args.toList())
    }

    data class Raw(val value: String) : UiText
}

@Composable
fun UiText.asString(
    language: AppDisplayLanguage = LocalAppDisplayLanguage.current,
): String = resolve(language)

fun UiText.resolve(language: AppDisplayLanguage): String = when (this) {
    is UiText.Resource -> if (args.isEmpty()) {
        resolveAppString(language, key)
    } else {
        resolveAppString(language, key, *args.toTypedArray())
    }

    is UiText.Plural -> if (args.isEmpty()) {
        resolveAppPluralString(language, key, quantity)
    } else {
        resolveAppPluralString(language, key, quantity, *args.toTypedArray())
    }

    is UiText.Raw -> value
}
