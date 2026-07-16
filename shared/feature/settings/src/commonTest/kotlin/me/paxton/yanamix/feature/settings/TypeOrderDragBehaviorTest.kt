package me.paxton.yanamix.feature.settings

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import me.paxton.yanamix.domain.settings.CrossServerComparisonCriterion
import kotlin.test.Test
import kotlin.test.assertEquals

class TypeOrderDragBehaviorTest {
    private val bounds = Rect(left = 0f, top = 100f, right = 320f, bottom = 300f)
    private val frozenSlots = TypeOrderSlotGeometry(
        referenceSlotIndex = 0,
        referenceCenterY = 30f,
        slotExtentPx = 60f,
    )

    private fun dragSourceBounds(
        hitBounds: Rect,
        contentBounds: Rect = hitBounds,
        slotIndex: Int? = null,
    ) = TypeOrderDragSourceBounds(
        hitBounds = hitBounds,
        contentBounds = contentBounds,
        slotIndex = slotIndex,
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
    fun dragAboveDividerIsAListCard() {
        assertEquals(true, isTypeOrderDragInUpperRegion(pointerY = 199f, dividerTop = 200f))
    }

    @Test
    fun dragOnOrBelowDividerIsAWaitingTag() {
        assertEquals(false, isTypeOrderDragInUpperRegion(pointerY = 200f, dividerTop = 200f))
        assertEquals(false, isTypeOrderDragInUpperRegion(pointerY = 240f, dividerTop = 200f))
    }

    @Test
    fun changingTheLeadingKeyKeepsTheViewportAtIndexZeroForButtonMoves() {
        assertEquals(
            TypeOrderLeadingAnchorRequest(index = 0, scrollOffset = 12),
            calculateTypeOrderLeadingAnchorRequest(
                previousFirstKey = "hdr10-plus",
                nextFirstKey = "dolby-vision",
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 12,
            ),
        )
    }

    @Test
    fun unchangedLeadingKeyDoesNotRequestAViewportReset() {
        assertEquals(
            null,
            calculateTypeOrderLeadingAnchorRequest(
                previousFirstKey = "hdr10-plus",
                nextFirstKey = "hdr10-plus",
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 12,
            ),
        )
    }

    @Test
    fun scrolledViewportIsNotForcedBackToTheAbsoluteFirstItem() {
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
    fun detailedCriteriaSwapAnchorsTheCurrentAbsoluteViewportSlot() {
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
    }

    @Test
    fun detailedCriteriaMutationDoesNotAnchorWhenVisibleItemIsUnchanged() {
        val order = listOf(
            CrossServerComparisonCriterion.Resolution,
            CrossServerComparisonCriterion.Hdr,
            CrossServerComparisonCriterion.FrameRate,
        )
        val next = listOf(
            CrossServerComparisonCriterion.Resolution,
            CrossServerComparisonCriterion.Hdr,
            CrossServerComparisonCriterion.FrameRate,
        )

        assertEquals(
            null,
            calculateDetailedCriteriaAnchorRequest(
                previousOrder = order,
                nextOrder = next,
                firstVisibleItemIndex = 7,
                firstVisibleItemScrollOffset = 18,
            ),
        )
    }

    @Test
    fun detailedCriteriaSwapKeepsAbsoluteViewportSlotWhenVisibleCriterionMovesUp() {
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
    fun listDragSourceOnlyCoversTheExplicitHandleAndNotTheMoveButtons() {
        val listSource = TypeOrderDragSourceKey(itemKey = "hdr10", fromList = true)
        val dragHandleBounds = Rect(left = 272f, top = 18f, right = 296f, bottom = 42f)

        assertEquals(
            null,
            resolveTypeOrderDragSource(
                pointer = Offset(220f, 30f),
                draftKeys = setOf("hdr10"),
                sourceBounds = mapOf(listSource to dragSourceBounds(dragHandleBounds)),
            ),
        )
        assertEquals(
            listSource,
            resolveTypeOrderDragSource(
                pointer = Offset(284f, 30f),
                draftKeys = setOf("hdr10"),
                sourceBounds = mapOf(listSource to dragSourceBounds(dragHandleBounds)),
            ),
        )
    }

    @Test
    fun dragSessionUsesTheCardBoundsForItsGrabAnchor() {
        val rowBounds = Rect(left = 0f, top = 100f, right = 320f, bottom = 164f)
        val handleBounds = Rect(left = 272f, top = 120f, right = 296f, bottom = 144f)
        val session = startTypeOrderDragSession(
            item = "a",
            draft = listOf("a", "b", "c"),
            fromList = true,
            pointer = Offset(284f, 132f),
            sourceBounds = rowBounds,
        )

        assertEquals(0.5f, session.anchorFraction.y)
        assertEquals(64f, session.listItemHeightPx)
        assertEquals(true, handleBounds.contains(Offset(284f, 132f)))
    }

    @Test
    fun listReleaseTargetWaitsForTheFinalInsertionSlot() {
        val source = TypeOrderDragSourceKey(itemKey = "a", fromList = true)
        val oldSlot = Rect(0f, 0f, 320f, 60f)
        val finalSlot = Rect(0f, 60f, 320f, 120f)

        assertEquals(
            null,
            resolveTypeOrderReleaseTargetBounds(
                itemKey = "a",
                insideList = true,
                insertionIndex = 1,
                sourceBounds = mapOf(source to dragSourceBounds(oldSlot, slotIndex = 0)),
            ),
        )
        assertEquals(
            finalSlot,
            resolveTypeOrderReleaseTargetBounds(
                itemKey = "a",
                insideList = true,
                insertionIndex = 1,
                sourceBounds = mapOf(source to dragSourceBounds(finalSlot, slotIndex = 1)),
            ),
        )
    }

    @Test
    fun tagReleaseUsesTheRealTagBounds() {
        val source = TypeOrderDragSourceKey(itemKey = "a", fromList = false)
        val tagBounds = Rect(20f, 180f, 100f, 220f)

        assertEquals(
            tagBounds,
            resolveTypeOrderReleaseTargetBounds(
                itemKey = "a",
                insideList = false,
                insertionIndex = 0,
                sourceBounds = mapOf(source to dragSourceBounds(tagBounds)),
            ),
        )
        assertEquals(
            Offset(40f, 210f),
            calculateTypeOrderReleaseTargetPointer(
                targetBounds = tagBounds,
                anchorFraction = Offset(0.25f, 0.75f),
            ),
        )
    }

    @Test
    fun cancellingAListDragReturnsToItsOriginalListSlotAndOrder() {
        val session = startTypeOrderDragSession(
            item = "b",
            draft = listOf("a", "b", "c"),
            fromList = true,
            pointer = Offset(200f, 190f),
            sourceBounds = Rect(0f, 60f, 320f, 120f),
            slotGeometry = frozenSlots,
        ).copy(
            insideList = false,
            insertionIndex = 0,
        )

        val release = createTypeOrderReleaseAnimation(session, commit = false)

        assertEquals(listOf("a", "b", "c"), release.finalDraft)
        assertEquals(true, release.insideList)
        assertEquals(1, release.insertionIndex)
    }

    @Test
    fun cancellingATagDragReturnsToTheTagFlow() {
        val session = startTypeOrderDragSession(
            item = "c",
            draft = listOf("a", "b"),
            fromList = false,
            pointer = Offset(80f, 200f),
            sourceBounds = Rect(20f, 180f, 100f, 220f),
            slotGeometry = frozenSlots,
        ).copy(
            insideList = true,
            insertionIndex = 1,
        )

        val release = createTypeOrderReleaseAnimation(session, commit = false)

        assertEquals(listOf("a", "b"), release.finalDraft)
        assertEquals(false, release.insideList)
    }

    @Test
    fun frozenSlotsResolveEveryInsertionPositionWithoutReadingPreviewLayout() {
        val baseSlotIndices = listOf(0, 1, 2)

        assertEquals(0, calculateTypeOrderInsertionIndex(10f, baseSlotIndices, frozenSlots, 0f, 0))
        assertEquals(1, calculateTypeOrderInsertionIndex(60f, baseSlotIndices, frozenSlots, 0f, 0))
        assertEquals(2, calculateTypeOrderInsertionIndex(120f, baseSlotIndices, frozenSlots, 0f, 0))
        assertEquals(3, calculateTypeOrderInsertionIndex(180f, baseSlotIndices, frozenSlots, 0f, 0))
    }

    @Test
    fun emptyBaseOrderInsertsAtStartWithoutSlotGeometry() {
        assertEquals(
            expected = 0,
            actual = calculateTypeOrderInsertionIndex(
                draggedCenterY = 120f,
                baseSlotIndices = emptyList(),
                slotGeometry = null,
                scrollDisplacementPx = 0f,
                fallbackIndex = 0,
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
        val slots = TypeOrderSlotGeometry(0, 60f, 60f)

        assertEquals(
            1,
            calculateTypeOrderInsertionIndex(draggedCenterY, listOf(0, 1), slots, 0f, 0),
        )
        assertEquals(
            2,
            calculateTypeOrderInsertionIndex(pointerY, listOf(0, 1), slots, 0f, 0),
        )
    }

    @Test
    fun samePointerTargetDoesNotChangeWhenTheLazyLayoutTemporarilyShiftsAllRows() {
        val session = startTypeOrderDragSession(
            item = "a",
            draft = listOf("a", "b", "c"),
            fromList = true,
            pointer = Offset(160f, 30f),
            sourceBounds = Rect(0f, 0f, 320f, 60f),
            slotGeometry = frozenSlots,
        )
        val first = resolveTypeOrderDragPlacement(session.copy(reorderPending = true), draggedCenterY = 120f)
        val repeated = resolveTypeOrderDragPlacement(first, draggedCenterY = 120f)

        assertEquals(1, first.insertionIndex)
        assertEquals(first, repeated)
        assertEquals(listOf("b", "a", "c"), repeated.previewDraft())
    }

    @Test
    fun autoScrollDisplacementMovesFrozenSlotsWithoutChangingTheirIdentity() {
        val baseSlotIndices = listOf(0, 1, 2, 3)

        assertEquals(1, calculateTypeOrderInsertionIndex(60f, baseSlotIndices, frozenSlots, 0f, 0))
        assertEquals(2, calculateTypeOrderInsertionIndex(60f, baseSlotIndices, frozenSlots, 60f, 0))
        assertEquals(0, calculateTypeOrderInsertionIndex(60f, baseSlotIndices, frozenSlots, -60f, 0))
    }

    @Test
    fun everyDraggedItemCanResolveToEveryInsertionSlotWithoutChangingOtherOrder() {
        val draft = listOf("a", "b", "c", "d", "e")
        draft.indices.forEach { draggedIndex ->
            val item = draft[draggedIndex]
            val session = startTypeOrderDragSession(
                item = item,
                draft = draft,
                fromList = true,
                pointer = Offset.Zero,
                sourceBounds = Rect(0f, 0f, 320f, 60f),
                slotGeometry = frozenSlots,
            )
            val candidateCenters = session.baseSlotIndices.map { slotIndex -> 30f + slotIndex * 60f }
            for (targetIndex in 0..session.baseDraft.size) {
                val draggedCenterY = when (targetIndex) {
                    0 -> candidateCenters.first() - 1f
                    session.baseDraft.size -> candidateCenters.last() + 1f
                    else -> (candidateCenters[targetIndex - 1] + candidateCenters[targetIndex]) / 2f
                }
                val resolved = resolveTypeOrderDragPlacement(
                    session = session.copy(reorderPending = true),
                    draggedCenterY = draggedCenterY,
                )

                assertEquals(targetIndex, resolved.insertionIndex, "dragged=$item target=$targetIndex")
                assertEquals(item, resolved.previewDraft()[targetIndex])
                assertEquals(session.baseDraft, resolved.previewDraft().filterNot { it == item })
            }
        }
    }

    @Test
    fun listDragOutsideListBecomesTagAndLeavesTheListImmediately() {
        val session = startTypeOrderDragSession(
            item = "b",
            draft = listOf("a", "b", "c"),
            fromList = true,
            pointer = Offset(80f, 140f),
            sourceBounds = Rect(0f, 100f, 240f, 160f),
        ).copy(
            insideList = false,
            insertionIndex = 1,
        )

        assertEquals(listOf("a", "c"), session.previewDraft())
        assertEquals(listOf("a", "c"), session.displayDraft())
    }

    @Test
    fun tagDragOnlyCreatesListPlaceholderWhileInsideList() {
        val outside = startTypeOrderDragSession(
            item = "c",
            draft = listOf("a", "b"),
            fromList = false,
            pointer = Offset(80f, 340f),
            sourceBounds = Rect(40f, 320f, 120f, 360f),
        )

        assertEquals(listOf("a", "b"), outside.previewDraft())
        assertEquals(listOf("a", "b"), outside.displayDraft())

        val inside = outside.copy(insideList = true, insertionIndex = 1)
        assertEquals(listOf("a", "c", "b"), inside.previewDraft())
        assertEquals(listOf("a", "c", "b"), inside.displayDraft())
    }

    @Test
    fun listDragKeepsItemInBothDraftsWhileInsideList() {
        val session = startTypeOrderDragSession(
            item = "b",
            draft = listOf("a", "b", "c"),
            fromList = true,
            pointer = Offset(80f, 140f),
            sourceBounds = Rect(0f, 100f, 240f, 160f),
        ).copy(
            insideList = true,
            insertionIndex = 2,
        )

        assertEquals(listOf("a", "c", "b"), session.previewDraft())
        assertEquals(listOf("a", "c", "b"), session.displayDraft())
    }

    @Test
    fun listDragStartsWithSourceRemovedFromBaseAndOriginalInsertionSlot() {
        val session = startTypeOrderDragSession(
            item = "c",
            draft = listOf("a", "b", "c", "d"),
            fromList = true,
            pointer = Offset(80f, 260f),
            sourceBounds = Rect(0f, 220f, 240f, 280f),
        )

        assertEquals(listOf("a", "b", "d"), session.baseDraft)
        assertEquals(2, session.insertionIndex)
        assertEquals(listOf("a", "b", "c", "d"), session.previewDraft())
    }

    @Test
    fun tagDragLeavingListRemovesTemporaryListItem() {
        val session = startTypeOrderDragSession(
            item = "c",
            draft = listOf("a", "b"),
            fromList = false,
            pointer = Offset(80f, 340f),
            sourceBounds = Rect(40f, 320f, 120f, 360f),
        ).copy(insideList = false, insertionIndex = 1)

        assertEquals(listOf("a", "b"), session.previewDraft())
        assertEquals(listOf("a", "b"), session.displayDraft())
    }

    @Test
    fun oneReferenceSlotCreatesOverlayTracksForEveryNonActiveRow() {
        val geometry = calculateTypeOrderDisplacedItemGeometry(
            draft = listOf("a", "b", "c", "d", "e"),
            excludedItems = setOf("c"),
            referenceSlotIndex = 3,
            referenceBounds = Rect(20f, 300f, 220f, 360f),
            slotExtentPx = 64f,
        )

        assertEquals(setOf("a", "b", "d", "e"), geometry.keys)
        assertEquals(Rect(20f, 108f, 220f, 168f), geometry.getValue("a").startBounds)
        assertEquals(Rect(20f, 172f, 220f, 232f), geometry.getValue("b").startBounds)
        assertEquals(Rect(20f, 300f, 220f, 360f), geometry.getValue("d").startBounds)
        assertEquals(Rect(20f, 364f, 220f, 424f), geometry.getValue("e").startBounds)
        assertEquals(0, geometry.getValue("a").startIndex)
        assertEquals(4, geometry.getValue("e").startIndex)
    }
}
