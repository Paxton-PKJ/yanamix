package me.paxton.yanamix.videoplayer.backend.mediamp

import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import org.koin.core.module.Module
import org.koin.core.scope.Scope
import org.koin.dsl.module

/** Both app entry points and host tests resolve this same platform binding. */
fun mediampPlayerBackendModule(): Module = module {
    single<MediaPlayerFactory> { platformMediampFactory() }
}

internal expect fun Scope.platformMediampFactory(): MediaPlayerFactory
