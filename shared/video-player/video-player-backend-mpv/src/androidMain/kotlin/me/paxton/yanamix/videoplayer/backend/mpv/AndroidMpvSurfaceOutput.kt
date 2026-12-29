package me.paxton.yanamix.videoplayer.backend.mpv

// The SurfaceHolder callback and the player's asynchronous unbind may race. The callback
// only touches this native output, never waits on a coroutine or calls back into Compose.
internal class AndroidMpvSurfaceOutput(
    private val setProperty: (String, String) -> MpvEngineResult<Unit>,
) {
    private var retired = false

    @Synchronized
    fun detach(): MpvEngineResult<Unit> {
        if (!retired) {
            for ((name, value) in listOf("force-window" to "no", "vo" to "null", "wid" to "0")) {
                val result = setProperty(name, value)
                if (result is MpvEngineResult.Failure) return result
            }
            retired = true
        }
        return MpvEngineResult.Success(Unit)
    }

    @Synchronized
    fun retireForDestruction() {
        retired = true
    }
}
