package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.remember
import me.paxton.yanamix.data.danmaku.danmakuModule
import me.paxton.yanamix.data.player.PlayerCacheOptions
import me.paxton.yanamix.data.player.playerCacheSettingsModule
import me.paxton.yanamix.data.player.playerEngineSettingsModule
import me.paxton.yanamix.data.player.playerInteractionModule
import me.paxton.yanamix.danmaku.source.dandanplay.dandanplayModule
import me.paxton.yanamix.danmaku.source.dandanplaycompatible.dandanplayCompatibleModule
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.ui.adaptive.UiFormFactor
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogLevel
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogger
import org.koin.compose.KoinContext
import org.koin.core.KoinApplication
import org.koin.core.module.Module
import org.koin.dsl.module

/**
 * The platform entry owns this container. No Activity or composition belongs in its modules.
 *
 * Callers must pass fresh [Module] instances (from factory functions or `val ... get() = module { ... }`
 * getters) rather than cached top-level `val` modules so independent containers do not share Koin singleton caches.
 */
fun createYanamixApplication(
    platformModule: Module,
    dataModule: Module,
    datasourceModule: Module?,
    playerBackendModule: Module,
    uiFormFactor: UiFormFactor = UiFormFactor.Handheld,
): KoinApplication {
    val definitions = listOfNotNull(
        dataModule,
        platformModule,
        playerDiagnosticLoggingModule(),
        playerBackendModule,
        datasourceModule,
        danmakuModule,
        playerInteractionModule,
        playerEngineSettingsModule,
        // Mobile has a bounded application heap; retain the existing platform-specific profiles.
        playerCacheSettingsModule(if (uiFormFactor == UiFormFactor.Desktop) PlayerCacheOptions.Desktop else PlayerCacheOptions.Mobile),
        dandanplayModule,
        dandanplayCompatibleModule,
    )
    val application = KoinApplication.init()
    try {
        application.modules(definitions)
        application.createEagerInstances()
        application.koin.getOrNull<AppLogger>()?.log(
            level = LogLevel.Info,
            tag = "YanamixApplication",
            message = "Application container started (formFactor=${uiFormFactor.name}, realDataSource=${datasourceModule != null})",
            context = LogContext(
                operation = "app_startup",
                extras = mapOf(
                    "form_factor" to uiFormFactor.name,
                    "real_data_source" to (datasourceModule != null).toString(),
                ),
            ),
        )
        return application
    } catch (failure: Throwable) {
        try {
            application.close()
        } catch (closeFailure: Throwable) {
            failure.addSuppressed(closeFailure)
        }
        throw failure
    }
}

private fun playerDiagnosticLoggingModule(): Module = module {
    single<PlayerDiagnosticLogger> {
        val appLogger = getOrNull<AppLogger>()
        if (appLogger == null) {
            PlayerDiagnosticLogger.Noop
        } else {
            PlayerDiagnosticLogger { level, tag, message, cause ->
                val mappedLevel = when (level) {
                    PlayerDiagnosticLogLevel.Debug -> LogLevel.Debug
                    PlayerDiagnosticLogLevel.Info -> LogLevel.Info
                    PlayerDiagnosticLogLevel.Warning -> LogLevel.Warning
                    PlayerDiagnosticLogLevel.Error -> LogLevel.Error
                }
                appLogger.log(mappedLevel, tag, message, cause)
            }
        }
    }
}

private class CompositionApplication(val application: KoinApplication) : RememberObserver {
    override fun onRemembered() = Unit
    override fun onForgotten() = closeApplication("forgotten")
    override fun onAbandoned() = closeApplication("abandoned")

    private fun closeApplication(reason: String) {
        application.koin.getOrNull<AppLogger>()?.log(
            level = LogLevel.Info,
            tag = "YanamixApplication",
            message = "Application container shutting down ($reason)",
            context = LogContext(
                operation = "app_shutdown",
                extras = mapOf("reason" to reason),
            ),
        )
        application.close()
    }
}

@Composable
internal fun rememberYanamixApplication(
    application: KoinApplication?,
    createApplication: () -> KoinApplication,
): KoinApplication = application ?: remember { CompositionApplication(createApplication()) }.application

/** Standalone previews/tests own a remembered container; platform Applications retain theirs. */
@Composable
internal fun YanamixApplicationContext(
    application: KoinApplication?,
    createApplication: () -> KoinApplication,
    content: @Composable () -> Unit,
) {
    val selected = rememberYanamixApplication(application, createApplication)
    KoinContext(context = selected.koin, content = content)
}
