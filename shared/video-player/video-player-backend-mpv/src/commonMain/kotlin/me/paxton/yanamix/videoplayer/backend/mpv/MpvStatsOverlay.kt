package me.paxton.yanamix.videoplayer.backend.mpv

// The bundled Paxton-PKJ LGPL libmpv builds ship without Lua, so the builtin stats.lua and its
// "script-binding stats/display-stats-toggle" are unavailable (the command returns
// MPV_ERROR_COMMAND / -12). The detailed playback data layer is instead rendered by libmpv's own
// OSD: osd-msg1 is a persistent OSD slot, visible at the default osd-level 1, whose ${property}
// expansions libmpv re-evaluates on every OSD redraw, so the values stay live during playback.
internal const val MPV_STATS_OVERLAY_OSD_PROPERTY = "osd-msg1"

// Cleared value for osd-msg1; an empty message removes the persistent OSD layer.
internal const val MPV_STATS_OVERLAY_OSD_CLEARED = ""

// Leading sequence shrinks the OSD font for the stats layer. mpv's default OSD font (size 55) is far
// too large for this many lines and clips them off the video window, which is why the builtin
// stats.lua renders with a small font. ${osd-ass-cc/0} switches to raw ASS so the {\fsN} font
// override is applied, then ${osd-ass-cc/1} restores escaping so the property values that follow
// cannot inject ASS tags. The override persists across the newline-separated lines of the message.
private const val MPV_STATS_OVERLAY_OSD_HEADER = "\${osd-ass-cc/0}{\\fs18}\${osd-ass-cc/1}"

// Mirrors the information density of mpv's builtin stats.lua page 1 (File / Video / Audio / Cache)
// using only mpv properties libmpv re-evaluates on each OSD redraw, so no Lua runtime is required.
internal val MPV_STATS_OVERLAY_OSD_TEMPLATE: String = MPV_STATS_OVERLAY_OSD_HEADER + listOf(
    "File: \${filename}",
    "Format: \${file-format}   Title: \${media-title}",
    "Position: \${time-pos} / \${duration}   (\${percent-pos} %)   Speed: \${speed}x",
    "",
    "Video: \${video-codec}   (\${video-format})",
    "Resolution: \${width}x\${height}" +
        "   Display: \${dwidth}x\${dheight}   Pixel: \${video-params/pixelformat}",
    "Colorspace: \${video-params/colormatrix}   Primaries: \${video-params/primaries}" +
        "   Gamma: \${video-params/gamma}   Levels: \${video-params/colorlevels}",
    "FPS: container \${container-fps}   estimated \${estimated-vf-fps}   display \${display-fps}",
    "Bitrate: \${video-bitrate}   HW decode: \${hwdec-current}   VO: \${current-vo}",
    "A-V sync: \${avsync}   Dropped: \${frame-drop-count} (vo) / \${decoder-frame-drop-count} (dec)",
    "",
    "Audio: \${audio-codec}   (\${audio-codec-name})",
    "Format: \${audio-params/format}   \${audio-params/samplerate} Hz" +
        "   \${audio-params/channel-count} ch (\${audio-params/channels})",
    "Bitrate: \${audio-bitrate}   AO: \${current-ao}",
    "",
    "Cache: \${demuxer-cache-duration} s buffered   Buffering: \${cache-buffering-state} %",
).joinToString("\n")
