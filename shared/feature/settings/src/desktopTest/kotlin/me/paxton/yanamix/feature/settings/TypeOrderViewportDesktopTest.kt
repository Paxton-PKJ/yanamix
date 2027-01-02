package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import me.paxton.yanamix.ui.foundation.component.AppSnackbarHost
import me.paxton.yanamix.ui.foundation.component.AppSnackbarManager
import me.paxton.yanamix.ui.foundation.component.LocalAppSnackbarManager
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class TypeOrderViewportDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun aggregationSettingsStrings(): AggregationSettingsStrings =
        runBlocking { resolveAggregationSettingsStrings() }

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
    fun moveButtonUsesTheSharedRowTranslationAnimation() {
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
        val firstSlotTop = composeRule.onNodeWithTag(typeOrderListRowTestTag("a"), useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.top
        val secondSlotTop = composeRule.onNodeWithTag(typeOrderListRowTestTag("b"), useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.top
        composeRule.mainClock.autoAdvance = false
        lateinit var positions: List<Float>
        try {
            composeRule.onAllNodesWithContentDescription(strings.moveDown)[0].performClick()
            positions = buildList {
                repeat(36) {
                    composeRule.mainClock.advanceTimeByFrame()
                    composeRule.waitForIdle()
                    add(
                        composeRule.onNodeWithTag(typeOrderListRowTestTag("b"), useUnmergedTree = true)
                            .fetchSemanticsNode().boundsInRoot.top,
                    )
                }
            }

            assertTrue(
                positions.any { it > firstSlotTop && it < secondSlotTop },
                "button move skipped the row translation animation: positions=$positions",
            )
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()
        val settledTop = composeRule.onNodeWithTag(typeOrderListRowTestTag("b"), useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.top
        assertEquals(firstSlotTop, settledTop, "button animation did not settle in the first slot")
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
    fun bottomEdgeAutoScrollReachesInitiallyInvisibleItemsAndCommitsFinalDraft() {
        val strings = aggregationSettingsStrings()
        val initialOrder = ('a'..'l').map(Char::toString)
        var savedOrder: List<String>? = null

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
                    onSave = { savedOrder = it },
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
            composeRule.onNodeWithTag(typeOrderDragHandleTestTag("a"), useUnmergedTree = true)
                .performTouchInput {
                down(Offset(center.x, center.y))
                moveBy(Offset(0f, 220f))
                advanceEventTime(16)
            }
            repeat(36) {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
            }
            composeRule.onNodeWithTag(TypeOrderListOverlayTestTag).performTouchInput {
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
                "auto-scroll split translated rows from the Lazy slot grid: " +
                    "slot=$slotExtent rows=$visibleRows offGrid=$offGridRows",
            )
        } finally {
            composeRule.onNodeWithTag(TypeOrderListOverlayTestTag).performTouchInput { up() }
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(strings.save).assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertTrue(
            savedOrder?.indexOf("a")?.let { it > 0 } == true,
            "bottom-edge drag did not commit a moved final draft: $savedOrder",
        )
    }

    @Test
    fun visibleDragCommitsTheFinalDraftWhenSaveIsPressed() {
        val strings = aggregationSettingsStrings()
        val initialOrder = listOf("a", "b", "c", "d")
        var savedOrder: List<String>? = null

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
                    onSave = { savedOrder = it },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onAllNodesWithContentDescription(strings.dragHandle)[0].performTouchInput {
            down(Offset(center.x, 1f))
            moveBy(Offset(0f, 81f))
            advanceEventTime(16)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(TypeOrderListOverlayTestTag).fetchSemanticsNode()
        composeRule.onNodeWithTag(TypeOrderListOverlayIndexTestTag).assertTextEquals("2")
        assertTrue(
            composeRule.onAllNodesWithTag(TypeOrderTagOverlayTestTag).fetchSemanticsNodes().isEmpty(),
            "drag switched to tag form before crossing the divider",
        )
        composeRule.onNodeWithTag(TypeOrderListOverlayTestTag).performTouchInput { up() }
        composeRule.waitForIdle()
        assertTrue(
            composeRule.onAllNodesWithTag(TypeOrderListOverlayTestTag).fetchSemanticsNodes().isEmpty(),
            "list overlay remained after release",
        )
        assertTrue(
            composeRule.onAllNodesWithTag(TypeOrderTagOverlayTestTag).fetchSemanticsNodes().isEmpty(),
            "tag overlay remained after release",
        )
        initialOrder.forEach { item ->
            composeRule.onNodeWithTag(typeOrderListRowTestTag(item), useUnmergedTree = true)
                .fetchSemanticsNode()
        }
        composeRule.onNodeWithText(strings.save).assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("b", "a", "c", "d"), savedOrder)
    }

    @Test
    fun releaseReturnAnimationSettlesAtFinalSlotWhenMovingDown() {
        assertReleaseReturnEndpointMatchesStableRow(
            draggedItem = "a",
            dragDeltaY = 81f,
            expectedOrder = listOf("b", "a"),
        )
    }

    @Test
    fun releaseReturnAnimationSettlesAtFinalSlotWhenMovingUp() {
        assertReleaseReturnEndpointMatchesStableRow(
            draggedItem = "b",
            dragDeltaY = -81f,
            expectedOrder = listOf("b", "a"),
        )
    }

    @Test
    fun releaseReturnAnimationSettlesAtOriginalSlotWhenOrderDoesNotChange() {
        assertReleaseReturnEndpointMatchesStableRow(
            draggedItem = "a",
            dragDeltaY = 20f,
            expectedOrder = listOf("a", "b"),
        )
    }

    @Test
    fun releasingTheOnlyOrderedItemDoesNotLeaveTheDialogSettling() {
        val strings = aggregationSettingsStrings()
        var savedOrder: List<String>? = null

        composeRule.setContent {
            MaterialTheme {
                TypeOrderEditorDialog(
                    title = "type order",
                    items = listOf("a"),
                    initialOrder = listOf("a"),
                    itemLabel = { it },
                    itemKey = { it },
                    strings = strings,
                    onDismiss = {},
                    onSave = { savedOrder = it },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onAllNodesWithContentDescription(strings.dragHandle)[0].performTouchInput {
            down(Offset(center.x, 1f))
            moveBy(Offset(0f, 20f))
            advanceEventTime(16)
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(strings.save).performClick()

        assertEquals(listOf("a"), savedOrder)
    }

    @Test
    fun tagDragIntoTheListSwitchesToCardFormAndCommitsItsInsertion() {
        val strings = aggregationSettingsStrings()
        val items = listOf("a", "b", "c")
        var savedOrder: List<String>? = null

        composeRule.setContent {
            MaterialTheme {
                TypeOrderEditorDialog(
                    title = "type order",
                    items = items,
                    initialOrder = listOf("a", "b"),
                    itemLabel = { it },
                    itemKey = { it },
                    strings = strings,
                    onDismiss = {},
                    onSave = { savedOrder = it },
                )
            }
        }

        composeRule.waitForIdle()
        val firstCenter = composeRule.onNodeWithTag(typeOrderListRowTestTag("a"), useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.center
        val secondCenter = composeRule.onNodeWithTag(typeOrderListRowTestTag("b"), useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.center
        val tag = composeRule.onNodeWithTag(typeOrderTagTestTag("c"), useUnmergedTree = true)
        val tagCenter = tag.fetchSemanticsNode().boundsInRoot.center
        val insertionPointer = Offset(
            x = firstCenter.x,
            y = (firstCenter.y + secondCenter.y) / 2f,
        )

        tag.performTouchInput {
            down(center)
            moveBy(insertionPointer - tagCenter)
            advanceEventTime(16)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(TypeOrderListOverlayTestTag).fetchSemanticsNode()
        composeRule.onNodeWithTag(TypeOrderListOverlayIndexTestTag).assertTextEquals("2")
        assertTrue(
            composeRule.onAllNodesWithTag(TypeOrderTagOverlayTestTag).fetchSemanticsNodes().isEmpty(),
            "tag drag did not switch to card form above the divider",
        )

        composeRule.onNodeWithTag(TypeOrderListOverlayTestTag).performTouchInput { up() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(typeOrderListRowTestTag("c"), useUnmergedTree = true)
            .fetchSemanticsNode()
        assertTrue(
            composeRule.onAllNodesWithTag(typeOrderTagTestTag("c"), useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty(),
            "inserted item remained in the tag area",
        )
        composeRule.onNodeWithText(strings.save).assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("a", "c", "b"), savedOrder)
    }

    @Test
    fun listDragIntoTheTagAreaSwitchesFormAndRemovesTheItemFromTheDraft() {
        val strings = aggregationSettingsStrings()
        val items = listOf("a", "b", "c")
        var savedOrder: List<String>? = null

        composeRule.setContent {
            MaterialTheme {
                TypeOrderEditorDialog(
                    title = "type order",
                    items = items,
                    initialOrder = items,
                    itemLabel = { it },
                    itemKey = { it },
                    strings = strings,
                    onDismiss = {},
                    onSave = { savedOrder = it },
                )
            }
        }

        composeRule.waitForIdle()
        val handle = composeRule.onNodeWithTag(typeOrderDragHandleTestTag("b"), useUnmergedTree = true)
        val handleCenter = handle.fetchSemanticsNode().boundsInRoot.center
        val tagAreaCenter = composeRule.onNodeWithText(strings.allTypesOrdered)
            .fetchSemanticsNode().boundsInRoot.center

        handle.performTouchInput {
            down(center)
            moveBy(tagAreaCenter - handleCenter)
            advanceEventTime(16)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(TypeOrderTagOverlayTestTag).fetchSemanticsNode()
        assertTrue(
            composeRule.onAllNodesWithTag(TypeOrderListOverlayTestTag).fetchSemanticsNodes().isEmpty(),
            "list drag did not switch to tag form below the divider",
        )

        composeRule.onNodeWithTag(TypeOrderTagOverlayTestTag).performTouchInput { up() }
        composeRule.waitForIdle()
        assertTrue(
            composeRule.onAllNodesWithTag(typeOrderListRowTestTag("b"), useUnmergedTree = true)
                .fetchSemanticsNodes().isEmpty(),
            "removed item remained in the ordered list",
        )
        val restoredTag = composeRule.onNodeWithTag(typeOrderTagTestTag("b"), useUnmergedTree = true)
        restoredTag.fetchSemanticsNode()
        restoredTag.performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(strings.save).assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("a", "c", "b"), savedOrder)
    }

    @Test
    fun topEdgeAutoScrollReturnsToInitiallyInvisibleItemsAndCommitsFinalDraft() {
        val strings = aggregationSettingsStrings()
        val initialOrder = ('a'..'l').map(Char::toString)
        var savedOrder: List<String>? = null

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
                    onSave = { savedOrder = it },
                )
            }
        }

        composeRule.waitForIdle()
        val viewport = composeRule.onNodeWithTag(TypeOrderOrderedViewportTestTag, useUnmergedTree = true)
        val initialViewportBounds = viewport.fetchSemanticsNode().boundsInRoot
        viewport.performTouchInput {
            swipe(
                start = Offset(initialViewportBounds.width / 2f, initialViewportBounds.height - 12f),
                end = Offset(center.x, 12f),
                durationMillis = 500,
            )
        }
        composeRule.waitForIdle()
        val viewportBounds = viewport.fetchSemanticsNode().boundsInRoot
        val visibleBefore = visibleRowBounds(initialOrder, viewportBounds)
        assertTrue("a" !in visibleBefore, "setup did not move the first item out of view: $visibleBefore")
        val fullyVisibleRows = visibleBefore.entries
            .filter { (_, bounds) -> bounds.bottom <= viewportBounds.bottom }
            .sortedBy { (_, bounds) -> bounds.center.y }
        val draggedItem = fullyVisibleRows[fullyVisibleRows.size / 2].key
        val handle = composeRule.onNodeWithTag(typeOrderDragHandleTestTag(draggedItem), useUnmergedTree = true)
        val handleCenter = handle.fetchSemanticsNode().boundsInRoot.center
        val topEdgePointer = Offset(handleCenter.x, viewportBounds.top + 4f)

        composeRule.mainClock.autoAdvance = false
        try {
            val pointerAfterStart = handleCenter + Offset(0f, -20f)
            handle.performTouchInput {
                down(center)
                moveBy(Offset(0f, -20f))
                advanceEventTime(16)
            }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(TypeOrderListOverlayTestTag).fetchSemanticsNode()
            composeRule.onNodeWithTag(TypeOrderListOverlayTestTag).performTouchInput {
                moveBy(topEdgePointer - pointerAfterStart)
                advanceEventTime(16)
            }
            repeat(100) {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
            }
            val visibleAfter = visibleRowBounds(initialOrder, viewportBounds)
            assertTrue(
                "a" in visibleAfter || "b" in visibleAfter,
                "top-edge drag did not reveal initially invisible rows: before=$visibleBefore after=$visibleAfter",
            )
        } finally {
            viewport.performTouchInput { up() }
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(strings.save).assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertTrue(
            savedOrder?.indexOf(draggedItem)?.let { it < initialOrder.indexOf(draggedItem) } == true,
            "top-edge drag did not commit an earlier final index: item=$draggedItem order=$savedOrder",
        )
    }

    @Test
    fun movingAwayFromTheBottomEdgeStopsAutoScroll() {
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
        val viewport = composeRule.onNodeWithTag(TypeOrderOrderedViewportTestTag, useUnmergedTree = true)
        val viewportBounds = viewport.fetchSemanticsNode().boundsInRoot
        val handle = composeRule.onNodeWithTag(typeOrderDragHandleTestTag("a"), useUnmergedTree = true)
        val handleCenter = handle.fetchSemanticsNode().boundsInRoot.center
        val bottomEdgePointer = Offset(handleCenter.x, viewportBounds.bottom - 4f)

        composeRule.mainClock.autoAdvance = false
        try {
            handle.performTouchInput {
                down(center)
                moveBy(bottomEdgePointer - handleCenter)
                advanceEventTime(16)
            }
            repeat(48) {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
            }
            composeRule.onNodeWithTag(TypeOrderListOverlayTestTag).performTouchInput {
                moveBy(Offset(0f, viewportBounds.center.y - bottomEdgePointer.y))
                advanceEventTime(16)
            }
            repeat(80) {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
            }
            val stableRows = visibleRowBounds(initialOrder.filterNot { it == "a" }, viewportBounds)
            val (referenceItem, referenceBounds) = stableRows.entries
                .first { (_, bounds) -> bounds.top >= viewportBounds.top && bounds.bottom <= viewportBounds.bottom }
            repeat(40) {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
            }
            val afterBounds = composeRule.onNodeWithTag(
                typeOrderListRowTestTag(referenceItem),
                useUnmergedTree = true,
            ).fetchSemanticsNode().boundsInRoot
            assertEquals(
                referenceBounds.top,
                afterBounds.top,
                "ordered viewport kept scrolling after the pointer left the bottom edge",
            )
        } finally {
            composeRule.onNodeWithTag(TypeOrderListOverlayTestTag).performTouchInput { up() }
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()
    }

    private fun visibleRowBounds(
        items: List<String>,
        viewportBounds: Rect,
    ): Map<String, Rect> = items.mapNotNull { item ->
        composeRule.onAllNodesWithTag(typeOrderListRowTestTag(item), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .firstOrNull { node -> node.boundsInRoot.intersects(viewportBounds) }
            ?.let { node -> item to node.boundsInRoot }
    }.toMap()

    private fun assertReleaseReturnEndpointMatchesStableRow(
        draggedItem: String,
        dragDeltaY: Float,
        expectedOrder: List<String>,
    ) {
        val strings = aggregationSettingsStrings()
        val initialOrder = listOf("a", "b")
        var savedOrder: List<String>? = null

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
                    onSave = { savedOrder = it },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag(typeOrderDragHandleTestTag(draggedItem), useUnmergedTree = true)
            .performTouchInput {
                down(center)
                moveBy(Offset(0f, dragDeltaY))
                advanceEventTime(16)
            }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(TypeOrderListOverlayTestTag).fetchSemanticsNode()

        var lastOverlayBounds: Rect? = null
        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.onNodeWithTag(TypeOrderListOverlayTestTag).performTouchInput { up() }
            repeat(100) {
                composeRule.waitForIdle()
                composeRule.onAllNodesWithTag(TypeOrderListOverlayTestTag)
                    .fetchSemanticsNodes()
                    .singleOrNull()
                    ?.let { node -> lastOverlayBounds = node.boundsInRoot }
                composeRule.mainClock.advanceTimeByFrame()
            }
        } finally {
            composeRule.mainClock.autoAdvance = true
        }

        composeRule.waitForIdle()
        val overlayEndpoint = assertNotNull(
            lastOverlayBounds,
            "release overlay disappeared before its return animation could be sampled",
        )
        val stableBounds = composeRule.onNodeWithTag(
            typeOrderListRowTestTag(draggedItem),
            useUnmergedTree = true,
        ).fetchSemanticsNode().boundsInRoot
        assertEquals(
            stableBounds,
            overlayEndpoint,
            "release overlay endpoint did not match the final stable row: " +
                "item=$draggedItem overlay=$overlayEndpoint stable=$stableBounds",
        )

        composeRule.onNodeWithText(strings.save).assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(expectedOrder, savedOrder)
    }

    @Test
    fun incompleteOrderWarningShowsInsideDialogWindowAndDoesNotLeakToOuterHostOnClose() {
        val strings = aggregationSettingsStrings()
        val outerSnackbarManager = AppSnackbarManager()
        var showDialog by mutableStateOf(true)

        composeRule.mainClock.autoAdvance = false
        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalAppSnackbarManager provides outerSnackbarManager) {
                    MaterialTheme {
                        Box(modifier = Modifier.fillMaxSize()) {
                            if (showDialog) {
                                TypeOrderEditorDialog(
                                    title = "type order",
                                    items = listOf("a", "b"),
                                    initialOrder = listOf("a"),
                                    itemLabel = { it },
                                    itemKey = { it },
                                    strings = strings,
                                    onDismiss = { showDialog = false },
                                    onSave = {},
                                )
                            }
                            AppSnackbarHost(
                                manager = outerSnackbarManager,
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                        }
                    }
                }
            }
            composeRule.mainClock.advanceTimeBy(500)
            composeRule.waitForIdle()

            composeRule.onNode(hasText(strings.incompleteOrder) and hasAnyAncestor(isDialog()))
                .assertIsDisplayed()
            assertFalse(runBlocking { outerSnackbarManager.dismissCurrent() })

            composeRule.onNode(hasText(strings.cancel) and hasAnyAncestor(isDialog())).performClick()
            composeRule.mainClock.advanceTimeBy(500)
            composeRule.waitForIdle()

            composeRule.onNodeWithText(strings.incompleteOrder).assertDoesNotExist()
            assertFalse(runBlocking { outerSnackbarManager.dismissCurrent() })
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }

    private fun Rect.intersects(other: Rect): Boolean =
        right > other.left && left < other.right && bottom > other.top && top < other.bottom

}
