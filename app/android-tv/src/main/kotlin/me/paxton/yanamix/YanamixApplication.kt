package me.paxton.yanamix

import android.app.Application
import me.paxton.yanamix.appshell.createYanamixApplication
import me.paxton.yanamix.appshell.yanamixAppVersion
import me.paxton.yanamix.datasource.emby.embyDatasourceModule
import me.paxton.yanamix.platform.android.androidPlatformModule
import me.paxton.yanamix.videoplayer.backend.mpv.mpvPlayerBackendModule
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import org.koin.core.KoinApplication
import org.koin.core.module.Module

/** Process resources survive Activity recreation and retain only the Application context. */
class YanamixApplication : Application() {
    lateinit var container: KoinApplication
        private set
    lateinit var datasourceModule: Module
        private set

    override fun onCreate() {
        super.onCreate()
        datasourceModule = embyDatasourceModule(version = yanamixAppVersion)
        container = createYanamixApplication(
            platformModule = androidPlatformModule(this),
            datasourceModule = datasourceModule,
            playerBackendModule = mpvPlayerBackendModule(),
            uiFormFactor = UiFormFactor.Tv,
        )
    }
}
