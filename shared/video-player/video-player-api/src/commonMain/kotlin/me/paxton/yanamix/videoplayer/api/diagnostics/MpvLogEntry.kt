package me.paxton.yanamix.videoplayer.api.diagnostics

/**
 * mpv 日志级别（严重度**升序**，与应用日志 `LogLevel` 同构）。
 *
 * 顺序有意与 `me.paxton.yanamix.platform.api.logging.LogLevel` 一致（越靠后越严重），使日志查看器的
 * 「最低等级」筛选、节点 `maxLevel` 聚合等既有写法可以逐字复用 `>=` / `maxOf`，无需为 mpv 另写一套
 * 比较方向。mpv 自身的数值级别方向相反（越小越严重），故两者之间必须显式换算，见 [MpvLogLevels]。
 */
enum class MpvLogLevel {
    Trace,
    Debug,
    Verbose,
    Info,
    Warn,
    Error,
    Fatal,
}

/**
 * mpv / MediaMP 的**原始数值级别**与 [MpvLogLevel] 之间的换算。
 *
 * 数值取自 MediaMP 的 `org.openani.mediamp.mpv.MPVLog`（`FATAL=10 / ERROR=20 / WARN=30 / INFO=40 /
 * V=50 / DEBUG=60 / TRACE=70`），与 libmpv 的 `mpv_log_level` 同一套编号。**越小越严重。**
 *
 * 为什么把这套编号放在 `video-player-api` 而不是留在 MediaMP 后端模块里：它是「mpv 日志」这一诊断契约
 * 的一部分，未来任何平台的 MediaMP mpv 后端上报的都是同一套数值。放在 api 层后，后端只需把回调里拿到的
 * 原始整数原样交给 [MpvLogSink]，换算与展示都不必逐平台重写。
 */
object MpvLogLevels {
    const val FATAL: Int = 10
    const val ERROR: Int = 20
    const val WARN: Int = 30
    const val INFO: Int = 40
    const val VERBOSE: Int = 50
    const val DEBUG: Int = 60
    const val TRACE: Int = 70

    /**
     * 把原始数值归一化为 [MpvLogLevel]。
     *
     * 用区间判定而非精确相等：libmpv 的编号是有意留空档的（10 的倍数），未来若新增中间级别，落在区间内
     * 的取值会被归入相邻的已知级别，而不是掉进一个「未知」分支被丢弃。超出已知范围的更大数值一律视为
     * [MpvLogLevel.Trace]（最不严重），不丢日志。
     */
    fun normalize(rawLevel: Int): MpvLogLevel = when {
        rawLevel <= FATAL -> MpvLogLevel.Fatal
        rawLevel <= ERROR -> MpvLogLevel.Error
        rawLevel <= WARN -> MpvLogLevel.Warn
        rawLevel <= INFO -> MpvLogLevel.Info
        rawLevel <= VERBOSE -> MpvLogLevel.Verbose
        rawLevel <= DEBUG -> MpvLogLevel.Debug
        else -> MpvLogLevel.Trace
    }
}

/**
 * 一条 mpv 日志。
 *
 * 字段分两类：
 * - **mpv 原样给出的**（[rawLevel] / [prefix] / [line] / [instanceHandle]）——不做任何文本解析，保留原始
 *   语义。mpv 的 `prefix` 本身就是结构化的模块名（`cplayer` / `vo/gpu-next` / `ffmpeg/demuxer` …），
 *   正是最有诊断价值的那一维，没必要再从 [line] 里猜。
 * - **采集端补的**（[sequence] / [timestamp] / [sessionId] / [level]）——mpv 回调不带时间戳，也不知道
 *   自己属于哪一次播放，这些只能由 [MpvLogStore] 在收到时补。
 */
data class MpvLogEntry(
    /** 全局单调递增的到达序号。同毫秒内多条日志靠它保持稳定顺序（mpv 一帧可发多条）。 */
    val sequence: Long,
    /** 采集时刻（epoch 毫秒）。mpv 回调本身不带时间，故这是「到达时间」而非「产生时间」。 */
    val timestamp: Long,
    /** 所属播放会话，见 [MpvLogSession]。会话开始前到达的日志（如运行时初始化）为 0。 */
    val sessionId: Long,
    /** 归一化级别，供筛选与配色。 */
    val level: MpvLogLevel,
    /** mpv 原始数值级别，原样保留（排查时可与 mpv 文档/日志直接对照）。 */
    val rawLevel: Int,
    /** mpv 模块名，如 `cplayer` / `vo/gpu-next` / `ffmpeg/demuxer`；MediaMP 自身的 Kotlin 层日志为 `mediamp`。 */
    val prefix: String,
    /** 日志正文（mpv 已去掉行尾换行）。 */
    val line: String,
    /** 发出该日志的 mpv 实例句柄。同一进程内可能存在多个实例，用它区分。 */
    val instanceHandle: Long,
)

/**
 * 一次播放会话：由后端在每次 load 时经 [MpvLogSink.beginSession] 开启。
 *
 * mpv 日志本身没有「第几次播放」的概念——同一个 mpv 实例会连续 load 多个文件（换集即在原实例上重新
 * loadfile），日志流首尾相连。会话号由采集端在 load 边界打点得出，是把连续日志切成可读单元的唯一依据。
 */
data class MpvLogSession(
    val id: Long,
    /** 人类可读的会话标签（通常是媒体/剧集标识）。后端未提供时为 null。 */
    val label: String?,
    val startedAt: Long,
)

/** [MpvLogStore] 的一次读取结果：日志条目（新的在前）与其所属会话表。 */
data class MpvLogSnapshot(
    val entries: List<MpvLogEntry>,
    val sessions: List<MpvLogSession>,
    /** 环形缓冲当前持有的总条数（不受读取端筛选影响）。 */
    val totalCount: Int,
)

/**
 * mpv 日志的采集入口：**平台无关**，由各平台的 MediaMP 后端调用。
 *
 * 这是「未来新增平台 mpv 后端」唯一需要对接的东西——后端拿到平台侧的日志回调后，把原始字段原样交给
 * [write]，并在每次 load 时调 [beginSession]。查看器、数据模型、生命周期策略一律不必改动。
 *
 * ## 线程契约
 *
 * [write] 会被 **mpv 的日志回调线程**直接调用，实现必须廉价且**绝不阻塞**——它与解码/渲染共线程时，
 * 任何阻塞都会直接表现为播放卡顿。[MpvLogStore] 的实现因此只做一次非阻塞入队。
 */
interface MpvLogSink {
    /**
     * 开启一个新的播放会话。由后端在每次 load / 换源时调用。
     *
     * @param label 人类可读标签（媒体或剧集标识），用于在查看器里区分「第几次播放的是哪一集」。
     */
    fun beginSession(label: String?)

    /**
     * 提交一条 mpv 日志。**在 mpv 回调线程上调用，必须非阻塞。**
     *
     * 参数刻意全部是原始类型：后端不需要认识 [MpvLogEntry]，也不需要做级别换算、补时间戳或判断会话，
     * 那些都由采集端完成。新平台接入时这里就是全部工作量。
     */
    fun write(rawLevel: Int, prefix: String, line: String, instanceHandle: Long)

    companion object {
        /** 空实现：宿主未接入日志采集时使用，保证后端可以无条件调用而不必处处判空。 */
        val Noop: MpvLogSink = object : MpvLogSink {
            override fun beginSession(label: String?) = Unit
            override fun write(rawLevel: Int, prefix: String, line: String, instanceHandle: Long) = Unit
        }
    }
}
