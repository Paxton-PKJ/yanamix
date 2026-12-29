package me.paxton.yanamix.danmaku.ui.atlas

import jdk.jfr.Enabled
import jdk.jfr.Event
import jdk.jfr.Name
import jdk.jfr.StackTrace

/** Unified capture only. One event per atlas build on the prepare worker; nano fields are System.nanoTime. */
@Name("yanamix.DanmakuAtlasBuild")
@Enabled(false)
@StackTrace(false)
internal class DanmakuAtlasBuildEvent : Event() {
    @JvmField var renderer = 0L
    @JvmField var queuedNano = 0L
    @JvmField var startNano = 0L
    @JvmField var endNano = 0L
    @JvmField var glyphs = 0
    @JvmField var pages = 0
    @JvmField var logicalBytes = 0L
    @JvmField var published = false
}

/** First hot replay of one ready asset on UI; its raster pages are first referenced by a GPU draw here. */
@Name("yanamix.DanmakuAtlasFirstDraw")
@Enabled(false)
@StackTrace(false)
internal class DanmakuAtlasFirstDrawEvent : Event() {
    @JvmField var renderer = 0L
    @JvmField var frame = 0L
    @JvmField var startNano = 0L
    @JvmField var endNano = 0L
    @JvmField var pages = 0
    @JvmField var logicalBytes = 0L
    @JvmField var colored = false
    /** First hot replay of this page kind in the process: first use of its runtime shader. */
    @JvmField var firstOfKind = false
}

/** One event per Host draw that touched the atlas renderer; aggregates per-frame UI work. */
@Name("yanamix.DanmakuAtlasFrame")
@Enabled(false)
@StackTrace(false)
internal class DanmakuAtlasFrameEvent : Event() {
    @JvmField var renderer = 0L
    @JvmField var frame = 0L
    @JvmField var beginNano = 0L
    @JvmField var endNano = 0L
    @JvmField var hotPasses = 0
    @JvmField var coldPasses = 0
    @JvmField var captures = 0
    @JvmField var firstDraws = 0
    @JvmField var retired = 0
    @JvmField var hotNanos = 0L
    @JvmField var matrixNanos = 0L
    @JvmField var coldNanos = 0L
    @JvmField var captureNanos = 0L
    @JvmField var resident = 0
    @JvmField var residentBytes = 0L
}

/** Renderer generation boundary; a Host data generation change opens a new renderer. */
@Name("yanamix.DanmakuAtlasRenderer")
@Enabled(false)
@StackTrace(false)
internal class DanmakuAtlasRendererEvent : Event() {
    @JvmField var renderer = 0L
    @JvmField var phase = ""
    @JvmField var nano = 0L
    @JvmField var captures = 0L
    @JvmField var builds = 0L
    @JvmField var hotPasses = 0L
    @JvmField var coldPasses = 0L
    @JvmField var retired = 0L
}
