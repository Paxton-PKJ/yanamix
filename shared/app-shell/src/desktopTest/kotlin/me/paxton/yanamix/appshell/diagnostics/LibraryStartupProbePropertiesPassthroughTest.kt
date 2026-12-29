package me.paxton.yanamix.appshell.diagnostics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import java.util.Properties

/**
 * 将独立环境变量中的 Gradle 预期与实际 Test worker 系统属性比较，证明属性确实到达 worker。
 *
 * 独立环境变量不依赖被测系统属性通道；属性缺失或传递不一致都会使断言失败。
 */
class LibraryStartupProbePropertiesPassthroughTest {
    @Test
    fun configuredProbePropertiesReachTheTestWorker() {
        val encoded = assertNotNull(
            System.getenv("YANAMIX_TEST_LIBRARY_STARTUP_PROPERTIES"),
            "Gradle 必须提供独立的探针属性预期环境变量",
        )
        val expected = Properties().apply { load(encoded.reader()) }
        listOf("yanamix.probe.libraryStartup", "yanamix.probe.libraryStartup.outputDir").forEach { name ->
            assertEquals(
                expected.getProperty(name),
                System.getProperty(name),
                "实际Test worker属性应与Gradle输入一致: $name",
            )
        }
    }
}
