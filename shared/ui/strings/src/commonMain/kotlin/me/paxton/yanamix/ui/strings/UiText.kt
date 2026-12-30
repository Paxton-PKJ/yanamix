package me.paxton.yanamix.ui.strings

import androidx.compose.runtime.Composable
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import org.jetbrains.compose.resources.PluralStringResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getPluralString
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Typed representation of user-visible text that can be held in state holders or non-Composable
 * layers and resolved into a localized [String] at the Composable UI boundary.
 */
sealed interface UiText {
    data class Resource(
        val res: StringResource,
        val args: List<Any> = emptyList(),
    ) : UiText {
        constructor(res: StringResource, vararg args: Any) : this(res, args.toList())
    }

    data class Plural(
        val res: PluralStringResource,
        val quantity: Int,
        val args: List<Any> = emptyList(),
    ) : UiText {
        constructor(res: PluralStringResource, quantity: Int, vararg args: Any) : this(res, quantity, args.toList())
    }

    data class Raw(val value: String) : UiText
}

@Composable
fun UiText.asString(): String = when (this) {
    is UiText.Resource -> if (args.isEmpty()) {
        stringResource(res)
    } else {
        stringResource(res, *args.toTypedArray())
    }
    is UiText.Plural -> if (args.isEmpty()) {
        pluralStringResource(res, quantity)
    } else {
        pluralStringResource(res, quantity, *args.toTypedArray())
    }
    is UiText.Raw -> value
}

suspend fun UiText.resolve(language: AppDisplayLanguage? = null): String {
    if (language != null) {
        applyPlatformLocale(language)
    }
    return when (this) {
        is UiText.Resource -> if (args.isEmpty()) {
            getString(res)
        } else {
            getString(res, *args.toTypedArray())
        }
        is UiText.Plural -> if (args.isEmpty()) {
            getPluralString(res, quantity)
        } else {
            getPluralString(res, quantity, *args.toTypedArray())
        }
        is UiText.Raw -> value
    }
}
