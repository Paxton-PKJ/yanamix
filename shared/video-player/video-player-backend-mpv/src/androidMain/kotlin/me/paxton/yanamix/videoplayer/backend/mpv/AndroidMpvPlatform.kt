package me.paxton.yanamix.videoplayer.backend.mpv

internal actual fun platformMpvEngineFactory(): MpvEngineFactory = AndroidMpvEngineFactory()
