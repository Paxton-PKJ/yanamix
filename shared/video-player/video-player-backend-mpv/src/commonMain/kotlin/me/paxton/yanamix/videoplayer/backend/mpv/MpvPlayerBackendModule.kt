package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module

fun mpvPlayerBackendModule(): Module = module {
    single { MpvMediaPlayerFactory() } bind MediaPlayerFactory::class
}
