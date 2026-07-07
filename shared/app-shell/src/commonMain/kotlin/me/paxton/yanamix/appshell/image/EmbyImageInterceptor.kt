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
        val token = tokenResolver.tokenForUrl(url)
        if (token != null) {
            request.headers.append("X-Emby-Token", token)
        }
        execute(request)
    }
}
