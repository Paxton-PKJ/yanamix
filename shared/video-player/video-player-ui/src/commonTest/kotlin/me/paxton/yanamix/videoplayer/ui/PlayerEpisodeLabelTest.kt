package me.paxton.yanamix.videoplayer.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import me.paxton.yanamix.videoplayer.api.PlayerEpisode
import me.paxton.yanamix.videoplayer.api.PlayerEpisodeContext
import me.paxton.yanamix.videoplayer.api.PlayerMedia

class PlayerEpisodeLabelTest {
    private fun media(
        title: String? = null,
        context: PlayerEpisodeContext? = null,
    ): PlayerMedia = PlayerMedia(id = "m", sources = emptyList(), title = title, episodeContext = context)

    @Test
    fun episodeLabelUsesSeasonEpisodeCodeAndTitle() {
        val context = PlayerEpisodeContext(
            episodes = listOf(PlayerEpisode(id = "e1", title = "Pilot", seasonNumber = 1, episodeNumber = 2)),
            currentIndex = 0,
        )
        assertEquals("S01E02 · Pilot", media(title = "Series", context = context).episodeLabel())
    }

    @Test
    fun episodeLabelFallsBackToTitleWhenNumbersUnknown() {
        val context = PlayerEpisodeContext(
            episodes = listOf(PlayerEpisode(id = "e1", title = "Special")),
            currentIndex = 0,
        )
        assertEquals("Special", media(context = context).episodeLabel())
    }

    @Test
    fun movieLabelIsTitleOnlyWithoutEpisodeCode() {
        assertEquals("The Movie", media(title = "The Movie").episodeLabel())
    }

    @Test
    fun labelIsNullWhenNoTitleOrEpisode() {
        assertNull(media().episodeLabel())
    }

    @Test
    fun episodeCodeFormatsTwoDigitsAndHandlesPartialNumbers() {
        assertEquals("S01E02", episodeCode(1, 2))
        assertEquals("S10E11", episodeCode(10, 11))
        assertEquals("S03", episodeCode(3, null))
        assertEquals("E04", episodeCode(null, 4))
        assertNull(episodeCode(null, null))
    }
}
