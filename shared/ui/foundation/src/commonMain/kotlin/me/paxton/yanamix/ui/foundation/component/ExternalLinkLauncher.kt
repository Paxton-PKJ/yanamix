package me.paxton.yanamix.ui.foundation.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.paxton.yanamix.domain.media.sanitizeExternalHttpUrl
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.i18n.OperationalErrorCode
import me.paxton.yanamix.ui.foundation.i18n.presentOperationalError

/**
 * Validates [url] as a public HTTP(S) URI and opens it via [uriHandler].
 *
 * Returns `null` on success, or a localized user-facing error message from [presentOperationalError]
 * without leaking raw [Throwable.message] details. Always rethrows [CancellationException].
 */
fun openSanitizedExternalUri(
    uriHandler: UriHandler,
    url: String,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
    onFailure: ((OperationalErrorCode, Throwable?) -> Unit)? = null,
): String? {
    val sanitizedUrl = sanitizeExternalHttpUrl(url)
    if (sanitizedUrl == null) {
        onFailure?.invoke(OperationalErrorCode.ExternalLinkInvalidUrl, null)
        return presentOperationalError(OperationalErrorCode.ExternalLinkInvalidUrl, language)
    }
    return try {
        uriHandler.openUri(sanitizedUrl)
        null
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Throwable) {
        onFailure?.invoke(OperationalErrorCode.ExternalLinkOpenFailed, error)
        presentOperationalError(OperationalErrorCode.ExternalLinkOpenFailed, language)
    }
}

/**
 * Remembers a click handler that opens external HTTP(S) links via [LocalUriHandler] and surfaces
 * transient validation or browser launch failures through [LocalAppSnackbarManager].
 */
@Composable
fun rememberExternalLinkOpener(
    uriHandler: UriHandler = LocalUriHandler.current,
    snackbarManager: AppSnackbarManager? = LocalAppSnackbarManager.current,
    language: AppDisplayLanguage = AppLanguageSettings.lockedDisplayLanguage,
    dedupeKey: String = "external-link-open-failed",
    onFailure: ((OperationalErrorCode, Throwable?) -> Unit)? = null,
): (String) -> Unit {
    val scope = rememberCoroutineScope()
    return remember(uriHandler, snackbarManager, language, dedupeKey, scope, onFailure) {
        { url: String ->
            val errorMessage = openSanitizedExternalUri(
                uriHandler = uriHandler,
                url = url,
                language = language,
                onFailure = onFailure,
            )
            if (errorMessage != null) {
                scope.launch {
                    snackbarManager?.show(
                        AppSnackbarMessage(
                            text = errorMessage,
                            severity = AppSnackbarSeverity.Error,
                            dedupeKey = dedupeKey,
                        ),
                    )
                }
            }
        }
    }
}
