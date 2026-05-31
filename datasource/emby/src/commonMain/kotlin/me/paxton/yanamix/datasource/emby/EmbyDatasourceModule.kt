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
        EmbyDatasource(
            clientProfile = EmbyClientProfile(
                deviceId = deviceId,
                version = version,
            ),
            logger = platformServices?.logger ?: getOrNull<AppLogger>(),
        )
    } bind MediaDatasource::class
}