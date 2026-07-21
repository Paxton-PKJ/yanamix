package me.paxton.yanamix.videoplayer.backend.mediamp

import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory

internal actual fun platformMediampMediaPlayerFactory(): MediaPlayerFactory =
    UnavailableMediampMediaPlayerFactory(
        reason = "Android MediaMP backend is not wired in this stage; the mpv backend remains the Android default.",
    )
