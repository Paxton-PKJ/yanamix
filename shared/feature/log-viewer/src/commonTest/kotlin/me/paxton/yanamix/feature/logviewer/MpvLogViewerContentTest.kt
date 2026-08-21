package me.paxton.yanamix.feature.logviewer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogEntry
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogLevel
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogLevels
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSession
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogSnapshot

class MpvLogViewerContentTest {

    @Test
    fun groupsBySessionThenModuleAndKeepsNewestSessionFirst() {
        val content = buildMpvLogContent(
            snapshot(
                sessions = listOf(session(1, "Ep1", at = 100), session(2, "Ep2", at = 200)),
                entries = listOf(
                    entry(sequence = 1, sessionId = 1, prefix = "cplayer", line = "a", at = 110),
                    entry(sequence = 2, sessionId = 1, prefix = "vo/gpu-next", line = "b", at = 120),
                    entry(sequence = 3, sessionId = 2, prefix = "cplayer", line = "c", at = 210),
                ),
            ),
            MpvLogFilter(),
        )

        assertEquals(listOf(2L, 1L), content.sessions.map { it.sessionId })
        assertEquals("Ep2", content.sessions.first().label)
        assertEquals(listOf("cplayer", "vo/gpu-next"), content.sessions.last().modules.map { it.prefix }.sorted())
    }

    @Test
    fun modulesWithTheWorstLevelComeFirstSoProblemSubsystemsAreVisibleWithoutScrolling() {
        val content = buildMpvLogContent(
            snapshot(
                sessions = listOf(session(1, "Ep1", at = 100)),
                entries = listOf(
                    // 条数多但级别低的模块，不应压过出错的模块。
                    entry(2, 1, "cplayer", "x", 110, MpvLogLevels.INFO),
                    entry(3, 1, "cplayer", "y", 111, MpvLogLevels.INFO),
                    entry(4, 1, "cplayer", "z", 112, MpvLogLevels.INFO),
                    entry(5, 1, "ffmpeg/demuxer", "bad", 113, MpvLogLevels.ERROR),
                ),
            ),
            MpvLogFilter(),
        )

        assertEquals(
            listOf("ffmpeg/demuxer", "cplayer"),
            content.sessions.single().modules.map { it.prefix },
        )
    }

    @Test
    fun entriesInsideAModuleKeepArrivalOrderEvenWithinTheSameMillisecond() {
        val content = buildMpvLogContent(
            snapshot(
                sessions = listOf(session(1, "Ep1", at = 100)),
                entries = listOf(
                    // 输入是"新的在前"，且三条同一毫秒——只有 sequence 能还原真实先后。
                    entry(3, 1, "cplayer", "third", at = 110),
                    entry(2, 1, "cplayer", "second", at = 110),
                    entry(1, 1, "cplayer", "first", at = 110),
                ),
            ),
            MpvLogFilter(),
        )

        assertEquals(
            listOf("first", "second", "third"),
            content.sessions.single().modules.single().entries.map { it.line },
        )
    }

    @Test
    fun minLevelFiltersTheSameWayAsTheAppLogViewer() {
        val snapshot = snapshot(
            sessions = listOf(session(1, "Ep1", at = 100)),
            entries = listOf(
                entry(1, 1, "cplayer", "verbose", 110, MpvLogLevels.VERBOSE),
                entry(2, 1, "cplayer", "info", 111, MpvLogLevels.INFO),
                entry(3, 1, "cplayer", "warn", 112, MpvLogLevels.WARN),
            ),
        )

        val warnAndAbove = buildMpvLogContent(snapshot, MpvLogFilter(minLevel = MpvLogLevel.Warn))
        assertEquals(1, warnAndAbove.matchedCount)
        assertEquals("warn", warnAndAbove.sessions.single().modules.single().entries.single().line)

        assertEquals(3, buildMpvLogContent(snapshot, MpvLogFilter()).matchedCount)
    }

    @Test
    fun emptyModuleSelectionMeansAllModulesNotNone() {
        val snapshot = snapshot(
            sessions = listOf(session(1, "Ep1", at = 100)),
            entries = listOf(
                entry(1, 1, "cplayer", "a", 110),
                entry(2, 1, "vo/gpu-next", "b", 111),
            ),
        )

        // 空集是"全部"而不是"一个都不要"——否则默认状态下页面会是空的。
        assertEquals(2, buildMpvLogContent(snapshot, MpvLogFilter()).matchedCount)
        assertEquals(
            1,
            buildMpvLogContent(snapshot, MpvLogFilter(modules = setOf("cplayer"))).matchedCount,
        )
    }

    @Test
    fun moduleChipsSurviveTheirOwnDeselectionBecauseFacetsIgnoreTheModuleFilter() {
        val snapshot = snapshot(
            sessions = listOf(session(1, "Ep1", at = 100)),
            entries = listOf(
                entry(1, 1, "cplayer", "a", 110),
                entry(2, 1, "vo/gpu-next", "b", 111),
            ),
        )

        // 选中 cplayer 后，vo/gpu-next 的 chip 仍必须在列表里——否则取消勾选后它连 chip 都没了，
        // 用户再也点不回来（分面筛选必须按"其他维度筛完"的结果生成本维度的可选项）。
        val content = buildMpvLogContent(snapshot, MpvLogFilter(modules = setOf("cplayer")))
        assertEquals(
            listOf("cplayer", "vo/gpu-next"),
            content.availableModules.map { it.prefix }.sorted(),
        )
        assertEquals(1, content.matchedCount)
    }

    @Test
    fun moduleChipsAreOrderedByVolumeSoTheNoisiestOnesAreEasiestToSwitchOff() {
        val content = buildMpvLogContent(
            snapshot(
                sessions = listOf(session(1, "Ep1", at = 100)),
                entries = listOf(
                    entry(1, 1, "quiet", "a", 110),
                    entry(2, 1, "noisy", "b", 111),
                    entry(3, 1, "noisy", "c", 112),
                    entry(4, 1, "noisy", "d", 113),
                ),
            ),
            MpvLogFilter(),
        )

        assertEquals(listOf("noisy", "quiet"), content.availableModules.map { it.prefix })
        assertEquals(listOf(3, 1), content.availableModules.map { it.count })
    }

    @Test
    fun searchMatchesMessageAndModuleCaseInsensitively() {
        val snapshot = snapshot(
            sessions = listOf(session(1, "Ep1", at = 100)),
            entries = listOf(
                entry(1, 1, "cplayer", "Using hardware decoding", 110),
                entry(2, 1, "vo/gpu-next", "swapchain created", 111),
            ),
        )

        assertEquals(1, buildMpvLogContent(snapshot, MpvLogFilter(query = "HARDWARE")).matchedCount)
        // 模块名也参与匹配：搜 "gpu" 能直接定位到 VO 那一路，不必先去点 chip。
        assertEquals(1, buildMpvLogContent(snapshot, MpvLogFilter(query = "gpu")).matchedCount)
        assertEquals(0, buildMpvLogContent(snapshot, MpvLogFilter(query = "nonexistent")).matchedCount)
    }

    @Test
    fun searchAndLevelNarrowTheModuleChipsButTotalCountStillReportsTheWholeBuffer() {
        val snapshot = snapshot(
            sessions = listOf(session(1, "Ep1", at = 100)),
            entries = listOf(
                entry(1, 1, "cplayer", "keep me", 110),
                entry(2, 1, "vo/gpu-next", "drop me", 111),
            ),
        )

        val content = buildMpvLogContent(snapshot, MpvLogFilter(query = "keep"))
        assertEquals(listOf("cplayer"), content.availableModules.map { it.prefix })
        assertEquals(1, content.matchedCount)
        // 「共 N 条」始终是缓冲总量，与筛选无关——否则用户无从判断是"没采到"还是"被筛掉了"。
        assertEquals(2, content.totalCount)
    }

    @Test
    fun entriesFromBeforeTheFirstLoadFormTheirOwnSessionZeroInsteadOfBeingDropped() {
        val content = buildMpvLogContent(
            snapshot(
                sessions = listOf(session(1, "Ep1", at = 200)),
                entries = listOf(
                    entry(2, 1, "cplayer", "playing", 210),
                    // 会话开始前的日志（runtime 解包、mpv_create/initialize）没有会话记录，
                    // 但仍必须出现——那正是排查"播放器起不来"时唯一有的东西。
                    entry(1, 0, "cplayer", "init", 100),
                ),
            ),
            MpvLogFilter(),
        )

        val zero = content.sessions.single { it.sessionId == 0L }
        assertEquals(null, zero.label)
        assertEquals("init", zero.modules.single().entries.single().line)
    }

    @Test
    fun sessionWhoseRecordWasEvictedStillRendersUsingItsEarliestEntry() {
        // 会话记录被淘汰但条目还在（剪枝按最旧条目走，边界情况下可能短暂并存）：
        // 节点仍须有一个可用的排序时间，否则会掉到列表底部或抛异常。
        val content = buildMpvLogContent(
            snapshot(sessions = emptyList(), entries = listOf(entry(1, 9, "cplayer", "orphan", 150))),
            MpvLogFilter(),
        )

        val node = content.sessions.single()
        assertEquals(9L, node.sessionId)
        assertEquals(150L, node.sortTimestamp)
        assertTrue(node.label == null)
    }

    private fun snapshot(
        sessions: List<MpvLogSession>,
        entries: List<MpvLogEntry>,
    ) = MpvLogSnapshot(entries = entries, sessions = sessions, totalCount = entries.size)

    private fun session(id: Long, label: String?, at: Long) =
        MpvLogSession(id = id, label = label, startedAt = at)

    private fun entry(
        sequence: Long,
        sessionId: Long,
        prefix: String,
        line: String,
        at: Long,
        rawLevel: Int = MpvLogLevels.INFO,
    ) = MpvLogEntry(
        sequence = sequence,
        timestamp = at,
        sessionId = sessionId,
        level = MpvLogLevels.normalize(rawLevel),
        rawLevel = rawLevel,
        prefix = prefix,
        line = line,
        instanceHandle = 1L,
    )
}
