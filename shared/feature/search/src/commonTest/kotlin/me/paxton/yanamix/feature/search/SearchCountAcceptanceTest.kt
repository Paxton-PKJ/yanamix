package me.paxton.yanamix.feature.search

import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.settings.AppDisplayLanguage
import me.paxton.yanamix.domain.settings.AppLanguageSettings

/**
 * Acceptance test for [resolveSearchStrings] count formatting across 0/1/2 under the locked display language.
 */
class SearchCountAcceptanceTest {

    @Test
    fun resultCountAndEpisodeCountCoverZeroOneTwo() {
        assertEquals(AppDisplayLanguage.SimplifiedChinese, AppLanguageSettings.lockedDisplayLanguage)
        val strings = resolveSearchStrings(AppLanguageSettings.lockedDisplayLanguage)

        assertEquals("0 个结果", strings.resultCount(0))
        assertEquals("1 个结果", strings.resultCount(1))
        assertEquals("2 个结果", strings.resultCount(2))

        assertEquals("0 集", strings.episodeCount(0))
        assertEquals("1 集", strings.episodeCount(1))
        assertEquals("2 集", strings.episodeCount(2))
    }
}
