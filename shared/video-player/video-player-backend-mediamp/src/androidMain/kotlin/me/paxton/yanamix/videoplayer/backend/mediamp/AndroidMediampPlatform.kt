package me.paxton.yanamix.videoplayer.backend.mediamp

import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings

internal actual fun platformMediampMediaPlayerFactory(
    @Suppress("UNUSED_PARAMETER") cacheSettings: PlayerCacheSettings?,
): MediaPlayerFactory =
    UnavailableMediampMediaPlayerFactory(
        reason = "Android MediaMP backend is not wired in this stage; the mpv backend remains the Android default.",
    )
