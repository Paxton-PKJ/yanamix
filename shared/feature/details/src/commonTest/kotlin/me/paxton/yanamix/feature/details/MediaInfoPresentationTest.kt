package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.paxton.yanamix.videoplayer.api.CachedPlaybackSource

class MediaInfoPresentationTest {
    private fun source(id: String) = CachedPlaybackSource(id = id)

    @Test
    fun selectedSourceMovesToFrontAndKeepsRelativeOrderOfTheRest() {
        val sources = listOf(source("a"), source("b"), source("c"))
        assertEquals(
            listOf("b", "a", "c"),
            orderedMediaInfoSources(sources, selectedSourceId = "b").map { it.id },
        )
    }

    @Test
    fun alreadyFirstSelectedSourceKeepsOriginalOrder() {
        val sources = listOf(source("a"), source("b"))
        assertEquals(
            listOf("a", "b"),
            orderedMediaInfoSources(sources, selectedSourceId = "a").map { it.id },
        )
    }

    @Test
    fun unknownSelectionLeavesOriginalOrder() {
        val sources = listOf(source("a"), source("b"))
        assertEquals(
            listOf("a", "b"),
            orderedMediaInfoSources(sources, selectedSourceId = "missing").map { it.id },
        )
        assertEquals(
            listOf("a", "b"),
            orderedMediaInfoSources(sources, selectedSourceId = null).map { it.id },
        )
    }

    @Test
    fun metaLineJoinsContainerSizeAndDate() {
        assertEquals("mkv · 2.1 GB · 2024-05-02 10:00:00", mediaInfoMetaLine("mkv", "2.1 GB", "2024-05-02 10:00:00"))
    }

    @Test
    fun pageContentWaitsForRegisterThenIdle() {
        val gate = PageContentSettleGate()
        assertEquals(false, gate.isSettled(registrationEpoch = 4, running = false))
        assertEquals(false, gate.isSettled(registrationEpoch = 5, running = true))
        assertEquals(true, gate.isSettled(registrationEpoch = 5, running = false))
    }

    @Test
    fun pageContentStaysHiddenWhileTransitionRunsAfterRegister() {
        val gate = PageContentSettleGate()
        gate.isSettled(registrationEpoch = 1, running = false)
        assertEquals(false, gate.isSettled(registrationEpoch = 2, running = true))
        assertEquals(false, gate.isSettled(registrationEpoch = 2, running = true))
    }

    @Test
    fun pageContentStaysSettledAfterIdle() {
        val gate = PageContentSettleGate()
        gate.isSettled(registrationEpoch = 1, running = false)
        gate.isSettled(registrationEpoch = 2, running = true)
        assertEquals(true, gate.isSettled(registrationEpoch = 2, running = false))
        assertEquals(true, gate.isSettled(registrationEpoch = 2, running = false))
    }

    @Test
    fun trackFieldValuesShareTheSameColumnX() {
        val labelColumn = trackFieldLabelColumnWidth(listOf(24, 80, 40), maxWidth = 200)
        assertEquals(80, labelColumn)
        val valueX = trackFieldValueColumnX(labelColumn, spacingPx = 8)
        assertEquals(88, valueX)
        listOf(24, 80, 40).forEach { _ ->
            assertEquals(valueX, trackFieldValueColumnX(labelColumn, spacingPx = 8))
        }
    }

    @Test
    fun trackFieldLabelColumnDoesNotExceedCardWidth() {
        assertEquals(120, trackFieldLabelColumnWidth(listOf(80, 300), maxWidth = 120))
        assertEquals(0, trackFieldLabelColumnWidth(listOf(80), maxWidth = 0))
        assertEquals(0, trackFieldLabelColumnWidth(emptyList(), maxWidth = 200))
    }

    @Test
    fun metaLineOmitsMissingFields() {
        assertEquals("mkv · 2.1 GB", mediaInfoMetaLine("mkv", "2.1 GB", null))
        assertEquals("2.1 GB", mediaInfoMetaLine("  ", "2.1 GB", null))
        assertNull(mediaInfoMetaLine(null, null, null))
        assertNull(mediaInfoMetaLine(" ", "", "  "))
    }
}
