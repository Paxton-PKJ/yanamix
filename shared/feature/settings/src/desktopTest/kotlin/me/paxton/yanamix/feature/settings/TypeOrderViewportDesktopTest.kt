package me.paxton.yanamix.feature.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TypeOrderViewportDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun movingTheAbsoluteFirstStableKeyDownKeepsTheViewportAtSlotZero() {
        val strings = aggregationSettingsStrings()
        val initialOrder = listOf("a", "b", "c", "d", "e", "f", "g", "h")

        composeRule.setContent {
            MaterialTheme {
                TypeOrderEditorDialog(
                    title = "type order",
                    items = initialOrder,
                    initialOrder = initialOrder,
                    itemLabel = { it },
                    itemKey = { it },
                    strings = strings,
                    onDismiss = {},
                    onSave = {},
                )
            }
        }

        composeRule.waitForIdle()
        val originalTop = composeRule.onNodeWithText("a")
            .getUnclippedBoundsInRoot()
            .top
            .value

        composeRule.onAllNodesWithContentDescription(strings.moveDown)[0].performClick()
        composeRule.waitForIdle()

        val promotedTop = composeRule.onNodeWithText("b")
            .getUnclippedBoundsInRoot()
            .top
            .value
        assertEquals(
            originalTop,
            promotedTop,
            "new first item top changed: original=$originalTop promoted=$promotedTop",
        )
    }

    @Test
    fun moveButtonUsesTheSharedDisplacementOverlayAnimation() {
        val strings = aggregationSettingsStrings()
        val initialOrder = listOf("a", "b", "c", "d", "e", "f")

        composeRule.setContent {
            MaterialTheme {
                TypeOrderEditorDialog(
                    title = "type order",
                    items = initialOrder,
                    initialOrder = initialOrder,
                    itemLabel = { it },
                    itemKey = { it },
                    strings = strings,
                    onDismiss = {},
                    onSave = {},
                )
            }
        }

        composeRule.waitForIdle()
        val firstSlotTop = composeRule.onNodeWithText("a").getUnclippedBoundsInRoot().top.value
        val secondSlotTop = composeRule.onNodeWithText("b").getUnclippedBoundsInRoot().top.value
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onAllNodesWithContentDescription(strings.moveDown)[0].performClick()
            val positions = buildList {
                repeat(36) {
                    composeRule.mainClock.advanceTimeByFrame()
                    composeRule.waitForIdle()
                    add(composeRule.onNodeWithText("b").getUnclippedBoundsInRoot().top.value)
                }
            }

            assertTrue(
                positions.any { it > firstSlotTop && it < secondSlotTop },
                "button move skipped the shared displacement animation: positions=$positions",
            )
            assertEquals(firstSlotTop, positions.last(), "button animation did not settle in the first slot")
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun movingAnItemThatWasPromotedToFirstDownKeepsTheViewportAtSlotZero() {
        val strings = aggregationSettingsStrings()
        val initialOrder = listOf("a", "b", "c", "d", "e", "f", "g", "h")

        composeRule.setContent {
            MaterialTheme {
                TypeOrderEditorDialog(
                    title = "type order",
                    items = initialOrder,
                    initialOrder = initialOrder,
                    itemLabel = { it },
                    itemKey = { it },
                    strings = strings,
                    onDismiss = {},
                    onSave = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onAllNodesWithContentDescription(strings.moveUp)[1].performClick()
        composeRule.waitForIdle()
        val promotedItemTop = composeRule.onNodeWithText("b")
            .getUnclippedBoundsInRoot()
            .top
            .value

        composeRule.onAllNodesWithContentDescription(strings.moveDown)[0].performClick()
        composeRule.waitForIdle()
        val restoredFirstItemTop = composeRule.onNodeWithText("a")
            .getUnclippedBoundsInRoot()
            .top
            .value

        assertEquals(
            promotedItemTop,
            restoredFirstItemTop,
            "new first item top changed after a promoted item moved down: " +
                "original=$promotedItemTop restored=$restoredFirstItemTop",
        )
    }

    @Test
    fun draggingTheFirstItemAcrossOnlyTheSecondRowDoesNotAlsoMoveTheThirdRow() {
        val strings = aggregationSettingsStrings()
        val initialOrder = listOf("a", "b", "c", "d", "e", "f", "g", "h")

        composeRule.setContent {
            MaterialTheme {
                TypeOrderEditorDialog(
                    title = "type order",
                    items = initialOrder,
                    initialOrder = initialOrder,
                    itemLabel = { it },
                    itemKey = { it },
                    strings = strings,
                    onDismiss = {},
                    onSave = {},
                )
            }
        }

        composeRule.waitForIdle()
        val originalFirstTop = composeRule.onNodeWithText("a")
            .getUnclippedBoundsInRoot()
            .top
            .value
        composeRule.onAllNodesWithContentDescription(strings.dragHandle)[0].performTouchInput {
            down(Offset(center.x, 1f))
            repeat(4) {
                moveBy(Offset(0f, 20f))
                advanceEventTime(16)
            }
            up()
        }
        composeRule.waitForIdle()

        val firstTop = composeRule.onNodeWithText("b").getUnclippedBoundsInRoot().top.value
        val draggedTop = composeRule.onNodeWithText("a").getUnclippedBoundsInRoot().top.value
        val thirdTop = composeRule.onNodeWithText("c").getUnclippedBoundsInRoot().top.value
        assertEquals(
            originalFirstTop,
            firstTop,
            "viewport moved without edge scrolling: original=$originalFirstTop first=$firstTop",
        )
        assertEquals(
            true,
            firstTop < draggedTop && draggedTop < thirdTop,
            "unexpected first-three positions: b=$firstTop a=$draggedTop c=$thirdTop",
        )
    }

    @Test
    fun fastPointerReleaseConsumesTheFinalPlacementAndKeepsTheViewportAnchor() {
        val strings = aggregationSettingsStrings()
        val initialOrder = listOf("a", "b", "c", "d", "e", "f", "g", "h")

        composeRule.setContent {
            MaterialTheme {
                TypeOrderEditorDialog(
                    title = "type order",
                    items = initialOrder,
                    initialOrder = initialOrder,
                    itemLabel = { it },
                    itemKey = { it },
                    strings = strings,
                    onDismiss = {},
                    onSave = {},
                )
            }
        }

        composeRule.waitForIdle()
        val originalFirstTop = composeRule.onNodeWithText("a")
            .getUnclippedBoundsInRoot()
            .top
            .value

        composeRule.onAllNodesWithContentDescription(strings.dragHandle)[0].performTouchInput {
            swipe(
                start = Offset(center.x, 1f),
                end = Offset(center.x, 81f),
                durationMillis = 50,
            )
        }
        composeRule.waitForIdle()

        val firstTop = composeRule.onNodeWithText("b").getUnclippedBoundsInRoot().top.value
        val draggedTop = composeRule.onNodeWithText("a").getUnclippedBoundsInRoot().top.value
        val thirdTop = composeRule.onNodeWithText("c").getUnclippedBoundsInRoot().top.value
        assertEquals(
            true,
            firstTop < draggedTop && draggedTop < thirdTop,
            "fast pointer updates skipped a slot: original=$originalFirstTop " +
                "b=$firstTop a=$draggedTop c=$thirdTop",
        )
        assertEquals(
            originalFirstTop,
            firstTop,
            "fast pointer updates moved the viewport: original=$originalFirstTop first=$firstTop",
        )
    }

    @Test
    fun fastFirstSwapKeepsTheSecondItemPlacementContinuous() {
        val strings = aggregationSettingsStrings()
        val initialOrder = listOf("a", "b", "c", "d", "e", "f", "g", "h")

        composeRule.setContent {
            MaterialTheme {
                TypeOrderEditorDialog(
                    title = "type order",
                    items = initialOrder,
                    initialOrder = initialOrder,
                    itemLabel = { it },
                    itemKey = { it },
                    strings = strings,
                    onDismiss = {},
                    onSave = {},
                )
            }
        }

        composeRule.waitForIdle()
        val firstSlotTop = composeRule.onNodeWithText("a").getUnclippedBoundsInRoot().top.value
        val secondSlotTop = composeRule.onNodeWithText("b").getUnclippedBoundsInRoot().top.value
        composeRule.mainClock.autoAdvance = false

        try {
            composeRule.onAllNodesWithContentDescription(strings.dragHandle)[0].performTouchInput {
                down(Offset(center.x, 1f))
                moveBy(Offset(0f, 81f))
                advanceEventTime(16)
                up()
            }

            val positions = buildList {
                repeat(12) {
                    composeRule.mainClock.advanceTimeByFrame()
                    composeRule.waitForIdle()
                    add(composeRule.onNodeWithText("b").getUnclippedBoundsInRoot().top.value)
                }
            }

            assertTrue(
                positions.all { it in firstSlotTop..secondSlotTop },
                "second item left its two valid slots during fast swap: " +
                    "first=$firstSlotTop second=$secondSlotTop positions=$positions",
            )
            assertTrue(
                positions.zipWithNext().all { (before, after) -> after <= before },
                "second item flashed to the final slot and then moved back: positions=$positions",
            )
            assertTrue(
                positions.any { it > firstSlotTop && it < secondSlotTop },
                "fast release cut off the second item's placement animation: positions=$positions",
            )
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun rapidFirstSecondReversalKeepsTheSecondItemBetweenItsSlots() {
        val strings = aggregationSettingsStrings()
        val initialOrder = listOf("a", "b", "c", "d", "e", "f", "g", "h")

        composeRule.setContent {
            MaterialTheme {
                TypeOrderEditorDialog(
                    title = "type order",
                    items = initialOrder,
                    initialOrder = initialOrder,
                    itemLabel = { it },
                    itemKey = { it },
                    strings = strings,
                    onDismiss = {},
                    onSave = {},
                )
            }
        }

        composeRule.waitForIdle()
        val firstSlotTop = composeRule.onNodeWithText("a").getUnclippedBoundsInRoot().top.value
        val secondSlotTop = composeRule.onNodeWithText("b").getUnclippedBoundsInRoot().top.value
        composeRule.mainClock.autoAdvance = false

        try {
            composeRule.onAllNodesWithContentDescription(strings.dragHandle)[0].performTouchInput {
                down(Offset(center.x, 1f))
                moveBy(Offset(0f, 81f))
                advanceEventTime(8)
            }
            repeat(2) {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
            }
            val beforeReverse = composeRule.onNodeWithText("b").getUnclippedBoundsInRoot().top.value

            composeRule.onAllNodesWithContentDescription(strings.dragHandle)[1].performTouchInput {
                moveBy(Offset(0f, -60f))
                advanceEventTime(8)
            }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            val afterReverse = composeRule.onNodeWithText("b").getUnclippedBoundsInRoot().top.value

            composeRule.onAllNodesWithContentDescription(strings.dragHandle)[0].performTouchInput {
                moveBy(Offset(0f, 60f))
                advanceEventTime(8)
            }
            val forwardPositions = buildList {
                repeat(8) {
                    composeRule.mainClock.advanceTimeByFrame()
                    composeRule.waitForIdle()
                    add(composeRule.onNodeWithText("b").getUnclippedBoundsInRoot().top.value)
                }
            }

            assertTrue(
                forwardPositions.all { it in firstSlotTop..secondSlotTop },
                "rapid reversal moved the second item outside its two slots: " +
                    "first=$firstSlotTop second=$secondSlotTop " +
                    "before=$beforeReverse reversed=$afterReverse forward=$forwardPositions",
            )
            assertTrue(
                forwardPositions.any { it > firstSlotTop && it < secondSlotTop },
                "rapid reversal skipped the second item's transition: forward=$forwardPositions",
            )
        } finally {
            composeRule.onAllNodesWithContentDescription(strings.dragHandle)[1].performTouchInput {
                up()
            }
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun displacedRowsStayInsideTheOrderedViewportWithoutOverlapping() {
        val strings = aggregationSettingsStrings()
        val initialOrder = ('a'..'h').map(Char::toString)

        composeRule.setContent {
            MaterialTheme {
                TypeOrderEditorDialog(
                    title = "type order",
                    items = initialOrder,
                    initialOrder = initialOrder,
                    itemLabel = { it },
                    itemKey = { it },
                    strings = strings,
                    onDismiss = {},
                    onSave = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("d").performTouchInput {
            swipe(
                start = Offset(center.x, center.y),
                end = Offset(center.x, center.y - 180f),
                durationMillis = 300,
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("f").performTouchInput {
            swipe(
                start = Offset(center.x, center.y),
                end = Offset(center.x, center.y + 180f),
                durationMillis = 300,
            )
        }
        composeRule.waitForIdle()
        val viewportBottom = composeRule.onNodeWithText(strings.availableTypes)
            .getUnclippedBoundsInRoot()
            .top
            .value
        val viewportTop = initialOrder.flatMap { label ->
            composeRule.onAllNodesWithText(label).fetchSemanticsNodes().map { node ->
                node.boundsInRoot
            }
        }.filter { bounds -> bounds.bottom <= viewportBottom }
            .minOf { bounds -> bounds.top }

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onAllNodesWithContentDescription(strings.dragHandle)[0].performTouchInput {
                down(Offset(center.x, center.y))
                moveBy(Offset(0f, 120f))
                advanceEventTime(16)
            }
            repeat(8) {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
            }

            val visibleBoundsByLabel = initialOrder.flatMap { label ->
                composeRule.onAllNodesWithText(label).fetchSemanticsNodes().map { node ->
                    label to node.boundsInRoot
                }
            }.filter { (_, bounds) -> bounds.width > 0f && bounds.height > 0f }
            val visibleBounds = visibleBoundsByLabel.map { (_, bounds) -> bounds }.sortedBy { it.top }

            assertTrue(
                visibleBounds.all { bounds ->
                    bounds.top >= viewportTop && bounds.bottom <= viewportBottom
                },
                "a displaced row escaped the ordered viewport: " +
                    "top=$viewportTop bottom=$viewportBottom rows=$visibleBounds",
            )
            val displacedBounds = visibleBoundsByLabel.filter { (label, _) -> label != "a" }
                .map { (_, bounds) -> bounds }
                .sortedBy { it.top }
            assertTrue(
                displacedBounds.zipWithNext().all { (before, after) -> before.bottom <= after.top },
                "displaced rows overlapped: rows=$displacedBounds",
            )
        } finally {
            composeRule.onAllNodesWithContentDescription(strings.dragHandle)[0].performTouchInput { up() }
            composeRule.mainClock.autoAdvance = true
        }
    }

    @Test
    fun autoScrollKeepsDisplacementOverlaysOnTheLazyListSlotGrid() {
        val strings = aggregationSettingsStrings()
        val initialOrder = ('a'..'l').map(Char::toString)

        composeRule.setContent {
            MaterialTheme {
                TypeOrderEditorDialog(
                    title = "type order",
                    items = initialOrder,
                    initialOrder = initialOrder,
                    itemLabel = { it },
                    itemKey = { it },
                    strings = strings,
                    onDismiss = {},
                    onSave = {},
                )
            }
        }

        composeRule.waitForIdle()
        val firstTop = composeRule.onNodeWithText("a").getUnclippedBoundsInRoot().top.value
        val secondTop = composeRule.onNodeWithText("b").getUnclippedBoundsInRoot().top.value
        val slotExtent = secondTop - firstTop
        val viewportBottom = composeRule.onNodeWithText(strings.availableTypes)
            .getUnclippedBoundsInRoot()
            .top
            .value
        composeRule.mainClock.autoAdvance = false

        try {
            composeRule.onAllNodesWithContentDescription(strings.dragHandle)[0].performTouchInput {
                down(Offset(center.x, center.y))
                moveBy(Offset(0f, 220f))
                advanceEventTime(16)
            }
            repeat(36) {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
            }
            composeRule.onAllNodesWithContentDescription(strings.dragHandle)[0].performTouchInput {
                moveBy(Offset(0f, -80f))
                advanceEventTime(16)
            }
            repeat(36) {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
            }

            val visibleRows = initialOrder.filterNot { it == "a" }.mapNotNull { label ->
                composeRule.onAllNodesWithText(label).fetchSemanticsNodes()
                    .map { node -> node.boundsInRoot }
                    .firstOrNull { bounds ->
                        bounds.width > 0f && bounds.height > 0f &&
                            bounds.bottom > firstTop && bounds.top < viewportBottom
                    }
                    ?.let { bounds -> label to bounds.top }
            }
            assertTrue(
                visibleRows.any { (label, _) -> initialOrder.indexOf(label) >= 5 },
                "the pointer did not auto-scroll far enough to expose later rows: rows=$visibleRows",
            )
            val referenceTop = visibleRows.first().second
            val offGridRows = visibleRows.filter { (_, top) ->
                val slots = (top - referenceTop) / slotExtent
                abs(slots - slots.roundToInt()) > 0.08f
            }
            assertTrue(
                offGridRows.isEmpty(),
                "auto-scroll split displacement overlays from the Lazy slot grid: " +
                    "slot=$slotExtent rows=$visibleRows offGrid=$offGridRows",
            )
        } finally {
            composeRule.onAllNodesWithContentDescription(strings.dragHandle)[0].performTouchInput { up() }
            composeRule.mainClock.autoAdvance = true
        }
    }

}
