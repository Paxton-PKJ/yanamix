package me.paxton.yanamix.datasource.emby.http

import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.paxton.yanamix.datasource.api.DatasourceError

/**
 * Preserve server explanations before the error reaches queue storage/logging.
 * See docs/development/logging.md (credentials) and docs/development/quality.md
 * (explicit failures, cancellation, and no unsupported truncation).
 */
internal suspend fun readEmbyResponseError(
    status: HttpStatusCode,
    request: EmbyRequest,
    accessToken: String?,
    readBody: suspend () -> String,
): DatasourceError {
    val error = EmbyErrorMapper.fromStatus(status, request)
    // Authentication errors retain their existing UI/session semantics.
    if (error !is DatasourceError.ResponseFailure) return error
    val detail = try {
        "responseBody=" + redactEmbyResponseText(readBody(), accessToken)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        // A diagnostic read failure must not turn a received 400 into a retryable network error.
        "responseBodyReadFailure=" + redactEmbyResponseText(failure.toString(), accessToken)
    }
    return error.copy(message = error.message + "\n" + detail)
}

private val credentialNames = setOf(
    "authorization", "xembyauthorization", "xembytoken", "accesstoken", "refreshtoken",
    "apikey", "token", "password", "pw", "clientsecret",
)
private const val redacted = "[REDACTED]"

// Plain-text/HTML errors may echo headers or credential-bearing URLs.
private val credentialAssignment = Regex(
    """(?i)(\b(?:x[-_]emby[-_]token|access[-_]?token|refresh[-_]?token|api[-_]?key|token|password|pw|client[-_]?secret)["']?\s*[:=]\s*)(?:"[^"]*"|'[^']*'|[^\s&<>"']+)""",
)
private val authorizationAssignment = Regex(
    """(?im)(\b(?:x[-_]emby[-_])?authorization["']?\s*[:=]\s*)(?:"[^"]*"|'[^']*'|[^\r\n<]+)""",
)

internal fun redactEmbyResponseText(text: String, accessToken: String?): String {
    val secrets = accessToken?.takeIf { it.isNotEmpty() }?.let {
        setOf(it, it.encodeURLParameter(), JsonPrimitive(it).toString().removeSurrounding("\""))
            .sortedByDescending(String::length)
    }.orEmpty()
    fun redactKnownSecrets(value: String): String {
        var result = value
        for (secret in secrets) result = result.replace(secret, redacted)
        return result
    }
    fun redactText(value: String): String {
        val result = credentialAssignment.replace(redactKnownSecrets(value)) { it.groupValues[1] + redacted }
        return authorizationAssignment.replace(result) { it.groupValues[1] + redacted }
    }
    fun redactJson(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.mapValues { (key, value) ->
            if (key.filter(Char::isLetterOrDigit).lowercase() in credentialNames) JsonPrimitive(redacted)
            else redactJson(value)
        })
        is JsonArray -> JsonArray(element.map(::redactJson))
        is JsonPrimitive -> if (element.isString) JsonPrimitive(redactText(element.content)) else element
    }
    val parsed = try {
        Json.parseToJsonElement(text)
    } catch (_: SerializationException) {
        null // Text/HTML is valid diagnostic content; it is not required to be JSON.
    }
    return if (parsed != null) redactKnownSecrets(redactJson(parsed).toString()) else redactText(text)
}
