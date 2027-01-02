package me.paxton.yanamix

import android.app.Application
import me.paxton.yanamix.appshell.createYanamixApplication
import me.paxton.yanamix.appshell.yanamixAppVersion
import me.paxton.yanamix.data.dataRealServerModule
import me.paxton.yanamix.datasource.emby.embyDatasourceModule
import me.paxton.yanamix.platform.android.androidPlatformModule
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.CrashReporter
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogDomain
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.PlatformLogResources
import me.paxton.yanamix.platform.api.logging.installUncaughtExceptionHandler
import me.paxton.yanamix.platform.api.logging.reportUncaughtCoroutineFailure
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
            playerBackendModule = mediampPlayerBackendModule(
                onBackgroundFailure = { message, cause ->
                    reportUncaughtCoroutineFailure(
                        logger = getOrNull<AppLogger>(),
                        crashReporter = getOrNull<CrashReporter>(),
                        tag = "AndroidMediampMediaPlayer",
                        source = "android_mediamp_background",
                        message = message,
                        cause = cause,
                        domain = LogDomain.Playback,
                    )
                },
            ),
            uiFormFactor = UiFormFactor.Tv,
        )
        installUncaughtExceptionHandler(
            crashReporter = container.koin.get<CrashReporter>(),
            platformId = "android-tv",
            platformLogResources = container.koin.getOrNull<PlatformLogResources>(),
        )
        container.koin.getOrNull<AppLogger>()?.log(
            level = LogLevel.Info,
            tag = "YanamixApplication",
            message = "Android TV application started (version=$yanamixAppVersion)",
            context = LogContext(
                operation = "app_startup",
                extras = mapOf("platform" to "android-tv", "version" to yanamixAppVersion),
            ),
        )
    }
}
