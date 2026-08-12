package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings

internal expect fun platformMpvEngineFactory(cacheSettings: PlayerCacheSettings?): MpvEngineFactory
