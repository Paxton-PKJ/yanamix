package me.paxton.yanamix.danmaku.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuConfig
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.TraditionalToSimplified
import kotlin.math.ceil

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
class DanmakuHostState internal constructor(
    /**
     * 本实例**固定**的运动模式（启动期由平台诊断配置解析一次，正常播放中不切换）。见 [DanmakuMotionMode]。
     * 生产走无参构造自动读取；测试可用 internal 构造注入指定模式做单变量对照。
     */
    internal val motionMode: DanmakuMotionMode,
) {

    /**
     * 生产构造：无参，启动期按平台诊断配置解析运动模式。未设置属性 → [DanmakuMotionMode.BOTH]（本轮默认，
     * 现有 64 测试与生产行为不变）；显式非法值 → 构造即抛 [IllegalArgumentException]，不静默回退。
     */
    constructor() : this(resolveDanmakuMotionMode())

    var config: DanmakuConfig by mutableStateOf(DanmakuConfig())
        private set

    private val preciseClockEnabled: Boolean get() = motionMode.preciseClock
    private val preflightEnabled: Boolean get() = motionMode.preflight

    // 内部可写的运动时钟（毫秒）。两 mode 各一份 backing，**互斥**：同一 tick 只写所选一份，另一份冻结，
    // 不存在并行运行的第二时间权威 / 平滑延迟 / 计数器。
    // - 精确模式（CLOCK/BOTH）：亚毫秒 Double 时钟；tick 从 anchor 一次算出并保留亚毫秒；mutableDoubleStateOf
    //   让 Canvas 观察其变化。见 docs/architecture/danmaku.md「运动时钟、内部精度与装载提示」。
    // - legacy 模式（BASELINE/PREFLIGHT）：忠实复刻 b4faf669 的整毫秒 Long 时钟；mutableLongStateOf 让 Canvas
    //   观察该 Long 快照变化。
    internal var precisePositionMs by mutableDoubleStateOf(0.0)
        private set
    private var legacyPositionMs by mutableLongStateOf(0L)

    /** 当前弹幕时钟位置（整毫秒边界），供异步弹幕加载完成时按同一个时间权威重排。 */
    val currentPositionMs: Long
        get() = estimatedPositionMs

    /**
     * 整毫秒派生的兼容读值，与内部时钟同源：精确模式为 [precisePositionMs] 的 Long 边界（截去小数）；
     * legacy 模式为整毫秒 [legacyPositionMs] 本身。**不是**第二个可写时钟——写入都走对应模式的 backing。
     */
    internal val estimatedPositionMs: Long
        get() = if (preciseClockEnabled) precisePositionMs.toLong() else legacyPositionMs

    /**
     * 供运动几何（绘制/过期/notice）消费的模式化位置（Double）：精确模式为亚毫秒精确时钟；legacy 模式为整毫秒
     * 时钟转 Double（值仍为整数毫秒，[rollingTravelPx] 走 Float 分支）。只选择当前模式的 backing，不新增权威。
     */
    internal val motionPosMs: Double
        get() = if (preciseClockEnabled) precisePositionMs else legacyPositionMs.toDouble()

    /**
     * 只读诊断入口（临时帧探针专用，不改变状态机语义）：当前是否暂停。见 [DanmakuFrameTrace]。
     */
    internal val isPaused: Boolean get() = paused

    /**
     * 只读诊断入口（临时帧探针专用）：当前**播放倍速**（与 `config.speed` 弹幕速度分开记录，二者不同义）。
     */
    internal val playbackSpeed: Float get() = speed

    /**
     * 只读诊断入口（临时帧探针专用，**不改** [needsAnchorReset] 字段或其他锚点行为）：tick 进入前是否仍在等待
     * wall 重锚（写入 CSV 的 `anchor_reset_pending`）。暂停时该位只是 pending（`tick` 提前返回、未应用），
     * 用于辨别「原 `updateSpeed`/恢复首 tick 保持位置」；**不**据此断言重复 `SpeedChanged`/重锚已复现或已应用。
     */
    internal val anchorResetPending: Boolean get() = needsAnchorReset

    // ---- 临时诊断：播放边界时间线 sink 注册表（默认空、无 sink 时零开销）----
    // 同一 State 可能同时被**多个** Host/composition 观测（例如分屏/嵌套预览）：每个 Host 把自己的探针挂进来，
    // 退出时只摘除并关闭**自己的**那一个。用列表而非单个 var，避免后挂的 composition 覆盖先挂的 sink。
    // 只有在探针开启（存在 trace）时 Host 才会挂 sink；未挂任何 sink 时 recordPlaybackDiagnostic 立即返回：
    // **不读时钟、不建对象、不做 IO**。
    private val diagnosticSinks = mutableListOf<DanmakuTimelineSink>()

    /** 挂上一个时间线 sink（幂等去重：同一实例重复挂不重复记录）。由 [DanmakuHost] 在组合期调用。 */
    fun attachDiagnosticSink(sink: DanmakuTimelineSink) {
        if (diagnosticSinks.none { it === sink }) diagnosticSinks.add(sink)
    }

    /** 摘除一个时间线 sink（按身份，只影响该实例）。由 [DanmakuHost] 在退出组合期调用。 */
    fun detachDiagnosticSink(sink: DanmakuTimelineSink) {
        diagnosticSinks.removeAll { it === sink }
    }

    /**
     * 记录一条**低频播放边界**（临时诊断）。由 feature/player 在既有事件消费者**旁**调用（[DanmakuPlaybackDiagnosticEvent]），
     * 记录的是**消费端观测时刻**，不改变事件处理顺序、暂停或重锚语义。
     *
     * - [positionMs] / [speed] 为可空：为 null 表示该事件未携带该量，独立的有值位写入 sidecar（缺失**不**伪成 0）。
     * - **无** sink 时立即返回：不读时钟、不建对象、不做 IO（探针关闭 = 默认路径）。
     * - **不改**任何状态机字段（无 `by mutableStateOf`、不写锚点/暂停/速度）；纯广播。
     * - 高频的 `PositionChanged` 不在此逐条记录（调用方只对低频边界调用本入口）。
     */
    fun recordPlaybackDiagnostic(
        event: DanmakuPlaybackDiagnosticEvent,
        positionMs: Long? = null,
        speed: Float? = null,
    ) {
        if (diagnosticSinks.isEmpty()) return
        for (i in diagnosticSinks.indices) {
            diagnosticSinks[i].recordPlaybackDiagnostic(event, positionMs, speed)
        }
    }

    internal val visibleDanmaku = mutableStateListOf<ActiveDanmaku>()

    // 匹配成功提示横幅（特殊样式提示弹幕，需求：匹配到弹幕后提示「已装载 N 条弹幕」）。null = 不显示。
    // 文案由上层（feature/player）按 AppDisplayLanguage 本地化后注入（danmaku-ui 不依赖 i18n / data，同 fontFamily 注入范式）。
    // 载入/滚动时机与普通弹幕一致（受弹幕时钟驱动、暂停时冻结），但入场时间明显领先于最早一条弹幕、并同样从右边缘滑入；
    // 不入轨道、不参与屏蔽词/密度/类型开关，由 DanmakuHost 以特殊样式（半透明圆角底 + 高亮描边、字号略大）渲染。
    internal var notice: String? by mutableStateOf(null)
        private set

    // 提示横幅入场时间（弹幕时钟 ms，含 globalOffset）。= 最早一条尚未过去的弹幕入场时间 − NOTICE_LEAD_MS，
    // 恒定领先最早弹幕 NOTICE_LEAD_MS（不再 clamp 到当前位置，见 showNotice）。渲染与过期都以 [motionPosMs] 相对此值推导。
    internal var noticeEntryTimeMs: Long by mutableLongStateOf(0L)
        private set

    /**
     * 当前装载数据的时间索引（按有效入场时间稳定排序 + 预计算键）。**装载期一次构建、seek 复用同一实例**：
     * 只有 [repopulate] 换数据时重建；[seek] 只换位置，不再对同一份数据重复排序 / 重算错峰 hash。
     * tick 的发射管线与 [earliestUpcomingEntryTimeMs] 的 notice 查询都读它。见 [DanmakuTimelineIndex]。
     */
    internal var timelineIndex: DanmakuTimelineIndex = DanmakuTimelineIndex.EMPTY
        private set
    private var nextIndex = 0

    // 无真实几何（hostWidth<=0，Host 尚未画过第一帧）时被**推迟**的历史回补请求。见 [resetTimelineTo] / [tick]：
    // 拿到有效尺寸后的下一 tick 按当前时钟位置执行一次；此前不预测量、不占轨、不消耗游标。每次 seek / 装载
    // （经 [resetTimelineTo]）都重算该位，故新一次 seek 或新数据装载会替换/清除旧的 pending。
    private var pendingBackfill = false

    // 运动锚点（位置）。两模式各用一份、互斥写入：精确模式用 Double（setPaused 恢复 / updateSpeed 重锚不丢
    // 亚毫秒小数）；legacy 模式用 Long（复刻 b4 整毫秒锚点）。anchorWallNanos 为本次锚定的帧时间，两模式共用。
    private var anchorPositionMsD = 0.0
    private var anchorPositionMsL = 0L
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
    // 只读诊断入口：设计坐标系下的 host 高（P 空间），供临时帧探针记录 host 尺寸。语义不变。
    internal var hostHeight = 0f
        private set
    // 当前显示器 density。几何里的设计常量（字号已是 .sp 自带 density；track/gap/stroke 非 sp）需 ×density
    // 才与 .sp 字号在同一物理口径，避免 HiDPI 上 trackHeight < 字高导致轨道重叠。
    internal var density = 1f
        private set

    // 实测文本宽度（BASE_FONT_SIZE 下，不含 fontScale）。由 DanmakuHost 注入；按文本缓存。
    // 生命周期：字体/测量器变化与**新数据装载**[repopulate]时清空；seek（同一份数据换位置）不清。
    private var widthMeasurer: ((String) -> Float)? = null
    // 单码点宽度测量器（BASE_FONT_SIZE 口径，不含 fontScale）。由 DanmakuHost 按当前字体/粗体注入；
    // 为 null 时关闭上界剪枝，回退到全量精确测量（兼容任意非可加的测试测量器）；非 null 时按
    // timelineIndex.uniqueRollingCodePoints 的真实内容懒校准当前数据世代的单码点宽度上界。
    private var codePointAdvanceMeasurer: ((String) -> Float)? = null
    // 当前测量器世代（字体/粗体/density）的单码点实测宽度缓存：跨 seek 与同字体 repopulate 复用，
    // 字体/粗体/测量器变更时清空。
    private val codePointWidthCache = HashMap<Int, Float>()
    // 基于当前数据世代真实滚动码点集合实测得到的单码点宽度上界（BASE_FONT_SIZE 口径，不含 fontScale）。
    // 若任意整串实测返回更高单码点宽（如正字距/扩展连字），立即向上自校准。
    private var calibratedMaxCodePointAdvancePx: Float? = null
    private var calibratedDataGeneration: Int = -1
    private var calibratedConvertToSimplified: Boolean = false
    // 当前字体/测量器是否满足次可加性（width(text) <= sum(width(cp))）；若整串实测超过码点宽度和则置 false，
    // 退回只使用全局单码点上界。
    private var subAdditiveCodePointSum: Boolean = true
    private val baseWidthCache = HashMap<String, Float>()
    private var widthMeasurerOwner: Any? = null
    private var widthPreparationEpoch = 0L
    private var widthCandidateIndex = -1
    private var widthCandidateEpoch = -1L
    private var widthCandidateText = ""

    internal val baseWidthCacheSize: Int get() = baseWidthCache.size
    internal val currentMaxCodePointAdvancePx: Float? get() = calibratedMaxCodePointAdvancePx

    /**
     * **数据世代**：只在 [repopulate]（[timelineIndex] 的构建点）递增，[seek] 不增。
     *
     * 供持有「随数据世代存活」的渲染侧缓存（[DanmakuHost] 的 [DanmakuRenderCache]）把它作为 `remember` key：
     * 装载新一批数据时释放上一批数据的布局缓存，而 seek 复用同一份数据时保留缓存。它只表达「这还是一批数据吗」，
     * 不是容量、年龄或周期阈值——不引入任何新的上限/回收策略。
     */
    internal var dataGeneration by mutableIntStateOf(0)
        private set

    // 屏蔽词过滤谓词：命中（返回 true）的弹幕不发射、不渲染。由上层（feature/player）把 blocklist 编译成谓词
    // 注入（danmaku-ui 不依赖 data/BlocklistEntry，同 fontFamily 的注入范式）。默认恒 false（不屏蔽任何弹幕）。
    // 过滤下移到渲染层（原在 UseCase.applyFilters）→ allDanmaku 是「未经屏蔽词过滤」的全量，故删词时后续该词
    // 弹幕能重新发射（恢复）；新增词时对已显示集合即时 removeAll。见 setBlockPredicate。
    private var blockPredicate: (Danmaku) -> Boolean = { false }

    fun setAnchor(positionMs: Long, wallNanos: Long, speed: Float) {
        if (preciseClockEnabled) anchorPositionMsD = positionMs.toDouble() else anchorPositionMsL = positionMs
        this.anchorWallNanos = wallNanos
        this.speed = speed
        this.needsAnchorReset = false
        setClockTo(positionMs)
    }

    // 把整毫秒位置装入当前模式的运动时钟（setAnchor / repopulate / 冻结期 syncPosition 共用边界）。
    // 只写所选模式的 backing，另一份保持冻结。
    private fun setClockTo(positionMs: Long) {
        if (preciseClockEnabled) precisePositionMs = positionMs.toDouble() else legacyPositionMs = positionMs
    }

    // 在当前模式时钟的当前位置重锚（setPaused 恢复 / updateSpeed 共用）。精确模式保留亚毫秒小数。
    private fun reanchorToClock() {
        if (preciseClockEnabled) anchorPositionMsD = precisePositionMs else anchorPositionMsL = legacyPositionMs
    }

    /**
     * 显示一条「匹配成功」提示横幅（特殊样式提示弹幕）。由上层在弹幕匹配成功、repopulate 之后调用，
     * 文本已按 AppDisplayLanguage 本地化（如「已装载 N 条弹幕」）。
     *
     * 载入/滚动时机与普通弹幕一致：入场时间以当前模式的弹幕时钟（[motionPosMs]）为准，暂停/加载时冻结、
     * 播放时推进；到达入场时间后从右边缘滑入、恒定像素速度左移，整条滚出左边缘后由 [expireNotice] 回收。
     * 入场时间 = 最早一条尚未入场弹幕的入场时间 − [NOTICE_LEAD_MS]，恒定领先该弹幕 [NOTICE_LEAD_MS]（不再
     * clamp 到当前位置，否则续播/密集起始时领先量被吃成 ~0）。earliest 恒 ≥ pos，故至多从右边缘内侧
     * pxPerSec×LEAD 像素处起滑，非屏幕中段 pop-in。无后续弹幕时立即从当前位置（右边缘）滑入。
     */
    fun showNotice(text: String) {
        widthPreparationEpoch++
        notice = text
        val earliest = earliestUpcomingEntryTimeMs()
        // 入场时间 = 最早一条尚未入场弹幕的入场时间 − NOTICE_LEAD_MS，恒定领先该弹幕 NOTICE_LEAD_MS（弹幕时钟 ms）。
        // 不再 clamp 到当前位置：续播/密集起始时 earliest≈pos，clamp 会把领先量吃成 ~0（提示紧贴首条弹幕，用户报的
        // 「提早量不够」）。earliest 恒 ≥ pos（见 earliestUpcomingEntryTimeMs），故 earliest−LEAD 至多早于 pos 一个
        // LEAD，即提示至多从右边缘内侧 pxPerSec×LEAD 像素处起滑（= 「提前 LEAD 出现」的字面含义，非屏幕中段 pop-in）。
        // 无后续弹幕时立即从当前位置（右边缘）滑入。
        // 无后续弹幕时立即从当前位置（右边缘）滑入；fallback 取精确时钟的 Long 边界（向下取整）——noticeEntryTimeMs
        // 只是兼容 Long 契约（entryTime 本身为 Long），内部运动时钟仍为精确 Double，不被此处取整反向限制。
        noticeEntryTimeMs = earliest?.minus(NOTICE_LEAD_MS) ?: estimatedPositionMs
    }

    // 最早一条「尚未入场」（其 Long 入场时间 ≥ 当前弹幕时钟位置）弹幕的入场时间（含 globalOffset），无则 null。
    // [timelineIndex] 已按 effectiveEntryBaseMs 升序，故「首个键 ≥ 门槛」即最早将来条目，用索引二分而不再逐条扫描。
    // 比较用**当前模式**的运动时钟（[motionPosMs]）：精确模式为亚毫秒 Double——精确时钟刚越过某整数入场时间
    // 不足 1ms 时，该条实为已过去、不算 future，会取到下一条真正未来；legacy 模式为整毫秒 Long 边界。
    // 键为 Long、位置为 Double，故门槛取 `ceil(pos − offset)`：对整数键而言 `key ≥ ceil(x)` 与 `key ≥ x` 等价
    // （吸收亚毫秒），不会把刚被精确时钟越过的整数入场误判成 future，也不会反向排除真正的将来条目。
    // 返回值是条目自身的 Long 入场时间（entryTime 本为 Long），仅比较用运动时钟。
    private fun earliestUpcomingEntryTimeMs(): Long? {
        val offset = config.globalOffsetMs
        val pos = motionPosMs
        val firstUpcoming = timelineIndex.firstIndexAtOrAfter(ceil(pos - offset).toLong())
        if (firstUpcoming >= timelineIndex.size) return null
        return timelineIndex.effectiveEntryBaseMs[firstUpcoming] + offset
    }

    // 提示横幅当前实测宽度（设计 dp）：与普通弹幕同口径实测（注入的 widthMeasurer），再乘提示专属放大系数。
    // 用于过期判定「整条滚出左边缘」，与渲染层 drawNotice 的宽度算法保持一致。
    private fun noticeMeasuredWidth(text: String): Float =
        baseWidth(text) * NOTICE_FONT_SCALE

    // 提示横幅过期回收：与滚动弹幕一致，仅当整条真正滚出左边缘（x + 实测宽 < 0）才清除。由 [tick] 在
    // 非暂停时调用 → 暂停/加载期间冻结不回收（与普通弹幕同步）。尚未入场（elapsed<0）时不回收。
    private fun expireNotice() {
        val text = notice ?: return
        val elapsed = motionPosMs - noticeEntryTimeMs
        if (elapsed < 0) return
        val travelled = rollingTravelPx(noticeEntryTimeMs, motionPosMs, rollingPxPerSec())
        val x = hostWidth - travelled
        if (x + noticeMeasuredWidth(text) < 0f) {
            notice = null
        }
    }

    fun setPaused(paused: Boolean) {
        if (this.paused == paused) return
        if (!paused) {
            reanchorToClock()
            needsAnchorReset = true
        }
        this.paused = paused
    }

    /**
     * 装载（或重排）弹幕数据：构建时间索引并把时间轴移到 [currentPositionMs]。
     *
     * @param enterFromRightEdge 为 true 时，发射游标二分定位到「尚未入场」的首条弹幕（有效入场时间 ≥ 当前位置），
     *   不回补当前位置之前本应在途的历史弹幕，使所有弹幕都从右边缘滑入。用于进入播放器/续播/匹配成功的首次
     *   加载（用户要求：续播时弹幕从右侧加载，而非在时间轴当前位置一次性铺满屏幕）。该路径不扫描历史候选，
     *   故也不会为过往文本测宽。
     *   为 false（默认）时保留历史回补：按**真实寿命**（滚动实测宽度 / 固定半开 dwell）逐条判定仍在途的过去
     *   条目并回补到屏幕中段，与常规拖拽语义一致（见 [firstBackfillIndex]）。
     */
    fun repopulate(danmakuList: List<Danmaku>, currentPositionMs: Long, enterFromRightEdge: Boolean = false) {
        // 新一批数据安装：递增数据世代（[DanmakuHost] 据此重建它的布局缓存），并释放上一批数据的实测宽度。
        // 宽度缓存按文本键、无淘汰，跨集累积只增不减；换数据即失效（同字体下同文本宽度虽然相同，但保留上一集
        // 的全部文本宽度对渲染没有价值）。**懒失效**：这里只清缓存，不预先重测整集，后续被真正访问到时才测。
        dataGeneration++
        baseWidthCache.clear()
        // 装载期一次构建时间索引：按「有效入场时间」排序（playTime + 确定性错峰），使 nextIndex 单调游标在错峰后
        // 仍成立——错峰把 elapsed 从右边缘起算的入场时刻整体前后挪，发射时机随之改变，故排序键必须是
        // effectiveEntryBaseMs 而非原始 playTime。索引把排序与错峰 hash 固定成数据结构，供后续 seek 复用。
        timelineIndex = DanmakuTimelineIndex.build(danmakuList) { effectiveEntryBaseMs(it) }
        resetTimelineTo(currentPositionMs, backfillHistory = !enterFromRightEdge)
    }

    /**
     * 在**已装载数据**上移动到新位置（seek 语义）：清可见集合、清旧提示横幅、清分配器占用，并按**真实寿命**
     * 回补当前位置仍应在途的历史条目（见 [firstBackfillIndex]）。**不重建时间索引**——数据装载才重建
     * （[repopulate]），seek 复用同一份已排序、已预计算键的索引，不对同一份数据重复 `sortedBy`/错峰 hash。
     *
     * 与 [repopulate] 的 `enterFromRightEdge=false` 是同一段回补语义，区别只在数据来源：seek 用当前已装载
     * 数据（而非再传一份 `resolvedDanmaku`），故**到达晚于新数据装载的 seek 不会把旧集数据带回渲染层**。
     *
     * 尚无真实几何（Host 未画过第一帧，[hostWidth] &lt;= 0）时**推迟**历史回补：记 pending，待拿到有效尺寸后的
     * 下一 tick 按当时的时钟位置执行一次（见 [resetTimelineTo]/[tick]）。新 API 允许 seek 早于首次布局，故这不
     * 是「无回补」——历史弹幕不会被静默丢弃。
     *
     * 未装载数据（索引为空）时语义等同「清空当前画面」：与历史 `repopulate(emptyList(), pos)` 一致。
     */
    fun seek(positionMs: Long) {
        resetTimelineTo(positionMs, backfillHistory = true)
    }

    // 把时间轴移到 positionMs（[repopulate] 装载后与 [seek] 共用）：位置入当前模式时钟并重锚、清可见集合与
    // 分配器占用、清旧提示，再按 backfillHistory 决定游标起点（历史回补 = 真实寿命扫描；否则二分定位不回补）。
    private fun resetTimelineTo(positionMs: Long, backfillHistory: Boolean) {
        widthPreparationEpoch++
        visibleDanmaku.clear()
        trackAllocator.reset()
        setClockTo(positionMs)
        reanchorToClock()
        needsAnchorReset = true
        pendingBackfill = false
        nextIndex = when {
            // enterFromRightEdge / 不回补分支：游标二分定位到「尚未入场」的首条，且**清除**任何更早遗留的
            // pending——首次从右缘装载的语义就是「不回补过去」，不受此前 seek 的推迟请求影响。
            !backfillHistory -> timelineIndex.firstIndexAtOrAfter(positionMs - config.globalOffsetMs)
            // 历史回补但尚无真实几何（hostWidth<=0）：滚动回补判据依赖 hostWidth，此刻无从计算 → **推迟**回补，
            // 记 pending，待拿到有效尺寸后的下一 tick 按当前时钟位置执行一次。新 API 允许 seek/repopulate 早于
            // 首次布局，故该分支在生产路径上可达：不能静默按「无回补」丢弃历史弹幕，也不能预测量/占轨/消耗
            // 游标来伪装完成。游标先停在「不回补」的二分位置；pending 未解决时 [tick] 提前返回、不发射。
            hostWidth <= 0f -> {
                pendingBackfill = true
                timelineIndex.firstIndexAtOrAfter(positionMs - config.globalOffsetMs)
            }
            // 已有真实几何：按**真实寿命**一次性完成历史回补（见 [firstBackfillIndex]）。
            else -> firstBackfillIndex(positionMs.toDouble())
        }
        // 清除上一集/上一次匹配残留的提示横幅：切集（Loading→repopulate 空）与 seek 都经此清空，
        // 匹配成功路径由上层在 repopulate 之后另调 showNotice 覆盖（顺序保证提示不被本次清空吞掉）。
        notice = null
        noticeEntryTimeMs = 0L
    }

    /**
     * 历史回补的游标起点（**调用方已保证 hostWidth > 0**）：从「当前位置之前」的最后一条候选人逐条往前考察，
     * 按**真实寿命**判断其是否仍在途，返回**最早仍在途**的那条下标（没有在途条目时返回当前位置对应的下标 =
     * 不回补过去条目）。
     *
     * 为什么必须真扫而不能用固定回看窗口：滚动条目的实际过屏时长 = (hostWidth + 该条实测宽) / pxPerSec，
     * 取决于**该条自己的文本宽度**；输入宽度没有上界，任何「两倍屏宽」之类的常数都会漏掉更长的条目
     * （见 implementation-audit.md A7：7200px 文本在 1920 宽 host 上过屏约 38s，远超 24s 的旧窗口）。
     * 也不能用「实测过的最大宽度」当回看上界——那只是下界，同样会漏（超长条目可能比已见的所有条目都宽）。
     *
     * 成本（诚实记录）：本函数只在 seek / 冷启动历史回补路径执行一次（或几何就绪后由 [tick] 补执行一次），
     * 是 O(当前位置之前的候选数) 的**线性**前缀扫描。其中只有「滚动 + 已越过屏左缘」的候选需要实测宽度
     * （左缘未越过屏左缘的必在屏内，无需测量），且实测结果进 [baseWidthCache]，同一文本在一个缓存世代内只测
     * 一次（播放期已测过的文本直接命中）。**这不是稳定播放路径的成本，也不声称本函数是性能改善**：它换来的
     * 是回补正确性——不再漏算超长条目，也不再让已过期的历史条目重新占轨、占密度。
     *
     * 无真实几何（hostWidth<=0）时**不**调用本函数：滚动几何无从计算，此时由 [resetTimelineTo] 记 pending、
     * 由 [tick] 在拿到有效尺寸后的下一 tick 再执行——不在此处猜一个「无回补」的结果冒充完成。
     */
    private fun firstBackfillIndex(pos: Double): Int {
        val cursor = timelineIndex.firstIndexAtOrAfter(ceil(pos - config.globalOffsetMs).toLong())
        if (cursor == 0) return cursor
        val offset = config.globalOffsetMs
        val pxPerSec = rollingPxPerSec()
        val fontScale = config.fontScale
        val fixedDwell = fixedDwellMs().toDouble()
        val baseTraverseMs = if (pxPerSec > 0f) hostWidth.toDouble() / pxPerSec.toDouble() * 1000.0 else Double.POSITIVE_INFINITY
        val initialBound = ensureCodePointBoundCalibrated()
        var earliest = cursor
        for (i in cursor - 1 downTo 0) {
            val entryTimeMs = timelineIndex.effectiveEntryBaseMs[i] + offset
            val bound = calibratedMaxCodePointAdvancePx ?: initialBound
            if (bound != null && pxPerSec > 0f && pos - entryTimeMs >= fixedDwell) {
                val msPerCodePoint = (bound.toDouble() * fontScale.toDouble()) / pxPerSec.toDouble() * 1000.0
                val maxRollingEndMs = entryTimeMs.toDouble() + baseTraverseMs +
                    timelineIndex.prefixMaxRollingCodePoints[i].toDouble() * msPerCodePoint
                if (maxRollingEndMs < pos) {
                    break
                }
            }
            val d = timelineIndex.entries[i]
            // 低成本预检先于昂贵文本处理：被类型开关/屏蔽词拒绝的条目不会发射，无需为它测宽。
            if (!isLocationAllowed(d.location)) continue
            if (blockPredicate(d)) continue
            if (isPastEntryInFlight(d, i, entryTimeMs, pos, pxPerSec)) earliest = i
        }
        return earliest
    }

    /**
     * **历史候选**（有效入场时刻早于当前位置）在当前位置是否仍在途——回补专用判据，与绘制/回收同源：
     * - 滚动：`x + 实测宽 >= 0`（x = hostWidth − 已行进距离），当存在基于真实内容校准的单码点宽度上界时，
     *   先按 `x + codePointCount * maxCodePointAdvance * fontScale < 0` O(1) 剪枝，若未剪掉且满足次可加性，
     *   再按该条各码点实测宽度和做第二级剪枝，避免为必然离屏的历史条目调用完整文本测宽；
     *   通过上界但实测仍已离屏的候选不写入 [baseWidthCache]，避免缓存随过期历史膨胀。
     * - 固定：半开寿命区间 `[entry, entry+dwell)` 内（与 [isFixedDanmakuVisible]/[isFixedDanmakuExpired] 共用端点）。
     *
     * 已过期的历史条目不得回补：否则它会重新占住轨道 tail 与密度名额，把本应在途/后续的条目错误挤掉。
     */
    private fun isPastEntryInFlight(
        d: Danmaku,
        index: Int,
        entryTimeMs: Long,
        pos: Double,
        pxPerSec: Float,
    ): Boolean = when (d.location) {
        DanmakuLocation.ROLLING -> {
            val x = hostWidth - rollingTravelPx(entryTimeMs, pos, pxPerSec)
            // 左缘还没越过屏左缘（x >= 0）时必在屏内，无需测宽；越过了先用内容校准上界剪枝，再按真实宽度判尾部。
            if (x >= 0f) {
                true
            } else {
                val bound = calibratedMaxCodePointAdvancePx
                if (bound != null && isRollingPrunedByBound(d, index, x, bound)) {
                    return false
                }
                val measuredWidth = measureRollingForBackfill(d, x)
                x + measuredWidth >= 0f
            }
        }
        DanmakuLocation.TOP, DanmakuLocation.BOTTOM -> !isFixedDanmakuExpired(entryTimeMs, pos)
    }

    /**
     * 两级严格上界剪枝：
     * 1. O(1) 全局上界：`x + rollingCodePointCounts[index] * bound * fontScale < 0f`（不展开文本/不查表）；
     * 2. 次可加逐码点求和上界：若个别超宽字形抬高了全局 `bound`，改用已缓存的逐码点实测宽之和做紧凑上界，
     *    不触发额外 `widthMeasurer` 调用。
     */
    private fun isRollingPrunedByBound(d: Danmaku, index: Int, x: Float, bound: Float): Boolean {
        val fontScale = config.fontScale
        if (x + timelineIndex.rollingCodePointCounts[index] * bound * fontScale < 0f) {
            return true
        }
        if (subAdditiveCodePointSum) {
            val tightSum = sumCachedCodePointWidths(d.displayText(config.convertToSimplified))
            if (tightSum != null && x + tightSum * fontScale < 0f) {
                return true
            }
        }
        return false
    }

    /**
     * 回补扫描专用测宽：命中缓存直接复用；未命中时实测并自校准上界，但若该条目已离屏（`x + measuredWidth < 0f`），
     * 不将过期文本写入 [baseWidthCache]，避免缓存随历史回补膨胀。仍在途条目照常入缓存供发射与后续 seek 复用。
     */
    private fun measureRollingForBackfill(d: Danmaku, x: Float): Float {
        val text = d.displayText(config.convertToSimplified)
        baseWidthCache[text]?.let { return it * config.fontScale }
        val base = measureBaseWidthUncached(text)
        val measured = base * config.fontScale
        if (x + measured >= 0f) {
            baseWidthCache[text] = base
        }
        return measured
    }

    /** 滚动弹幕按真实宽度是否仍在屏内：`x + 实测宽 >= 0`。发射回补与回补扫描共用，避免两处拼写分叉。 */
    private fun isRollingEntryInFlight(entryTimeMs: Long, pos: Double, measuredWidth: Float): Boolean =
        hostWidth - rollingTravelPx(entryTimeMs, pos, rollingPxPerSec()) + measuredWidth >= 0f

    /** 固定弹幕（TOP/BOTTOM）：其寿命端点只取决于 dwell，不依赖文本宽度，故可在测宽之前判定。 */
    private fun isFixedDanmakuLocation(location: DanmakuLocation): Boolean =
        location == DanmakuLocation.TOP || location == DanmakuLocation.BOTTOM

    fun syncPosition(positionMs: Long, speed: Float) {
        this.speed = speed
        // PositionChanged 不携带采样时对应的单调 wall time，经后端协程/StateFlow 到达时可能已迟到；播放中用它
        // 硬重锚会让下一帧冻结或前后跳。连续运动只由 withFrameNanos 驱动；seek/切集通过 repopulate 精确校正。
        // 暂停/加载/缓冲期间帧时钟不推进，此时采样可安全更新冻结位置，恢复时再从该位置建立新 wall anchor。
        if (paused) {
            setClockTo(positionMs)
            reanchorToClock()
            needsAnchorReset = true
        }
    }

    fun updateSpeed(rate: Float) {
        // 同倍率重复更新幂等：当前倍速与 rate 相同 → 现有 wall 锚点仍然有效，立即返回，不重锚、不置重锚位。
        // 否则重复到达的 SpeedChanged（rate == 当前倍速，例如后端重复上报）会在下一 tick 把 anchorWallNanos
        // 重设为该帧时间，使该帧 elapsed=0、位置原地不动（见 implementation-audit.md A6）。真正倍速变化仍走
        // 既有重锚语义（在当前精确位置重锚，随后按新倍率推进）。
        if (rate == speed) return
        reanchorToClock()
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
     * - 字号/显示区域：轨道数随之变化；**原地重订**已显示弹幕的当前轨道（不换轨），使后续新发射弹幕既用新
     *   轨道数、又尊重已显示弹幕占用、不重叠；高轨越界（轨道数变少）的弹幕移除（绘制本会裁剪）。
     * - 速度、字号/区域、繁简测量口径、类型开关：都会改变**占用时长/宽度/轨数/幸存集合**，统一在
     *   [rebookVisibleIntoAllocator] 里从空表按幸存**原轨**重登记，使后续发射的净空判断与实际可见项一致
     *   （见 implementation-audit.md A2/A4；宽高比路径见 [setHostSize]）。
     *
     * 不再调用 relayoutVisible（从头重分配轨道 → 已显示弹幕垂直跳轨，即用户报的「切换时位置突然调整」）。
     */
    fun updateConfig(config: DanmakuConfig) {
        widthPreparationEpoch++
        val old = this.config
        this.config = config
        val fontChanged = old.fontId != config.fontId || old.bold != config.bold
        if (fontChanged) {
            // 字形宽度随字体/粗体变化，旧 baseWidth 与单码点校准缓存均失效；trackHeight 取决于 fontScale（未变）→ 轨道数不变、不重排。
            baseWidthCache.clear()
            codePointWidthCache.clear()
            calibratedMaxCodePointAdvancePx = null
            calibratedDataGeneration = -1
            subAdditiveCodePointSum = true
        }
        // 类型开关变更：立即移除已被禁用类型的已显示弹幕（即时生效），幸存弹幕保持原轨道（不重排、不跳位）。
        val typeChanged = old.allowTop != config.allowTop ||
            old.allowBottom != config.allowBottom ||
            old.allowRolling != config.allowRolling
        if (typeChanged) {
            visibleDanmaku.removeAll { !isLocationAllowed(it.danmaku.location) }
        }
        // 字号/显示区域变更会改变轨道数（也可能因整数取整而不变）：先按新几何重算分配器轨道数。
        val trackCountChanged = old.fontScale != config.fontScale ||
            old.displayAreaRatio != config.displayAreaRatio
        if (trackCountChanged) {
            recomputeTrackMetrics() // 计数变化时替换 trackAllocator（tail 清零）
        }
        // 使占用表与当前幸存可见项**一致**：任何改变占用时长/宽度/轨数的配置变更，都从空表按幸存条目**原轨道**
        // 重登记，使后续新发射弹幕的 allocate 读到正确净空。触发条件：
        // - speed：改滚动净空（pxPerSec = hostWidth/基准 × speed）与固定 dwell；
        // - fontScale/displayAreaRatio：改轨数并改 measuredWidth（baseWidth × fontScale）；
        // - convertToSimplified：改测量文本（displayText）→ 改 measuredWidth；
        // - 类型开关：移除条目后须释放其占用（A4）。
        // 纯绘制项（opacity/color/stroke/enableColor/总开关/offset）不改占用，**不**触发重建（避免每帧/每滑块
        // 全表重 book）。字体/粗体不在此处：此处仍持有旧字形闭包，宽度会沿用旧口径——改由 setWidthMeasurer 在
        // **新测量闭包**注入时重登记。
        val occupancyChanged = old.speed != config.speed ||
            trackCountChanged ||
            old.convertToSimplified != config.convertToSimplified ||
            typeChanged
        if (occupancyChanged) {
            rebookVisibleIntoAllocator(removeOutOfRange = true)
        }
    }

    /**
     * 使分配器占用表与当前幸存可见项**一致**：从空表重建，把每条幸存弹幕按其**原轨道**登记占用（不重新
     * allocate、不换轨），使后续新发射弹幕的 allocate 读到与已显示项一致的净空。覆盖一切改变占用的变更：
     * 速度（滚动净空/固定 dwell）、宽高比（hostWidth→pxPerSec）、字号/区域（轨数与宽度）、字体/繁简测量
     * 口径、类型与屏蔽过滤（移除后释放占用）。已显示弹幕的轨道与位置保持不变（区别于旧的 relayoutVisible
     * 从头重分配）。
     *
     * @param removeOutOfRange 轨数变少时是否顺带移除越界高轨弹幕（它们本就会因 y 越界被绘制裁剪）。在
     *   **绘制回调**（[setHostSize]，onDraw 内调用）必须为 false——draw 不得修改可见集合（tick/draw 同帧
     *   串行，draw 写列表会破坏绘制读取的一致性）；越界项留在可见集合，留待下次 tick 过期回收或非 draw 的
     *   配置更新清理。非 draw 上下文（updateConfig/setWidthMeasurer/setBlockPredicate）传 true 立即清理。
     */
    private fun rebookVisibleIntoAllocator(removeOutOfRange: Boolean) {
        // 必须先 reset 到空表：只 book 是「取 max」，无法**释放**已被移除条目残留的 tail（A4：屏蔽移除后的
        // 幽灵预订），也无法**缩短**因提速/变宽而变短的旧 tail（A2：加速后仍按旧更晚 tail 误拒）。reset 后
        // 逐条 book（同轨多条取最晚者）。visibleDanmaku 为空时也要 reset——正是「移除后释放全部占用」的情形。
        trackAllocator.reset()
        if (visibleDanmaku.isEmpty()) return
        var toRemove: MutableList<ActiveDanmaku>? = null
        for (active in visibleDanmaku) {
            if (active.track >= trackAllocator.trackCount) {
                if (removeOutOfRange) {
                    val pending = toRemove ?: ArrayList<ActiveDanmaku>().also { toRemove = it }
                    pending.add(active)
                }
                continue
            }
            trackAllocator.book(
                active.danmaku.location,
                active.track,
                active.entryTimeMs,
                blockingDurationMs(active.danmaku.location, measuredWidth(active)),
            )
        }
        toRemove?.let { visibleDanmaku.removeAll(it) }
    }

    internal fun setWidthMeasurer(measurer: (String) -> Float) {
        setWidthMeasurer(Any(), codePointAdvanceMeasurer = null, measurer = measurer)
    }

    internal fun setWidthMeasurer(
        codePointAdvanceMeasurer: ((String) -> Float)?,
        measurer: (String) -> Float,
    ) {
        setWidthMeasurer(Any(), codePointAdvanceMeasurer = codePointAdvanceMeasurer, measurer = measurer)
    }

    internal fun setWidthMeasurer(owner: Any, measurer: (String) -> Float) {
        setWidthMeasurer(owner, codePointAdvanceMeasurer = null, measurer = measurer)
    }

    internal fun setWidthMeasurer(
        owner: Any,
        codePointAdvanceMeasurer: ((String) -> Float)?,
        measurer: (String) -> Float,
    ) {
        widthPreparationEpoch++
        widthMeasurerOwner = owner
        widthMeasurer = measurer
        this.codePointAdvanceMeasurer = codePointAdvanceMeasurer
        codePointWidthCache.clear()
        calibratedMaxCodePointAdvancePx = null
        calibratedDataGeneration = -1
        subAdditiveCodePointSum = true
        // 新测量器口径（字体/粗体变更后重建闭包，或首次注入）与旧缓存不一致：清空强制按新口径重测。
        baseWidthCache.clear()
        // 清缓存后**立刻**用新口径重登记占用：滚动净空 blockingDuration = (measuredWidth + gap)/pxPerSec 取决于
        // 实测宽度，字形变宽后同轨后续新条须等更久，否则按旧（更窄）净空排布会重叠。这里务必在 setWidthMeasurer
        // 内（而非 updateConfig）执行，因只有此处才拿到**新**字形闭包；用旧闭包宽度重登记等于没修。不换轨、不
        // 重排（按原轨道 book，区别于旧 relayoutVisible 从头重分配）。
        rebookVisibleIntoAllocator(removeOutOfRange = true)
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
        widthPreparationEpoch++
        blockPredicate = predicate
        if (visibleDanmaku.isEmpty()) return
        val before = visibleDanmaku.size
        visibleDanmaku.removeAll { predicate(it.danmaku) }
        // 命中项被移除后，其**轨道占用必须随之释放**：否则已消失的条目仍占着 tail，后续同轨新条被这些幽灵预订
        // 错误拒绝（A4）。仅在实际移除发生时重建（幸存者按原轨重订，不换轨、不跳位）。
        if (visibleDanmaku.size != before) rebookVisibleIntoAllocator(removeOutOfRange = false)
    }

    fun tick(frameTimeNanos: Long) {
        if (paused) return

        if (needsAnchorReset) {
            anchorWallNanos = frameTimeNanos
            needsAnchorReset = false
        }

        if (preciseClockEnabled) {
            // 从 anchor 一次算出精确位置：先整毫秒除法再乘倍速会把亚毫秒之差量化掉（60Hz 下相邻帧位移 16/17/17ms）。
            // 全程 Double，内部不提前 Long/Float 量化；只有公开 Long 边界才取整。
            val elapsedMs = (frameTimeNanos - anchorWallNanos) / 1_000_000.0
            precisePositionMs = anchorPositionMsD + elapsedMs * speed.toDouble()
        } else {
            // legacy 分支忠实复刻 b4faf669 的整毫秒时钟：先整毫秒整除再乘倍速并取整，位置为整毫秒 Long
            // （`(elapsedNanos / 1_000_000L * speed).toLong()`）。不做任何 Double 平滑，避免伪 legacy。
            val elapsedMs = ((frameTimeNanos - anchorWallNanos) / 1_000_000L * speed).toLong()
            legacyPositionMs = anchorPositionMsL + elapsedMs
        }

        // 无真实几何（hostWidth<=0）时被推迟的历史回补：拿到有效尺寸后的**下一 tick**按当前时钟实际位置执行一次。
        // 仍无几何时保持 pending 并提前返回——不预测量、不占轨、不消耗游标（回补判据依赖 hostWidth，此时无法
        // 计算，更不能用「不回补」冒充完成）。几何就绪后在此重算游标，随后照常过期+发射，回补的历史条目与
        // 本帧新发射条目统一走 [emitNewDanmaku]。见 [resetTimelineTo] / [firstBackfillIndex]。
        if (pendingBackfill) {
            if (hostWidth <= 0f) return
            pendingBackfill = false
            nextIndex = firstBackfillIndex(motionPosMs)
        }

        // 先回收本帧已过期条目，再发射：发射的密度判定读取的是「回收后」的可见集合，已过期条目不再占用
        // densityLimit 名额而使新弹幕被拒（且单调游标已前进 → 永久漏发，见 implementation-audit.md A1）。
        // 半开寿命边界（固定弹幕 elapsed >= dwell 即过期，见 R6）、EMIT_LOOK_AHEAD_MS 前视与单调游标语义均
        // 不变——回收只做移除，不改变发射窗口或游标。
        expireOldDanmaku()
        emitNewDanmaku()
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
        if (densityChanged) widthPreparationEpoch++
        hostWidth = width
        hostHeight = height
        this.density = density
        if (sizeChanged || densityChanged) {
            recomputeTrackMetrics()
            // 尺寸/DPI 变化改滚动净空（pxPerSec = hostWidth/基准 × speed）并可能改轨数 → 从空表按幸存**原轨**
            // 重登记，使后续新发射弹幕按新净空排布、不重叠（A3）。本函数在 **onDraw 内**调用，故**不**修改可见
            // 集合（removeOutOfRange=false）：越界高轨留给下次 tick 过期或非 draw 配置更新清理。纯同宽高比
            // resize 下 P 空间 hostWidth/height 不变 → sizeChanged=false → 不重复 rebook。
            rebookVisibleIntoAllocator(removeOutOfRange = false)
        }
    }

    // 当前有效像素速度（设计 dp/s）：与设计屏宽成比例（分辨率无关的观感）× 用户弹幕速度。播放倍速通过
    // precisePositionMs 推进体现，不并入此处，避免重复加速。注意此处是「设计 dp/s」——onDraw 用 scale(s)
    // 随窗口整体缩放，故滚动速度与字号同比例缩放、过屏时间仍 ~BASE_ROLLING_TRAVERSE_MS 基准（分辨率/DPI 无关）。
    internal fun rollingPxPerSec(): Float =
        (hostWidth / (BASE_ROLLING_TRAVERSE_MS / 1000f)) * config.speed.coerceAtLeast(0.1f)

    /**
     * 滚动位移几何（预缩放空间 P 的横向 px）：从入场点 [entryTimeMs] 到当前运动位置 [positionMs] 已行进的横向距离。
     * 返回值是 P 空间单位（= scale(s) 前的物理 px），**不是**设计 dp；末端由 [DanmakuHost] 的 scale(s) 映射到物理像素。
     *
     * tick 的过期回收、提示横幅回收与 [DanmakuHost] 的 Canvas 绘制**共用**此函数：若各写一份公式，取整口径会分叉，
     * 出现「屏幕已空但状态仍留」或「绘制位置与回收边界错位」。共用还使该核心几何可在无窗口的离线测试中直接断言。
     *
     * 按**固定模式**选择几何口径：精确模式用 Double（
     * `pxPerSec * (positionMs - entryTimeMs) / 1000`）；legacy 模式复刻 b4 的 Float 几何
     * （`pxPerSec * (positionMsLong - entryTimeMs) / 1000f`，以整毫秒 elapsed 计算）。两模式都保证
     * 绘制/过期/notice 用同一分支（[motionPosMs] 亦按模式选择），不因取整分叉。needs: 单一运动几何来源。
     */
    internal fun rollingTravelPx(entryTimeMs: Long, positionMs: Double, pxPerSec: Float): Float =
        if (preciseClockEnabled) {
            (pxPerSec.toDouble() * (positionMs - entryTimeMs) / 1000.0).toFloat()
        } else {
            pxPerSec * (positionMs.toLong() - entryTimeMs) / 1000f
        }

    // 轨道高度（设计 dp）：字号已是 .sp（自带 ×density），gap 是裸常量故需 ×density 才与字高同口径。
    // 全式 ×density 修复 HiDPI 上 trackHeight < 字高的潜在轨道重叠；density=1 时与历史完全一致。
    internal fun trackHeightPx(): Float = (BASE_FONT_SIZE * config.fontScale + TRACK_GAP) * density

    internal fun displayHeightPx(): Float = hostHeight * config.displayAreaRatio

    // 一条弹幕当前实测宽度（随 fontScale 线性缩放）。文本与渲染同口径（含繁转简），保证几何与绘制一致。
    internal fun measuredWidth(active: ActiveDanmaku): Float =
        baseWidth(active.displayText(config.convertToSimplified)) * config.fontScale

    private fun baseWidth(text: String): Float {
        baseWidthCache[text]?.let { return it }
        val width = measureBaseWidthUncached(text)
        baseWidthCache[text] = width
        return width
    }

    private fun measureBaseWidthUncached(text: String): Float {
        val measurer = widthMeasurer
        return if (measurer != null) {
            val width = measurer(text)
            observeMeasuredWidth(text, width)
            width
        } else {
            // 测量器尚未注入（首帧前）时的保守回退：按字数估算，仅用于极早期帧，注入后即被实测覆盖。
            text.length * BASE_FONT_SIZE * FALLBACK_CHAR_WIDTH_FACTOR
        }
    }

    /**
     * 按当前装载的 [timelineIndex] 中全部滚动弹幕实际出现的 Unicode 码点懒校准单码点宽度上界。
     * - 无 [codePointAdvanceMeasurer] 时返回 null（关闭上界剪枝，保证任意非可加测试测量器的精确性）；
     * - 同一 `(dataGeneration, convertToSimplified)` 世代内只校准一次，且单码点实测宽度在当前字体世代内
     *   经 [codePointWidthCache] 复用；
     * - 若任意码点返回非有限或负宽度，放弃剪枝返回 null，绝不以不可靠上界误剪可见弹幕。
     */
    private fun ensureCodePointBoundCalibrated(): Float? {
        val cpMeasurer = codePointAdvanceMeasurer ?: return null
        val simplify = config.convertToSimplified
        val existing = calibratedMaxCodePointAdvancePx
        if (existing != null &&
            calibratedDataGeneration == dataGeneration &&
            calibratedConvertToSimplified == simplify
        ) {
            return existing
        }
        var maxAdvance = 0f
        for (rawCp in timelineIndex.uniqueRollingCodePoints) {
            val effectiveCp = if (simplify && rawCp <= 0xFFFF) {
                val rawStr = rawCp.toChar().toString()
                val converted = TraditionalToSimplified.convert(rawStr)
                if (converted.isNotEmpty()) converted[0].code else rawCp
            } else {
                rawCp
            }
            val width = codePointWidthCache[effectiveCp] ?: run {
                val measured = cpMeasurer(codePointToString(effectiveCp))
                if (!measured.isFinite() || measured < 0f) {
                    calibratedMaxCodePointAdvancePx = null
                    calibratedDataGeneration = -1
                    return null
                }
                codePointWidthCache[effectiveCp] = measured
                measured
            }
            if (width > maxAdvance) {
                maxAdvance = width
            }
        }
        calibratedMaxCodePointAdvancePx = maxAdvance
        calibratedDataGeneration = dataGeneration
        calibratedConvertToSimplified = simplify
        return maxAdvance
    }

    private fun sumCachedCodePointWidths(text: String): Float? {
        var sum = 0f
        forEachCodePoint(text) { cp ->
            val w = codePointWidthCache[cp] ?: return null
            sum += w
        }
        return sum
    }

    private fun observeMeasuredWidth(text: String, width: Float) {
        val currentBound = calibratedMaxCodePointAdvancePx ?: return
        if (text.isEmpty() || !width.isFinite() || width <= 0f) return
        val cpCount = countCodePoints(text)
        if (cpCount <= 0) return
        val perCp = width / cpCount
        if (perCp > currentBound) {
            calibratedMaxCodePointAdvancePx = perCp
        }
        if (subAdditiveCodePointSum) {
            val cachedSum = sumCachedCodePointWidths(text)
            if (cachedSum != null && width > cachedSum + 1e-3f) {
                subAdditiveCodePointSum = false
            }
        }
    }

    internal fun ownsWidthMeasurer(owner: Any): Boolean = widthMeasurerOwner === owner
    internal val widthPreparationGeneration: Long get() = widthPreparationEpoch
    internal val widthPreparationCursor: Int get() = nextIndex
    internal val widthPreparationEligible: Boolean get() = !pendingBackfill && notice == null

    internal var preparedWidthRevision: Long = 0L
        private set

    internal fun nextWidthPreparation(owner: Any, cohort: Boolean = false): InitialWidthTicket? =
        widthPreparation(owner, initialOnly = false, cohort = cohort)

    /** A read-only opportunity for the first future miss, never a reservation or an emission. */
    internal fun initialWidthPreparation(owner: Any): InitialWidthTicket? = widthPreparation(owner, initialOnly = true)

    private fun widthPreparation(owner: Any, initialOnly: Boolean, cohort: Boolean = false): InitialWidthTicket? {
        if (!config.enabled || widthMeasurer == null || !ownsWidthMeasurer(owner) || hostWidth <= 0f ||
            pendingBackfill || notice != null) return null
        if (initialOnly && (visibleDanmaku.isNotEmpty() || baseWidthCache.isNotEmpty())) return null
        if (config.densityLimit > 0 && visibleDanmaku.size >= config.densityLimit) return null
        val pos = motionPosMs
        var index = nextIndex
        // Diagnostic cohort scope is anchored to the actual cursor, never to the last
        // completed request. Reuse the emission look-ahead span; completion cannot
        // slide this boundary forward and drain the rest of the timeline.
        val cohortStart = if (cohort && !initialOnly) timelineIndex.effectiveEntryBaseMs.getOrNull(nextIndex) else null
        while (index < timelineIndex.size) {
            val entry = timelineIndex.entries[index]
            val base = timelineIndex.effectiveEntryBaseMs[index]
            index++
            if (cohortStart != null) {
                val distance = base - cohortStart
                // Sorted times make a negative subtraction an overflow outside this span.
                if (distance < 0L || distance > EMIT_LOOK_AHEAD_MS) return null
            }
            if (!isLocationAllowed(entry.location) || blockPredicate(entry)) {
                if (initialOnly) continue else return null
            }
            val time = base + config.globalOffsetMs
            if (time < pos && isFixedDanmakuLocation(entry.location) && isFixedDanmakuExpired(time, pos)) {
                if (initialOnly) continue else return null
            }
            if (preflightEnabled && trackAllocator.findAvailableTrack(entry.location, time) < 0) {
                if (initialOnly) continue else return null
            }
            // An already due legitimate miss must keep its original synchronous path. In
            // particular, never skip it in order to prepare a later entry instead.
            if (base <= pos - config.globalOffsetMs + EMIT_LOOK_AHEAD_MS) return null
            // The default stops at a cached nearest candidate. The explicit cohort
            // diagnostic may pass cached members only inside the fixed front span.
            // Filtered or unavailable entries still stop both modes without scanning
            // their future tail. Neither mode advances or reserves the emission cursor.
            // Reuse its expanded text while the cursor is unchanged instead of allocating it
            // on every draw between preparation completion and actual emission.
            val candidateIndex = index - 1
            if (widthCandidateIndex != candidateIndex || widthCandidateEpoch != widthPreparationEpoch) {
                widthCandidateText = entry.displayText(config.convertToSimplified)
                widthCandidateIndex = candidateIndex
                widthCandidateEpoch = widthPreparationEpoch
            }
            if (baseWidthCache.containsKey(widthCandidateText)) {
                if (cohortStart != null) continue
                return null
            }
            return InitialWidthTicket(widthCandidateText, widthPreparationEpoch, owner)
        }
        return null
    }

    internal fun stillNeedsPreparedWidth(ticket: InitialWidthTicket): Boolean =
        ticket.epoch == widthPreparationEpoch && ticket.owner === widthMeasurerOwner &&
            !baseWidthCache.containsKey(ticket.text)

    internal fun acceptPreparedWidth(ticket: InitialWidthTicket, width: Float): Boolean {
        if (!stillNeedsPreparedWidth(ticket)) return false
        observeMeasuredWidth(ticket.text, width)
        baseWidthCache[ticket.text] = width
        preparedWidthRevision++
        return true
    }

    private fun recomputeTrackMetrics() {
        val newTrackCount = (displayHeightPx() / trackHeightPx()).toInt().coerceAtLeast(1)
        if (newTrackCount != trackAllocator.trackCount) {
            trackAllocator = TrackAllocator(newTrackCount)
        }
    }

    private fun emitNewDanmaku() {
        val offset = config.globalOffsetMs
        // 发射管线统一用「有效入场时间 = playTime + 错峰 + offset」，nextIndex 按索引键的升序单调游走。错峰把
        // 负偏移弹幕的发射时机一并提前，故其发射瞬间 elapsed=0、从右边缘滑入（无 pop-in）。
        val pos = motionPosMs
        val rawWindowEnd = pos - offset + EMIT_LOOK_AHEAD_MS

        while (nextIndex < timelineIndex.size) {
            val d = timelineIndex.entries[nextIndex]
            val effectiveBase = timelineIndex.effectiveEntryBaseMs[nextIndex]
            if (effectiveBase > rawWindowEnd) break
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
            val isPastEntry = entryTimeMs < pos
            // 已过去的历史候选（seek / 回补后，或时钟跳变后）必须在**占用轨道/密度之前**按真实寿命判定：
            // 已过期者不得回补（A7）。固定弹幕的寿命端点只取决于 dwell、**不含文本宽度** → 可在展开富文本/
            // 简繁/测宽之前直接排除；滚动弹幕的在途判定需要该条真实宽度 → 只能放在测宽之后（见下）。
            // 尚未到入场时刻的条目（含 EMIT_LOOK_AHEAD_MS 前视窗口内的）不做此判定，与历史行为一致。
            if (isPastEntry && isFixedDanmakuLocation(d.location) && isFixedDanmakuExpired(entryTimeMs, pos)) {
                nextIndex++
                continue
            }
            val pastRollingX = if (isPastEntry && d.location == DanmakuLocation.ROLLING) {
                hostWidth - rollingTravelPx(entryTimeMs, pos, rollingPxPerSec())
            } else {
                0f
            }
            if (isPastEntry && d.location == DanmakuLocation.ROLLING && pastRollingX < 0f) {
                val bound = ensureCodePointBoundCalibrated()
                if (bound != null && isRollingPrunedByBound(d, nextIndex, pastRollingX, bound)) {
                    nextIndex++
                    continue
                }
            }
            // 空轨预检（仅 preflight 模式启用）：在展开富文本/繁简转换/测宽等昂贵文本处理之前，先只读判断是否有轨
            // 可入（判据与 allocate 完全一致，不预订、不改 tail）。无空轨时直接丢弃该条，省去其文本测量；有轨仍照旧
            // 测量后由 allocate 正式登记（允许一次便宜的二扫描），不改变占用登记、显示集合与轨道语义。
            // baseline/clock 模式（preflight=false）保持 b4 行为：不做预检，直接测宽后再 allocate。
            if (preflightEnabled && trackAllocator.findAvailableTrack(d.location, entryTimeMs) < 0) {
                nextIndex++
                continue
            }
            val rawDisplayText = d.displayText()
            val simplifiedDisplayText = if (config.convertToSimplified) {
                TraditionalToSimplified.convert(rawDisplayText)
            } else {
                null
            }
            val displayText = simplifiedDisplayText ?: rawDisplayText
            val measuredWidth = if (isPastEntry && d.location == DanmakuLocation.ROLLING && pastRollingX < 0f) {
                val cached = baseWidthCache[displayText]
                if (cached != null) {
                    cached * config.fontScale
                } else {
                    val base = measureBaseWidthUncached(displayText)
                    val measured = base * config.fontScale
                    if (pastRollingX + measured < 0f) {
                        nextIndex++
                        continue
                    }
                    baseWidthCache[displayText] = base
                    measured
                }
            } else {
                baseWidth(displayText) * config.fontScale
            }
            // 滚动历史候选按**真实宽度**判是否仍在屏内（x + 实测宽 >= 0）：旧的固定回看窗口既会漏算超长条目
            // （A7），也会把窗口内已过期的历史条目重新登记进分配器、占住 tail 与密度名额。
            if (isPastEntry && !isFixedDanmakuLocation(d.location) && !isRollingEntryInFlight(entryTimeMs, pos, measuredWidth)) {
                nextIndex++
                continue
            }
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
        // 只读收集 + 一次批量提交。visibleDanmaku 仍是 SnapshotStateList（不替换为普通 list），回收结果与
        // 逐项 predicate removeAll 等价、生效时刻不变（仍在同帧发射之前，见 tick）。
        val expired = collectExpiredDanmaku(motionPosMs) ?: return
        visibleDanmaku.removeAll(expired)
    }

    /**
     * 收集当前位置 [pos] 已过期的可见条目（只读，不修改可见集合）。**没有过期项时返回 null**——不建集合、
     * 不做列表写，使绝大多数稳定帧零额外分配。由 [expireOldDanmaku] 收集后一次 `removeAll(elements)` 提交
     * （R2：同帧 N 条过期只产生 1 次列表写通知，而不是逐项 predicate removeAll 的 N 次）。
     *
     * 两处刻意的热路径取舍（R9，只改变实现代价、不改变任何结果）：
     * - **索引遍历**：`for (i in 0 until size)` 读 `visibleDanmaku[i]`，避免每个稳定帧在 SnapshotStateList 上
     *   新建一个迭代器对象（与 [forEachVisibleDanmaku] 的绘制遍历同一写法）。
     * - **返回 `Set` 而不是 `List`**：`removeAll(Collection)` 的批量删除是对**实参**逐项做成员查询
     *   （`c.contains(element)`）。实参是 ArrayList 时每次 contains 都要线性扫过期列表，整轮退化为
     *   O(可见数 × 过期数)；`Set` 的成员查询是 O(1)。成员判定按**身份**（[ActiveDanmaku] 未定义
     *   equals/hashCode），与「恰好移除被收集到的那几条」的引用语义一致。
     *
     * 过期判据本身未改：滚动弹幕整条滚出左边缘（`x + 实测宽 < 0`，位移走与绘制共用的 [rollingTravelPx]）；
     * 固定弹幕走半开寿命端点（[isFixedDanmakuExpired]，R6 已统一）。
     *
     * 边界：以上只是分配/成员查询代价的收敛，**没有**帧耗时测量，不能据此声称顿挫改善；通知数、结果与顺序
     * 由 DanmakuHostStateBatchExpiryTest 的同一批断言守护。
     */
    internal fun collectExpiredDanmaku(pos: Double): MutableSet<ActiveDanmaku>? {
        val size = visibleDanmaku.size
        if (size == 0) return null
        var expired: MutableSet<ActiveDanmaku>? = null
        for (i in 0 until size) {
            val active = visibleDanmaku[i]
            val isExpired = when (active.danmaku.location) {
                DanmakuLocation.ROLLING -> {
                    // 仅当整条真正滚出左边缘才回收（x + 实测宽 < 0），不再用偏小估算提前裁掉尾巴。
                    val x = hostWidth - rollingTravelPx(active.entryTimeMs, pos, rollingPxPerSec())
                    x + measuredWidth(active) < 0f
                }
                DanmakuLocation.TOP, DanmakuLocation.BOTTOM -> {
                    // 半开可见区间 [entry, entry+dwell)：恰 dwell 即回收（**有意取代**历史的严格 `>dwell`，见 R6），
                    // 与 TrackAllocator 的 `entry >= tail` 可复用判据一致——恰 end 回收后空出的轨道/密度名额同帧可
                    // 被新条使用。走与绘制共用的寿命端点 helper，避免「回收」与「可见」两处判据分叉。
                    isFixedDanmakuExpired(active.entryTimeMs, pos)
                }
            }
            if (isExpired) {
                val pending = expired ?: HashSet<ActiveDanmaku>().also { expired = it }
                pending.add(active)
            }
        }
        return expired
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

    /**
     * 固定弹幕（TOP/BOTTOM）当前是否处于**可见区间** `[entry, entry+dwell)`（半开）。dwell = [fixedDwellMs]
     * （= FIXED_DURATION_MS / speed）。[DanmakuHost] 的绘制入口据此判断「尚未到 entry 不画」——发射含
     * [EMIT_LOOK_AHEAD_MS] 前视，固定弹幕可在 entry 前 ~50ms 被投入可见集合，此时不应提前显示（尾端相邻项
     * 也不会短暂重叠）。
     *
     * 半开区间与 [TrackAllocator] 的 `entry >= tail` 可复用判据一致：恰 end 视为已回收，空出的轨道/密度名额
     * 同帧即可被新条使用。**有意取代**历史严格的 `> dwell` 比较（见 R6）。与 [isFixedDanmakuExpired] 共用同一
     * 端点，保证「绘制可见」与「回收」不自相矛盾。
     */
    internal fun isFixedDanmakuVisible(entryTimeMs: Long, positionMs: Double): Boolean =
        positionMs - entryTimeMs >= 0.0 && !isFixedDanmakuExpired(entryTimeMs, positionMs)

    /**
     * 固定弹幕是否已过寿命端点：elapsed `>= dwell` 即过期/回收（半开区间端点）。[expireOldDanmaku] 与
     * [isFixedDanmakuVisible] 共用此判据。滚动弹幕不适用（其回收按真实宽度 `x + measuredWidth < 0`，本 R6 未改）。
     */
    internal fun isFixedDanmakuExpired(entryTimeMs: Long, positionMs: Double): Boolean =
        positionMs - entryTimeMs >= fixedDwellMs().toDouble()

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

internal class InitialWidthTicket internal constructor(val text: String, internal val epoch: Long, internal val owner: Any)
