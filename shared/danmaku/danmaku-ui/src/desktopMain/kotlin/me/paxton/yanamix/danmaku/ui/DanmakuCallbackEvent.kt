package me.paxton.yanamix.danmaku.ui

import jdk.jfr.Event
import jdk.jfr.Name

/** One event per measured callback in unified capture only. The explicit nano
 * fields identify the measured interval; JFR startTime is the later emission.
 * eventThread provides Java + OS thread IDs for the QPC-aligned kernel trace.
 */
@Name("yanamix.DanmakuCallback")
internal class DanmakuCallbackEvent : Event() {
    @JvmField var sessionId = ""
    @JvmField var tickSequence = 0L
    @JvmField var kind = ""
    @JvmField var frameTimeNano = 0L
    @JvmField var arrivalNano = 0L
    @JvmField var startNano = 0L
    @JvmField var endNano = 0L
    @JvmField var visibleCount = 0
}
