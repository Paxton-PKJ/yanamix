package me.paxton.yanamix.ui.mediaselect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.videoplayer.api.PlayerMediaSource
import me.paxton.yanamix.videoplayer.api.PlayerTracks
import me.paxton.yanamix.videoplayer.api.PlayerVideoTrack

class MediaVersionNameCleanerTest {
    private val frieren = MediaVersionNameContext(
        mediaTitle = "Sousou no Frieren",
        seasonNumber = 1,
        episodeNumber = 1,
        isEpisode = true,
    )

    private val lastOfUs = MediaVersionNameContext(
        mediaTitle = "The Last of Us",
        seasonNumber = 1,
        episodeNumber = 3,
        isEpisode = true,
    )

    private val bocchi = MediaVersionNameContext(
        mediaTitle = "Bocchi the Rock!",
        seasonNumber = 1,
        episodeNumber = 1,
        isEpisode = true,
    )

    @Test
    fun stripsSpaceSeparatedMediaTitleAndEpisodeAndResolution() {
        assertEquals(
            "[Lilith-Raws] [Baha][WEB-DL][AVC AAC][CHT]",
            cleanVersionFileName(
                "[Lilith-Raws] Sousou no Frieren - 01 [Baha][WEB-DL][1080p][AVC AAC][CHT].mkv",
                frieren,
            ),
        )
    }

    @Test
    fun stripsDotSeparatedMediaTitleAndSeasonEpisodeCombo() {
        assertEquals(
            "WEB-DL.DV.HEVC.Atmos",
            cleanVersionFileName(
                "The.Last.of.Us.S01E03.2160p.WEB-DL.DV.HEVC.Atmos.mkv",
                lastOfUs,
            ),
        )
    }

    @Test
    fun stripsUnderscoreSeparatedMediaTitle() {
        assertEquals(
            "WEB-DL_x264_DTS",
            cleanVersionFileName(
                "The_Last_of_Us_S01E03_1080p_WEB-DL_x264_DTS.mkv",
                lastOfUs,
            ),
        )
    }

    @Test
    fun stripsHyphenSeparatedMediaTitle() {
        assertEquals(
            "[ANi] [Baha][WEB-DL][AAC AVC][CHT]",
            cleanVersionFileName(
                "[ANi] Sousou-no-Frieren - 01 [1080P][Baha][WEB-DL][AAC AVC][CHT].mp4",
                frieren,
            ),
        )
    }

    @Test
    fun stripsAnimeBracketEpisodeAndResolutionInsideQualityToken() {
        assertEquals(
            "[VCB-Studio] [Ma10p][x265_flac]",
            cleanVersionFileName(
                "[VCB-Studio] Bocchi the Rock! [01][Ma10p_1080p][x265_flac].mkv",
                bocchi,
            ),
        )
    }

    @Test
    fun stripsS01DotE03Form() {
        assertEquals(
            "WEB-DL.HEVC",
            cleanVersionFileName(
                "The.Last.of.Us.S01.E03.1080p.WEB-DL.HEVC.mkv",
                lastOfUs,
            ),
        )
    }

    @Test
    fun stripsS1E1Form() {
        assertEquals(
            "BluRay.x264.DTS",
            cleanVersionFileName(
                "The.Last.of.Us.S1E3.1080p.BluRay.x264.DTS.mkv",
                lastOfUs,
            ),
        )
    }

    @Test
    fun strips1x01Form() {
        assertEquals(
            "WEB-DL.HEVC",
            cleanVersionFileName(
                "The.Last.of.Us.1x03.1080p.WEB-DL.HEVC.mkv",
                lastOfUs,
            ),
        )
    }

    @Test
    fun stripsEp01Form() {
        assertEquals(
            "[Group] [WEB-DL][CHT]",
            cleanVersionFileName(
                "[Group] Sousou no Frieren EP01 [1080p][WEB-DL][CHT].mkv",
                frieren,
            ),
        )
    }

    @Test
    fun stripsChineseEpisodeMarker() {
        assertEquals(
            "[Group] [WEB-DL]",
            cleanVersionFileName(
                "[Group] Sousou no Frieren 第01集 [1080p][WEB-DL].mkv",
                frieren,
            ),
        )
        assertEquals(
            "[Group] [WEB-DL]",
            cleanVersionFileName(
                "[Group] Sousou no Frieren 第1集 [1080p][WEB-DL].mkv",
                frieren,
            ),
        )
    }

    @Test
    fun strips4kAndUhdAndFullHd() {
        assertEquals(
            "WEB-DL.HEVC",
            cleanVersionFileName("The.Last.of.Us.S01E03.4K.WEB-DL.HEVC.mkv", lastOfUs),
        )
        assertEquals(
            "BluRay.HEVC",
            cleanVersionFileName("The.Last.of.Us.S01E03.UHD.BluRay.HEVC.mkv", lastOfUs),
        )
        assertEquals(
            "WEB-DL.AVC",
            cleanVersionFileName("The.Last.of.Us.S01E03.Full HD.WEB-DL.AVC.mkv", lastOfUs),
        )
    }

    @Test
    fun stripsPixelDimensionsAsAWhole() {
        assertEquals(
            "BluRay.x264",
            cleanVersionFileName(
                "The.Last.of.Us.S01E03.1920x1080.BluRay.x264.mkv",
                lastOfUs,
            ),
        )
    }

    @Test
    fun numericTitle86IsOnlyRemovedAsAWholeTitleToken() {
        val context = MediaVersionNameContext(
            mediaTitle = "86",
            seasonNumber = 1,
            episodeNumber = 1,
            isEpisode = true,
        )
        assertEquals(
            "[Group] [WEB-DL]",
            cleanVersionFileName("[Group] 86 - 01 [1080p][WEB-DL].mkv", context),
        )
        assertEquals(
            "WEB-DL",
            cleanVersionFileName("86.S01E01.1080p.WEB-DL.mkv", context),
        )
        val unrelated = cleanVersionFileName(
            "Something.S01E86.1080p.WEB-DL.mkv",
            context,
        )
        assertTrue(unrelated.contains("E86"), "got $unrelated")
        assertTrue(!unrelated.contains("1080"), "got $unrelated")
    }

    @Test
    fun doesNotStripCodecsBitDepthHdrAudioLanguageOrUnknownTokens() {
        val cleaned = cleanVersionFileName(
            "[Lilith-Raws] Sousou no Frieren - 01 [Baha][WEB-DL][1080p][AVC AAC][CHT][x264][x265][10bit][HDR][DV][Atmos][REMUX][BluRay].mkv",
            frieren,
        )
        listOf(
            "Lilith-Raws",
            "Baha",
            "WEB-DL",
            "AVC AAC",
            "CHT",
            "x264",
            "x265",
            "10bit",
            "HDR",
            "DV",
            "Atmos",
            "REMUX",
            "BluRay",
        ).forEach { token ->
            assertTrue(cleaned.contains(token), "missing $token in $cleaned")
        }
        assertTrue(!cleaned.contains("1080"), "got $cleaned")
        assertTrue(!cleaned.contains("Sousou"), "got $cleaned")
    }

    @Test
    fun keepsYearAndDoesNotTreatItAsEpisode() {
        val movie = MediaVersionNameContext(mediaTitle = "Dune", isEpisode = false)
        assertEquals(
            "2024.BluRay.x265",
            cleanVersionFileName("Dune.2024.1080p.BluRay.x265.mkv", movie),
        )
    }

    @Test
    fun emptyCleanFallsBackToOriginalFileNameWithoutExtension() {
        val context = MediaVersionNameContext(
            mediaTitle = "Show",
            seasonNumber = 1,
            episodeNumber = 1,
            isEpisode = true,
        )
        assertEquals(
            "Show.S01E01.1080p",
            cleanVersionFileName("Show.S01E01.1080p.mkv", context),
        )
    }

    @Test
    fun unrecognizedFileNameIsLeftIntactAsideFromExtension() {
        assertEquals(
            "completely-custom-release-name",
            cleanVersionFileName(
                "completely-custom-release-name.mkv",
                MediaVersionNameContext(mediaTitle = "Unrelated Title"),
            ),
        )
    }

    @Test
    fun collidingCleanedNamesFallBackToKeepingResolutionThenOriginal() {
        val context = lastOfUs
        val names = resolveVersionDisplayNames(
            originalFileNamesById = mapOf(
                "a" to "The.Last.of.Us.S01E03.1080p.WEB-DL.DV.HEVC.Atmos",
                "b" to "The.Last.of.Us.S01E03.2160p.WEB-DL.DV.HEVC.Atmos",
            ),
            context = context,
        )
        assertNotEquals(names.getValue("a"), names.getValue("b"))
        assertTrue(names.getValue("a").contains("1080p"), "got ${names["a"]}")
        assertTrue(names.getValue("b").contains("2160p"), "got ${names["b"]}")
        assertTrue(names.getValue("a").contains("WEB-DL"), "got ${names["a"]}")
    }

    @Test
    fun collidingNamesThatRemainIdenticalUseOriginalFileNames() {
        val context = MediaVersionNameContext(mediaTitle = "Show", isEpisode = false)
        val names = resolveVersionDisplayNames(
            originalFileNamesById = mapOf(
                "a" to "Show.1080p",
                "b" to "Show.1080p",
            ),
            context = context,
            fallbackById = mapOf("a" to "Show.1080p", "b" to "Show.1080p"),
        )
        assertNotEquals(names.getValue("a"), names.getValue("b"))
        assertEquals("a", names.getValue("a"))
        assertEquals("b", names.getValue("b"))
    }

    @Test
    fun versionDisplayNamesUsesCleanedFileNameWhenPathExists() {
        val source = PlayerMediaSource(
            id = "src-1",
            uri = "https://example.com/src-1",
            path = """D:\media\[Lilith-Raws] Sousou no Frieren - 01 [Baha][WEB-DL][1080p][AVC AAC][CHT].mkv""",
            tracks = PlayerTracks(
                video = listOf(PlayerVideoTrack(id = "1", title = "1080p HEVC 国语内嵌")),
            ),
        )
        val names = versionDisplayNames(listOf(source), frieren)
        assertEquals("[Lilith-Raws] [Baha][WEB-DL][AVC AAC][CHT]", names.getValue("src-1"))
        assertEquals(names.getValue("src-1"), source.versionTitle(names))
    }

    @Test
    fun versionDisplayNamesFallsBackToVideoTitleWhenPathIsMissing() {
        val source = PlayerMediaSource(
            id = "src-1",
            uri = "https://example.com/src-1",
            tracks = PlayerTracks(
                video = listOf(PlayerVideoTrack(id = "1", title = "1080p HEVC 国语内嵌")),
            ),
        )
        val names = versionDisplayNames(listOf(source), frieren)
        assertEquals("1080p HEVC 国语内嵌", names.getValue("src-1"))
    }

    @Test
    fun originalFileNameFromPathStripsDirectoriesAndExtension() {
        assertEquals(
            "movie",
            originalFileNameFromPath("/media/library/movie.mkv"),
        )
        assertEquals(
            "movie",
            originalFileNameFromPath("""C:\media\library\movie.mp4"""),
        )
    }
}
