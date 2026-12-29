package me.paxton.yanamix.diagnostics

import java.awt.EventQueue
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import org.junit.Test
import org.jetbrains.skiko.SkiaLayerProperties
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Tests the actual coroutine thread-context boundary in a fresh Gradle worker. */
class AtlasCoroutineEnvironmentTest {
    @Test
    fun configuredGpuCacheReachesSkikoLayerProperties() {
        val expected = System.getProperty("yanamix.atlas.expectedGpuResourceCacheLimit")?.toLong() ?: -1L
        val actual = SkiaLayerProperties().gpuResourceCacheLimit
        assertEquals(expected, actual, "The diagnostic setting must reach the worker and Skiko's startup properties")
        println("ATLAS_GPU_CACHE_ENV expected=$expected layer_configured=$actual property=${System.getProperty("skiko.gpu.resourceCacheLimit")}")
    }

    private data class Sample(val id: Long, val name: String)
    private fun sample() = Thread.currentThread().let { Sample(it.id, it.name) }
    private fun edtSample(): Sample {
        check(!EventQueue.isDispatchThread())
        val result = AtomicReference<Sample>()
        EventQueue.invokeAndWait { result.set(sample()) }
        return result.get()
    }

    @Test
    fun configuredDebugMatchesRealEdtSuspensionAndRestoration() {
        assertTrue(AtlasCoroutineEnvironmentTest::class.java.desiredAssertionStatus(), "Retain Gradle/JUnit assertions")
        val mode = checkNotNull(System.getProperty("yanamix.atlas.expectedCoroutineDebug"))
        check(mode == "off" || mode == "on")
        val baseline = edtSample()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val samples = ArrayList<Sample>()
        val name = "atlas-capture-environment"
        runBlocking {
            val job = launch(Dispatchers.Swing + CoroutineName(name)) {
                samples += sample()
                entered.complete(Unit)
                release.await()
                samples += sample()
            }
            entered.await()
            // This native EDT callback can run only after the child suspended;
            // release remains incomplete until the callback has finished.
            assertEquals(baseline, edtSample(), "Restore the EDT name while the coroutine is suspended")
            release.complete(Unit)
            job.join()
            val other = async(Dispatchers.Swing + CoroutineName(name)) { sample() }.await()
            assertEquals(baseline.id, other.id)
            assertEquals(2, samples.size)
            for (observed in samples) {
                assertEquals(baseline.id, observed.id)
                if (mode == "off") {
                    assertEquals(baseline.name, observed.name, "Default capture must not enable coroutine thread renaming through -ea")
                } else {
                    assertTrue(observed.name.matches(Regex(Regex.escape(baseline.name) + " @" + name + "#[0-9]+")))
                }
            }
            assertEquals(samples[0], samples[1], "Resume the same coroutine identity on EDT")
            if (mode == "on") assertNotEquals(samples[0].name, other.name, "Different coroutine IDs remain observable")
            else assertEquals(baseline.name, other.name)
        }
        assertEquals(baseline, edtSample(), "Restore the EDT name after completion")
        println("ATLAS_COROUTINE_ENV expected=$mode configured=${System.getProperty("kotlinx.coroutines.debug")} first=${samples.first().name} resumed=${samples.last().name}")
        println("ATLAS_COROUTINES_SOURCE=${kotlinx.coroutines.Job::class.java.protectionDomain.codeSource.location}")
    }
}
