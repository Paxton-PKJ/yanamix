package me.paxton.yanamix.feature.player

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.settings.AppLanguageSettings
import me.paxton.yanamix.ui.foundation.i18n.localizedAppText

/** Real M3 Slider gestures: commit-on-release rows report once per gesture, ordinary rows on every move. */
@OptIn(ExperimentalTestApi::class)
class DanmakuSliderCommitTest {
    private val slider = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
    private val resetLabel = localizedAppText(
        simplifiedChinese = "复位",
        english = "Reset",
        language = AppLanguageSettings.currentDisplayLanguage,
    )

    private fun dragAcross(commitOnRelease: Boolean): Pair<List<Float>, Float> {
        val reported = mutableListOf<Float>()
        var committed by mutableFloatStateOf(2f)
        runComposeUiTest {
            setContent {
                MaterialTheme {
                    SliderRow(
                        label = "stroke",
                        value = committed,
                        valueRange = 0f..6f,
                        defaultValue = 2f,
                        valueFormat = { "%.1f".format(it) },
                        onValueChange = { reported += it; committed = it },
                        commitOnRelease = commitOnRelease,
                    )
                }
            }
            onNode(slider).performMouseInput {
                // The node's touch bounds extend past the window; start inside it and end past the track end.
                moveTo(percentOffset(.2f, .5f))
                press()
                moveTo(center)
                moveTo(percentOffset(.99f, .5f))
            }
            waitForIdle()
            if (commitOnRelease) {
                assertTrue(reported.isEmpty(), "No config write while the pointer is still down: $reported")
                onNodeWithText("6.0").assertExists()
            } else {
                assertEquals(2, reported.size, "Each of the two moves writes before release: $reported")
            }
            onNode(slider).performMouseInput { release() }
            waitForIdle()
        }
        return reported to committed
    }

    @Test
    fun commitOnReleaseReportsOnlyTheReleasedValue() {
        val (reported, committed) = dragAcross(commitOnRelease = true)
        assertEquals(1, reported.size, "One write per gesture: $reported")
        assertEquals(6f, committed)
    }

    @Test
    fun ordinaryRowsKeepReportingEveryMove() {
        val (reported, committed) = dragAcross(commitOnRelease = false)
        assertEquals(2, reported.size, "Release adds no extra write for live rows: $reported")
        assertEquals(6f, committed)
    }

    @Test
    fun resetCommitsImmediately() {
        val reported = mutableListOf<Float>()
        var committed by mutableFloatStateOf(4f)
        runComposeUiTest {
            setContent {
                MaterialTheme {
                    SliderRow(
                        label = "stroke",
                        value = committed,
                        valueRange = 0f..6f,
                        defaultValue = 2f,
                        valueFormat = { "%.1f".format(it) },
                        onValueChange = { reported += it; committed = it },
                        commitOnRelease = true,
                    )
                }
            }
            onNodeWithText(resetLabel).performClick()
            waitForIdle()
            assertEquals(listOf(2f), reported)
            onNodeWithText("2.0").assertExists()
        }
    }
}
