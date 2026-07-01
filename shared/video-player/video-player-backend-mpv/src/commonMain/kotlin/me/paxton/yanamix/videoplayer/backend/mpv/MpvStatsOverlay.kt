package me.paxton.yanamix.videoplayer.backend.mpv

// The bundled Paxton-PKJ LGPL libmpv builds ship without Lua, so the builtin stats.lua and its
// "script-binding stats/display-stats-toggle" are unavailable (the command returns
// MPV_ERROR_COMMAND / -12). The detailed playback data layer is instead rendered by libmpv's own
// OSD: osd-msg1 is the message slot shown at the default osd-level 1, whose ${property} expansions
// libmpv re-evaluates on every OSD redraw, so the values stay live during playback.
//
// IMPORTANT: osd-msgN is shown only AT osd-level N (not >= N). The default osd-level is 1, so this
// layer relies on osd-msg1 and the engine must NOT raise osd-level (doing so both hides osd-msg1 and
// turns on mpv's automatic built-in status timer).
internal const val MPV_STATS_OVERLAY_OSD_PROPERTY = "osd-msg1"

// Cleared value for osd-msg1; an empty message removes the persistent OSD layer.
internal const val MPV_STATS_OVERLAY_OSD_CLEARED = ""

// Section headers and all body text are ASCII only. The bundled LGPL libmpv font has no glyph for
// decorative box-drawing characters (e.g. U+25A0 "■"), so libass substitutes a fallback that renders
// as garbage (the "io"-looking characters reported by the user). Plain "=== X ===" is safe and still
// groups clearly.
private fun section(title: String): String = "=== $title ==="

// The most-detailed stats tier is long. mpv renders the OSD on a fixed virtual canvas 720 units tall
// (MP_ASS_FONT_PLAYRESY) that is scaled to the window with osd-scale-by-window (default on), so the
// block occupies a constant FRACTION of screen height regardless of resolution. To honour the user's
// "limit to 3/4 screen height, shrink the font if it overflows" requirement, the font size is derived
// from the line count so the block always fits within 3/4 of that canvas; adding rows shrinks the
// font instead of overflowing the video window. A min keeps it legible, a max keeps it from ballooning
// when there are few lines. This is a justified, documented sizing constraint (not a silent cap).
private const val OSD_CANVAS_HEIGHT = 720f
private const val MAX_HEIGHT_FRACTION = 0.75f
// libass 真实 OSD 行高因子（含 ascent+descent+linegap 与段间空行/margin 摊分）。字号现由原生 osd-font-size
// 注入并同样落在 720 画布，故本因子决定「按行数算出的字号能否让整块压进 3/4」。实测逐步标定：2.0→1.33（字号
// 偏小）→1.1（1.33 下块仍只占约半屏多、预算未吃满，说明真实行高更小）。1.1 时约 29 行 statsOverlayFontSize≈16，
// 观感更饱满且仍在 3/4 预算与 MAX_FONT_SIZE 内。
private const val LINE_HEIGHT_FACTOR = 1.1f
private const val MIN_FONT_SIZE = 8
private const val MAX_FONT_SIZE = 18

internal fun statsOverlayFontSize(lineCount: Int): Int {
    if (lineCount <= 0) return MAX_FONT_SIZE
    val heightBudget = OSD_CANVAS_HEIGHT * MAX_HEIGHT_FRACTION
    val fitted = (heightBudget / (lineCount * LINE_HEIGHT_FACTOR)).toInt()
    return fitted.coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)
}

// Each visible line of the stats layer (section headers, data rows, blank separators). Mirrors (and
// exceeds) mpv's builtin stats.lua page 1 using only properties libmpv re-evaluates on each OSD
// redraw, so no Lua runtime is required — plus the live playback-time metrics stats.lua shows: A-V
// sync drift, frame drops/delays, vsync jitter, cache speed/time, remaining time. Display-sync-only
// metrics (vsync ratio/jitter, mistimed) read as unavailable outside display-sync mode; they are kept
// because the user asked for mpv's most-detailed tier, which surfaces them.
private val MPV_STATS_OVERLAY_OSD_LINES: List<String> = listOf(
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

// ${osd-ass-cc/0}{\fsN}${osd-ass-cc/1} 的 ASS 转义在本 LGPL 构建**不可靠**：实测（用户截图）字号杠杆完全
// 没接上——正文始终渲染在默认 osd-font-size，{\fsN} 从未生效，且 osd-ass-cc 顶部易残留字面乱码。改用 mpv
// **原生 osd-font-size 属性**注入字号：真属性、同样落在 720 OSD 画布、同样受 osd-scale-by-window 缩放，但
// 完全不依赖 ASS 转义。engine 在开启统计层时把 osd-font-size 设为 statsOverlayFontSize(lineCount)，关闭时
// 复位到 mpv 默认值。模板本体只留纯文本行（无任何 ASS 控制码）。
internal const val MPV_OSD_FONT_SIZE_PROPERTY = "osd-font-size"

// mpv osd-font-size 的默认值（关闭统计层时复位到此，恢复其他 OSD 消息的正常字号）。
internal const val MPV_OSD_FONT_SIZE_DEFAULT = 55

internal fun statsOverlayOsdFontSize(): Int = statsOverlayFontSize(MPV_STATS_OVERLAY_OSD_LINES.size)

internal val MPV_STATS_OVERLAY_OSD_TEMPLATE: String =
    MPV_STATS_OVERLAY_OSD_LINES.joinToString("\n")
