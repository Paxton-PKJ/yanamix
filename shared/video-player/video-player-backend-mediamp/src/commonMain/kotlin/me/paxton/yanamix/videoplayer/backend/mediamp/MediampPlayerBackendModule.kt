package me.paxton.yanamix.videoplayer.backend.mediamp

import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import org.koin.core.module.Module
import org.koin.core.scope.Scope
import org.koin.dsl.module

/** Both app entry points and host tests resolve this same platform binding. */
fun mediampPlayerBackendModule(
    onBackgroundFailure: (Scope.(message: String, cause: Throwable) -> Unit)? = null,
): Module = module {
    single<MediaPlayerFactory> {
        platformMediampFactory(
            onBackgroundFailure = onBackgroundFailure?.let { handler ->
                { message, cause -> handler(message, cause) }
            },
        )
    }
}

internal expect fun Scope.platformMediampFactory(
    onBackgroundFailure: ((message: String, cause: Throwable) -> Unit)? = null,
): MediaPlayerFactory
