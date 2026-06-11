package me.paxton.yanamix.videoplayer.backend.mpv

internal data class MpvRuntimeProfile(
    val platform: MpvRuntimePlatform,
    val nativeArtifact: MpvNativeArtifact,
    val desktopRenderBinding: MpvDesktopRenderBinding = MpvDesktopRenderBinding.NotApplicable,
    val nativeRuntimeProvided: Boolean,
)

internal enum class MpvRuntimePlatform {
    Android,
    Windows,
    Linux,
    UnsupportedDesktop,
}

internal enum class MpvNativeArtifact {
    MediaKitLibmpvAndroidVideoBuildLgplFull,
    ZhongflyMpvWinbuildLgpl,
    NotProvided,
}

internal enum class MpvDesktopRenderBinding {
    WindowId,
    NotApplicable,
}

internal fun androidMpvRuntimeProfile(): MpvRuntimeProfile = MpvRuntimeProfile(
    platform = MpvRuntimePlatform.Android,
    nativeArtifact = MpvNativeArtifact.MediaKitLibmpvAndroidVideoBuildLgplFull,
    nativeRuntimeProvided = true,
)

internal fun windowsMpvRuntimeProfile(): MpvRuntimeProfile = MpvRuntimeProfile(
    platform = MpvRuntimePlatform.Windows,
    nativeArtifact = MpvNativeArtifact.ZhongflyMpvWinbuildLgpl,
    desktopRenderBinding = MpvDesktopRenderBinding.WindowId,
    nativeRuntimeProvided = true,
)

internal fun linuxMpvRuntimeProfile(): MpvRuntimeProfile = MpvRuntimeProfile(
    platform = MpvRuntimePlatform.Linux,
    nativeArtifact = MpvNativeArtifact.NotProvided,
    nativeRuntimeProvided = false,
)

internal fun unsupportedDesktopMpvRuntimeProfile(): MpvRuntimeProfile = MpvRuntimeProfile(
    platform = MpvRuntimePlatform.UnsupportedDesktop,
    nativeArtifact = MpvNativeArtifact.NotProvided,
    nativeRuntimeProvided = false,
)
