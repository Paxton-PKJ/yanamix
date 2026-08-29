package me.paxton.yanamix.videoplayer.backend.mediamp

import me.paxton.yanamix.videoplayer.api.MediaPlayerFactory
import me.paxton.yanamix.videoplayer.api.PlayerCacheSettings
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import kotlinx.coroutines.flow.Flow
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSink

internal actual fun platformMediampMediaPlayerFactory(
    @Suppress("UNUSED_PARAMETER") cacheSettings: PlayerCacheSettings?,
    @Suppress("UNUSED_PARAMETER") engineSettings: PlayerEngineSettings,
    @Suppress("UNUSED_PARAMETER") engineSettingsFlow: Flow<PlayerEngineSettings>,
    // Android 尚未接入 MediaMP 后端，故没有 mpv 日志可采集。接入时把该平台的 MediaMP 日志回调接到这个
    // sink 即可——数据模型、查看器、生命周期策略均无需改动（见 MpvLogSink 文档）。
    @Suppress("UNUSED_PARAMETER") logSink: MpvLogSink,
): MediaPlayerFactory =
    UnavailableMediampMediaPlayerFactory(
        reason = "Android MediaMP backend is not wired in this stage; the mpv backend remains the Android default.",
    )
