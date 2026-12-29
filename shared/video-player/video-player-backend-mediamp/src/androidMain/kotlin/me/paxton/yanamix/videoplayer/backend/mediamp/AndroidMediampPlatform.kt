package me.paxton.yanamix.videoplayer.backend.mediamp

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import kotlinx.coroutines.flow.Flow
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSink
import org.koin.core.module.Module
import org.koin.dsl.module

/** Resolves the Application context registered by androidPlatformModule, never an Activity. */
fun androidMediampPlayerBackendModule(): Module = module {
    single<MediaPlayerFactory> { androidMediampMediaPlayerFactory(get()) }
}

fun androidMediampMediaPlayerFactory(context: Context): MediaPlayerFactory =
    AndroidMediampMediaPlayerFactory(context.applicationContext)

internal class AndroidMediampMediaPlayerFactory(context: Context) : MediaPlayerFactory {
    private val appContext = context.applicationContext
    override val capabilities = androidMediampCapabilities()

    // Media3 checks its application Looper during construction and every player operation.
    override suspend fun createPlayer(): MediaPlayer = withContext(Dispatchers.Main.immediate) {
        AndroidMediampMediaPlayer(appContext, capabilities)
    }
}

internal actual fun platformMediampMediaPlayerFactory(
    @Suppress("UNUSED_PARAMETER") cacheSettings: PlayerCacheSettings?,
    @Suppress("UNUSED_PARAMETER") engineSettings: PlayerEngineSettings,
    @Suppress("UNUSED_PARAMETER") engineSettingsFlow: Flow<PlayerEngineSettings>,
    @Suppress("UNUSED_PARAMETER") logSink: MpvLogSink,
): MediaPlayerFactory = error(
    "Android MediaMP requires an Application context; use androidMediampPlayerBackendModule() " +
        "or androidMediampMediaPlayerFactory(context).",
)
