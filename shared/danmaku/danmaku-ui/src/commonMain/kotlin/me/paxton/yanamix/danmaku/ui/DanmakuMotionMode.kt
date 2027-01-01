package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.DanmakuDiagnosticLogger
import me.paxton.yanamix.danmaku.api.info

/**
 * 弹幕运动模式的**临时诊断开关**（非长期架构决定）：用于在同一源码基线/依赖/设置/后端下，把「内部精确时钟」
 * 与「空轨预检」两项改动切成可单变量对照的四档，供用户运行应用时区分各自对真实顿挫的贡献。
 *
 * 两个正交轴：
 * - [preciseClock]：运动时钟精度与滚动几何口径。true = 内部 `precisePositionMs: Double` 亚毫秒时钟 +
 *   `rollingTravelPx` 精确 Double 几何（本轮 Task 2）；false = 忠实复刻 `b4faf669` 的整毫秒 Long 时钟
 *   （`(elapsedNanos / 1_000_000L * speed).toLong()`）与 Float 滚动几何（`pxPerSec * elapsedLong / 1000f`）。
 * - [preflight]：发射管线是否在测宽前做只读空轨预检（本轮 Task 3）。
 *
 * 每实例模式在**构造期固定**，正常播放中不切换。启动配置由平台诊断属性读取：桌面读
 * JVM 系统属性 `yanamix.experiment.danmakuMode`（由 `app/desktop/build.gradle.kts` 的 JavaExec 参数
 * provider 从同名 Gradle 属性 `-Pyanamix.experiment.danmakuMode=` 透传）；Android 无该用户入口，恒返回
 * 默认 [DanmakuMotionMode.BOTH]。本枚举**不**进入 data/feature 设置或任何公开业务 API。
 *
 * **本实验不预先指定最终保留哪一套实现**：诊断期间默认仍是 [DanmakuMotionMode.BOTH]（不传属性即生产现行
 * 行为）；收到用户单变量对照/根因证据后，按证据**修复或回退受影响的改动**、验证所选的那一套单一实现，**再**
 * 连带本诊断模式（枚举/两轴分支/actual/Gradle 透传/专属回归）一并移除。最终保留 `both`、`clock` 还是回退旧
 * 算法，取决于证据，不由本设计预设。见 work 记录
 * `docs/work/72373f00-00b8-4d2c-a8d6-d826fdf78759-danmaku-frame-pacing/record.md`。
 */
internal enum class DanmakuMotionMode(
    /** true = 内部亚毫秒 Double 时钟 + 精确滚动几何；false = 复刻 b4 的整毫秒 Long 时钟 + Float 几何。 */
    val preciseClock: Boolean,
    /** true = 发射管线在测宽前做只读空轨预检；false = 无预检（与 b4 一致，先测宽再 allocate）。 */
    val preflight: Boolean,
) {
    /** b4faf669 旧整毫秒时钟/几何/调度口径 + 无新预检。 */
    BASELINE(preciseClock = false, preflight = false),

    /** 本轮精确时钟/几何 + 无预检。 */
    CLOCK(preciseClock = true, preflight = false),

    /** 旧时钟/几何/调度 + 有预检。 */
    PREFLIGHT(preciseClock = false, preflight = true),

    /** 当前 Double + 预检（无属性时的默认，现有 64 测试与生产默认行为）。 */
    BOTH(preciseClock = true, preflight = true),
}

/** 未显式设置实验属性时的默认模式：保持本轮 Double + 预检（现有 64 测试/生产默认行为）。 */
internal val DEFAULT_DANMAKU_MOTION_MODE = DanmakuMotionMode.BOTH

/**
 * 解析启动诊断属性值 → [DanmakuMotionMode]。
 *
 * - null → [DEFAULT_DANMAKU_MOTION_MODE]（**未设置**属性，走生产默认）。
 * - 显式 `baseline` / `clock` / `preflight` / `both`（大小写不敏感、去首尾空白）→ 对应模式。
 * - **其他任何显式值（含空字符串/全空白）→ 抛 [IllegalArgumentException]**，绝不静默回退到默认：空/空白
 *   是被**显式设置**了属性，属非法实验参数，与写错的 token 同等对待，不当成「未设置」或生产默认。
 */
internal fun parseDanmakuMotionMode(raw: String?): DanmakuMotionMode {
    if (raw == null) return DEFAULT_DANMAKU_MOTION_MODE
    return when (raw.trim().lowercase()) {
        "baseline" -> DanmakuMotionMode.BASELINE
        "clock" -> DanmakuMotionMode.CLOCK
        "preflight" -> DanmakuMotionMode.PREFLIGHT
        "both" -> DanmakuMotionMode.BOTH
        else -> throw IllegalArgumentException(
            "Unsupported yanamix.experiment.danmakuMode='$raw'. " +
                "Valid values: baseline, clock, preflight, both; omit the property for the default (both).",
        )
    }
}

/**
 * 启动期解析本实例运动模式（生产无参构造调用一次，模式随后固定）。
 *
 * 显式设置属性（`raw != null`）时记录**一行**启动诊断日志（所选模式、时钟精度、预检开关）；未设置（null）时
 * 不打印任何内容。空/空白虽也满足 `raw != null`，但 [parseDanmakuMotionMode] 会先抛
 * [IllegalArgumentException]，故**不会**打出这行日志。不新增每帧日志、IO 或分配。
 */
internal fun resolveDanmakuMotionMode(
    logger: DanmakuDiagnosticLogger = DanmakuDiagnosticLogger.Noop,
): DanmakuMotionMode {
    val raw = experimentDanmakuModeProperty()
    val mode = parseDanmakuMotionMode(raw)
    if (raw != null) {
        logger.info(
            tag = "DanmakuMotionMode",
            message = "Motion mode experiment active: mode=${mode.name} " +
                "preciseClock=${mode.preciseClock} preflight=${mode.preflight}",
        )
    }
    return mode
}

/**
 * 平台诊断属性读取（启动期一次）：
 * - 桌面（JVM）：`System.getProperty("yanamix.experiment.danmakuMode")`，由 Gradle `-Pyanamix.experiment.danmakuMode=` 透传。
 * - Android：无该用户入口，恒返回 null（→ 默认 [DanmakuMotionMode.BOTH]），不新增 Android 用户配置。
 */
internal expect fun experimentDanmakuModeProperty(): String?
