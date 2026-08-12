package me.paxton.yanamix.videoplayer.backend.mpv

import me.paxton.yanamix.videoplayer.api.MediaPlayer
import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import me.paxton.yanamix.videoplayer.api.PlayerCapabilities

class MpvMediaPlayerFactory private constructor(
    private val engineFactory: MpvEngineFactory = platformMpvEngineFactory(null),
    override val capabilities: PlayerCapabilities = mpvPlayerCapabilities(engineFactory.runtimeProfile),
) : MediaPlayerFactory {
    /**
     * @param cacheSettings 播放缓存配置（来自「设置 → 播放器」）。null＝用 mpv/上游默认值。
     * 缓存容量在引擎初始化时写入，故与后端切换同为「下次进入播放页生效」。
     */
    constructor(cacheSettings: PlayerCacheSettings? = null) : this(platformMpvEngineFactory(cacheSettings))

    internal constructor(engineFactory: MpvEngineFactory) : this(
        engineFactory = engineFactory,
        capabilities = mpvPlayerCapabilities(engineFactory.runtimeProfile),
    )

    override suspend fun createPlayer(): MediaPlayer = MpvMediaPlayer(
        engine = engineFactory.createEngine(),
        capabilities = capabilities,
    )
}
