package me.paxton.yanamix.videoplayer.backend.mpv

internal actual fun platformMpvEngineFactory(
    @Suppress("UNUSED_PARAMETER") cacheSettings: me.paxton.yanamix.videoplayer.api.PlayerCacheSettings?,
): MpvEngineFactory {
    val profile = desktopMpvRuntimeProfile(System.getProperty("os.name"))
    return when (profile.platform) {
        MpvRuntimePlatform.Windows -> WindowsMpvEngineFactory()
        MpvRuntimePlatform.Linux,
        MpvRuntimePlatform.UnsupportedDesktop,
        -> UnavailableMpvEngineFactory(
            runtimeProfile = profile,
            reason = "Desktop native runtime is only implemented for Windows --wid in Stage 6. Linux is not provided or tested in this stage.",
        )
        MpvRuntimePlatform.Android -> UnavailableMpvEngineFactory(
            runtimeProfile = profile,
            reason = "Android is not a desktop platform.",
        )
    }
}

internal fun desktopMpvRuntimeProfile(osName: String): MpvRuntimeProfile {
    val normalized = osName.lowercase()
    return when {
        "windows" in normalized -> windowsMpvRuntimeProfile()
        "linux" in normalized -> linuxMpvRuntimeProfile()
        else -> unsupportedDesktopMpvRuntimeProfile()
    }
}
