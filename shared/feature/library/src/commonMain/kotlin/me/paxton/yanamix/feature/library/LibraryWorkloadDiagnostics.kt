package me.paxton.yanamix.feature.library

/**
 * 媒体库启动工作负载诊断的可选接缝（默认关闭）。
 *
 * 生产默认构造 [LibraryStateHolder] 时不传本类，Holder 完全走原调用路径：不读时钟、不构造事件、
 * 不启动协程、不访问 IO。只有 app-shell 的启动探针显式注入时才记录。
 *
 * 时钟原点由调用方统一提供（桌面探针用 `System.nanoTime`），Holder 内部不另取时间源。记录只做内存
 * 入队，不做同步 IO；导出由应用入口在退出后一次性完成。阶段名不携带 LibraryId / mediaId / 服务器名 /
 * URL / token 等业务身份，计数粒度见 [LibraryWorkloadPhases]。
 *
 * 计时用 try/finally 包住原工作：取消或异常时仍记录结束点，并原样向外传播，不吞异常、不改变控制流。
 */
class LibraryWorkloadDiagnostics(
    private val clock: () -> Long,
    private val sink: (phase: String, startNs: Long, endNs: Long) -> Unit,
) {
    /** 与探针共用的单调时钟（纳秒），Holder 不自行创建时间源。 */
    fun nowNanos(): Long = clock()

    /** 直接记录一个区间；结束点由调用方给出。 */
    fun record(phase: String, startNs: Long, endNs: Long) {
        sink(phase, startNs, endNs)
    }

    /** 零长度标记：开始与结束都取当前时刻。 */
    fun marker(phase: String) {
        val now = clock()
        sink(phase, now, now)
    }

    /** 同步工作区间。返回 `block()` 的原值（包括 null），不会因结果可空而重复执行。 */
    fun <T> measure(phase: String, block: () -> T): T {
        val started = clock()
        try {
            return block()
        } finally {
            sink(phase, started, clock())
        }
    }

    /** 挂起工作区间（含首读 `first`、长期 `collect` 生命周期）。取消与异常原样传播。 */
    suspend fun <T> measureSuspend(phase: String, block: suspend () -> T): T {
        val started = clock()
        try {
            return block()
        } finally {
            sink(phase, started, clock())
        }
    }
}

/**
 * Holder 记录的固定阶段名。
 *
 * 首次读取与长期观察分成不同阶段：`initial` 是 `load()` 的预读 `first`（正常终止），`observation` 是
 * 长期 collector（owner 取消时结束）。因此两类计数不能相加成“HTTP 次数”——一次 collection 入口不等于
 * 一次网络请求，缓存命中、后台刷新协调与取消都会改变实际网络行为。
 *
 * 每库 browse 共用同一阶段名，不记录 LibraryId：同一阶段出现多次即表示本代对多个库各做了一次读取。
 * 记录顺序（FIFO）保留，但事件本身不含 generation；需要区分“本代/上一代”时按 marker 与相邻区间切分。
 */
object LibraryWorkloadPhases {
    /** 每代主加载开始（同步，在协程 launch 之前）。 */
    const val LoadBegin = "library.load/begin"

    /** 本代原子首内容提交（`_state` 写入之后）。 */
    const val ContentCommit = "library.load/content-commit"

    /** 首次读取：继续观看。 */
    const val WatchHistoryInitial = "library.watch-history/initial"

    /** 首次读取：库清单。 */
    const val LibrariesInitial = "library.libraries/initial"

    /** 首次读取：各库分区 browse（同阶段可多次，不记 LibraryId）。 */
    const val BrowseInitial = "library.browse/initial"

    /** 长期观察：继续观看。 */
    const val WatchHistoryObservation = "library.watch-history/observation"

    /** 长期观察：库清单。 */
    const val LibrariesObservation = "library.libraries/observation"

    /** 长期观察：各库分区 browse（同阶段可多次，不记 LibraryId）。 */
    const val BrowseObservation = "library.browse/observation"

    /** 归属解析（挂起，可能含网络往返）。 */
    const val Attribution = "library.attribution"

    /** 推荐定稿池同步计算（每次调用一次区间）。 */
    const val Recommendation = "library.recommendation"

    /** 页面内容投影同步计算（每次调用一次区间）。 */
    const val ContentProjection = "library.content-projection"

    /** 追加到 observation 阶段后的 Resource 发射标记后缀。 */
    const val EmissionSuffix = "/emission"

    fun emission(observationPhase: String): String = observationPhase + EmissionSuffix
}
