package me.paxton.yanamix

import android.app.Application
import me.paxton.yanamix.appshell.createYanamixApplication
import me.paxton.yanamix.appshell.yanamixAppVersion
import me.paxton.yanamix.data.dataRealServerModule
import me.paxton.yanamix.datasource.emby.embyDatasourceModule
import me.paxton.yanamix.platform.android.androidPlatformModule
import me.paxton.yanamix.videoplayer.backend.mediamp.mediampPlayerBackendModule
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import org.koin.core.KoinApplication

/** Process resources survive Activity recreation and retain only the Application context. */
class YanamixApplication : Application() {
    lateinit var container: KoinApplication
        private set

    override fun onCreate() {
        super.onCreate()
        container = createYanamixApplication(
            platformModule = androidPlatformModule(this, isTv = true),
            dataModule = dataRealServerModule,
            datasourceModule = embyDatasourceModule(version = yanamixAppVersion),
            playerBackendModule = mediampPlayerBackendModule(),
            uiFormFactor = UiFormFactor.Tv,
        )
    }
}
