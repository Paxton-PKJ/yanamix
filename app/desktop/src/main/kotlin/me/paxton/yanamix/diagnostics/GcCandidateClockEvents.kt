package me.paxton.yanamix.diagnostics

import jdk.jfr.Enabled
import jdk.jfr.Event
import jdk.jfr.Name
import jdk.jfr.StackTrace

// The point timestamp is inside the QPC interval carried by its companion bracket.
// Both events are default-off; only this candidate's recording enables them.
@Name("yanamix.GcClockPoint")
@Enabled(false)
@StackTrace(false)
internal class GcClockPoint : Event() {
    @JvmField var captureId: String = ""
    @JvmField var sequence: Long = 0L
}

@Name("yanamix.GcClockBracket")
@Enabled(false)
@StackTrace(false)
internal class GcClockBracket : Event() {
    @JvmField var captureId: String = ""
    @JvmField var sequence: Long = 0L
    @JvmField var qpcBefore: Long = 0L
    @JvmField var qpcAfter: Long = 0L
    @JvmField var qpcFrequency: Long = 0L
}
