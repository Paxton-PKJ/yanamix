package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings

internal actual fun platformMpvEngineFactory(cacheSettings: PlayerCacheSettings?): MpvEngineFactory =
    AndroidMpvEngineFactory(cacheSettings = cacheSettings)
