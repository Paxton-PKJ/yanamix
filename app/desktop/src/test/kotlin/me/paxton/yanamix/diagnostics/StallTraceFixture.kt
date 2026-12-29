package me.paxton.yanamix.diagnostics

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch

/** Controlled CLI only: real monitor contention, no window/player/profile/network. */
internal object StallTraceFixture {
    @JvmStatic
    fun main(args: Array<String>) {
        System.setProperty(GC_CAPTURE_PROFILE, "stalls")
        if (args[0] == "profile-only") {
            check(!jdk.jfr.FlightRecorder.isInitialized())
            val failure = runCatching { GcCandidateCapture.startIfRequested() }.exceptionOrNull()
            check(failure is IllegalStateException && failure.message.orEmpty().contains("requires"))
            check(!jdk.jfr.FlightRecorder.isInitialized())
            check(!Files.exists(Path.of(args[1]).resolve("docs")))
            println("STALL_PROFILE_WITHOUT_MODE_REJECTED_BEFORE_JFR")
            return
        }
        System.setProperty(GC_CANDIDATE_MODE, "concurrent")
        System.setProperty(GC_CANDIDATE_WORKTREE, args[1])
        GcCandidateCapture.runApplication {
            StallTraceContext.mark(StallTraceKind.WindowFocus, true)
            StallTraceContext.mark(StallTraceKind.FullscreenRequested, true)
            val lock = Any()
            val attempting = CountDownLatch(1)
            val contender = Thread({ contendWithMonitor(lock, attempting) }, "yanamix-stall-contender")
            synchronized(lock) {
                contender.start()
                attempting.await()
                while (contender.state != Thread.State.BLOCKED) Thread.onSpinWait()
                // Hold the proven contended monitor for twice the profile's 10ms gate.
                // This is a fixture stimulus, not a production timeout or limit.
                val started = System.nanoTime()
                while (System.nanoTime() - started < 20_000_000L) Thread.onSpinWait()
            }
            contender.join()
            println("STALL_FIXTURE_COMPLETE")
        }
    }

    private fun contendWithMonitor(lock: Any, attempting: CountDownLatch) {
        attempting.countDown()
        synchronized(lock) { check(StallTraceContext.isActive) }
    }
}
