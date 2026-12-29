package me.paxton.yanamix.diagnostics

import com.sun.management.GarbageCollectionNotificationInfo
import java.lang.management.ManagementFactory
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import javax.management.NotificationEmitter
import javax.management.NotificationListener
import javax.management.openmbean.CompositeData

/** Pure CLI child: no Main, Compose window, media, profile or network. */
internal object GcCandidateFixture {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args[0] == "off") {
            check(!jdk.jfr.FlightRecorder.isInitialized())
            check(!StallTraceContext.isActive)
            StallTraceContext.mark(StallTraceKind.CloseRequested)
            check(GcCandidateCapture.startIfRequested() == null)
            check(!jdk.jfr.FlightRecorder.isInitialized())
            check(!java.nio.file.Files.exists(Path.of(args[1]).resolve("docs")))
            println("GC_FIXTURE_OFF_NO_RECORDING_OR_IO")
            return
        }
        val mode = checkNotNull(GcCandidateMode.parse(args[0]))
        val collectors = ManagementFactory.getGarbageCollectorMXBeans()
        val old = collectors.first { it.name.contains("Old Generation") }
        var oldCount = old.collectionCount
        val concurrent = collectors.firstOrNull { it.name.contains("Concurrent GC") }
        var concurrentCount = concurrent?.collectionCount
        val explicit = CountDownLatch(1)
        val major = CountDownLatch(1)
        val listener = NotificationListener { notification, _ ->
            val data = notification.userData
            if (data is CompositeData) {
                val info = GarbageCollectionNotificationInfo.from(data)
                if (info.gcCause == "System.gc()") explicit.countDown()
                if (info.gcName == old.name && old.collectionCount > oldCount) major.countDown()
                if (concurrent != null && info.gcName == concurrent.name && concurrent.collectionCount > checkNotNull(concurrentCount)) {
                    major.countDown()
                }
            }
        }
        // Exercise the SAME owned close-before-exit lifecycle as Main, with a CLI
        // block in place of the window loop. Process exit must leave readable JFR.
        System.setProperty(GC_CANDIDATE_MODE, mode.value)
        System.setProperty(GC_CANDIDATE_WORKTREE, args[1])
        GcCandidateCapture.runApplication {
            oldCount = old.collectionCount
            concurrentCount = concurrent?.collectionCount
            for (collector in collectors) (collector as NotificationEmitter).addNotificationListener(listener, null, null)
            try {
                System.gc()
                explicit.await()
                major.await()
                println("GC_FIXTURE_COMPLETE")
            } finally {
                for (collector in collectors) (collector as NotificationEmitter).removeNotificationListener(listener)
            }
        }
    }
}
