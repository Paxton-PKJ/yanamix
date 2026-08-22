package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings

/**
 * 自构建 mpv 后端的工厂。缓存行为沿用各平台引擎的内置选项，不接受应用设置下发
 * （见 [mpvPlayerBackendModule] 的说明）。
 */
class MpvMediaPlayerFactory private constructor(
    private val engineFactory: MpvEngineFactory,
    private val engineSettings: PlayerEngineSettings = PlayerEngineSettings(),
    override val capabilities: PlayerCapabilities = mpvPlayerCapabilities(engineFactory.runtimeProfile),
) : MediaPlayerFactory {
    constructor(settings: PlayerEngineSettings = PlayerEngineSettings()) : this(platformMpvEngineFactory(), settings)

    internal constructor(engineFactory: MpvEngineFactory) : this(
        engineFactory = engineFactory,
        capabilities = mpvPlayerCapabilities(engineFactory.runtimeProfile),
    )

    override suspend fun createPlayer(): MediaPlayer = MpvMediaPlayer(
        engine = engineFactory.createEngine(engineSettings),
        capabilities = capabilities,
    )
}
