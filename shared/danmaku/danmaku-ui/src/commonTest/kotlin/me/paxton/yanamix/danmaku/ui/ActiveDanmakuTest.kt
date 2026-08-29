package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.DanmakuSpan
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class ActiveDanmakuTest {

    @Test
    fun displayTextReusesRawAndSimplifiedInstancesAcrossFrames() {
        val active = ActiveDanmaku(
            danmaku = Danmaku(
                id = "1",
                providerId = "test",
                playTimeMs = 0,
                color = 0xFFFFFF,
                text = "fallback",
                location = DanmakuLocation.ROLLING,
                richContent = listOf(
                    DanmakuSpan.Text("後"),
                    DanmakuSpan.StyledRun("爲"),
                ),
            ),
            track = 0,
            entryTimeMs = 0,
        )

        val raw = active.displayText(convertToSimplified = false)
        val simplified = active.displayText(convertToSimplified = true)

        assertEquals("後爲", raw)
        assertEquals("后为", simplified)
        assertSame(raw, active.displayText(convertToSimplified = false))
        assertSame(simplified, active.displayText(convertToSimplified = true))
    }
}
