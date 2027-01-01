package me.paxton.yanamix.danmaku

import java.awt.EventQueue
import java.awt.Frame
import java.awt.GraphicsEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import me.paxton.yanamix.danmaku.ui.ComposeDanmakuFrameSource
import org.junit.Assume.assumeFalse

class ConfiguredDanmakuFrameSourceTest {
    @Test
    fun defaultsToVblankOnWindowsAndComposeOnNonWindows() {
        assertEquals("vblank", configuredDanmakuFrameSource(mode = null, osName = "Windows 11"))
        assertEquals("compose", configuredDanmakuFrameSource(mode = null, osName = "Linux"))
        assertEquals("compose", configuredDanmakuFrameSource(mode = null, osName = "Mac OS X"))
    }

    @Test
    fun respectsExplicitOverridesAndRejectsInvalidValues() {
        assertEquals("compose", configuredDanmakuFrameSource(mode = "compose", osName = "Windows 11"))
        assertEquals("vblank", configuredDanmakuFrameSource(mode = "vblank", osName = "Linux"))
        assertFailsWith<IllegalStateException> {
            configuredDanmakuFrameSource(mode = "unknown", osName = "Linux")
        }
    }

    @Test
    fun ownerSelectsComposeDanmakuFrameSourceForLinuxDefault() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val owner = DesktopDanmakuFrameSourceOwner(
            mode = configuredDanmakuFrameSource(mode = null, osName = "Linux"),
            createWindowSource = { error("WindowVBlankFrameSource must not be created on Linux default") },
        )
        EventQueue.invokeAndWait {
            val frame = Frame("Linux danmaku frame source test")
            try {
                val source = owner.sourceFor(frame, mainWindowContainsPlayer = true)
                assertSame(ComposeDanmakuFrameSource, source)
            } finally {
                owner.close()
                frame.dispose()
            }
        }
    }
}
