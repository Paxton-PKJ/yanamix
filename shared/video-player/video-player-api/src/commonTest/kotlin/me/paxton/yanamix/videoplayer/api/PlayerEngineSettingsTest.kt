package me.paxton.yanamix.videoplayer.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PlayerEngineSettingsTest {
    @Test
    fun parsesOptionsAndKeepsEqualsInValue() {
        val result = assertIs<MpvOptionsParseResult.Success>(parseMpvOptions("hwdec=auto\nprofile=fast=a=b\n"))
        assertEquals(listOf(MpvOption("hwdec", "auto"), MpvOption("profile", "fast=a=b")), result.options)
    }

    @Test
    fun rejectsMalformedNonEmptyLine() {
        val result = assertIs<MpvOptionsParseResult.Invalid>(parseMpvOptions("hwdec=auto\ninvalid"))
        assertEquals(2, result.lineNumber)
        assertEquals("invalid", result.line)
    }
}
