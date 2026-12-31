package me.paxton.yanamix.ui.mediaselect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource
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

    @Test
    fun multiVersionBatchProducesExactExpectedLabelsAcrossNonCollidingCollidingAndIdenticalCases() {
        val nonColliding = resolveVersionDisplayNames(
            originalFileNamesById = mapOf(
                "v1" to "[Lilith-Raws] Sousou no Frieren - 01 [Baha][WEB-DL][1080p][AVC AAC][CHT]",
                "v2" to "[ANi] Sousou-no-Frieren - 01 [1080P][Baha][WEB-DL][AAC AVC][CHT]",
                "v3" to "[VCB-Studio] Sousou no Frieren [01][Ma10p_1080p][x265_flac]",
                "v4" to "Sousou.no.Frieren.S01E01.2160p.WEB-DL.DV.HEVC.Atmos",
                "v5" to null,
            ),
            context = frieren,
            fallbackById = mapOf("v5" to "Fallback Track Title"),
        )
        assertEquals("[Lilith-Raws] [Baha][WEB-DL][AVC AAC][CHT]", nonColliding.getValue("v1"))
        assertEquals("[ANi] [Baha][WEB-DL][AAC AVC][CHT]", nonColliding.getValue("v2"))
        assertEquals("[VCB-Studio] [Ma10p][x265_flac]", nonColliding.getValue("v3"))
        assertEquals("WEB-DL.DV.HEVC.Atmos", nonColliding.getValue("v4"))
        assertEquals("Fallback Track Title", nonColliding.getValue("v5"))

        val mixedCollision = resolveVersionDisplayNames(
            originalFileNamesById = mapOf(
                "a" to "The.Last.of.Us.S01E03.1080p.WEB-DL.DV.HEVC.Atmos",
                "b" to "The.Last.of.Us.S01E03.2160p.WEB-DL.DV.HEVC.Atmos",
                "c" to "The.Last.of.Us.S01E03.1080p.BluRay.x264.DTS",
            ),
            context = lastOfUs,
        )
        assertEquals("1080p.WEB-DL.DV.HEVC.Atmos", mixedCollision.getValue("a"))
        assertEquals("2160p.WEB-DL.DV.HEVC.Atmos", mixedCollision.getValue("b"))
        assertEquals("BluRay.x264.DTS", mixedCollision.getValue("c"))

        val identicalCollision = resolveVersionDisplayNames(
            originalFileNamesById = mapOf(
                "x" to "The.Last.of.Us.S01E03.1080p.WEB-DL",
                "y" to "The.Last.of.Us.S01E03.1080p.WEB-DL",
            ),
            context = lastOfUs,
        )
        assertEquals("x", identicalCollision.getValue("x"))
        assertEquals("y", identicalCollision.getValue("y"))
    }

    @Test
    fun resolveVersionDisplayNamesSkipsKeepResolutionWhenNoCollisionsOccur() {
        val computedIds = mutableListOf<String>()
        val names = resolveVersionDisplayNamesInternal(
            originalFileNamesById = mapOf(
                "v1" to "[Lilith-Raws] Sousou no Frieren - 01 [Baha][WEB-DL][1080p][AVC AAC][CHT]",
                "v2" to "[ANi] Sousou-no-Frieren - 01 [1080P][Baha][WEB-DL][AAC AVC][CHT]",
                "v3" to "[VCB-Studio] Sousou no Frieren [01][Ma10p_1080p][x265_flac]",
            ),
            context = frieren,
            onKeepResolutionComputed = computedIds::add,
        )
        assertEquals(emptyList(), computedIds)
        assertEquals("[Lilith-Raws] [Baha][WEB-DL][AVC AAC][CHT]", names.getValue("v1"))
        assertEquals("[ANi] [Baha][WEB-DL][AAC AVC][CHT]", names.getValue("v2"))
        assertEquals("[VCB-Studio] [Ma10p][x265_flac]", names.getValue("v3"))
    }

    @Test
    fun resolveVersionDisplayNamesComputesKeepResolutionLazilyOnlyForCollidingIds() {
        val computedIds = mutableListOf<String>()
        val names = resolveVersionDisplayNamesInternal(
            originalFileNamesById = mapOf(
                "a" to "The.Last.of.Us.S01E03.1080p.WEB-DL.DV.HEVC.Atmos",
                "b" to "The.Last.of.Us.S01E03.2160p.WEB-DL.DV.HEVC.Atmos",
                "c" to "The.Last.of.Us.S01E03.1080p.BluRay.x264.DTS",
            ),
            context = lastOfUs,
            onKeepResolutionComputed = computedIds::add,
        )
        assertEquals(setOf("a", "b"), computedIds.toSet())
        assertEquals(2, computedIds.size)
        assertEquals("1080p.WEB-DL.DV.HEVC.Atmos", names.getValue("a"))
        assertEquals("2160p.WEB-DL.DV.HEVC.Atmos", names.getValue("b"))
        assertEquals("BluRay.x264.DTS", names.getValue("c"))
    }

    @Test
    fun resolveVersionDisplayNamesCachesKeepResolutionAcrossMultipleLadderSteps() {
        val computedIds = mutableListOf<String>()
        val context = MediaVersionNameContext(mediaTitle = "Show", isEpisode = false)
        val names = resolveVersionDisplayNamesInternal(
            originalFileNamesById = mapOf(
                "a" to "Show.1080p.WEB-DL",
                "b" to "Show.1080p.WEB-DL",
            ),
            context = context,
            fallbackById = mapOf("a" to "Show.1080p.WEB-DL", "b" to "Show.1080p.WEB-DL"),
            onKeepResolutionComputed = computedIds::add,
        )
        assertEquals(setOf("a", "b"), computedIds.toSet())
        assertEquals(2, computedIds.size)
        assertEquals("a", names.getValue("a"))
        assertEquals("b", names.getValue("b"))
    }

    @Test
    fun resolveVersionDisplayNamesHandlesEmptyAndNullInputsWithoutKeepResolution() {
        val computedIds = mutableListOf<String>()
        assertEquals(
            emptyMap(),
            resolveVersionDisplayNamesInternal(
                originalFileNamesById = emptyMap(),
                context = frieren,
                onKeepResolutionComputed = computedIds::add,
            ),
        )
        val nullPaths = resolveVersionDisplayNamesInternal(
            originalFileNamesById = mapOf("a" to null, "b" to null),
            context = frieren,
            fallbackById = mapOf("a" to "Track A", "b" to "Track B"),
            onKeepResolutionComputed = computedIds::add,
        )
        assertEquals(emptyList(), computedIds)
        assertEquals(mapOf("a" to "Track A", "b" to "Track B"), nullPaths)
    }

    @Test
    fun benchmarkMultiVersionEpisodeBatches() {
        val fiveVersions = mapOf(
            "v1" to "[Lilith-Raws] Sousou no Frieren - 01 [Baha][WEB-DL][1080p][AVC AAC][CHT]",
            "v2" to "[ANi] Sousou-no-Frieren - 01 [1080P][Baha][WEB-DL][AAC AVC][CHT]",
            "v3" to "[VCB-Studio] Sousou no Frieren [01][Ma10p_1080p][x265_flac]",
            "v4" to "Sousou.no.Frieren.S01E01.2160p.WEB-DL.DV.HEVC.Atmos",
            "v5" to "Sousou.no.Frieren.S01E01.1080p.BluRay.REMUX.HEVC.FLAC",
        )
        val tenVersions = fiveVersions + mapOf(
            "v6" to "[SubsPlease] Sousou no Frieren - 01 (1080p) [WEB-DL][AAC]",
            "v7" to "[Erai-raws] Sousou no Frieren - 01 [1080p][Multiple Subtitle][HEVC]",
            "v8" to "Sousou_no_Frieren_S01E01_720p_WEB-DL_x264_AAC",
            "v9" to "Sousou.no.Frieren.S01E01.1080p.WEB-DL.DV.HEVC.Atmos",
            "v10" to "Sousou.no.Frieren.S01E01.4K.UHD.BluRay.x265.10bit.HDR",
        )

        val warmupIterations = 100
        val measureIterations = 500
        repeat(warmupIterations) {
            resolveVersionDisplayNames(fiveVersions, frieren)
            resolveVersionDisplayNames(tenVersions, frieren)
        }

        val clock = TimeSource.Monotonic
        val start5 = clock.markNow()
        var last5: Map<String, String> = emptyMap()
        repeat(measureIterations) {
            last5 = resolveVersionDisplayNames(fiveVersions, frieren)
        }
        val elapsed5 = start5.elapsedNow()

        val start10 = clock.markNow()
        var last10: Map<String, String> = emptyMap()
        repeat(measureIterations) {
            last10 = resolveVersionDisplayNames(tenVersions, frieren)
        }
        val elapsed10 = start10.elapsedNow()

        assertEquals(5, last5.size)
        assertEquals(5, last5.values.toSet().size)
        assertEquals(10, last10.size)
        assertEquals(10, last10.values.toSet().size)
        // v4 (2160p) and v9 (1080p) collide after stripping resolution and must disambiguate.
        assertTrue(last10.getValue("v4").contains("2160p"), "got ${last10["v4"]}")
        assertTrue(last10.getValue("v9").contains("1080p"), "got ${last10["v9"]}")
        println(
            "MediaVersionNameCleaner benchmark ($measureIterations iterations): " +
                "5-version=${elapsed5.inWholeMilliseconds}ms, 10-version=${elapsed10.inWholeMilliseconds}ms",
        )
    }
}
