package me.paxton.yanamix.platform.api.file

import java.awt.Desktop
import kotlin.test.Test
import kotlin.test.assertEquals

class RevealDirectoryDesktopTest {
    @Test
    fun canRevealDirectoryMatchesDesktopSupported() {
        val expected = Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)
        assertEquals(expected, canRevealDirectory)
    }
}
