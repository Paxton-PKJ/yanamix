package me.paxton.yanamix.datasource.emby

import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.logging.AppLogger
import org.koin.dsl.bind
import org.koin.dsl.module

fun embyDatasourceModule(
    deviceId: String = "yanamix-device",
    version: String = "0.1.0",
) = module {
    single<MediaDatasource> {
        val platformServices = getOrNull<PlatformServices>()
        // 追踪装饰器：为每次数据源操作生成 traceId，使操作内触发的 HTTP 请求日志聚到同一操作下
        // （日志查看器「操作 → 请求」两级展示）。EmbyDatasource 本体零改动。
        TracingMediaDatasource(
            EmbyDatasource(
                clientProfile = EmbyClientProfile(
                    deviceId = deviceId,
                    version = version,
                ),
                logger = platformServices?.logger ?: getOrNull<AppLogger>(),
            ),
        )
    } bind MediaDatasource::class
}