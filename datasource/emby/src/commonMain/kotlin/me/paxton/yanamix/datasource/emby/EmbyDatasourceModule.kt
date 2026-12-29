package me.paxton.yanamix.datasource.emby

import io.ktor.client.HttpClient
import me.paxton.yanamix.datasource.api.MediaDatasource
import me.paxton.yanamix.datasource.emby.http.EmbyClientProfile
import me.paxton.yanamix.datasource.emby.http.EmbyHttpClient
import me.paxton.yanamix.datasource.emby.http.EmbyImageRequestPolicy
import me.paxton.yanamix.domain.image.ImageRequestPolicy
import me.paxton.yanamix.domain.settings.ImageSizeTierProvider
import me.paxton.yanamix.platform.api.PlatformServices
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.storage.SettingsStore
import org.koin.dsl.module
import org.koin.dsl.onClose

/**
 * Emby 数据源装配。[version] 进入 `X-Emby-Authorization` 的 Version 字段，由入口传入应用版本（catalog `yanamix-app`）。
 * DeviceId 不再由入口给定：首次请求时由 [EmbyDeviceIdStore] 从容器内的 [SettingsStore] 读取或生成。
 */
fun embyDatasourceModule(version: String) = embyDatasourceModule(version = version, createTransport = null)

/** [createTransport] 只供测试替换 Ktor 客户端（MockEngine）；生产为 null，沿用 EmbyDatasource 的共享默认客户端。 */
internal fun embyDatasourceModule(
    version: String,
    createTransport: ((AppLogger?) -> HttpClient)?,
) = module {
    single<ImageRequestPolicy> { EmbyImageRequestPolicy }
    single {
        val platformServices = getOrNull<PlatformServices>()
        val deviceIdStore = EmbyDeviceIdStore(get<SettingsStore>())
        // 媒体图片质量档位提供者：由 app 组装层用 SettingsRepository 实现后注入 Koin（datasource 模块
        // 不依赖 shared:data，只依赖 domain 抽象 ImageSizeTierProvider）。未注入时回退默认档。
        val sizeTierProvider = getOrNull<ImageSizeTierProvider>() ?: ImageSizeTierProvider.Default
        val logger = platformServices?.logger ?: getOrNull<AppLogger>()
        // 追踪装饰器：为每次数据源操作生成 traceId，使操作内触发的 HTTP 请求日志聚到同一操作下
        // （日志查看器「操作 → 请求」两级展示）。
        EmbyDatasource(
            clientProfile = EmbyClientProfile(
                deviceId = deviceIdStore::deviceId,
                version = version,
            ),
            logger = logger,
            sizeTierProvider = sizeTierProvider,
            createTransport = createTransport?.let { factory -> { factory(logger) } }
                ?: { EmbyHttpClient.createDefaultKtorClient(logger) },
        )
    } onClose { it?.close() }
    single<MediaDatasource> { TracingMediaDatasource(get<EmbyDatasource>()) }
}
