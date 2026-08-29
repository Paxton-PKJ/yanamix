package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DanmakuHostStateTest {

    private fun createState(): DanmakuHostState {
        val state = DanmakuHostState()
        // 注入确定性宽度测量器（每字符 12px @ BASE_FONT_SIZE），让几何/过期可断言。
        state.setWidthMeasurer { text -> text.length * 12f }
        state.setHostSize(1920f, 1080f, density = 1f)
        return state
    }

    private fun danmaku(
        id: String = "d1",
        playTimeMs: Long = 1000L,
        text: String = "hello",
        location: DanmakuLocation = DanmakuLocation.ROLLING,
    ) = Danmaku(
        id = id,
        providerId = "test",
        playTimeMs = playTimeMs,
        color = 0xFFFFFF,
        text = text,
        location = location,
    )

    @Test
    fun tick_advances_estimatedPosition() {
        val state = createState()
        state.setPaused(false)

        val startNanos = 1_000_000_000L
        state.tick(startNanos)
        assertEquals(0L, state.estimatedPositionMs)

        val laterNanos = startNanos + 500_000_000L // +500ms
        state.tick(laterNanos)
        assertEquals(500L, state.estimatedPositionMs)
    }

    @Test
    fun tick_does_nothing_when_paused() {
        val state = createState()
        state.tick(1_000_000_000L)
        assertEquals(0L, state.estimatedPositionMs)

        state.tick(2_000_000_000L)
        assertEquals(0L, state.estimatedPositionMs)
    }

    @Test
    fun setPaused_freezes_position() {
        val state = createState()
        state.setPaused(false)

        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 300_000_000L)
        assertEquals(300L, state.estimatedPositionMs)

        state.setPaused(true)
        state.tick(t0 + 1_000_000_000L)
        assertEquals(300L, state.estimatedPositionMs)
    }

    @Test
    fun setPaused_resume_continues_from_frozen_position() {
        val state = createState()
        state.setPaused(false)

        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 200_000_000L)
        state.setPaused(true)

        state.setPaused(false)
        val resumeT = t0 + 5_000_000_000L
        state.tick(resumeT)
        assertEquals(200L, state.estimatedPositionMs)

        state.tick(resumeT + 100_000_000L)
        assertEquals(300L, state.estimatedPositionMs)
    }

    @Test
    fun setAnchor_updates_position_immediately() {
        val state = createState()
        state.setAnchor(positionMs = 5000L, wallNanos = 10_000_000_000L, speed = 1.0f)
        assertEquals(5000L, state.estimatedPositionMs)
    }

    @Test
    fun updateSpeed_affects_subsequent_ticks() {
        val state = createState()
        state.setPaused(false)

        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 100_000_000L)
        assertEquals(100L, state.estimatedPositionMs)

        state.updateSpeed(2.0f)
        state.tick(t0 + 200_000_000L)
        assertEquals(100L, state.estimatedPositionMs)

        state.tick(t0 + 400_000_000L)
        assertEquals(500L, state.estimatedPositionMs)
    }

    @Test
    fun positionSyncKeepsNextFrameMoving() {
        val state = createState()
        state.setPaused(false)

        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 16_000_000L)
        assertEquals(16L, state.estimatedPositionMs)

        // PositionChanged 到达的值与当前帧估计一致；下一帧仍应继续推进，而不是因重新设 wall anchor 而冻结一帧。
        state.syncPosition(positionMs = 16L, speed = 1.0f)
        state.tick(t0 + 32_000_000L)

        assertEquals(32L, state.estimatedPositionMs)
    }

    @Test
    fun laggingPositionSampleDoesNotMoveRollingDanmakuBackward() {
        val state = createState()
        state.setPaused(false)

        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 16_000_000L)

        state.syncPosition(positionMs = 10L, speed = 1.0f)
        assertEquals(16L, state.estimatedPositionMs)
        state.tick(t0 + 32_000_000L)

        assertEquals(32L, state.estimatedPositionMs)
    }

    @Test
    fun leadingPositionSampleDoesNotDisturbActiveFrameClock() {
        val state = createState()
        state.setPaused(false)

        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 16_000_000L)

        state.syncPosition(positionMs = 20L, speed = 1.0f)
        assertEquals(16L, state.estimatedPositionMs)
        state.tick(t0 + 32_000_000L)

        assertEquals(32L, state.estimatedPositionMs)
    }

    @Test
    fun positionSyncUpdatesFrozenClockBeforePlaybackResumes() {
        val state = createState()

        state.syncPosition(positionMs = 5000L, speed = 1.0f)
        assertEquals(5000L, state.estimatedPositionMs)

        state.setPaused(false)
        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 16_000_000L)

        assertEquals(5016L, state.estimatedPositionMs)
    }

    @Test
    fun repopulate_resets_visible_and_index() {
        val state = createState()
        state.setPaused(false)

        val list = listOf(
            danmaku(id = "a", playTimeMs = 500L),
            danmaku(id = "b", playTimeMs = 1000L),
            danmaku(id = "c", playTimeMs = 2000L),
        )
        state.repopulate(list, currentPositionMs = 1000L)
        assertEquals(1000L, state.estimatedPositionMs)
        assertTrue(state.visibleDanmaku.isEmpty())
    }

    @Test
    fun repopulate_then_tick_emits_danmaku_in_window() {
        val state = createState()
        state.setPaused(false)

        val list = listOf(
            danmaku(id = "a", playTimeMs = 1000L),
            danmaku(id = "b", playTimeMs = 1020L),
            danmaku(id = "c", playTimeMs = 8000L),
        )
        state.repopulate(list, currentPositionMs = 990L)

        val t0 = 1_000_000_000L
        state.tick(t0) // pos = 990
        // pos = 3000：覆盖 a/b 的错峰窗口上限（playTime+1000），但仍远低于 c 的下限（8000-1000）。
        // 错峰后 a/b 发射顺序可能互换（按有效入场时间排序），故只断言集合而非顺序。
        state.tick(t0 + 2_010_000_000L)

        assertEquals(2, state.visibleDanmaku.size)
        val ids = state.visibleDanmaku.map { it.danmaku.id }.toSet()
        assertEquals(setOf("a", "b"), ids)
    }

    @Test
    fun repopulate_default_backfillsInFlightDanmaku_atCurrentPosition() {
        // 默认（seek 语义）：续播位置 P 之前 ~maxLifetime 内本应在途的历史弹幕会被回补并发射（呈现在屏幕中段）。
        val state = createState()
        state.setPaused(false)
        val list = listOf(
            danmaku(id = "past", playTimeMs = 8000L),   // P 之前、maxLifetime 窗口内 → 默认回补
            danmaku(id = "future", playTimeMs = 30000L), // P 之后很远 → 尚未入场
        )
        state.repopulate(list, currentPositionMs = 10000L) // enterFromRightEdge = false（默认）

        val t0 = 1_000_000_000L
        state.tick(t0) // 锚定 pos=10000 并发射
        assertTrue(state.visibleDanmaku.any { it.danmaku.id == "past" })
    }

    @Test
    fun repopulate_enterFromRightEdge_skipsInFlightBacklog() {
        // enterFromRightEdge：续播/首次加载时不回补 P 之前的历史弹幕，全部从右边缘滑入
        //（用户要求：续播不在时间轴当前位置一次性铺满屏幕）。
        val state = createState()
        state.setPaused(false)
        val list = listOf(
            danmaku(id = "past", playTimeMs = 8000L),   // P 之前、maxLifetime 窗口内 → 应被跳过
            danmaku(id = "future", playTimeMs = 30000L), // P 之后 → 后续从右边缘滑入
        )
        state.repopulate(list, currentPositionMs = 10000L, enterFromRightEdge = true)

        val t0 = 1_000_000_000L
        state.tick(t0) // 锚定 pos=10000 并发射：past 已越过游标，不发射
        assertTrue(state.visibleDanmaku.none { it.danmaku.id == "past" })
    }

    @Test
    fun rolling_danmaku_entersOnDifferentTracks() {
        // 两条有效入场间隔小于前一条清空右边界所需时间的滚动弹幕必须分轨。
        // 使用相同文本得到相同确定性错峰，使有效入场间隔严格等于原始 playTime 差，避免测试依赖 hash 偏移。
        val state = createState()
        state.setPaused(false)
        val list = listOf(
            danmaku(id = "a", playTimeMs = 5000L, text = "same-text"),
            danmaku(id = "b", playTimeMs = 5100L, text = "same-text"),
        )
        state.repopulate(list, currentPositionMs = 3990L)
        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 3_000_000_000L) // pos 远超 playTime+错峰上限，两条都入场
        assertEquals(2, state.visibleDanmaku.size)
        val tracks = state.visibleDanmaku.map { it.track }.toSet()
        assertEquals(2, tracks.size, "two rolling danmaku must use different tracks")
    }

    @Test
    fun rolling_entryTime_followsPlayTime_notEmitMoment() {
        // 入场时间应以 playTime（+offset=0）为基准（而非「发射当下的位置」），确保按时间均匀进场。
        // ROLLING 叠加确定性错峰偏移 [-1000,1000)（打散齐头并排），故入场时间落在 [playTime-1000, playTime+1000)。
        val state = createState()
        state.setPaused(false)
        val list = listOf(danmaku(id = "a", playTimeMs = 5000L))
        state.repopulate(list, currentPositionMs = 3990L)
        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 3_000_000_000L) // pos 远超 playTime+错峰上限，确保已入场
        assertEquals(1, state.visibleDanmaku.size)
        val entry = state.visibleDanmaku[0].entryTimeMs
        assertTrue(entry in 4000L until 6000L, "entryTime $entry 应在 [4000,6000) 内（playTime ± 错峰偏移）")
    }

    @Test
    fun offset_shiftsEntryTime() {
        // 正偏移把弹幕推后出现：playTime=5000 + offset=2000 → 有效入场基准 7000，叠加错峰 [-1000,1000)。
        val state = createState()
        state.updateConfig(DanmakuConfig(globalOffsetMs = 2000L))
        state.setPaused(false)
        val list = listOf(danmaku(id = "a", playTimeMs = 5000L))
        state.repopulate(list, currentPositionMs = 5990L)
        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 3_000_000_000L) // pos 覆盖 7000 + 错峰上限
        assertEquals(1, state.visibleDanmaku.size)
        val entry = state.visibleDanmaku[0].entryTimeMs
        assertTrue(entry in 6000L until 8000L, "entryTime $entry 应在 [6000,8000) 内（playTime+offset ± 错峰偏移）")
    }

    @Test
    fun rolling_sameTimestampBatch_isStaggered_notHeadAligned() {
        // 一批同 playTimeMs 的滚动弹幕入场时间不应全相同（否则 elapsed 相同→x 相同→齐头并排）。
        // 确定性错峰给不同内容分散偏移，故它们的 entryTime 应出现多于一个不同值。
        val state = createState()
        state.setPaused(false)
        val list = (0 until 8).map { i ->
            danmaku(id = "d$i", playTimeMs = 5000L, text = "danmaku-content-$i")
        }
        state.repopulate(list, currentPositionMs = 3990L)
        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 3_000_000_000L) // 全部入场
        val entries = state.visibleDanmaku.map { it.entryTimeMs }.toSet()
        assertTrue(entries.size > 1, "同刻批次入场时间应被错峰打散，实际只有 ${entries.size} 个不同值")
        // 每条仍在 [playTime-1000, playTime+1000) 内。
        assertTrue(state.visibleDanmaku.all { it.entryTimeMs in 4000L until 6000L })
    }

    @Test
    fun fixed_expiry_removes_after_dwell() {
        val state = createState()
        state.updateConfig(DanmakuConfig(speed = 1.0f))
        state.setPaused(false)

        val list = listOf(
            danmaku(id = "a", playTimeMs = 100L, location = DanmakuLocation.TOP),
        )
        state.repopulate(list, currentPositionMs = 50L)

        val t0 = 1_000_000_000L
        state.tick(t0) // pos = 50
        state.tick(t0 + 100_000_000L) // pos = 150, emits "a"
        assertEquals(1, state.visibleDanmaku.size)

        // FIXED_DURATION_MS = 5000, dwell @ speed 1.0 = 5000ms; entry 150 → expires at 5150.
        state.tick(t0 + 5200_000_000L) // pos = 5250 > 5150
        assertEquals(0, state.visibleDanmaku.size)
    }

    @Test
    fun density_limit_caps_visible_count() {
        val state = createState()
        state.updateConfig(DanmakuConfig(densityLimit = 2))
        state.setPaused(false)

        val list = (1..10).map { i -> danmaku(id = "d$i", playTimeMs = 1000L + i) }
        state.repopulate(list, currentPositionMs = 990L)

        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 2_010_000_000L) // pos≈3000，覆盖错峰窗口，全部落入发射窗口后由密度上限截到 2

        assertTrue(state.visibleDanmaku.size <= 2)
    }

    @Test
    fun highDensityProductionIterationRemainsStableAcrossEmitAndExpiryFrames() {
        val state = createState()
        state.updateConfig(DanmakuConfig(densityLimit = 0))
        state.setPaused(false)
        val list = (0 until 120).map { index ->
            danmaku(
                id = "d$index",
                playTimeMs = 1000L + index * 20L,
                text = "dense-$index",
                location = if (index % 3 == 0) DanmakuLocation.TOP else DanmakuLocation.ROLLING,
            )
        }
        state.repopulate(list, currentPositionMs = 990L)

        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 3_500_000_000L)
        val firstFrameIds = mutableSetOf<String>()
        state.forEachVisibleDanmaku { firstFrameIds += it.danmaku.id }
        assertTrue(firstFrameIds.isNotEmpty())
        assertEquals(state.visibleDanmaku.size, firstFrameIds.size)
        val repeatedFrameIds = mutableSetOf<String>()
        state.forEachVisibleDanmaku { repeatedFrameIds += it.danmaku.id }
        assertEquals(firstFrameIds, repeatedFrameIds)

        state.tick(t0 + 12_000_000_000L)
        val afterExpiryIds = mutableSetOf<String>()
        state.forEachVisibleDanmaku { afterExpiryIds += it.danmaku.id }
        assertEquals(state.visibleDanmaku.size, afterExpiryIds.size)
    }

    @Test
    fun location_filter_respects_config() {
        val state = createState()
        state.updateConfig(DanmakuConfig(allowTop = false))
        state.setPaused(false)

        val list = listOf(
            danmaku(id = "top1", playTimeMs = 1000L, location = DanmakuLocation.TOP),
            danmaku(id = "roll1", playTimeMs = 1000L, location = DanmakuLocation.ROLLING),
        )
        state.repopulate(list, currentPositionMs = 990L)

        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 2_010_000_000L) // pos≈3000，覆盖 ROLLING 错峰窗口，确保 roll1 已入场

        assertEquals(1, state.visibleDanmaku.size)
        assertEquals("roll1", state.visibleDanmaku[0].danmaku.id)
    }

    @Test
    fun updateConfig_relayoutsVisible_whenTypeDisabled() {
        // 即时关闭顶部弹幕：已显示的顶部弹幕应被重排移除（item 7 即时生效 + 重排）。
        val state = createState()
        state.setPaused(false)
        val list = listOf(
            danmaku(id = "top1", playTimeMs = 1000L, location = DanmakuLocation.TOP),
            danmaku(id = "roll1", playTimeMs = 1000L, location = DanmakuLocation.ROLLING),
        )
        state.repopulate(list, currentPositionMs = 990L)
        val t0 = 1_000_000_000L
        state.tick(t0)
        state.tick(t0 + 2_010_000_000L) // pos≈3000，覆盖 ROLLING 错峰窗口，两条都入场
        assertEquals(2, state.visibleDanmaku.size)

        state.updateConfig(DanmakuConfig(allowTop = false))
        assertEquals(1, state.visibleDanmaku.size)
        assertEquals("roll1", state.visibleDanmaku[0].danmaku.id)
    }

    @Test
    fun showNotice_leadsEarliestUpcomingDanmaku() {
        // 提示入场时间明显领先于最早一条弹幕：= 最早弹幕入场时间 − NOTICE_LEAD_MS（TOP 无错峰，入场时间即 playTime）。
        val state = createState()
        val list = listOf(danmaku(id = "top1", playTimeMs = 5000L, location = DanmakuLocation.TOP))
        state.repopulate(list, currentPositionMs = 0L)
        state.showNotice("已装载 1 条弹幕")
        assertEquals("已装载 1 条弹幕", state.notice)
        assertEquals(5000L - DanmakuHostState.NOTICE_LEAD_MS, state.noticeEntryTimeMs)
    }

    @Test
    fun showNotice_noUpcoming_entersAtCurrentPosition() {
        // 无后续弹幕（或都已过去）时，提示立即从当前位置入场（从右边缘滑入），不早于当前位置。
        val state = createState()
        state.repopulate(emptyList(), currentPositionMs = 1000L)
        state.showNotice("已装载 0 条弹幕")
        assertEquals(1000L, state.noticeEntryTimeMs)
    }

    @Test
    fun showNotice_keepsFullLead_whenEarliestWithinLeadOfPosition() {
        // 续播/密集起始：最早弹幕就在当前位置之后不足 NOTICE_LEAD_MS。入场时间应恒为 earliest − LEAD
        //（可早于当前位置），不再被 clamp 到当前位置吃掉领先量（用户报的「提早量不够、紧贴其他弹幕」）。
        val state = createState()
        val list = listOf(danmaku(id = "top1", playTimeMs = 10500L, location = DanmakuLocation.TOP))
        state.repopulate(list, currentPositionMs = 10000L) // earliest(10500) − pos(10000)=500 < LEAD(1000)
        state.showNotice("已装载 1 条弹幕")
        assertEquals(10500L - DanmakuHostState.NOTICE_LEAD_MS, state.noticeEntryTimeMs)
    }

    @Test
    fun notice_expiresAfterScrollingOutLeftEdge() {
        // 提示受弹幕时钟驱动：随 tick 推进，整条滚出左边缘后由 expireNotice 回收（与滚动弹幕一致）。
        val state = createState()
        state.setPaused(false)
        state.repopulate(emptyList(), currentPositionMs = 0L)
        state.showNotice("hello") // 无后续弹幕 → 入场时间 = 当前位置 0

        val t0 = 1_000_000_000L
        state.tick(t0) // 锚定；estimatedPositionMs=0，x=hostWidth，未离屏
        assertEquals("hello", state.notice)

        // pxPerSec=1920/8=240；width=baseWidth("hello"=5×12=60)×1.15≈69；离屏需 travelled>1920+69。
        // 前进 8s：travelled=1920，x=0，尾部(+69)仍在屏内，未回收。
        state.tick(t0 + 8_000_000_000L)
        assertEquals("hello", state.notice)

        // 前进 9s：travelled=2160，x=-240，x+69<0，整条滚出左边缘 → 回收。
        state.tick(t0 + 9_000_000_000L)
        assertEquals(null, state.notice)
    }

    @Test
    fun notice_expiryMatchesItsFixedNoticeFontSize_whenDanmakuFontScaleChanges() {
        // Notice 绘制字号不跟随 config.fontScale；过期宽度必须使用相同口径，否则大字号配置会让已离屏 notice 延迟回收。
        val state = createState()
        state.updateConfig(DanmakuConfig(fontScale = 2f))
        state.setPaused(false)
        state.repopulate(emptyList(), currentPositionMs = 0L)
        state.showNotice("hello")

        val t0 = 1_000_000_000L
        state.tick(t0)
        // pxPerSec=240；8.4s 后 x=-96。Notice 实际宽约 69px，已经完整离屏；若错误乘 fontScale 则宽约 138px、不会回收。
        state.tick(t0 + 8_400_000_000L)

        assertEquals(null, state.notice)
    }

    @Test
    fun notice_frozenWhilePaused() {
        // 暂停/加载期间弹幕时钟冻结，提示不推进、不回收（与普通弹幕同步）。
        val state = createState()
        // 保持 paused（初始即 true）：模拟「加载第一条弹幕前」视频仍在加载。
        state.repopulate(emptyList(), currentPositionMs = 0L)
        state.showNotice("hello")
        state.tick(1_000_000_000L)
        state.tick(100_000_000_000L) // paused 早退，estimatedPositionMs 不变、不回收
        assertEquals("hello", state.notice)
    }

    @Test
    fun repopulate_clearsNotice() {
        // 切集/seek 经 repopulate 清除上一次匹配残留的提示横幅（匹配成功路径由上层在 repopulate 之后另调 showNotice）。
        val state = createState()
        state.showNotice("已装载 10 条弹幕")
        assertEquals("已装载 10 条弹幕", state.notice)

        state.repopulate(emptyList(), currentPositionMs = 0L)
        assertEquals(null, state.notice)
    }
}
