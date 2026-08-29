package me.paxton.yanamix.videoplayer.backend.mpv

internal interface MpvEngineFactory {
    val runtimeProfile: MpvRuntimeProfile

    fun createEngine(settings: me.paxton.yanamix.videoplayer.api.PlayerEngineSettings = me.paxton.yanamix.videoplayer.api.PlayerEngineSettings()): MpvEngine
}

internal class UnavailableMpvEngineFactory(
    override val runtimeProfile: MpvRuntimeProfile,
    private val reason: String,
) : MpvEngineFactory {
    override fun createEngine(settings: me.paxton.yanamix.videoplayer.api.PlayerEngineSettings): MpvEngine = UnavailableMpvEngine(runtimeProfile, reason)
}
