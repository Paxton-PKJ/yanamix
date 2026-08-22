package me.paxton.yanamix.videoplayer.backend.mediamp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.videoplayer.api.MpvOption
import me.paxton.yanamix.videoplayer.api.VideoEnhancementMode

class MediampEngineSettingsTest {
    @Test
    fun enhancementModesRemainExplicit() {
        assertEquals(listOf(VideoEnhancementMode.Off, VideoEnhancementMode.Performance, VideoEnhancementMode.Quality), VideoEnhancementMode.entries)
    }

    @Test
    fun customOptionValuesAreStructured() {
        val option = MpvOption("gpu-api", "d3d11")
        assertTrue(option.name.isNotBlank())
        assertTrue(option.value.isNotBlank())
    }

    @Test
    fun colorProfileKeepsSdrColorManagementEnabled() {
        assertEquals(listOf("gpu-dumb-mode" to "no"), mediampRequiredColorOptions())
    }
}
