package me.paxton.yanamix.feature.settings

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.test.Test
import kotlin.test.assertEquals
import me.paxton.yanamix.domain.settings.CrossServerComparisonCriterion

class TypeOrderDragBehaviorTest {
    private val bounds = Rect(left = 0f, top = 100f, right = 320f, bottom = 300f)

    private fun dragSourceBounds(
        hitBounds: Rect,
        contentBounds: Rect = hitBounds,
    ) = TypeOrderDragSourceBounds(
        hitBounds = hitBounds,
        contentBounds = contentBounds,
    )

    @Test
    fun pointerInsideTheTopEdgeProducesNegativeScrollDelta() {
        assertEquals(
            expected = -15f,
            actual = calculateTypeOrderAutoScrollDelta(
                pointerY = 110f,
                bounds = bounds,
                edgePx = 40f,
                maxDeltaPx = 20f,
                enabled = true,
            ),
        )
    }

    @Test
    fun pointerPastTheTopEdgeProducesMaximumNegativeScrollDelta() {
        assertEquals(
            expected = -20f,
            actual = calculateTypeOrderAutoScrollDelta(
                pointerY = 60f,
                bounds = bounds,
                edgePx = 40f,
                maxDeltaPx = 20f,
                enabled = true,
            ),
        )
    }

    @Test
    fun pointerAtTheTopEdgeRegionStartDoesNotScrollUp() {
        assertEquals(
            expected = 0f,
            actual = calculateTypeOrderAutoScrollDelta(
                pointerY = bounds.top + 40f,
                bounds = bounds,
                edgePx = 40f,
                maxDeltaPx = 20f,
                enabled = true,
            ),
        )
    }

    @Test
    fun pointerNearBottomProducesPositiveScrollDelta() {
        assertEquals(
            expected = 20f,
            actual = calculateTypeOrderAutoScrollDelta(
                pointerY = 310f,
                bounds = bounds,
                edgePx = 40f,
                maxDeltaPx = 20f,
                enabled = true,
            ),
        )
    }

    @Test
    fun pointerAwayFromEdgesDoesNotScroll() {
        assertEquals(
            expected = 0f,
            actual = calculateTypeOrderAutoScrollDelta(
                pointerY = 200f,
                bounds = bounds,
                edgePx = 40f,
                maxDeltaPx = 20f,
                enabled = true,
            ),
        )
    }

    @Test
    fun disabledDragDoesNotScroll() {
        assertEquals(
            expected = 0f,
            actual = calculateTypeOrderAutoScrollDelta(
                pointerY = 310f,
                bounds = bounds,
                edgePx = 40f,
                maxDeltaPx = 20f,
                enabled = false,
            ),
        )
    }

    @Test
    fun dividerSeparatesListCardAndWaitingTagForms() {
        assertEquals(true, isTypeOrderDragInUpperRegion(pointerY = 199f, dividerTop = 200f))
        assertEquals(false, isTypeOrderDragInUpperRegion(pointerY = 200f, dividerTop = 200f))
        assertEquals(false, isTypeOrderDragInUpperRegion(pointerY = 240f, dividerTop = 200f))
    }

    @Test
    fun leadingKeyChangeAtAbsoluteStartKeepsTheViewportAnchor() {
        assertEquals(
            TypeOrderLeadingAnchorRequest(index = 0, scrollOffset = 12),
            calculateTypeOrderLeadingAnchorRequest(
                previousFirstKey = "hdr10-plus",
                nextFirstKey = "dolby-vision",
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 12,
            ),
        )
        assertEquals(
            null,
            calculateTypeOrderLeadingAnchorRequest(
                previousFirstKey = "hdr10-plus",
                nextFirstKey = "hdr10-plus",
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 12,
            ),
        )
        assertEquals(
            null,
            calculateTypeOrderLeadingAnchorRequest(
                previousFirstKey = "hdr10-plus",
                nextFirstKey = "dolby-vision",
                firstVisibleItemIndex = 2,
                firstVisibleItemScrollOffset = 12,
            ),
        )
    }

    @Test
    fun detailedCriteriaMutationKeepsTheCurrentAbsoluteViewportSlot() {
        val previous = listOf(
            CrossServerComparisonCriterion.Resolution,
            CrossServerComparisonCriterion.Hdr,
            CrossServerComparisonCriterion.FrameRate,
        )
        val next = listOf(
            CrossServerComparisonCriterion.Hdr,
            CrossServerComparisonCriterion.Resolution,
            CrossServerComparisonCriterion.FrameRate,
        )

        assertEquals(
            TypeOrderLeadingAnchorRequest(index = 7, scrollOffset = 18),
            calculateDetailedCriteriaAnchorRequest(
                previousOrder = previous,
                nextOrder = next,
                firstVisibleItemIndex = 7,
                firstVisibleItemScrollOffset = 18,
            ),
        )
        assertEquals(
            null,
            calculateDetailedCriteriaAnchorRequest(
                previousOrder = previous,
                nextOrder = previous,
                firstVisibleItemIndex = 7,
                firstVisibleItemScrollOffset = 18,
            ),
        )
    }

    @Test
    fun dragSourceHitUsesTheItemsCurrentZoneAndIgnoresStaleBounds() {
        val listSource = TypeOrderDragSourceKey(itemKey = "hdr10", fromList = true)
        val tagSource = TypeOrderDragSourceKey(itemKey = "hdr10", fromList = false)
        val sourceBounds = linkedMapOf(
            listSource to dragSourceBounds(Rect(0f, 0f, 200f, 60f)),
            tagSource to dragSourceBounds(Rect(0f, 100f, 100f, 140f)),
        )

        assertEquals(
            listSource,
            resolveTypeOrderDragSource(
                pointer = Offset(80f, 30f),
                draftKeys = setOf("hdr10"),
                sourceBounds = sourceBounds,
            ),
        )
        assertEquals(
            tagSource,
            resolveTypeOrderDragSource(
                pointer = Offset(80f, 120f),
                draftKeys = emptySet(),
                sourceBounds = sourceBounds,
            ),
        )
        assertEquals(
            null,
            resolveTypeOrderDragSource(
                pointer = Offset(80f, 30f),
                draftKeys = emptySet(),
                sourceBounds = sourceBounds,
            ),
        )
    }

    @Test
    fun listDragSourceOnlyCoversTheExplicitHandle() {
        val source = TypeOrderDragSourceKey(itemKey = "hdr10", fromList = true)
        val handleBounds = Rect(left = 272f, top = 18f, right = 296f, bottom = 42f)
        val sourceBounds = mapOf(source to dragSourceBounds(handleBounds))

        assertEquals(
            null,
            resolveTypeOrderDragSource(
                pointer = Offset(220f, 30f),
                draftKeys = setOf("hdr10"),
                sourceBounds = sourceBounds,
            ),
        )
        assertEquals(
            source,
            resolveTypeOrderDragSource(
                pointer = Offset(284f, 30f),
                draftKeys = setOf("hdr10"),
                sourceBounds = sourceBounds,
            ),
        )
    }

    @Test
    fun sourceRegistryUnregistersOnlyTheDisposedZoneEntry() {
        val listSource = TypeOrderDragSourceKey(itemKey = "hdr10", fromList = true)
        val tagSource = TypeOrderDragSourceKey(itemKey = "hdr10", fromList = false)
        val listBounds = dragSourceBounds(Rect(0f, 0f, 200f, 60f))
        val tagBounds = dragSourceBounds(Rect(0f, 100f, 100f, 140f))

        val registered = updateTypeOrderDragSourceBounds(emptyMap(), listSource, listBounds)
            .let { updateTypeOrderDragSourceBounds(it, tagSource, tagBounds) }
        val afterListDispose = updateTypeOrderDragSourceBounds(registered, listSource, null)

        assertEquals(mapOf(tagSource to tagBounds), afterListDispose)
    }

    @Test
    fun releasePointerPreservesTheOriginalGrabAnchor() {
        assertEquals(
            Offset(40f, 210f),
            calculateTypeOrderReleaseTargetPointer(
                targetBounds = Rect(20f, 180f, 100f, 220f),
                anchorFraction = Offset(0.25f, 0.75f),
            ),
        )
    }

    @Test
    fun cancelRestoresTheStartingOrderForBothOrigins() {
        assertEquals(
            listOf("a", "b", "c"),
            calculateTypeOrderSettledOrder(
                startOrder = listOf("a", "b", "c"),
                item = "b",
                insideList = false,
                insertionIndex = 0,
                commit = false,
            ),
        )
        assertEquals(
            listOf("a", "b"),
            calculateTypeOrderSettledOrder(
                startOrder = listOf("a", "b"),
                item = "c",
                insideList = true,
                insertionIndex = 1,
                commit = false,
            ),
        )
    }

    @Test
    fun commitUsesTheFinalCrossZonePreview() {
        assertEquals(
            listOf("a", "c"),
            calculateTypeOrderSettledOrder(
                startOrder = listOf("a", "b", "c"),
                item = "b",
                insideList = false,
                insertionIndex = 1,
                commit = true,
            ),
        )
        assertEquals(
            listOf("a", "c", "b"),
            calculateTypeOrderSettledOrder(
                startOrder = listOf("a", "b"),
                item = "c",
                insideList = true,
                insertionIndex = 1,
                commit = true,
            ),
        )
    }

    @Test
    fun insertionUsesDraggedCardCenterInsteadOfGrabPointer() {
        val pointerY = 130f
        val draggedCenterY = calculateTypeOrderDraggedCenterY(
            pointerY = pointerY,
            anchorFractionY = 0.9f,
            itemHeight = 60f,
        )
        val visibleSlots = listOf(
            TypeOrderVisibleSlot(baseIndex = 0, centerY = 60f),
            TypeOrderVisibleSlot(baseIndex = 1, centerY = 120f),
        )

        assertEquals(
            1,
            calculateTypeOrderInsertionFromVisibleSlots(
                draggedCenterY = draggedCenterY,
                visibleSlots = visibleSlots,
                baseSize = 2,
                fallbackIndex = 0,
            ),
        )
        assertEquals(
            2,
            calculateTypeOrderInsertionFromVisibleSlots(
                draggedCenterY = pointerY,
                visibleSlots = visibleSlots,
                baseSize = 2,
                fallbackIndex = 0,
            ),
        )
    }

    @Test
    fun everyDraggedItemCanResolveToEveryInsertionSlotWithoutChangingOtherOrder() {
        val startOrder = listOf("a", "b", "c", "d", "e")
        startOrder.forEach { item ->
            val baseOrder = startOrder.filterNot { it == item }
            val visibleSlots = baseOrder.indices.map { index ->
                TypeOrderVisibleSlot(baseIndex = index, centerY = 30f + index * 60f)
            }
            for (targetIndex in 0..baseOrder.size) {
                val draggedCenterY = when (targetIndex) {
                    0 -> visibleSlots.first().centerY - 1f
                    baseOrder.size -> visibleSlots.last().centerY + 1f
                    else -> (visibleSlots[targetIndex - 1].centerY + visibleSlots[targetIndex].centerY) / 2f
                }
                val insertion = calculateTypeOrderInsertionFromVisibleSlots(
                    draggedCenterY = draggedCenterY,
                    visibleSlots = visibleSlots,
                    baseSize = baseOrder.size,
                    fallbackIndex = startOrder.indexOf(item),
                )
                val preview = calculateTypeOrderPreviewOrder(
                    startOrder = startOrder,
                    item = item,
                    insideList = true,
                    insertionIndex = insertion,
                )

                assertEquals(targetIndex, insertion, "dragged=$item target=$targetIndex")
                assertEquals(item, preview[targetIndex])
                assertEquals(baseOrder, preview.filterNot { it == item })
            }
        }
    }

    @Test
    fun rowTranslationUsesPreviewAndCurrentLazySlotIndices() {
        val listPreview = listOf("b", "a", "c")
        assertEquals(
            -1,
            calculateTypeOrderRowOffsetSlots(
                startOrder = listOf("a", "b", "c"),
                previewOrder = listPreview,
                item = "b",
                activeItem = "a",
                sourceCollapsed = false,
            ),
        )
        assertEquals(
            0,
            calculateTypeOrderRowOffsetSlots(
                startOrder = listOf("a", "b", "c"),
                previewOrder = listPreview,
                item = "c",
                activeItem = "a",
                sourceCollapsed = false,
            ),
        )
        assertEquals(
            1,
            calculateTypeOrderRowOffsetSlots(
                startOrder = listOf("a", "b"),
                previewOrder = listOf("a", "c", "b"),
                item = "b",
                activeItem = "c",
                sourceCollapsed = false,
            ),
        )
        assertEquals(
            0,
            calculateTypeOrderRowOffsetSlots(
                startOrder = listOf("a", "b", "c"),
                previewOrder = listOf("a", "c"),
                item = "c",
                activeItem = "b",
                sourceCollapsed = true,
            ),
        )
    }

    @Test
    fun liveVisibleSlotsOnlyAdvanceInsertionThroughTheCurrentViewport() {
        val visibleSlots = listOf(
            TypeOrderVisibleSlot(baseIndex = 3, centerY = 30f),
            TypeOrderVisibleSlot(baseIndex = 4, centerY = 90f),
            TypeOrderVisibleSlot(baseIndex = 5, centerY = 150f),
        )

        assertEquals(
            3,
            calculateTypeOrderInsertionFromVisibleSlots(
                draggedCenterY = 20f,
                visibleSlots = visibleSlots,
                baseSize = 10,
                fallbackIndex = 4,
            ),
        )
        assertEquals(
            4,
            calculateTypeOrderInsertionFromVisibleSlots(
                draggedCenterY = 60f,
                visibleSlots = visibleSlots,
                baseSize = 10,
                fallbackIndex = 4,
            ),
        )
        assertEquals(
            6,
            calculateTypeOrderInsertionFromVisibleSlots(
                draggedCenterY = 170f,
                visibleSlots = visibleSlots,
                baseSize = 10,
                fallbackIndex = 4,
            ),
        )
    }

    @Test
    fun releaseCenterUsesTheActiveStartOrderSlotForEveryMoveDirection() {
        assertEquals(
            414f,
            calculateTypeOrderReleaseCenterY(
                insertionIndex = 1,
                originIndex = 0,
                sourceOccupiesLayoutSlot = true,
                activeLayoutCenterY = 350f,
                visibleSlots = listOf(TypeOrderVisibleSlot(baseIndex = 0, centerY = 414f)),
                slotExtent = 64f,
                fallbackCenterY = null,
            ),
        )
        assertEquals(
            350f,
            calculateTypeOrderReleaseCenterY(
                insertionIndex = 0,
                originIndex = 1,
                sourceOccupiesLayoutSlot = true,
                activeLayoutCenterY = 414f,
                visibleSlots = listOf(TypeOrderVisibleSlot(baseIndex = 0, centerY = 350f)),
                slotExtent = 64f,
                fallbackCenterY = null,
            ),
        )
        assertEquals(
            350f,
            calculateTypeOrderReleaseCenterY(
                insertionIndex = 0,
                originIndex = 0,
                sourceOccupiesLayoutSlot = true,
                activeLayoutCenterY = 350f,
                visibleSlots = listOf(TypeOrderVisibleSlot(baseIndex = 0, centerY = 414f)),
                slotExtent = 64f,
                fallbackCenterY = null,
            ),
        )
    }

    @Test
    fun releaseCenterUsesTheReferencesPhysicalSlotWhenTheSourceIsNotVisible() {
        assertEquals(
            414f,
            calculateTypeOrderReleaseCenterY(
                insertionIndex = 1,
                originIndex = 0,
                sourceOccupiesLayoutSlot = true,
                activeLayoutCenterY = null,
                visibleSlots = listOf(TypeOrderVisibleSlot(baseIndex = 0, centerY = 414f)),
                slotExtent = 64f,
                fallbackCenterY = null,
            ),
        )
        assertEquals(
            414f,
            calculateTypeOrderReleaseCenterY(
                insertionIndex = 1,
                originIndex = -1,
                sourceOccupiesLayoutSlot = false,
                activeLayoutCenterY = null,
                visibleSlots = listOf(TypeOrderVisibleSlot(baseIndex = 0, centerY = 350f)),
                slotExtent = 64f,
                fallbackCenterY = null,
            ),
        )
        assertEquals(
            350f,
            calculateTypeOrderReleaseCenterY(
                insertionIndex = 0,
                originIndex = -1,
                sourceOccupiesLayoutSlot = false,
                activeLayoutCenterY = null,
                visibleSlots = emptyList(),
                slotExtent = 64f,
                fallbackCenterY = 350f,
            ),
        )
    }
}
