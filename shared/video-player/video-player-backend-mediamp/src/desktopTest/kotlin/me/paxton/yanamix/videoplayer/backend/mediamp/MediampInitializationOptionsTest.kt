package me.paxton.yanamix.videoplayer.backend.mediamp

import java.nio.file.Files
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import me.paxton.yanamix.videoplayer.api.MpvOption
import me.paxton.yanamix.videoplayer.api.PlayerEngineSettings
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogLevel
import me.paxton.yanamix.videoplayer.api.diagnostics.PlayerDiagnosticLogger
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.openani.mediamp.mpv.MPVHandle
import org.openani.mediamp.mpv.MpvMediampPlayer

/**
 * Task C 的初始化配置专项验证：`WindowsMediampMediaPlayerFactory` 现在经上游 `configureOptions`，
 * 在上游默认之后、`mpv_initialize` 之前写入项目 color/PGS/cache 与用户有效选项（见
 * [WindowsMediampMediaPlayerFactory] 与
 * `docs/work/324fd01a-c6d8-4ff4-81a5-e5eb85fd8214-mediamp-0-5-1/plan.md` C1–C6）。
 *
 * 与 [MediampEngineSettingsTest.userOptionsSurviveInitializationInDeclaredOrder] 的区别：那里的
 * `config=no` 本身就是上游默认值，只能作为保持性断言；本类用**独占临时 config-dir** 取得真正能区分
 * 「initialize 之前/之后」的证据（配置文件只在 initialize 阶段被读取），并独立覆盖 initialize 之后
 * 上游覆写的四个键。所有配置目录都是本测试自建、自清，绝不读取用户正式 mpv 配置。
 */
class MediampInitializationOptionsTest {
    private val isWindows = "windows" in System.getProperty("os.name").orEmpty().lowercase()

    /**
     * initialize 专用选项必须在 `mpv_initialize` 之前应用。
     *
     * mpv 只在 initialize 阶段读取 `--config-dir` 下的配置文件，此后写入 `config` / `config-dir`
     * 属性只是改回读值、不会补读配置。因此：独占目录里放 `mpv.conf: volume=42`，用户项声明
     * `config-dir=<该目录>` + `config=yes`：
     * - 迁移前（构造后再写）：配置文件已错过读取时机 → `volume` 保持默认 100。
     * - 迁移后（hook 内写入）：配置文件被读取 → `volume` 为 42。
     *
     * 该目录只属于本测试，`config=yes` 不会读取用户正式 mpv 配置目录。
     */
    @Test(timeout = 60_000)
    fun initializationOnlyOptionsAreAppliedBeforeNativeInitialize() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        val configDir = Files.createTempDirectory("yanamix-mediamp-init-cfg").toFile()
        try {
            // mpv.conf 的语法与命令行一致：`option=value`。
            java.io.File(configDir, "mpv.conf").writeText("volume=42\n")
            runBlocking {
                val player = withTimeout(60_000) {
                    WindowsMediampMediaPlayerFactory(
                        mainDispatcher = mediampTestMachineDispatcher(),
                        engineSettings = PlayerEngineSettings(
                            mpvOptionsText = "config-dir=${configDir.absolutePath}\nconfig=yes",
                        ),
                    ).createPlayer()
                }
                try {
                    val handle = (player as DesktopMediampMediaPlayer).mediamp.impl as MPVHandle
                    assertEquals(
                        "yes",
                        handle.getPropertyString("options/config"),
                        "the user's config=yes must be the effective value",
                    )
                    assertEquals(
                        configDir.absolutePath,
                        handle.getPropertyString("options/config-dir"),
                        "the user's config-dir must be the effective value",
                    )
                    assertEquals(
                        42.0,
                        handle.getPropertyString("volume")?.toDoubleOrNull(),
                        "a config-dir option is only honored when config-dir/config are applied before mpv_initialize",
                    )
                } finally {
                    withContext(Dispatchers.IO) { player.release() }
                }
            }
        } finally {
            configDir.deleteRecursively()
        }
    }

    /**
     * C-R1 指定的隔离形态：独占**空**临时目录作为 `config-dir`，并保持 `config=no`。
     *
     * 该用例确认测量入口真实可读（`options/config-dir` / `options/config` 不是 null），并顺带守住
     * 项目必需选项确实落到 native：`gpu-dumb-mode=no`（SDR 色彩管理）与 `blend-subtitles=video`
     * （图形字幕走视频坐标/色彩路径）。这是一条保持性用例——它不区分选项是在 initialize 之前还是
     * 之后写入，时机证据由 [initializationOnlyOptionsAreAppliedBeforeNativeInitialize] 承担。
     */
    @Test(timeout = 60_000)
    fun emptyConfigDirKeepsConfigDisabledAndIsReadable() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        val configDir = Files.createTempDirectory("yanamix-mediamp-empty-cfg").toFile()
        try {
            runBlocking {
                val player = withTimeout(60_000) {
                    WindowsMediampMediaPlayerFactory(
                        mainDispatcher = mediampTestMachineDispatcher(),
                        engineSettings = PlayerEngineSettings(
                            mpvOptionsText = "config-dir=${configDir.absolutePath}\nconfig=no",
                        ),
                    ).createPlayer()
                }
                try {
                    val handle = (player as DesktopMediampMediaPlayer).mediamp.impl as MPVHandle
                    assertEquals(
                        configDir.absolutePath,
                        handle.getPropertyString("options/config-dir"),
                        "config-dir must be readable and carry the user value",
                    )
                    assertEquals("no", handle.getPropertyString("options/config"))
                    assertEquals(
                        "no",
                        handle.getPropertyString("gpu-dumb-mode"),
                        "the project-required SDR color-management option must reach native",
                    )
                    assertEquals(
                        "video",
                        handle.getPropertyString("blend-subtitles"),
                        "the project-required PGS profile must reach native",
                    )
                } finally {
                    withContext(Dispatchers.IO) { player.release() }
                }
            }
        } finally {
            configDir.deleteRecursively()
        }
    }

    /**
     * 上游在 `initialize()` 之后写 `save-position-on-quit` / `force-window` / `idle` / `keep-open`。
     * 迁移后用户值先写在 hook 内、会被这四个覆写冲掉，因此工厂必须按用户原顺序重放这四个键
     * （且只重放这四个）。这里用与上游默认不同的值验证**四键在 initialize 之后的重放**确实发生：
     * - `save-position-on-quit` 上游 `no` → 用户 `yes`
     * - `idle` 上游 `yes` → 用户 `no`
     * - `keep-open` 上游 `always` → 用户 `no`
     * - `force-window` 上游 `no` → 用户 `yes`
     *
     * 每个键都用重复键（末次写入生效）同时验证原顺序。四个回读值全部来自真实 native 属性。
     *
     * **前置 `vo=null` 的作用**：本用例**不挂 surface**。若沿用默认 `vo=libmpv`，无 render context 时
     * VO 初始化会失败，mpv 可能因此主动把 `force-window` 改回 `no`，掩盖本用例要验证的重放结果。前置
     * `vo=null`（null video output，不依赖 render context）隔离这一副作用，使四键回读只反映「初始化后
     * 重放」本身。`vo` 不在重放集合内，用户重复键的原顺序与四项断言均不变。
     *
     * **边界**：本用例不涉及真实图形输出，只断言四键在 native 属性层的最终取值；`force-window` 在无
     * surface / 有 surface 下与真实播放的关系由外部探针与 `WindowsMediampPlaybackLoopTest` 另行承担，
     * 不由本用例宣称。本用例自己有单键负对照：临时只从重放集合移除 `force-window`，本用例即以
     * `expected:<yes> but was:<no>` 判红（其余三键仍绿），证明 `force-window` 的回读可单独区分重放与否。
     */
    @Test(timeout = 60_000)
    fun postInitializeOverwrittenKeysFollowUserOrder() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        runBlocking {
            val player = withTimeout(60_000) {
                WindowsMediampMediaPlayerFactory(
                    mainDispatcher = mediampTestMachineDispatcher(),
                    engineSettings = PlayerEngineSettings(
                        mpvOptionsText = buildString {
                            // 前置排除 video output：本用例不挂 surface，若沿用默认 vo=libmpv，VO 初始化
                            // 会因缺 render context 失败、令 mpv 主动把 force-window 改回 no，掩盖重放结果
                            // （见用例 KDoc）。vo 不在重放集合内，不影响四键断言与用户原顺序。
                            appendLine("vo=null")
                            // 重复键：末次写入必须生效，且证明重放保持用户原顺序。
                            appendLine("save-position-on-quit=no")
                            appendLine("save-position-on-quit=yes")
                            appendLine("force-window=yes")
                            appendLine("idle=yes")
                            appendLine("idle=no")
                            appendLine("keep-open=always")
                            appendLine("keep-open=no")
                        },
                    ),
                ).createPlayer()
            }
            try {
                val handle = (player as DesktopMediampMediaPlayer).mediamp.impl as MPVHandle
                assertEquals(
                    "yes",
                    handle.getPropertyString("save-position-on-quit"),
                    "the last duplicate user value must win over the post-initialize override",
                )
                assertEquals(
                    "no",
                    handle.getPropertyString("idle"),
                    "the last duplicate user value must win over the post-initialize override",
                )
                assertEquals(
                    "no",
                    handle.getPropertyString("keep-open"),
                    "the last duplicate user value must win over the post-initialize override",
                )
                assertEquals(
                    "yes",
                    handle.getPropertyString("force-window"),
                    "the user force-window must survive the post-initialize override",
                )
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }

    /**
     * 重放集合的纯函数覆盖：只有 `save-position-on-quit` / `force-window` / `idle` / `keep-open`
     * 被挑出，其余用户键（含 `af` 这类 append/list 选项）不重放，且保序、保留重复项。
     *
     * 边界：本用例只证明筛选出的集合与保序（含重复项保留），不证明这些键在 native 层的真实生效路径；
     * native 侧由 [postInitializeOverwrittenKeysFollowUserOrder] 承担，那里已对 `force-window` 单键做
     * 独立负对照（见该用例说明）。
     */
    @Test
    fun onlyTheFourPostInitializeKeysAreReplayedInOriginalOrder() {
        val options = listOf(
            MpvOption("save-position-on-quit", "yes"),
            MpvOption("af", "volume=0.5"),
            MpvOption("keep-open", "always"),
            MpvOption("idle", "no"),
            MpvOption("keep-open", "no"),
            MpvOption("force-window", "yes"),
            MpvOption("cache-secs", "23"),
        )
        assertEquals(
            listOf(
                MpvOption("save-position-on-quit", "yes"),
                MpvOption("keep-open", "always"),
                MpvOption("idle", "no"),
                MpvOption("keep-open", "no"),
                MpvOption("force-window", "yes"),
            ),
            mpvOptionsReappliedAfterInitialize(options),
        )
    }

    /**
     * C-R2：上游 0.5.1 的 `JvmMpvMediampPlayer` 构造在 `configureNativeHandle` 外已有
     * `catch (Throwable) { nativeHandle.close(); throw e }`（发布 JAR 字节码已核，见工作记录）。
     * 本用例用抛 sentinel 的公开 hook 走真实构造路径，验证：
     * 1. 原异常对象本身被重新抛出（身份不变，不包装）；
     * 2. 捕获到的 handle 确实已被 close ——`MPVHandle.destroy()` 在 native 指针已归零时返回 false，
     *    这是无需触碰已释放裸指针即可读取的公开状态；
     * 3. 失败后仍能正常新建实例。
     *
     * 边界：只证明「构造期 configureOptions 抛异常」这一条路径会关闭该实例的 native handle，不外推
     * 到取消、其它清理失败或全部 Throwable。
     */
    @Test(timeout = 60_000)
    fun configureOptionsFailureClosesNativeHandleAndPreservesException() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        runBlocking {
            val sentinel = IllegalStateException("sentinel thrown from configureOptions")
            val captured = arrayOfNulls<MPVHandle>(1)
            val thrown = try {
                MpvMediampPlayer(
                    context = Any(),
                    parentCoroutineContext = EmptyCoroutineContext,
                    mainDispatcher = mediampTestMachineDispatcher(),
                    configureOptions = { handle ->
                        captured[0] = handle
                        throw sentinel
                    },
                )
                null
            } catch (error: IllegalStateException) {
                error
            }
            assertSame(
                sentinel,
                thrown,
                "the original exception object must be rethrown unchanged",
            )
            val handle = captured[0] ?: error("configureOptions was not invoked")
            // destroy() 在 native 指针为 0 时直接返回 false（不触碰已释放指针）；未关闭时为 true。
            assertFalse(
                handle.destroy(),
                "the native handle must have been closed by the constructor's Throwable handler",
            )

            // 失败不得让后续创建不可用。
            val player = MpvMediampPlayer(
                context = Any(),
                parentCoroutineContext = EmptyCoroutineContext,
                mainDispatcher = mediampTestMachineDispatcher(),
            )
            try {
                val live = player.impl as MPVHandle
                assertTrue(live.option("volume", "50"), "a freshly constructed player must still work")
            } finally {
                withContext(Dispatchers.IO) { player.close() }
            }
        }
    }

    /**
     * C-R4：无效自定义项的告警 / 继续语义。
     *
     * 用户选项文本里放一个明确不存在、且不含敏感值的键（`yanamix-test-unknown-option=1`），后面紧跟
     * 合法项 `cache-secs=23`。`applyCustomMpvOptions` 对写失败的项只打印告警、不中止：
     * 1. 经可恢复的 `System.err` 捕获核到该函数的精确拒绝信息（不改日志文案）；
     * 2. 工厂仍成功构造 player，且无效键不掩盖其后的合法项——真实 handle 回读 `cache-secs=23`。
     *
     * `System.err` 仅在 try/finally 内临时替换，finally 必定恢复；不吞任何真实异常。
     */
    @Test(timeout = 60_000)
    fun invalidCustomOptionWarnsAndDoesNotMaskSubsequentOptions() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        val captured = mutableListOf<Triple<PlayerDiagnosticLogLevel, String, String>>()
        val diagnosticLogger = PlayerDiagnosticLogger { level, tag, message, _ ->
            captured += Triple(level, tag, message)
        }
        runBlocking {
            val player = withTimeout(60_000) {
                WindowsMediampMediaPlayerFactory(
                    mainDispatcher = mediampTestMachineDispatcher(),
                    engineSettings = PlayerEngineSettings(
                        mpvOptionsText = "yanamix-test-unknown-option=1\ncache-secs=23",
                    ),
                    diagnosticLogger = diagnosticLogger,
                ).createPlayer()
            }
            try {
                val handle = (player as DesktopMediampMediaPlayer).mediamp.impl as MPVHandle
                assertEquals(
                    23.0,
                    handle.getPropertyString("cache-secs")?.toDoubleOrNull(),
                    "a rejected custom option must not mask the following valid option",
                )
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
        val expected = Triple(
            PlayerDiagnosticLogLevel.Warning,
            "DesktopMediamp",
            "mpv rejected custom option yanamix-test-unknown-option=1; the option may require initialization-time configuration",
        )
        assertTrue(
            expected in captured,
            "expected the exact rejection warning; captured=$captured",
        )
    }

    @Test
    fun defaultNetworkOptionsProvideTimeoutAndReconnectDefaults() {
        assertEquals(
            listOf(
                "network-timeout" to "15",
                "stream-lavf-o" to "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=5",
            ),
            mediampDefaultNetworkOptions(),
        )
    }

    @Test
    fun applyNetworkSettingsWritesOptionsInOrderUsingInjectedWriter() {
        val captured = mutableListOf<Triple<PlayerDiagnosticLogLevel, String, String>>()
        val diagnosticLogger = PlayerDiagnosticLogger { level, tag, message, _ ->
            captured += Triple(level, tag, message)
        }
        val writes = mutableListOf<Pair<String, String>>()
        applyNetworkSettings(diagnosticLogger = diagnosticLogger) { name, value ->
            writes += name to value
            true
        }
        assertEquals(
            listOf(
                "network-timeout" to "15",
                "stream-lavf-o" to "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=5",
            ),
            writes,
            "network options must be written in declared order",
        )
        assertTrue(
            captured.isEmpty(),
            "accepted network options must not emit warnings; captured=$captured",
        )
    }

    @Test
    fun applyNetworkSettingsLogsWarningAndContinuesWhenOptionRejected() {
        val captured = mutableListOf<Triple<PlayerDiagnosticLogLevel, String, String>>()
        val diagnosticLogger = PlayerDiagnosticLogger { level, tag, message, _ ->
            captured += Triple(level, tag, message)
        }
        val writes = mutableListOf<Pair<String, String>>()
        applyNetworkSettings(diagnosticLogger = diagnosticLogger) { name, value ->
            writes += name to value
            name != "network-timeout"
        }
        assertEquals(
            listOf(
                "network-timeout" to "15",
                "stream-lavf-o" to "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=5",
            ),
            writes,
            "a rejected network option must not prevent subsequent network options from being written",
        )
        val expected = Triple(
            PlayerDiagnosticLogLevel.Warning,
            "DesktopMediamp",
            "mpv rejected network option network-timeout=15; network behaviour falls back to upstream defaults",
        )
        assertTrue(
            expected in captured,
            "expected the exact network rejection warning; captured=$captured",
        )
    }

    @Test
    fun networkSettingsUseTheInjectedOptionWriter() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        val handle = MPVHandle(Any())
        try {
            val writes = mutableListOf<Pair<String, String>>()
            applyNetworkSettings(handle) { name, value ->
                writes += name to value
                true
            }
            assertEquals(
                mediampDefaultNetworkOptions(),
                writes,
                "the MPVHandle overload must delegate all network options to the injected writer in order",
            )
        } finally {
            handle.close()
        }
    }

    @Test(timeout = 60_000)
    fun defaultNetworkOptionsReachNativeMpvHandle() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        runBlocking {
            val player = withTimeout(60_000) {
                WindowsMediampMediaPlayerFactory(
                    mainDispatcher = mediampTestMachineDispatcher(),
                ).createPlayer()
            }
            try {
                val handle = (player as DesktopMediampMediaPlayer).mediamp.impl as MPVHandle
                assertEquals(
                    15.0,
                    handle.getPropertyString("network-timeout")?.toDoubleOrNull(),
                    "default network-timeout must reach native MPVHandle",
                )
                assertEquals(
                    "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=5",
                    handle.getPropertyString("stream-lavf-o"),
                    "default stream-lavf-o reconnect options must reach native MPVHandle",
                )
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }

    @Test(timeout = 60_000)
    fun userMpvOptionsOverrideDefaultNetworkOptions() {
        assumeTrue("MediaMP Windows runtime is required", isWindows)
        runBlocking {
            val player = withTimeout(60_000) {
                WindowsMediampMediaPlayerFactory(
                    mainDispatcher = mediampTestMachineDispatcher(),
                    engineSettings = PlayerEngineSettings(
                        mpvOptionsText = "network-timeout=30\nstream-lavf-o=reconnect=0",
                    ),
                ).createPlayer()
            }
            try {
                val handle = (player as DesktopMediampMediaPlayer).mediamp.impl as MPVHandle
                assertEquals(
                    30.0,
                    handle.getPropertyString("network-timeout")?.toDoubleOrNull(),
                    "user network-timeout in mpvOptionsText must override project default",
                )
                assertEquals(
                    "reconnect=0",
                    handle.getPropertyString("stream-lavf-o"),
                    "user stream-lavf-o in mpvOptionsText must override project default",
                )
            } finally {
                withContext(Dispatchers.IO) { player.release() }
            }
        }
    }
}
