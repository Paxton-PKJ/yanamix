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

// ${osd-ass-cc/0} disables OSD text escaping (raw ASS is interpreted), ${osd-ass-cc/1} restores it so
// the property values that follow cannot inject ASS tags. Section headers are emitted while escaping
// is off (so the bold/colour ASS tags apply) and switch escaping back on before any ${property}.
private const val ASS_RAW = "\${osd-ass-cc/0}"
private const val ASS_ESC = "\${osd-ass-cc/1}"

// A small font keeps the now-longer, most-detailed layer inside the video window (mpv's default OSD
// font size 55 would clip the lower rows). The size override persists across the whole message.
private const val MPV_STATS_OVERLAY_OSD_HEADER = ASS_RAW + "{\\fs16}" + ASS_ESC

// A bold amber section header, emitted in raw-ASS mode then returned to escaped mode. Makes the
// File / Playback / Video / Performance / Audio / Cache grouping visually obvious.
private fun section(title: String): String =
    ASS_RAW + "{\\b1\\1c&H00CCFF&}■ " + title + "{\\b0\\1c&HFFFFFF&}" + ASS_ESC

// Mirrors (and exceeds) mpv's builtin stats.lua page 1 using only properties libmpv re-evaluates on
// each OSD redraw, so no Lua runtime is required. Beyond the original File/Video/Audio/Cache snapshot
// this adds the live playback-time metrics stats.lua shows — A-V sync drift, frame drops/delays,
// vsync jitter, cache speed/time, remaining time — grouped under bold section headers.
//
// Display-sync-only metrics (vsync ratio/jitter, mistimed frames) populate when mpv runs in
// display-sync mode and otherwise read as unavailable; they are kept because the user asked for mpv's
// most-detailed tier, which surfaces them.
internal val MPV_STATS_OVERLAY_OSD_TEMPLATE: String = MPV_STATS_OVERLAY_OSD_HEADER + "\n" + listOf(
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
).joinToString("\n")
