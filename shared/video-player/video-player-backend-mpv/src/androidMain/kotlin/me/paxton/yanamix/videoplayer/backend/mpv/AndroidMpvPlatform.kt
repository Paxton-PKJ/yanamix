package me.paxton.yanamix.videoplayer.backend.mpv

internal actual fun platformMpvEngineFactory(): MpvEngineFactory = UnavailableMpvEngineFactory(
    runtimeProfile = androidMpvRuntimeProfile(),
    reason = "Android native binding is a Stage 6.5+ task. Expected LGPL full native artifacts from media-kit/libmpv-android-video-build so embedded image subtitles are decoded by libmpv.",
)
