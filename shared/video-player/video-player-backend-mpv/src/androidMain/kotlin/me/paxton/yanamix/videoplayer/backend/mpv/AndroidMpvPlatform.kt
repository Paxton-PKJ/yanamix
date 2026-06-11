package me.paxton.yanamix.videoplayer.backend.mpv

internal actual fun platformMpvEngineFactory(): MpvEngineFactory = UnavailableMpvEngineFactory(
    runtimeProfile = androidMpvRuntimeProfile(),
    reason = "Android native binding is a Stage 6.5+ task. Expected jarnedemeulemeester/libmpv-android v1.0.0 or an equivalent gpu-next artifact so embedded image subtitles are decoded by libmpv.",
)
