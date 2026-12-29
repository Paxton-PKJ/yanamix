package me.paxton.yanamix.diagnostics

import jdk.jfr.FlightRecorder
import jdk.jfr.Recording

internal const val GC_CAPTURE_PROFILE = "yanamix.diagnostics.captureProfile"

internal enum class GcCaptureProfile(val value: String) {
    Gc("gc"), Stalls("stalls");

    companion object {
        fun parse(raw: String?): GcCaptureProfile = when (raw?.trim()?.lowercase()) {
            null, "gc" -> Gc
            "stalls" -> Stalls
            else -> error("Invalid $GC_CAPTURE_PROFILE; expected gc or stalls")
        }
    }
}

/** Sampling/lock settings retain the prior timeline probe's measured configuration.
 * See docs/work/72373f00-00b8-4d2c-a8d6-d826fdf78759-danmaku-frame-pacing/stall-trace-plan.md.
 * The 10ms wait threshold filters diagnostic events, not application work. Shorter
 * waits and unsampled work remain unknown; this profile is explicitly opt-in.
 */
internal fun stallTraceSettings(): Map<String, String> = buildMap {
    fun event(name: String, vararg settings: Pair<String, String>) {
        put("$name#enabled", "true")
        for ((key, value) in settings) put("$name#$key", value)
    }
    event("jdk.ExecutionSample", "period" to "10 ms")
    event("jdk.NativeMethodSample", "period" to "20 ms")
    event("jdk.ThreadCPULoad", "period" to "10 s")
    for (name in listOf("jdk.ThreadPark", "jdk.JavaMonitorEnter", "jdk.JavaMonitorWait", "jdk.ThreadSleep")) {
        event(name, "threshold" to "10 ms", "stackTrace" to "true")
    }
    // These event types have no stackTrace setting in the actual JBR registry.
    for (name in listOf("jdk.SafepointBegin", "jdk.SafepointStateSynchronization", "jdk.SafepointEnd", "jdk.ExecuteVMOperation")) {
        event(name, "threshold" to "0 ms")
    }
}

internal fun applyStallTraceProfile(recording: Recording): Map<String, String> {
    val settings = stallTraceSettings()
    val supported = FlightRecorder.getFlightRecorder().eventTypes.associateBy { it.name }
    for (key in settings.keys) {
        val (event, control) = key.split('#', limit = 2)
        val type = checkNotNull(supported[event]) { "Stall trace event unsupported: $event" }
        check(type.settingDescriptors.any { it.name == control }) { "Stall trace setting unsupported: $key" }
    }
    recording.settings = recording.settings + settings
    check(settings.all { (key, value) -> recording.settings[key] == value }) { "Stall trace settings not applied" }
    recording.enable(StallContextEvent::class.java).withoutStackTrace()
    return settings
}
