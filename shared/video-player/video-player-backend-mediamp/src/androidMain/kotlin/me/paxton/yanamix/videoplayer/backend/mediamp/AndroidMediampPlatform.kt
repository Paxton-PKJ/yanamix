package me.paxton.yanamix.videoplayer.backend.mediamp

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogger
import org.koin.core.scope.Scope

// DI resolution does not start a codec query or allocate a player. The Android platform
// module owns the Application context, which is only needed when entering playback.
internal actual fun Scope.platformMediampFactory(
    onBackgroundFailure: ((message: String, cause: Throwable) -> Unit)?,
): MediaPlayerFactory =
    AndroidMediampMediaPlayerFactory(
        appContext = { get<Context>().applicationContext },
        diagnosticLogger = getOrNull<PlayerDiagnosticLogger>() ?: PlayerDiagnosticLogger.Noop,
        onBackgroundFailure = onBackgroundFailure,
    )

internal class AndroidMediampMediaPlayerFactory(
    private val capabilityCache: AndroidMediampCapabilityCache,
    private val playerCreator: (PlayerCapabilities) -> MediaPlayer,
) : MediaPlayerFactory {
    constructor(
        appContext: () -> Context,
        diagnosticLogger: PlayerDiagnosticLogger = PlayerDiagnosticLogger.Noop,
        onBackgroundFailure: ((message: String, cause: Throwable) -> Unit)? = null,
    ) : this(
        capabilityCache = androidMediampCapabilityCache,
        playerCreator = { capabilities ->
            AndroidMediampMediaPlayer(
                context = appContext(),
                capabilities = capabilities,
                diagnosticLogger = diagnosticLogger,
                onBackgroundFailure = onBackgroundFailure,
            )
        },
    )

    override val capabilities: PlayerCapabilities
        get() = capabilityCache.capabilities

    override suspend fun resolveCapabilities(): PlayerCapabilities =
        capabilityCache.resolveCapabilities()

    override suspend fun createPlayer(): MediaPlayer {
        val resolvedCapabilities = resolveCapabilities()
        return withContext(Dispatchers.Main.immediate) {
            playerCreator(resolvedCapabilities)
        }
    }
}
