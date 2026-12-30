package me.paxton.yanamix.videoplayer.backend.mediamp

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import org.koin.core.scope.Scope

// DI resolution does not start a codec query or allocate a player. The Android platform
// module owns the Application context, which is only needed when entering playback.
internal actual fun Scope.platformMediampFactory(): MediaPlayerFactory =
    AndroidMediampMediaPlayerFactory { get<Context>().applicationContext }

internal class AndroidMediampMediaPlayerFactory(
    private val appContext: () -> Context,
) : MediaPlayerFactory {
    override val capabilities by lazy { androidMediampCapabilities() }

    override suspend fun createPlayer(): MediaPlayer = withContext(Dispatchers.Main.immediate) {
        AndroidMediampMediaPlayer(appContext(), capabilities)
    }
}
