package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.TraditionalToSimplified

/**
 * 弹幕渲染状态机。位置插值用「锚点 + 帧时钟」；几何完全由每条弹幕自身的 [Danmaku.playTimeMs] 推导
 * （而非「发射当下」），从根本消除「成批同刻从右侧涌出 / 多行堆叠」。
 *
 * 关键设计（见 docs/stages/changes/danmaku-overlay-and-match-rework.md）：
 * - 滚动弹幕恒定像素速度（长短同速，长弹幕只是整体过屏更久），靠轨道入场净空避免重叠。
 * - 文本宽度用注入的 [widthMeasurer] 实测（按 BASE_FONT_SIZE 测、随 fontScale 线性缩放），
 *   只有整条真正滚出左边缘才回收，修复「未完全离屏就消失」。
 * - 样式/区域/类型开关/偏移等配置即时生效，且作用于「已显示」弹幕：影响布局的变更触发对当前可见
 *   集合重排（不重新拉取弹幕）。
 */
@Stable
class DanmakuHostState {

    var config: DanmakuConfig by mutableStateOf(DanmakuConfig())
        private set

    internal var estimatedPositionMs by mutableLongStateOf(0L)
        private set

    // Render geometry keeps fractional milliseconds; the integer field above remains the public/event-compatible clock.
    internal var estimatedPositionFractionalMs: Double = 0.0
        private set

    /** 当前弹幕时钟位置，供异步弹幕加载完成时按同一个时间权威重排。 */
    val currentPositionMs: Long
        get() = estimatedPositionMs

    internal val visibleDanmaku = mutableStateListOf<ActiveDanmaku>()

    // 匹配成功提示横幅（特殊样式提示弹幕，需求：匹配到弹幕后提示「已装载 N 条弹幕」）。null = 不显示。
    // 文案由上层（feature/player）按 AppDisplayLanguage 本地化后注入（danmaku-ui 不依赖 i18n / data，同 fontFamily 注入范式）。
    // 载入/滚动时机与普通弹幕一致（受弹幕时钟驱动、暂停时冻结），但入场时间明显领先于最早一条弹幕、并同样从右边缘滑入；
    // 不入轨道、不参与屏蔽词/密度/类型开关，由 DanmakuHost 以特殊样式（半透明圆角底 + 高亮描边、字号略大）渲染。
    internal var notice: String? by mutableStateOf(null)
        private set

    // 提示横幅入场时间（弹幕时钟 ms，含 globalOffset）。= 最早一条尚未过去的弹幕入场时间 − NOTICE_LEAD_MS，
    // 恒定领先最早弹幕 NOTICE_LEAD_MS（不再 clamp 到当前位置，见 showNotice）。渲染与过期都以 estimatedPositionMs 相对此值推导。
    internal var noticeEntryTimeMs: Long by mutableLongStateOf(0L)
        private set

    private var allDanmaku: List<Danmaku> = emptyList()
    private var nextIndex = 0

    private var anchorPositionMs = 0L
    private var anchorPositionFractionalMs = 0.0
    private var anchorWallNanos = 0L
    private var speed = 1.0f
    private var paused = true
    private var needsAnchorReset = true

    private var trackAllocator = TrackAllocator(DEFAULT_TRACK_COUNT)
    // 设计坐标系下的 host 尺寸（已除以 density，单位 = 设计 dp）。状态机全部几何公式跑在设计坐标系，
    // onDraw 用 scale(s) 把设计坐标映射回物理 px（s = hostHeightDp / 1080；见 DanmakuHost）。
    // 这样：给定显示器 density 恒定 → 设计高 = hostHeightDp 恒定 → 纯尺寸 resize（同比例）轨道数不变、
    // 不重排、不 rebook、缓存不失效，只有 s 平滑变化。
    internal var hostWidth = 0f
        private set
    private var hostHeight = 0f
    // 当前显示器 density。几何里的设计常量（字号已是 .sp 自带 density；track/gap/stroke 非 sp）需 ×density
    // 才与 .sp 字号在同一物理口径，避免 HiDPI 上 trackHeight < 字高导致轨道重叠。
    internal var density = 1f
        private set

    // 实测文本宽度（BASE_FONT_SIZE 下，不含 fontScale）。由 DanmakuHost 注入；按文本缓存。
    private var widthMeasurer: ((String) -> Float)? = null
    private val baseWidthCache = HashMap<String, Float>()

    // 屏蔽词过滤谓词：命中（返回 true）的弹幕不发射、不渲染。由上层（feature/player）把 blocklist 编译成谓词
    // 注入（danmaku-ui 不依赖 data/BlocklistEntry，同 fontFamily 的注入范式）。默认恒 false（不屏蔽任何弹幕）。
    // 过滤下移到渲染层（原在 UseCase.applyFilters）→ allDanmaku 是「未经屏蔽词过滤」的全量，故删词时后续该词
    // 弹幕能重新发射（恢复）；新增词时对已显示集合即时 removeAll。见 setBlockPredicate。
    private var blockPredicate: (Danmaku) -> Boolean = { false }

    fun setAnchor(positionMs: Long, wallNanos: Long, speed: Float) {
        this.anchorPositionMs = positionMs
        this.anchorPositionFractionalMs = positionMs.toDouble()
        this.anchorWallNanos = wallNanos
        this.speed = speed
        this.needsAnchorReset = false
        estimatedPositionMs = positionMs
        estimatedPositionFractionalMs = positionMs.toDouble()
    }

    /**
     * 显示一条「匹配成功」提示横幅（特殊样式提示弹幕）。由上层在弹幕匹配成功、repopulate 之后调用，
     * 文本已按 AppDisplayLanguage 本地化（如「已装载 N 条弹幕」）。
     *
     * 载入/滚动时机与普通弹幕一致：入场时间以弹幕时钟（[estimatedPositionMs]）为准，暂停/加载时冻结、
     * 播放时推进；到达入场时间后从右边缘滑入、恒定像素速度左移，整条滚出左边缘后由 [expireNotice] 回收。
     * 入场时间 = 最早一条尚未入场弹幕的入场时间 − [NOTICE_LEAD_MS]，恒定领先该弹幕 [NOTICE_LEAD_MS]（不再
     * clamp 到当前位置，否则续播/密集起始时领先量被吃成 ~0）。earliest 恒 ≥ pos，故至多从右边缘内侧
     * pxPerSec×LEAD 像素处起滑，非屏幕中段 pop-in。无后续弹幕时立即从当前位置（右边缘）滑入。
     */
    fun showNotice(text: String) {
        notice = text
        val earliest = earliestUpcomingEntryTimeMs()
        // 入场时间 = 最早一条尚未入场弹幕的入场时间 − NOTICE_LEAD_MS，恒定领先该弹幕 NOTICE_LEAD_MS（弹幕时钟 ms）。
        // 不再 clamp 到当前位置：续播/密集起始时 earliest≈pos，clamp 会把领先量吃成 ~0（提示紧贴首条弹幕，用户报的
        // 「提早量不够」）。earliest 恒 ≥ pos（见 earliestUpcomingEntryTimeMs），故 earliest−LEAD 至多早于 pos 一个
        // LEAD，即提示至多从右边缘内侧 pxPerSec×LEAD 像素处起滑（= 「提前 LEAD 出现」的字面含义，非屏幕中段 pop-in）。
        // 无后续弹幕时立即从当前位置（右边缘）滑入。
        noticeEntryTimeMs = earliest?.minus(NOTICE_LEAD_MS) ?: estimatedPositionMs
    }

    // 最早一条「尚未入场」（入场时间 ≥ 当前弹幕时钟位置）弹幕的入场时间（含 globalOffset），无则 null。
    // allDanmaku 已按 effectiveEntryBaseMs 升序，取首条入场时间不早于当前位置者即为最早的将来弹幕。
    private fun earliestUpcomingEntryTimeMs(): Long? {
        val offset = config.globalOffsetMs
        val pos = estimatedPositionMs
        for (d in allDanmaku) {
            val entry = effectiveEntryBaseMs(d) + offset
            if (entry >= pos) return entry
        }
        return null
    }

    // 提示横幅当前实测宽度（设计 dp）：与普通弹幕同口径实测（注入的 widthMeasurer），再乘提示专属放大系数。
    // 用于过期判定「整条滚出左边缘」，与渲染层 drawNotice 的宽度算法保持一致。
    private fun noticeMeasuredWidth(text: String): Float =
        baseWidth(text) * NOTICE_FONT_SCALE

    // 提示横幅过期回收：与滚动弹幕一致，仅当整条真正滚出左边缘（x + 实测宽 < 0）才清除。由 [tick] 在
    // 非暂停时调用 → 暂停/加载期间冻结不回收（与普通弹幕同步）。尚未入场（elapsed<0）时不回收。
    private fun expireNotice() {
        val text = notice ?: return
        val elapsed = estimatedPositionFractionalMs - noticeEntryTimeMs.toDouble()
        if (elapsed < 0) return
        val travelled = rollingPxPerSec() * elapsed / 1000f
        val x = hostWidth - travelled
        if (x + noticeMeasuredWidth(text) < 0f) {
            notice = null
        }
    }

    fun setPaused(paused: Boolean) {
        if (this.paused == paused) return
        if (!paused) {
            anchorPositionMs = estimatedPositionMs
            anchorPositionFractionalMs = estimatedPositionFractionalMs
            needsAnchorReset = true
        }
        this.paused = paused
    }

    /**
     * 重排弹幕数据。
     *
     * @param enterFromRightEdge 为 true 时，发射游标从「尚未入场」的首条弹幕（有效入场时间 ≥ 当前位置）起算，
     *   不回补当前位置之前 ~maxLifetime 内本应处于屏幕中段的历史弹幕，使所有弹幕都从右边缘滑入。用于
     *   进入播放器/续播/匹配成功的首次加载（用户要求：续播时弹幕从右侧加载，而非在时间轴当前位置一次性铺满屏幕）。
     *   为 false（默认）时保留历史回补：seek 后需展示当前位置本应在途的弹幕于屏幕中段，与常规拖拽语义一致。
     */
    fun repopulate(danmakuList: List<Danmaku>, currentPositionMs: Long, enterFromRightEdge: Boolean = false) {
        // 按「有效入场时间」排序（playTime + 确定性错峰），使 nextIndex 单调游标在错峰后仍成立：错峰把 elapsed
        // 从右边缘起算的入场时刻整体前后挪，发射时机随之改变，故排序键必须是 effectiveEntryBaseMs 而非原始 playTime。
        allDanmaku = danmakuList.sortedBy { effectiveEntryBaseMs(it) }
        visibleDanmaku.clear()
        trackAllocator.reset()
        estimatedPositionMs = currentPositionMs
        estimatedPositionFractionalMs = currentPositionMs.toDouble()
        anchorPositionMs = currentPositionMs
        anchorPositionFractionalMs = currentPositionMs.toDouble()
        needsAnchorReset = true
        resetNextIndex(currentPositionMs, enterFromRightEdge)
        // 清除上一集/上一次匹配残留的提示横幅：切集（Loading→repopulate 空）与 seek 都经此清空，
        // 匹配成功路径由上层在 repopulate 之后另调 showNotice 覆盖（顺序保证提示不被本次清空吞掉）。
        notice = null
        noticeEntryTimeMs = 0L
    }

    fun syncPosition(positionMs: Long, speed: Float) {
        this.speed = speed
        // PositionChanged 不携带采样时对应的单调 wall time，经后端协程/StateFlow 到达时可能已迟到；播放中用它
        // 硬重锚会让下一帧冻结或前后跳。连续运动只由 withFrameNanos 驱动；seek/切集通过 repopulate 精确校正。
        // 暂停/加载/缓冲期间帧时钟不推进，此时采样可安全更新冻结位置，恢复时再从该位置建立新 wall anchor。
        if (paused) {
            anchorPositionMs = positionMs
            anchorPositionFractionalMs = positionMs.toDouble()
            estimatedPositionMs = positionMs
            estimatedPositionFractionalMs = positionMs.toDouble()
            needsAnchorReset = true
        }
    }

    fun updateSpeed(rate: Float) {
        anchorPositionMs = estimatedPositionMs
        anchorPositionFractionalMs = estimatedPositionFractionalMs
        needsAnchorReset = true
        speed = rate
    }

    /**
     * 即时更新配置。**任何**设置变更都立即作用于已显示弹幕，且不重排、不改变它们的轨道（不发生位置突跳）：
     * - 纯绘制项（透明度、颜色、描边、繁简、总开关）与偏移项：drawPhase / 发射门限每帧实时读取 config，
     *   天然即时、无布局影响。
     * - 字体/粗体：清 baseWidthCache，下次实测按新字形；字形经上层 lambda 即时注入 DanmakuHost
     *   （见 PlayerDanmakuEffect）。
     * - 类型开关：立即移除已被禁用类型的已显示弹幕（即时生效），幸存弹幕保持原轨道。
     * - 字号/显示区域：轨道数随之变化；重建分配器后**原地重订**已显示弹幕的当前轨道（不换轨），使后续新
     *   发射弹幕既用新轨道数、又尊重已显示弹幕占用、不重叠；高轨越界（轨道数变少）的弹幕移除（绘制本会裁剪）。
     *
     * 不再调用 relayoutVisible（从头重分配轨道 → 已显示弹幕垂直跳轨，即用户报的「切换时位置突然调整」）。
     */
    fun updateConfig(config: DanmakuConfig) {
        val old = this.config
        this.config = config
        val fontChanged = old.fontId != config.fontId || old.bold != config.bold
        if (fontChanged) {
            // 字形宽度随字体/粗体变化，旧 baseWidth 失效；trackHeight 取决于 fontScale（未变）→ 轨道数不变、不重排。
            baseWidthCache.clear()
        }
        // 类型开关变更：立即移除已被禁用类型的已显示弹幕（即时生效），幸存弹幕保持原轨道（不重排、不跳位）。
        val typeChanged = old.allowTop != config.allowTop ||
            old.allowBottom != config.allowBottom ||
            old.allowRolling != config.allowRolling
        if (typeChanged) {
            visibleDanmaku.removeAll { !isLocationAllowed(it.danmaku.location) }
        }
        // 字号/显示区域变更会改变轨道数。重建分配器后原地重订已显示弹幕的当前轨道（不换轨），使后续新发射
        // 弹幕的分配既用新轨道数、又尊重已显示弹幕占用、不重叠；已显示弹幕位置不变。
        val trackCountChanged = old.fontScale != config.fontScale ||
            old.displayAreaRatio != config.displayAreaRatio
        if (trackCountChanged) {
            recomputeTrackMetrics() // 计数变化时替换 trackAllocator（tail 清零）
            rebookVisibleIntoAllocator()
        }
    }

    /**
     * 轨道数变化（字号/显示区域调整）后，把已显示弹幕**按其当前轨道**重新登记进新分配器，使后续新发射
     * 弹幕的轨道分配尊重已显示弹幕的占用、不重叠；已显示弹幕的轨道与位置保持不变（区别于旧的
     * relayoutVisible 从头重分配）。轨道数变少时，超出新轨道数的高轨弹幕在此移除（它们本就会因 y 越界
     * 被绘制裁剪）。
     */
    private fun rebookVisibleIntoAllocator() {
        if (visibleDanmaku.isEmpty()) return
        val toRemove = ArrayList<ActiveDanmaku>()
        for (active in visibleDanmaku) {
            if (active.track >= trackAllocator.trackCount) {
                toRemove += active
                continue
            }
            trackAllocator.book(
                active.danmaku.location,
                active.track,
                active.entryTimeMs,
                blockingDurationMs(active.danmaku.location, measuredWidth(active)),
            )
        }
        if (toRemove.isNotEmpty()) visibleDanmaku.removeAll(toRemove)
    }

    internal fun setWidthMeasurer(measurer: (String) -> Float) {
        widthMeasurer = measurer
        // 新测量器口径（字体/粗体变更后重建闭包，或首次注入）与旧缓存不一致：清空强制按新口径重测。
        // 不 relayoutVisible：字形宽度变化不改变 trackHeight（取决于 fontScale）→ 轨道数不变 →
        // 已显示弹幕轨道仍有效，重排反而令其垂直跳轨。宽度在下次 baseWidth 实测时自行更新即可。
        baseWidthCache.clear()
    }

    /**
     * 注入屏蔽词过滤谓词（true = 该弹幕被屏蔽，不渲染）。由上层（feature/player）把 blocklist 编译成谓词
     * 后注入（danmaku-ui 不依赖 data 层的 BlocklistEntry，同 fontFamily 注入范式）。
     *
     * 即时生效（AGENTS「设置对已显示弹幕即时生效、不重排」）：注入新谓词后立即对**已显示**集合 removeAll
     * 命中项——新增屏蔽词时屏上命中弹幕立即消失。删除屏蔽词只影响**后续发射**（emit 门限用单调游标 nextIndex，
     * 已越过的不回补，与滚动弹幕「错过即错过」的时间轴语义一致）；已显示的幸存弹幕保持原轨道，不重排、不跳位。
     * 无屏蔽词时上层注入恒 false 谓词（不过滤）。谓词恒定引用时应由调用方 remember，避免每帧重设。
     */
    fun setBlockPredicate(predicate: (Danmaku) -> Boolean) {
        blockPredicate = predicate
        if (visibleDanmaku.isNotEmpty()) {
            visibleDanmaku.removeAll { predicate(it.danmaku) }
        }
    }

    fun tick(frameTimeNanos: Long) {
        if (paused) return

        if (needsAnchorReset) {
            anchorWallNanos = frameTimeNanos
            needsAnchorReset = false
        }

        val elapsedNanos = frameTimeNanos - anchorWallNanos
        val elapsedMs = fractionalElapsedMillis(elapsedNanos, speed)
        estimatedPositionFractionalMs = anchorPositionFractionalMs + elapsedMs
        estimatedPositionMs = estimatedPositionFractionalMs.toLong()

        emitNewDanmaku()
        expireOldDanmaku()
        // 提示横幅与滚动弹幕同一弹幕时钟：仅在非暂停时推进/回收，加载/暂停期间冻结（与普通弹幕一致）。
        expireNotice()
    }

    internal fun setHostSize(width: Float, height: Float, density: Float) {
        // width/height 来自 onDraw 的设计 dp（= 物理 px / density，由 DanmakuHost 算好后传入）。
        // density 同步更新：HiDPI 切换（很少见，但窗口跨屏拖动时可能）会改 density → trackHeight 口径变 →
        // 需重算轨道数。纯尺寸 resize（density 不变）→ hostWidth/height 变但设计高（= 实际传入已是设计 dp，
        // 同比例缩放下设计高不变）轨道数不变，recomputeTrackMetrics 内部 eq 判断会跳过替换分配器，不重排。
        val sizeChanged = hostWidth != width || hostHeight != height
        val densityChanged = this.density != density
        hostWidth = width
        hostHeight = height
        this.density = density
        if (sizeChanged || densityChanged) {
            recomputeTrackMetrics()
        }
    }

    // 当前有效像素速度（设计 dp/s）：与设计屏宽成比例（分辨率无关的观感）× 用户弹幕速度。播放倍速通过
    // estimatedPositionMs 推进体现，不并入此处，避免重复加速。注意此处是「设计 dp/s」——onDraw 用 scale(s)
    // 随窗口整体缩放，故滚动速度与字号同比例缩放、过屏时间仍 ~BASE_ROLLING_TRAVERSE_MS 基准（分辨率/DPI 无关）。
    internal fun rollingPxPerSec(): Float =
        (hostWidth / (BASE_ROLLING_TRAVERSE_MS / 1000f)) * config.speed.coerceAtLeast(0.1f)

    // 轨道高度（设计 dp）：字号已是 .sp（自带 ×density），gap 是裸常量故需 ×density 才与字高同口径。
    // 全式 ×density 修复 HiDPI 上 trackHeight < 字高的潜在轨道重叠；density=1 时与历史完全一致。
    internal fun trackHeightPx(): Float = (BASE_FONT_SIZE * config.fontScale + TRACK_GAP) * density

    internal fun displayHeightPx(): Float = hostHeight * config.displayAreaRatio

    // 一条弹幕当前实测宽度（随 fontScale 线性缩放）。文本与渲染同口径（含繁转简），保证几何与绘制一致。
    internal fun measuredWidth(active: ActiveDanmaku): Float =
        baseWidth(active.displayText(config.convertToSimplified)) * config.fontScale

    private fun baseWidth(text: String): Float {
        baseWidthCache[text]?.let { return it }
        val measurer = widthMeasurer
        val width = if (measurer != null) {
            measurer(text)
        } else {
            // 测量器尚未注入（首帧前）时的保守回退：按字数估算，仅用于极早期帧，注入后即被实测覆盖。
            text.length * BASE_FONT_SIZE * FALLBACK_CHAR_WIDTH_FACTOR
        }
        baseWidthCache[text] = width
        return width
    }

    private fun recomputeTrackMetrics() {
        val newTrackCount = (displayHeightPx() / trackHeightPx()).toInt().coerceAtLeast(1)
        if (newTrackCount != trackAllocator.trackCount) {
            trackAllocator = TrackAllocator(newTrackCount)
        }
    }

    private fun resetNextIndex(positionMs: Long, enterFromRightEdge: Boolean = false) {
        // 门限用有效入场时间（含错峰），与 allDanmaku 的排序键、emit 门限同口径。
        // enterFromRightEdge：游标落在「有效入场时间 ≥ 当前位置」的首条，不回补历史（当前位置之前 ~maxLifetime
        //   本应在途的弹幕），使全部弹幕从右边缘滑入（续播/首次加载）。否则回补 maxLifetime 窗口内历史弹幕，
        //   令其在屏幕中段呈现在途状态（seek 语义）。
        val rawThreshold = if (enterFromRightEdge) {
            positionMs - config.globalOffsetMs
        } else {
            positionMs - config.globalOffsetMs - maxLifetimeMs()
        }
        nextIndex = allDanmaku.indexOfFirst { effectiveEntryBaseMs(it) >= rawThreshold }
            .let { if (it < 0) allDanmaku.size else it }
    }

    private fun emitNewDanmaku() {
        val offset = config.globalOffsetMs
        // 发射管线统一用「有效入场时间 = playTime + 错峰」，nextIndex 按其升序单调游走。错峰把负偏移弹幕的
        // 发射时机一并提前，故其发射瞬间 elapsed=0、从右边缘滑入（无 pop-in）。
        val rawWindowEnd = estimatedPositionMs - offset + EMIT_LOOK_AHEAD_MS
        val rawDropBefore = estimatedPositionMs - offset - maxLifetimeMs()

        while (nextIndex < allDanmaku.size) {
            val d = allDanmaku[nextIndex]
            val effectiveBase = effectiveEntryBaseMs(d)
            if (effectiveBase > rawWindowEnd) break
            if (effectiveBase < rawDropBefore) { // 早已过期，跳过不渲染
                nextIndex++
                continue
            }
            if (!isLocationAllowed(d.location)) {
                nextIndex++
                continue
            }
            // 屏蔽词：命中当前 blockPredicate 的弹幕不发射（放 allocate 之前，避免占用轨道净空影响后续排布）。
            // 谓词由上层按当前 blocklist 编译注入（ADR-0036），删词恢复靠后续该词弹幕进入发射窗口时不再命中；
            // 已越过 nextIndex 的不回补（与滚动弹幕「错过即错过」的时间轴语义一致，无追溯重排）。
            if (blockPredicate(d)) {
                nextIndex++
                continue
            }
            if (config.densityLimit > 0 && visibleDanmaku.size >= config.densityLimit) {
                nextIndex++
                continue
            }

            val entryTimeMs = effectiveBase + offset
            val rawDisplayText = d.displayText()
            val simplifiedDisplayText = if (config.convertToSimplified) {
                TraditionalToSimplified.convert(rawDisplayText)
            } else {
                null
            }
            val measuredWidth = baseWidth(simplifiedDisplayText ?: rawDisplayText) * config.fontScale
            val track = trackAllocator.allocate(d.location, entryTimeMs, blockingDurationMs(d.location, measuredWidth))
            if (track < 0) { // 无空轨（密度过高），按依据丢弃该条，继续后续
                nextIndex++
                continue
            }
            visibleDanmaku.add(
                ActiveDanmaku(
                    danmaku = d,
                    track = track,
                    entryTimeMs = entryTimeMs,
                    rawDisplayText = rawDisplayText,
                    simplifiedDisplayText = simplifiedDisplayText,
                )
            )
            nextIndex++
        }
    }

    private fun expireOldDanmaku() {
        if (visibleDanmaku.isEmpty()) return
        val pos = estimatedPositionFractionalMs
        visibleDanmaku.removeAll { active ->
            when (active.danmaku.location) {
                DanmakuLocation.ROLLING -> {
                    // 仅当整条真正滚出左边缘才回收（x + 实测宽 < 0），不再用偏小估算提前裁掉尾巴。
                    val elapsed = pos - active.entryTimeMs.toDouble()
                    val travelled = rollingPxPerSec() * elapsed / 1000f
                    val x = hostWidth - travelled
                    x + measuredWidth(active) < 0f
                }
                DanmakuLocation.TOP, DanmakuLocation.BOTTOM -> {
                    pos - active.entryTimeMs.toDouble() > fixedDwellMs()
                }
            }
        }
    }

    // 轨道在「下一条入场」前的占用时长：滚动弹幕＝前一条尾部清空右边界所需时间（入场净空）+ 间隙；
    // 固定弹幕＝停留时长。同速下入场净空满足即全程不重叠。TRACK_HORIZONTAL_GAP ×density 与字宽同口径。
    private fun blockingDurationMs(location: DanmakuLocation, measuredWidth: Float): Long = when (location) {
        DanmakuLocation.ROLLING -> {
            val pxPerSec = rollingPxPerSec().coerceAtLeast(1f)
            val clearMs = (measuredWidth + TRACK_HORIZONTAL_GAP * density) / pxPerSec * 1000f
            clearMs.toLong()
        }
        DanmakuLocation.TOP, DanmakuLocation.BOTTOM -> fixedDwellMs()
    }

    private fun fixedDwellMs(): Long = (FIXED_DURATION_MS / config.speed.coerceAtLeast(0.1f)).toLong()

    // 滚动弹幕全程过屏的上限时长（含最长可能文本），用于发射窗口回看边界。取屏宽两倍宽度的保守上界。
    private fun maxLifetimeMs(): Long {
        val pxPerSec = rollingPxPerSec().coerceAtLeast(1f)
        return ((hostWidth * 3f) / pxPerSec * 1000f).toLong().coerceAtLeast(FIXED_DURATION_MS)
    }

    private fun isLocationAllowed(location: DanmakuLocation): Boolean = when (location) {
        DanmakuLocation.ROLLING -> config.allowRolling
        DanmakuLocation.TOP -> config.allowTop
        DanmakuLocation.BOTTOM -> config.allowBottom
    }

    // 滚动弹幕入场横向错峰（见 ADR-0033 §11）：弹幕源常把一批弹幕打同一 playTimeMs，它们 elapsed 相同 → x
    // 相同 → 垂直「齐头并排」涌入，观感差。给每条 ROLLING 叠加一个**确定性伪随机偏移** [-上限, +上限)，使同刻
    // 批次错开入场、头部不再对齐。种子取「内容 hash + playTimeMs」→ 同一条每帧算出相同偏移（不抖动）、不同条
    // 分散。
    // 关键：偏移并入「有效入场时间」effectiveTime = playTime + jitter，**驱动整个发射管线**（排序 / 发射门限 /
    // entryTime），而非只挪渲染 x。因此负偏移的弹幕在 currentMs 到达 playTime-上限 时就被发射，发射瞬间
    // elapsed=0 → 照常从右边缘滑入，**无 pop-in**（修复「负偏移弹幕从屏幕中部凭空出现」）。轨道 blocking /
    // 渲染 x / 过期回收三处都用 entryTime，自动一致。TOP/BOTTOM 居中固定、无齐头问题，不错峰。
    private fun rollingEntryJitterMs(danmaku: Danmaku): Long {
        if (danmaku.location != DanmakuLocation.ROLLING) return 0L
        val seed = danmaku.text.hashCode() * 31 + danmaku.playTimeMs
        // 取非负余数映射到 [0, 2*上限) 再平移到 [-上限, +上限)。
        val positive = seed xor (seed ushr 32)
        val span = ROLLING_ENTRY_JITTER_MS * 2
        val mod = (positive % span).let { if (it < 0) it + span else it }
        return mod - ROLLING_ENTRY_JITTER_MS
    }

    // 有效入场时间：playTime 叠加确定性错峰偏移。发射管线（排序/门限/entryTime）统一以此为准，保证负偏移
    // 弹幕也从右边缘滑入。offset（globalOffsetMs）为全局均匀平移，不影响相对顺序，故在发射处另加、不并入此值。
    private fun effectiveEntryBaseMs(danmaku: Danmaku): Long =
        danmaku.playTimeMs + rollingEntryJitterMs(danmaku)

    internal companion object {
        const val DEFAULT_TRACK_COUNT = 12
        const val BASE_FONT_SIZE = 24f
        const val TRACK_GAP = 4f
        const val TRACK_HORIZONTAL_GAP = 48f // 同轨相邻弹幕的最小水平间隙（px）
        const val BASE_ROLLING_TRAVERSE_MS = 8000f
        const val FIXED_DURATION_MS = 5000L
        const val FALLBACK_CHAR_WIDTH_FACTOR = 0.6f
        const val EMIT_LOOK_AHEAD_MS = 50L
        // 滚动弹幕入场错峰幅度（ms）：同 playTimeMs 批次在 [-此值, +此值) 内确定性伪随机偏移，打散「齐头并排」。
        // 1000ms（前后各 1s）跨度大、分散充分。偏移并入有效入场时间驱动发射时机，负偏移弹幕也从右边缘滑入、
        // 无 pop-in。见 ADR-0033 §11。
        const val ROLLING_ENTRY_JITTER_MS = 1000L
        // 匹配成功提示横幅相对「最早一条弹幕」的领先量（弹幕时钟 ms）。提示入场时间 = 最早弹幕入场时间 − 此值
        // （不早于当前位置），使提示明显先于第一条弹幕出现、与后续弹幕同速时恒定领先约 pxPerSec×此值 像素。
        // 这是「明显领先于最早弹幕」需求的量化参数（非播放/加载链路阈值、非兜底），仅供后续可调。
        const val NOTICE_LEAD_MS = 1000L
        // 提示横幅字号相对基准弹幕的放大系数：使其在一众滚动弹幕中更醒目。状态机（过期宽度）与渲染层同用此值。
        const val NOTICE_FONT_SCALE = 1.15f
    }
}

internal fun fractionalElapsedMillis(elapsedNanos: Long, speed: Float): Double =
    elapsedNanos.toDouble() / 1_000_000.0 * speed.toDouble()
