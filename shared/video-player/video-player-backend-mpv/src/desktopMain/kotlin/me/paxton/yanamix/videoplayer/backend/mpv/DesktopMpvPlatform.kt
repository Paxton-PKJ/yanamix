package me.paxton.yanamix.videoplayer.backend.mpv

internal actual fun platformMpvEngineFactory(): MpvEngineFactory = UnavailableMpvEngineFactory(
    runtimeProfile = desktopMpvRuntimeProfile(System.getProperty("os.name")),
    reason = "Desktop native binding is a Stage 6.5+ task. Windows expects LGPL zhongfly/mpv-winbuild artifacts with --wid child-window rendering; Linux is not provided or tested in this stage.",
)

internal fun desktopMpvRuntimeProfile(osName: String): MpvRuntimeProfile {
    val normalized = osName.lowercase()
    return when {
        "windows" in normalized -> windowsMpvRuntimeProfile()
        "linux" in normalized -> linuxMpvRuntimeProfile()
        else -> unsupportedDesktopMpvRuntimeProfile()
    }
}
