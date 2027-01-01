package me.paxton.yanamix.platform.desktop

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import me.paxton.yanamix.platform.api.logging.AppLogger
import me.paxton.yanamix.platform.api.logging.LogContext
import me.paxton.yanamix.platform.api.logging.LogLevel

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopSystemAppearanceProviderTest {
    @Test
    fun pollsDarkThemeAndAccentColorChangesOnConfiguredInterval() = runTest {
        var darkTheme = false
        var accentColor: Long? = 0xFF112233L
        val provider = DesktopSystemAppearanceProvider(
            logger = RecordingLogger(),
            pollIntervalMs = 1_000L,
            dispatcher = StandardTestDispatcher(testScheduler),
            darkThemeReader = { darkTheme },
            accentColorReader = { accentColor },
        )
        try {
            assertFalse(provider.isSystemInDarkTheme.value)
            assertEquals(0xFF112233L, provider.systemAccentColorArgb.value)

            runCurrent()
            darkTheme = true
            accentColor = 0xFF445566L

            advanceTimeBy(1_000L)
            runCurrent()
            assertTrue(provider.isSystemInDarkTheme.value)
            assertEquals(0xFF445566L, provider.systemAccentColorArgb.value)
        } finally {
            provider.close()
        }
    }

    @Test
    fun monitorScopeLogsUncaughtFailureAndClosesCleanlyOnCancellation() = runTest {
        val logger = RecordingLogger()
        val provider = DesktopSystemAppearanceProvider(
            logger = logger,
            pollIntervalMs = 1_000L,
            dispatcher = StandardTestDispatcher(testScheduler),
            darkThemeReader = { false },
            accentColorReader = { null },
        )
        val siblingStarted = CompletableDeferred<Unit>()
        val siblingCancelled = CompletableDeferred<Unit>()
        try {
            provider.monitorScope.launch {
                siblingStarted.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    siblingCancelled.complete(Unit)
                }
            }
            provider.monitorScope.launch {
                throw IllegalStateException("boom in DesktopSystemAppearanceProvider monitorScope")
            }
            runCurrent()

            assertTrue(siblingStarted.isCompleted)
            assertFalse(siblingCancelled.isCompleted, "Sibling coroutine must stay active on SupervisorJob scope.")
            assertTrue(
                logger.entries.any {
                    it.level == LogLevel.Error &&
                        it.tag == "DesktopSystemAppearanceProvider" &&
                        it.cause is IllegalStateException
                },
                "Uncaught failure on monitorScope must be logged via AppLogger at Error level.",
            )

            val errorsBeforeClose = logger.entries.count { it.level == LogLevel.Error }
            provider.close()
            runCurrent()
            assertTrue(siblingCancelled.isCompleted, "close() must cancel active coroutines cleanly.")
            assertEquals(
                errorsBeforeClose,
                logger.entries.count { it.level == LogLevel.Error },
                "CancellationException from close() must not be logged as an error.",
            )
            assertFalse(logger.entries.any { it.cause is CancellationException })
        } finally {
            provider.close()
        }
    }

    @Test
    fun linuxPortalMonitorUpdatesAppearanceWithoutRunningPollingLoop() = runTest {
        var darkReads = 0
        var accentReads = 0
        val emitDark = CompletableDeferred<(Boolean) -> Unit>()
        val emitAccent = CompletableDeferred<(Long?) -> Unit>()
        val provider = DesktopSystemAppearanceProvider(
            logger = RecordingLogger(),
            pollIntervalMs = 1_000L,
            dispatcher = StandardTestDispatcher(testScheduler),
            darkThemeReader = {
                darkReads += 1
                false
            },
            accentColorReader = {
                accentReads += 1
                null
            },
            enablePolling = false,
            linuxPortalMonitor = object : LinuxPortalAppearanceMonitor {
                override suspend fun observe(
                    onDarkThemeChanged: (Boolean) -> Unit,
                    onAccentColorChanged: (Long?) -> Unit,
                ) {
                    emitDark.complete(onDarkThemeChanged)
                    emitAccent.complete(onAccentColorChanged)
                    awaitCancellation()
                }
            },
        )
        try {
            runCurrent()
            // Advance well beyond the 2-second Win32 polling interval; readers must only be called once initially.
            advanceTimeBy(10_000L)
            runCurrent()
            assertEquals(1, darkReads)
            assertEquals(1, accentReads)

            emitDark.await().invoke(true)
            emitAccent.await().invoke(0xFF336699L)
            assertTrue(provider.isSystemInDarkTheme.value)
            assertEquals(0xFF336699L, provider.systemAccentColorArgb.value)
        } finally {
            provider.close()
        }
    }

    @Test
    fun parsesXdgPortalColorSchemeAccentColorAndSettingChangedSignals() {
        assertEquals(true, parsePortalColorScheme("(<uint32 1>,)"))
        assertEquals(false, parsePortalColorScheme("(<uint32 0>,)"))
        assertEquals(false, parsePortalColorScheme("(<uint32 2>,)"))
        assertEquals(null, parsePortalColorScheme("(<uint32 9>,)"))

        assertEquals(0xFF336699L, parsePortalAccentColor("(<(0.2, 0.4, 0.6)>,)"))
        assertEquals(null, parsePortalAccentColor("(<(1.5, 0.0, 0.0)>,)"))

        val darkChange = parsePortalSettingChangedLine(
            "/org/freedesktop/portal/desktop: org.freedesktop.portal.Settings.SettingChanged " +
                "('org.freedesktop.appearance', 'color-scheme', <uint32 1>)",
        )
        assertEquals(PortalSettingChange.ColorScheme(true), darkChange)

        val accentChange = parsePortalSettingChangedLine(
            "/org/freedesktop/portal/desktop: org.freedesktop.portal.Settings.SettingChanged " +
                "('org.freedesktop.appearance', 'accent-color', <(1.0, 0.0, 0.5)>)",
        )
        assertEquals(PortalSettingChange.AccentColor(0xFFFF0080L), accentChange)
    }

    private data class RecordedLog(
        val level: LogLevel,
        val tag: String,
        val message: String,
        val cause: Throwable?,
        val context: LogContext?,
    )

    private class RecordingLogger : AppLogger {
        val entries = CopyOnWriteArrayList<RecordedLog>()

        override fun log(
            level: LogLevel,
            tag: String,
            message: String,
            cause: Throwable?,
            context: LogContext?,
        ) {
            entries += RecordedLog(level, tag, message, cause, context)
        }
    }
}
