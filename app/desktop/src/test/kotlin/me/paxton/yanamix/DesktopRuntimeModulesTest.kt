package me.paxton.yanamix

import java.io.File
import java.sql.DriverManager
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopRuntimeModulesTest {
    @Test
    fun configuredDesktopRuntimeModulesIncludePlaybackAndDiagnosticDependencies() {
        val declared = declaredRuntimeModules()
        val expected = setOf(
            "java.instrument",
            "java.management",
            "java.sql",
            "jdk.jfr",
            "jdk.management",
            "jdk.unsupported",
        )
        val missing = expected - declared
        assertTrue(
            missing.isEmpty(),
            "compose.desktop nativeDistributions.modules is missing required JDK modules: $missing (declared=$declared)",
        )
    }

    @Test
    fun playbackAndDiagnosticClassesLoadUnderPackagedRuntimeModuleSet() {
        val declared = declaredRuntimeModules()
        val limitModules = declared.sorted().joinToString(",")
        val javaExecutable = File(
            System.getProperty("java.home"),
            if (System.getProperty("os.name").startsWith("Windows")) "bin${File.separator}java.exe" else "bin${File.separator}java",
        )
        assertTrue(javaExecutable.isFile, "Missing java executable at ${javaExecutable.absolutePath}")

        val process = ProcessBuilder(
            javaExecutable.absolutePath,
            "--limit-modules",
            limitModules,
            "-cp",
            System.getProperty("java.class.path"),
            DesktopRuntimeModulesProbe::class.java.name,
        ).redirectErrorStream(true).start()

        val output = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), "Module probe child JVM timed out:\n$output")
        assertEquals(
            0,
            process.exitValue(),
            "Child JVM restricted to packaged runtime modules ($limitModules) failed to load playback/diagnostic classes:\n$output",
        )
        assertTrue(
            output.contains("DESKTOP_RUNTIME_MODULES_PROBE_OK"),
            "Expected probe confirmation in output:\n$output",
        )
    }

    private fun declaredRuntimeModules(): Set<String> {
        val raw = assertNotNull(
            System.getProperty("yanamix.desktop.runtimeModules"),
            "Missing yanamix.desktop.runtimeModules test system property",
        )
        return raw.split(",").map(String::trim).filter(String::isNotEmpty).toSet()
    }
}

object DesktopRuntimeModulesProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        // Exercise the exact JFR Event subclasses instantiated on Windows video playback entry
        // (WindowsVBlankDriver, DesktopAtlasTextRenderer, DiagnosticPlayerTrace, DiagnosticAppLog)
        // plus jdk.management and java.sql dependencies used by desktop diagnostics and SQLite cache.
        val eventClasses = listOf(
            "me.paxton.yanamix.danmaku.DanmakuDisplayPulseEvent",
            "me.paxton.yanamix.danmaku.DanmakuDisplayOutputEvent",
            "me.paxton.yanamix.danmaku.ui.DanmakuCallbackEvent",
            "me.paxton.yanamix.danmaku.ui.atlas.DanmakuAtlasBuildEvent",
            "me.paxton.yanamix.danmaku.ui.atlas.DanmakuAtlasFirstDrawEvent",
            "me.paxton.yanamix.danmaku.ui.atlas.DanmakuAtlasFrameEvent",
            "me.paxton.yanamix.danmaku.ui.atlas.DanmakuAtlasRendererEvent",
            "me.paxton.yanamix.videoplayer.api.diagnostics.PlayerBoundaryEvent",
            "me.paxton.yanamix.videoplayer.api.diagnostics.EngineLogEvent",
            "me.paxton.yanamix.platform.desktop.DiagnosticAppLog",
        )
        for (className in eventClasses) {
            val clazz = Class.forName(className)
            val ctor = clazz.getDeclaredConstructor()
            ctor.isAccessible = true
            val instance = ctor.newInstance()
            check(instance is jdk.jfr.Event) { "$className did not instantiate as jdk.jfr.Event" }
        }
        // Verify jdk.management (used by GcCandidateCapture) and java.sql (used by SQLDelight JdbcSqliteDriver).
        Class.forName("com.sun.management.HotSpotDiagnosticMXBean")
        Class.forName("me.paxton.yanamix.diagnostics.GcCandidateCapture")
        checkNotNull(DriverManager::class.java.name)
        println("DESKTOP_RUNTIME_MODULES_PROBE_OK")
    }
}
