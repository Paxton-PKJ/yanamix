package me.paxton.yanamix.videoplayer.backend.mpv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class AndroidMpvSurfaceOutputTest {
    @Test
    fun holderDestructionAndLaterUnbindDisableOutputOnlyOnce() {
        val commands = mutableListOf<String>()
        val output = AndroidMpvSurfaceOutput { key, value ->
            commands += "$key=$value"
            MpvEngineResult.Success(Unit)
        }
        repeat(2) { assertIs<MpvEngineResult.Success<Unit>>(output.detach()) }
        assertEquals(listOf("force-window=no", "vo=null", "wid=0"), commands)
    }

    @Test
    fun rejectedShutdownDoesNotClearTheWindowOrClaimSuccess() {
        val commands = mutableListOf<String>()
        val output = AndroidMpvSurfaceOutput { key, _ ->
            commands += key
            if (key == "vo") MpvEngineResult.Failure(MpvEngineFailure(MpvEngineOperation.UnbindSurface, "busy"))
            else MpvEngineResult.Success(Unit)
        }
        assertIs<MpvEngineResult.Failure>(output.detach())
        assertEquals(listOf("force-window", "vo"), commands)
        output.retireForDestruction()
        output.detach()
        assertEquals(listOf("force-window", "vo"), commands)
    }
}
