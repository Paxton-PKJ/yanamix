package me.paxton.yanamix.appshell.image

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import me.paxton.yanamix.data.image.ServerTokenResolver

fun createImageHttpClient(tokenResolver: ServerTokenResolver): HttpClient = HttpClient {
    expectSuccess = false
}.also { client ->
    client.plugin(HttpSend).intercept { request ->
        val url = request.url.toString()
        resolveEmbyTokenToAppend(
            existingToken = request.headers["X-Emby-Token"],
            url = url,
            resolveToken = tokenResolver::tokenForUrl,
        )?.let { token ->
            request.headers.append("X-Emby-Token", token)
        }
        execute(request)
    }
}


internal suspend fun resolveEmbyTokenToAppend(
    existingToken: String?,
    url: String,
    resolveToken: suspend (String) -> String?,
): String? = if (existingToken == null) resolveToken(url) else null
