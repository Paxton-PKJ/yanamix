package me.paxton.yanamix.playback.resolver

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import me.paxton.yanamix.datasource.api.DatasourceAudioTrack
import me.paxton.yanamix.datasource.api.DatasourceSubtitleTrack
import me.paxton.yanamix.domain.error.DomainResult
import me.paxton.yanamix.playback.testing.datasourcePlaybackFixture
import me.paxton.yanamix.playback.testing.directPlaybackSourceFixture
import me.paxton.yanamix.playback.testing.fakePlayerCapabilities
import me.paxton.yanamix.videoplayer.api.PlayerMedia

/**
 * 中文脚本偏好（work 2676d3de 第 10 项）：简繁两个别名集合共享 zh/zho/chi/cmn，修复前任何中文轨都算命中，
 * 调用方按轨道顺序取第一个，于是偏好 zh-Hans 时会选中排在前面的 zh-Hant。
 *
 * 排序规则：脚本一致（或双方都无脚本）最先；一方无脚本（chi/zho/zh）其次；简繁互配最后，但仍算命中，
 * 保证原来能命中的轨道不会变成不命中。
 */
class LanguagePreferenceOrderTest {
    private val resolver = DefaultPlaybackResolver()

    @Test
    fun simplifiedPreferenceSelectsSimplifiedTrackEvenWhenTraditionalComesFirst() {
        val selected = selectedSubtitle(
            preferred = "zh-Hans",
            "sub-hant" to "zh-Hant",
            "sub-hans" to "zh-Hans",
        )

        assertEquals("sub-hans", selected)
    }

    @Test
    fun traditionalPreferenceSelectsTraditionalTrackEvenWhenSimplifiedComesFirst() {
        val selected = selectedSubtitle(
            preferred = "zh-TW",
            "sub-hans" to "zh-CN",
            "sub-hant" to "zh-HK",
        )

        assertEquals("sub-hant", selected)
    }

    @Test
    fun scriptlessChineseTrackRanksBetweenExactScriptAndCrossScript() {
        assertEquals(
            "sub-chi",
            selectedSubtitle(preferred = "zh-Hans", "sub-hant" to "zh-Hant", "sub-chi" to "chi"),
            "无脚本标签（chi）应排在繁体之前",
        )
        assertEquals(
            "sub-hans",
            selectedSubtitle(preferred = "zh-Hans", "sub-zho" to "zho", "sub-hans" to "zh-Hans"),
            "脚本一致应排在无脚本标签之前",
        )
    }

    @Test
    fun crossScriptTrackStillMatchesWhenNothingCloserExists() {
        assertEquals("sub-hant", selectedSubtitle(preferred = "zh-Hans", "sub-eng" to "eng", "sub-hant" to "zh-Hant"))
    }

    @Test
    fun scriptlessPreferenceKeepsTrackOrderAmongScriptedTracks() {
        assertEquals("sub-hant", selectedSubtitle(preferred = "chi", "sub-hant" to "zh-Hant", "sub-hans" to "zh-Hans"))
        assertEquals(
            "sub-zho",
            selectedSubtitle(preferred = "chi", "sub-hant" to "zh-Hant", "sub-zho" to "zho"),
            "无脚本偏好下，同为无脚本的轨道是精确匹配",
        )
    }

    @Test
    fun audioSelectionAndOrderingUseTheSameRanking() {
        val media = resolve(
            preferredAudio = "zh-Hans",
            audio = listOf(
                DatasourceAudioTrack("audio-hant", "aac", "zh-Hant", "Cantonese"),
                DatasourceAudioTrack("audio-eng", "aac", "eng", "English", isDefault = true),
                DatasourceAudioTrack("audio-hans", "aac", "zh-Hans", "Mandarin"),
            ),
        )

        assertEquals("audio-hans", media.sources.single().selectedTracks.audioTrackId)
        assertEquals(listOf("audio-hans", "audio-hant", "audio-eng"), media.tracks.audio.map { it.id })
    }

    @Test
    fun nonChineseLanguagesKeepPlainAliasMatching() {
        assertTrue("eng".matchesLanguagePreference("en"))
        assertTrue("jpn".matchesLanguagePreference("ja-JP"))
        assertEquals(false, "eng".matchesLanguagePreference("jpn"))
    }

    private fun selectedSubtitle(preferred: String, vararg tracks: Pair<String, String>): String? {
        val media = resolve(
            preferredSubtitle = preferred,
            subtitles = tracks.map { (id, language) ->
                DatasourceSubtitleTrack(id, "srt", language, id, external = false)
            },
        )
        return media.sources.single().selectedTracks.subtitleTrackId
    }

    private fun resolve(
        preferredAudio: String? = null,
        preferredSubtitle: String? = null,
        audio: List<DatasourceAudioTrack> = listOf(DatasourceAudioTrack("audio-1", "aac", "jpn", "Japanese")),
        subtitles: List<DatasourceSubtitleTrack> = emptyList(),
    ): PlayerMedia {
        val result = resolver.resolve(
            playback = datasourcePlaybackFixture(
                sources = listOf(directPlaybackSourceFixture(audioTracks = audio, subtitleTracks = subtitles)),
            ),
            preference = PlaybackPreference(
                preferredAudioLanguage = preferredAudio,
                preferredSubtitleLanguage = preferredSubtitle,
            ),
            capabilities = fakePlayerCapabilities(),
        )
        return assertIs<DomainResult.Success<PlayerMedia>>(result).value
    }
}
