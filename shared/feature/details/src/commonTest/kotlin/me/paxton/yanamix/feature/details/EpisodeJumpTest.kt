package me.paxton.yanamix.feature.details

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.paxton.yanamix.domain.id.MediaId
import me.paxton.yanamix.domain.id.MediaRef
import me.paxton.yanamix.domain.id.ServerId
import me.paxton.yanamix.domain.media.EpisodeSummary

class EpisodeJumpTest {
    private val serverId = ServerId("server-1")
    private val episodes = listOf(
        episode("e1", 1),
        episode("e2", 2),
        episode("e3", 3),
        episode("e4", 4),
        episode("e5", 5),
    )

    @Test
    fun jumpNumberPrefersEpisodeNumberThenOneBasedIndex() {
        assertEquals(3, episodeJumpNumber(episodes[2], 2))
        assertEquals(4, episodeJumpNumber(episode("x", number = null), 3))
    }

    @Test
    fun jumpIndexUsesSelectedEpisodeThenPlaybackTarget() {
        val selected = MediaRef(serverId, MediaId("e4"))
        val preview = MediaRef(serverId, MediaId("e2"))
        assertEquals(3, episodeJumpIndex(episodes, selected, preview))
        assertEquals(1, episodeJumpIndex(episodes, selectedEpisodeRef = null, preview))
        assertEquals(0, episodeJumpIndex(episodes, selectedEpisodeRef = null, playbackTargetRef = null))
    }

    @Test
    fun maxNumberUsesTheLargerOfCountAndDisplayedNumbers() {
        assertEquals(5, episodeJumpMaxNumber(episodes))
        val sparse = listOf(episode("a", 1), episode("b", 12))
        assertEquals(12, episodeJumpMaxNumber(sparse))
    }

    @Test
    fun filterKeepsDigitsAndASingleLeadingMinus() {
        assertEquals("12", filterEpisodeJumpInput("1a2"))
        assertEquals("-3", filterEpisodeJumpInput("-3"))
        assertEquals("-3", filterEpisodeJumpInput("--3"))
        assertEquals("31", filterEpisodeJumpInput("3-1"))
        assertEquals("", filterEpisodeJumpInput("abc"))
    }

    @Test
    fun emptyOrNonIntegerInputDoesNotResolve() {
        assertNull(resolveEpisodeJumpInput(episodes, ""))
        assertNull(resolveEpisodeJumpInput(episodes, "   "))
        assertNull(resolveEpisodeJumpInput(episodes, "-"))
        assertNull(resolveEpisodeJumpInput(episodes, "abc"))
        assertNull(resolveEpisodeJumpInput(emptyList(), "1"))
    }

    @Test
    fun validInputSelectsMatchingEpisode() {
        assertEquals("e3", resolveEpisodeJumpInput(episodes, "3")?.id?.value)
        assertEquals("e1", resolveEpisodeJumpInput(episodes, "1")?.id?.value)
        assertEquals("e5", resolveEpisodeJumpInput(episodes, "5")?.id?.value)
    }

    @Test
    fun inputBelowOneClampsToFirstEpisode() {
        assertEquals("e1", resolveEpisodeJumpInput(episodes, "0")?.id?.value)
        assertEquals("e1", resolveEpisodeJumpInput(episodes, "-8")?.id?.value)
    }

    @Test
    fun inputAboveMaxClampsToLastEpisode() {
        assertEquals("e5", resolveEpisodeJumpInput(episodes, "6")?.id?.value)
        assertEquals("e5", resolveEpisodeJumpInput(episodes, "99")?.id?.value)
        assertEquals("e5", resolveEpisodeJumpInput(episodes, "9999999999")?.id?.value)
    }

    @Test
    fun firstAndLastAreListEndsNotPlusOrMinusOne() {
        val current = episodes[2]
        assertEquals("e1", episodes.first().id.value)
        assertEquals("e5", episodes.last().id.value)
        assertEquals("e3", current.id.value)
        assertEquals(false, episodes.first().id == episodes[episodes.indexOf(current) - 1].id)
        assertEquals(false, episodes.last().id == episodes[episodes.indexOf(current) + 1].id)
    }

    @Test
    fun visibleCountIsFixedAndOddSoTheCenterSlotExists() {
        assertEquals(5, EpisodeJumpVisibleCount)
        assertEquals(1, EpisodeJumpVisibleCount % 2)
    }

    private fun episode(id: String, number: Int?) = EpisodeSummary(
        id = MediaId(id),
        title = "Episode ${number ?: id}",
        seasonNumber = 1,
        episodeNumber = number,
    )
}
