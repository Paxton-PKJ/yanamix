package me.paxton.yanamix.diagnostics

import java.awt.EventQueue
import java.util.concurrent.atomic.AtomicBoolean
import jdk.jfr.Enabled
import jdk.jfr.Event
import jdk.jfr.Name
import jdk.jfr.StackTrace
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import me.paxton.yanamix.appshell.DiagnosticPlaybackScenario
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogLevel

internal const val PLAYBACK_SCENARIO = "yanamix.diagnostics.playbackScenario"
internal const val PLAYBACK_SCENARIO_RESULT = "yanamix.diagnostics.playbackScenarioResult"

@Name("yanamix.PlaybackScenario")
@Enabled(false)
@StackTrace(false)
internal class PlaybackScenarioEvent : Event() {
    @JvmField var step = ""
    @JvmField var segment = 0
    @JvmField var danmakuVisible = false
    @JvmField var hasPosition = false
    @JvmField var positionNanos = 0L
    @JvmField var nano = 0L
}

/**
 * Unified-capture automatic playback: one media, one start/end range, ordered danmaku-visible segments.
 * Spec: `mediaId=<id>;startMs=<ms>;endMs=<ms>;segments=on,off,on-nostroke,...[;stroke=keep|off]`; a segment
 * `on-nostroke` shows danmaku without stroke for that segment only. Invalid specs fail at startup.
 * After the route has released its player, the application is closed through the normal close path.
 */
internal class DesktopPlaybackScenario private constructor(
    override val mediaId: String,
    override val start: Duration,
    override val end: Duration,
    override val danmakuVisibleSegments: List<Boolean>,
    override val danmakuStrokeOff: Boolean,
    override val segmentStrokeOff: List<Boolean?>,
    private val logger: AppLogger? = null,
) : DiagnosticPlaybackScenario {
    private val done = AtomicBoolean()
    @Volatile var closeApplication: (() -> Unit)? = null

    override fun mark(step: String, segment: Int, danmakuVisible: Boolean, position: Duration?) {
        PlaybackScenarioEvent().also {
            it.step = step
            it.segment = segment
            it.danmakuVisible = danmakuVisible
            it.hasPosition = position != null
            it.positionNanos = position?.inWholeNanoseconds ?: 0L
            it.nano = System.nanoTime()
            it.commit()
        }
        logger?.log(
            LogLevel.Info,
            "DesktopPlaybackScenario",
            "[Yanamix scenario] $step segment=$segment danmaku=$danmakuVisible position=$position",
        )
    }

    override fun finished(failure: String?) {
        // Read by UnifiedCapture on close and written to the runtime receipt.
        System.setProperty(PLAYBACK_SCENARIO_RESULT, failure?.let { "failed:$it" } ?: "completed")
        done.set(true)
    }

    override fun playerReleased() {
        if (!done.get()) return
        // Called from the route's NonCancellable cleanup; close after the current UI work.
        EventQueue.invokeLater { closeApplication?.invoke() }
    }

    companion object {
        fun fromSystemProperty(logger: AppLogger? = null): DesktopPlaybackScenario? {
            val spec = System.getProperty(PLAYBACK_SCENARIO) ?: return null
            check(System.getProperty(UNIFIED_CAPTURE_DIR) != null) { "Playback scenario requires unified capture" }
            return parse(spec, logger = logger)
        }

        fun parse(spec: String, logger: AppLogger? = null): DesktopPlaybackScenario {
            val fields = spec.split(';').associate { part ->
                val pair = part.split('=', limit = 2)
                require(pair.size == 2 && pair[0].isNotBlank() && pair[1].isNotBlank()) { "Invalid playback scenario field: $part" }
                pair[0].trim() to pair[1].trim()
            }
            val required = setOf("mediaId", "startMs", "endMs", "segments")
            require(fields.keys.containsAll(required) && (fields.keys - required).all { it == "stroke" }) { "Playback scenario fields: ${fields.keys}" }
            val strokeOff = when (fields["stroke"]) {
                null, "keep" -> false
                "off" -> true
                else -> throw IllegalArgumentException("stroke must be keep or off: ${fields["stroke"]}")
            }
            val start = requireNotNull(fields.getValue("startMs").toLongOrNull()) { "startMs must be an integer" }.milliseconds
            val end = requireNotNull(fields.getValue("endMs").toLongOrNull()) { "endMs must be an integer" }.milliseconds
            require(start >= Duration.ZERO && end > start) { "Playback scenario requires 0 <= start < end" }
            val tokens = fields.getValue("segments").split(',').map { it.trim() }
            val segments = tokens.map { value ->
                when (value) {
                    "on", "on-nostroke" -> true
                    "off" -> false
                    else -> throw IllegalArgumentException("Segment must be on, on-nostroke or off: $value")
                }
            }
            val segmentStroke = tokens.map { if (it == "on-nostroke") true else null }
            return DesktopPlaybackScenario(fields.getValue("mediaId"), start, end, segments, strokeOff, segmentStroke, logger)
        }
    }
}
