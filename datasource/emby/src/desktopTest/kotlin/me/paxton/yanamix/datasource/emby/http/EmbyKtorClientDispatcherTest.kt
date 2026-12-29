package me.paxton.yanamix.datasource.emby.http

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 共用客户端的 OkHttp `Dispatcher` 不能保留默认的总计 64、每 host 5 个并发上限（原因见 [createEmbyKtorClient]）。
 *
 * 每 host 上限另有 `EmbyDatasourceTransportConcurrencyTest` 用真实服务器验证；总计 64 的上限要 65 个以上同时
 * 挂起的连接才能用行为暴露，所以这里直接检查配置值。
 */
class EmbyKtorClientDispatcherTest {
    @Test
    fun sharedTransportDispatcherHasNoRequestCeilings() {
        val dispatcher = unboundedEmbyDispatcher()
        assertEquals(Int.MAX_VALUE, dispatcher.maxRequests)
        assertEquals(Int.MAX_VALUE, dispatcher.maxRequestsPerHost)
    }
}
