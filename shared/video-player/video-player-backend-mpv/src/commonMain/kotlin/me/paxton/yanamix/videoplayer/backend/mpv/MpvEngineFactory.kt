package me.paxton.yanamix.videoplayer.backend.mpv

internal interface MpvEngineFactory {
    val runtimeProfile: MpvRuntimeProfile

    fun createEngine(): MpvEngine
}

internal class UnavailableMpvEngineFactory(
    override val runtimeProfile: MpvRuntimeProfile,
    private val reason: String,
) : MpvEngineFactory {
    override fun createEngine(): MpvEngine = UnavailableMpvEngine(runtimeProfile, reason)
}
