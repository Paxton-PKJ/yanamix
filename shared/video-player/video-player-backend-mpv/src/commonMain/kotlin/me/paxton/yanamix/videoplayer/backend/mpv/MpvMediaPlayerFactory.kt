package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities

class MpvMediaPlayerFactory private constructor(
    private val engineFactory: MpvEngineFactory = platformMpvEngineFactory(),
    override val capabilities: PlayerCapabilities = mpvPlayerCapabilities(engineFactory.runtimeProfile),
) : MediaPlayerFactory {
    constructor() : this(platformMpvEngineFactory())

    internal constructor(engineFactory: MpvEngineFactory) : this(
        engineFactory = engineFactory,
        capabilities = mpvPlayerCapabilities(engineFactory.runtimeProfile),
    )

    override suspend fun createPlayer(): MediaPlayer = MpvMediaPlayer(
        engine = engineFactory.createEngine(),
        capabilities = capabilities,
    )
}
