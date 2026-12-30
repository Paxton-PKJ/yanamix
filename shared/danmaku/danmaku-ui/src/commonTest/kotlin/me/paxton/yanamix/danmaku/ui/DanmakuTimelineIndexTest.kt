package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation
import me.paxton.yanamix.danmaku.api.DanmakuSpan
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * R7：[DanmakuTimelineIndex] 是「装载期一次构建、seek 复用」的排序 + 预计算键数据结构。本文件只断言它的
 * 纯数据契约（排序键、同键稳定顺序、键只算一次、二分下界），不涉及 Host 的发射/回补行为（那些见
 * `DanmakuSeekBackfillTest` 与 `DanmakuSeekIndexReuseTest`）。
 */
class DanmakuTimelineIndexTest {

    private fun danmaku(id: String) = Danmaku(
        id = id, providerId = "r7", playTimeMs = 0L,
        color = 0xFFFFFF, text = id, location = DanmakuLocation.TOP,
    )

    @Test
    fun build_sortsByKey_andKeepsInputOrderForEqualKeys() {
        val a = danmaku("a")
        val b = danmaku("b")
        val c = danmaku("c")
        val d = danmaku("d")
        val keys = mapOf("a" to 20L, "b" to 10L, "c" to 20L, "d" to 30L)

        val index = DanmakuTimelineIndex.build(listOf(a, b, c, d)) { keys.getValue(it.id) }

        // 同键（a/c，均 20）保持**输入顺序**：与历史 `sortedBy { effectiveEntryBaseMs(it) }` 的稳定性一致。
        assertEquals(listOf("b", "a", "c", "d"), index.entries.map { it.id })
        assertContentEquals(longArrayOf(10L, 20L, 20L, 30L), index.effectiveEntryBaseMs)
    }

    @Test
    fun build_evaluatesTheKeyOncePerItem() {
        // 键（含错峰 hash 的调用方口径）在构建期每条只算一次，不在排序与取键之间重复计算。
        var keyEvaluations = 0
        val source = (0 until 5).map { danmaku("d$it") }
        DanmakuTimelineIndex.build(source) { keyEvaluations++; it.id.length.toLong() }
        assertEquals(source.size, keyEvaluations)
    }

    @Test
    fun firstIndexAtOrAfter_returnsTheLowerBoundOfTheSortedKeys() {
        val source = listOf(danmaku("a"), danmaku("b"), danmaku("c"), danmaku("d"))
        val keys = mapOf("a" to 10L, "b" to 20L, "c" to 20L, "d" to 30L)
        val index = DanmakuTimelineIndex.build(source) { keys.getValue(it.id) }

        assertEquals(0, index.firstIndexAtOrAfter(Long.MIN_VALUE), "低于所有键 → 首个下标")
        assertEquals(0, index.firstIndexAtOrAfter(9L))
        assertEquals(0, index.firstIndexAtOrAfter(10L), "恰等于首键 → 该键下标")
        assertEquals(1, index.firstIndexAtOrAfter(11L), "落在两键之间 → 下一个键的下标")
        assertEquals(1, index.firstIndexAtOrAfter(20L), "等于重复键 → 该重复段的首个下标")
        assertEquals(3, index.firstIndexAtOrAfter(21L))
        assertEquals(3, index.firstIndexAtOrAfter(30L))
        assertEquals(index.size, index.firstIndexAtOrAfter(31L), "高于所有键 → size 哨兵")
        assertEquals(index.size, index.firstIndexAtOrAfter(Long.MAX_VALUE))
    }

    @Test
    fun emptyIndex_hasNoEntriesAndNoUpcomingIndex() {
        val index = DanmakuTimelineIndex.build(emptyList()) { 0L }
        assertEquals(0, index.size)
        assertEquals(0, index.firstIndexAtOrAfter(Long.MIN_VALUE))
        assertEquals(0, index.firstIndexAtOrAfter(0L))
        assertEquals(DanmakuTimelineIndex.EMPTY.size, index.size)
        assertEquals(0, index.rollingCodePointCounts.size)
        assertEquals(0, index.prefixMaxRollingCodePoints.size)
        assertEquals(0, index.uniqueRollingCodePoints.size)
    }

    @Test
    fun build_computesRollingCodePointCountsPrefixMaxAndUniqueCodePointsInSortedOrder() {
        val fixedLong = Danmaku(
            id = "fixed",
            providerId = "r7",
            playTimeMs = 10L,
            color = 0xFFFFFF,
            text = "fixed-comment-with-very-long-text",
            location = DanmakuLocation.TOP,
        )
        val rollingShort = Danmaku(
            id = "short",
            providerId = "r7",
            playTimeMs = 20L,
            color = 0xFFFFFF,
            text = "a😀c", // 3 code points, 4 UTF-16 chars
            location = DanmakuLocation.ROLLING,
        )
        val rollingRich = Danmaku(
            id = "rich",
            providerId = "r7",
            playTimeMs = 30L,
            color = 0xFFFFFF,
            text = "ignored-raw",
            richContent = listOf(
                DanmakuSpan.Text("hello"),
                DanmakuSpan.Emoji("smile"),
                DanmakuSpan.StyledRun("world!"),
            ),
            location = DanmakuLocation.ROLLING,
        )
        val rollingShorterAfter = Danmaku(
            id = "after",
            providerId = "r7",
            playTimeMs = 40L,
            color = 0xFFFFFF,
            text = "\uD883\uDEDE!", // 𰻞 (U+30EDE) + '!' = 2 code points
            location = DanmakuLocation.ROLLING,
        )

        val index = DanmakuTimelineIndex.build(
            listOf(rollingShorterAfter, rollingRich, fixedLong, rollingShort),
        ) { it.playTimeMs }

        assertEquals(listOf("fixed", "short", "rich", "after"), index.entries.map { it.id })
        assertContentEquals(intArrayOf(0, 3, 11, 2), index.rollingCodePointCounts)
        assertContentEquals(intArrayOf(0, 3, 11, 11), index.prefixMaxRollingCodePoints)
        val expectedUnique = setOf(
            'a'.code, 0x1F600, 'c'.code,
            'h'.code, 'e'.code, 'l'.code, 'o'.code, 'w'.code, 'r'.code, 'd'.code, '!'.code,
            0x30EDE,
        )
        assertEquals(expectedUnique, index.uniqueRollingCodePoints.toSet())
    }
}
