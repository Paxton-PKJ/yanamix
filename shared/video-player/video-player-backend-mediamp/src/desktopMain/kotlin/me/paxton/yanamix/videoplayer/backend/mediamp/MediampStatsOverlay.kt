package me.paxton.yanamix.videoplayer.backend.mediamp

// MediaMP 的 mpv 构建与 Paxton-PKJ LGPL 构建一样不带 Lua（mediamp mpvAssemble 传 -Dlua=disabled），
// stats.lua 的 "script-binding stats/display-stats-toggle" 不可用。统计数据层沿用 backend-mpv 的
// 方案：把包含 ${property} 展开的模板写入 osd-msg1（默认 osd-level 1 的常驻消息槽，libmpv 每次 OSD
// 重绘都会重新求值属性，数据保持实时），关闭时清空。字号经原生 osd-font-size 属性注入。
//
// 本文件是 backend-mpv `MpvStatsOverlay.kt` 同规则的本模块副本：两个后端为互相独立的模块
//（docs/01-initial-project-structure.md 边界条款禁止互相依赖），且不为此新增共享抽象层。
internal const val MEDIAMP_STATS_OVERLAY_OSD_PROPERTY = "osd-msg1"
internal const val MEDIAMP_STATS_OVERLAY_OSD_CLEARED = ""

private fun section(title: String): String = "=== $title ==="

// 与 backend-mpv 相同的限高标定：OSD 虚拟画布 720 高，块限高 3/4 画布，行高因子 1.1 实测标定；
// 行数越多字号越小，MIN/MAX 保证可读且不膨胀。这是有依据、有文档的尺寸约束（非静默上限）。
private const val OSD_CANVAS_HEIGHT = 720f
private const val MAX_HEIGHT_FRACTION = 0.75f
private const val LINE_HEIGHT_FACTOR = 1.1f
private const val MIN_FONT_SIZE = 8
private const val MAX_FONT_SIZE = 18

internal fun mediampStatsOverlayFontSize(lineCount: Int): Int {
    if (lineCount <= 0) return MAX_FONT_SIZE
    val heightBudget = OSD_CANVAS_HEIGHT * MAX_HEIGHT_FRACTION
    val fitted = (heightBudget / (lineCount * LINE_HEIGHT_FACTOR)).toInt()
    return fitted.coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)
}

internal const val MEDIAMP_OSD_FONT_SIZE_PROPERTY = "osd-font-size"
internal const val MEDIAMP_OSD_FONT_SIZE_DEFAULT = 55

// 纯 ASCII 文本行（无 ASS 控制码）：LGPL 字体缺少装饰字形，ASS 转义在该类构建上不可靠。
private val MEDIAMP_STATS_OVERLAY_OSD_LINES: List<String> = listOf(
    section("File"),
    "File: \${filename}",
    "Format: \${file-format}   Size: \${file-size}   Title: \${media-title}",
    "Chapter: \${chapter}/\${chapters}",
    "",
    section("Playback"),
    "Position: \${time-pos} / \${duration}   (\${percent-pos} %)",
    "Speed: \${speed}x   Remaining: \${playtime-remaining}",
    "A-V sync: \${avsync}   Total sync change: \${total-avsync-change}",
    "",
    section("Video"),
    "Codec: \${video-codec}   (\${video-format})",
    "Resolution: \${width}x\${height}" +
        "   Display: \${dwidth}x\${dheight}   Pixel: \${video-params/pixelformat}",
    "Colorspace: \${video-params/colormatrix}   Primaries: \${video-params/primaries}" +
        "   Gamma: \${video-params/gamma}   Levels: \${video-params/colorlevels}",
    "FPS: container \${container-fps}   estimated \${estimated-vf-fps}   display \${display-fps}",
    "Bitrate: \${video-bitrate}   HW decode: \${hwdec-current}   VO: \${current-vo}",
    "",
    section("Performance"),
    "Dropped: \${frame-drop-count} (vo) / \${decoder-frame-drop-count} (dec)" +
        "   delayed \${vo-delayed-frame-count}",
    "Vsync: jitter \${vsync-jitter}   ratio \${vsync-ratio}   mistimed \${mistimed-frame-count}",
    "",
    section("Audio"),
    "Codec: \${audio-codec}   (\${audio-codec-name})",
    "Format: \${audio-params/format}   \${audio-params/samplerate} Hz" +
        "   \${audio-params/channel-count} ch (\${audio-params/channels})",
    "Bitrate: \${audio-bitrate}   AO: \${current-ao}",
    "",
    section("Cache"),
    "Buffered: \${demuxer-cache-duration} s   ahead \${demuxer-cache-time} s" +
        "   Buffering: \${cache-buffering-state} %",
    "Read speed: \${cache-speed}",
)

internal fun mediampStatsOverlayOsdFontSize(): Int =
    mediampStatsOverlayFontSize(MEDIAMP_STATS_OVERLAY_OSD_LINES.size)

internal val MEDIAMP_STATS_OVERLAY_OSD_TEMPLATE: String =
    MEDIAMP_STATS_OVERLAY_OSD_LINES.joinToString("\n")
