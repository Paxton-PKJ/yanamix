package me.paxton.yanamix.feature.logviewer

import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlin.coroutines.CoroutineContext
import me.paxton.yanamix.platform.api.logging.LogEntry
import me.paxton.yanamix.platform.api.logging.LogLevel
import me.paxton.yanamix.platform.api.logging.LogStorage
import me.paxton.yanamix.videoplayer.api.diagnostics.MpvLogStore
import org.junit.Rule
import org.junit.Test

class LogViewerErrorRecoveryDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun appLogViewerRouteRecoversFromErrorWhenRetryClickedWithAutoRefreshPaused() {
        val storage = RecoverableLogStorage(
            entries = listOf(
                LogEntry(
                    timestamp = 1_700_000_000_000L,
                    level = LogLevel.Info,
                    tag = "RecoveryTag",
                    message = "Recovered app log entry",
                ),
            ),
        )
        val holderScope = CoroutineScope(Dispatchers.Unconfined + Job())
        val holder = LogViewerStateHolder(
            logStorage = storage,
            scope = holderScope,
            workDispatcher = Dispatchers.Unconfined,
        )
        holder.setAutoRefreshEnabled(false)

        try {
            composeRule.setContent {
                MaterialTheme {
                    Surface(modifier = Modifier.size(640.dp, 420.dp).testTag("log-viewer-root")) {
                        LogViewerRoute(
                            holder = holder,
                            trailingActions = {},
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText("App log storage unavailable").assertIsDisplayed()
            composeRule.onNodeWithText("重试").assertIsDisplayed()
            saveScreenshot("log-viewer-root", "/tmp/log-viewer-error-state.png")

            storage.shouldFail = false
            composeRule.onNodeWithText("重试").performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithText("Recovered app log entry").assertIsDisplayed()
        } finally {
            holderScope.cancel()
        }
    }

    @Test
    fun mpvLogViewerRouteRecoversFromErrorWhenRetryClickedWithAutoRefreshPaused() {
        val appStorage = RecoverableLogStorage(entries = emptyList(), initialFail = false)
        val holderScope = CoroutineScope(Dispatchers.Unconfined + Job())
        val mpvStore = MpvLogStore(scope = holderScope)
        mpvStore.beginSession(label = "Episode 1")
        mpvStore.write(
            rawLevel = 40,
            prefix = "cplayer",
            line = "Recovered mpv log line",
            instanceHandle = 1L,
        )
        val mpvWorkDispatcher = ToggleableFailingDispatcher(
            failureMessage = "MPV log store unavailable",
            initialFail = true,
        )
        val appHolder = LogViewerStateHolder(
            logStorage = appStorage,
            scope = holderScope,
            workDispatcher = Dispatchers.Unconfined,
        )
        val mpvHolder = MpvLogViewerStateHolder(
            store = mpvStore,
            scope = holderScope,
            workDispatcher = mpvWorkDispatcher,
        )
        mpvHolder.setAutoRefreshEnabled(false)

        try {
            composeRule.setContent {
                MaterialTheme {
                    Surface(modifier = Modifier.size(640.dp, 420.dp)) {
                        LogViewerRoute(
                            holder = appHolder,
                            trailingActions = {},
                            mpvHolder = mpvHolder,
                            source = LogViewerSource.Mpv,
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            composeRule.onNodeWithText("MPV log store unavailable").assertIsDisplayed()
            composeRule.onNodeWithText("重试").assertIsDisplayed()

            mpvWorkDispatcher.shouldFail = false
            composeRule.onNodeWithText("重试").performClick()
            composeRule.waitForIdle()

            composeRule.onNodeWithText("Episode 1").assertIsDisplayed()
            composeRule.onNodeWithText("Recovered mpv log line").assertIsDisplayed()
        } finally {
            holderScope.cancel()
        }
    }

    private fun saveScreenshot(tag: String, path: String) {
        val image = composeRule.onNodeWithTag(tag, useUnmergedTree = true).captureToImage().toAwtImage()
        val file = File(path)
        file.parentFile?.mkdirs()
        ImageIO.write(image, "png", file)
    }

    private class RecoverableLogStorage(
        private val entries: List<LogEntry>,
        initialFail: Boolean = true,
    ) : LogStorage {
        var shouldFail = initialFail
        private val _changes = MutableSharedFlow<Unit>(replay = 1, extraBufferCapacity = 4)
            .apply { tryEmit(Unit) }
        override val changes: Flow<Unit> = _changes.asSharedFlow()

        override suspend fun readRecentLogs(maxCount: Int, minLevel: LogLevel?): List<LogEntry> {
            if (shouldFail) throw IllegalStateException("App log storage unavailable")
            return entries
        }

        override suspend fun readLogsByTag(tag: String, maxCount: Int, minLevel: LogLevel?): List<LogEntry> = emptyList()
        override suspend fun clearAllLogs() = Unit
        override suspend fun getLogCount(): Long = entries.size.toLong()
    }

    private class ToggleableFailingDispatcher(
        private val failureMessage: String,
        initialFail: Boolean,
    ) : CoroutineDispatcher() {
        var shouldFail = initialFail

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (shouldFail) {
                throw IllegalStateException(failureMessage)
            }
            block.run()
        }
    }
}
