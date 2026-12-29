package me.paxton.yanamix.datasource.emby.http

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig

/**
 * Emby API 的 Ktor 客户端，显式使用 OkHttp 引擎（此前靠 ServiceLoader 隐式选中的也是它）。
 *
 * 同一个 [me.paxton.yanamix.datasource.emby.EmbyDatasource] 的全部请求共用这个客户端。此前每次调用各建一个
 * 客户端、各有一个 OkHttp `Dispatcher`，每个只承载一两个请求，`Dispatcher` 默认的总计 64、每 host 5 个并发
 * 上限从未生效；共用后，这两个上限会让发往同一服务器的第 6 个请求开始排队。实现必须取消这两个上限，
 * 使并发行为与共用前一致。是否需要并发上限是另一个问题，要按实测另行决定。
 */
internal expect fun createEmbyKtorClient(configure: HttpClientConfig<*>.() -> Unit): HttpClient
