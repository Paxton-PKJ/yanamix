package me.paxton.yanamix.appshell.diagnostics

import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import kotlin.time.Duration.Companion.minutes

/** The existing controlled-graphics budget, shared only by the two complete UI replays. */
@OptIn(ExperimentalTestApi::class, androidx.compose.ui.InternalComposeUiApi::class)
internal fun runControlledGraphicsReplay(
    width: Int,
    height: Int,
    block: suspend DesktopComposeUiTest.() -> Unit,
) = kotlinx.coroutines.test.runTest(timeout = 5.minutes) {
    // Compose 1.12 v2 otherwise adds an outer runTest with a one-minute default,
    // independent of the inner testTimeout. Hosted full replays took 64–81 seconds;
    // the root-page replay recorded 184 frames through 68 seconds and completed
    // every first-visit/reentry assertion. Keep the v2 composition dispatcher.
    val ui = DesktopComposeUiTest(width = width, height = height, useStandardTestDispatcherForComposition = true)
    ui.runTest { ui.block() }
}
