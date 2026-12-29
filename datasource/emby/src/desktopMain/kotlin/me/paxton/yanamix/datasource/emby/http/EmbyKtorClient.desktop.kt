package me.paxton.yanamix.datasource.emby.http

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import okhttp3.Dispatcher

internal actual fun createEmbyKtorClient(configure: HttpClientConfig<*>.() -> Unit): HttpClient = HttpClient(OkHttp) {
    engine {
        config { dispatcher(unboundedEmbyDispatcher()) }
    }
    configure()
}

/** 取消 OkHttp `Dispatcher` 默认的总计 64、每 host 5 个并发上限，原因见 [createEmbyKtorClient]。 */
internal fun unboundedEmbyDispatcher(): Dispatcher = Dispatcher().apply {
    maxRequests = Int.MAX_VALUE
    maxRequestsPerHost = Int.MAX_VALUE
}
