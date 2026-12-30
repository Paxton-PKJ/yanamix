package me.paxton.yanamix.danmaku.ui

import me.paxton.yanamix.danmaku.api.Danmaku
import me.paxton.yanamix.danmaku.api.DanmakuLocation

/**
 * 装载期构建、tick/seek/notice 复用的**弹幕时间索引**：按「有效入场时间」（playTime + 确定性错峰）稳定排序的
 * 条目表 + 与之平行的**预计算键**与**滚动字符长度前缀最大值**。
 *
 * 为什么把它独立出来：同一份匹配结果会经历「装载一次 + 每次 seek 一次」的使用。历史实现在每处都重新
 * `sortedBy { effectiveEntryBaseMs(it) }` 并重新计算错峰 hash；本索引把排序、错峰 hash 与稳定顺序固定成
 * 装载期一次的数据结构，seek 只换位置、**复用同一实例**（见 [DanmakuHostState.seek]）。
 *
 * 稳定顺序：与历史 `sortedBy { effectiveEntryBaseMs(it) }` 同键、同稳定性（同键条目保持**输入顺序**），
 * 故发射顺序、错峰语义与 offset 语义都不因引入索引而改变。
 *
 * 键是 Long 且升序，故「首个键 >= 门槛」用二分（[firstIndexAtOrAfter]）；门槛若由精确 Double 位置派生，
 * 由调用方先取整到 Long 再做同等比较。
 *
 * 滚动码点统计：仅对 [DanmakuLocation.ROLLING] 记录 `displayText(convertToSimplified = false)` 的 Unicode
 * 码点数（[me.paxton.yanamix.danmaku.api.TraditionalToSimplified.convert] 严格 BMP 逐字 1:1 映射，不改变
 * 码点数），固定弹幕记 0；[prefixMaxRollingCodePoints] 为 `[0..i]` 的码点数前缀最大值，[uniqueRollingCodePoints]
 * 为本批数据全部滚动弹幕中实际出现的不重复 Unicode 码点集合，供 `DanmakuHostState` 在当前字体世代按真实内容
 * 懒校准单码点宽度上界并严格保真地剪枝过期历史条目。
 */
internal class DanmakuTimelineIndex private constructor(
    /** 按 [effectiveEntryBaseMs] 升序排列的弹幕条目（同键保持输入顺序）。 */
    val entries: List<Danmaku>,
    /** 与 [entries] 平行的有效入场键（不含 globalOffsetMs；offset 是全局均匀平移，不改变相对顺序）。 */
    val effectiveEntryBaseMs: LongArray,
    /** 与 [entries] 平行的滚动弹幕显示文本 Unicode 码点数（固定弹幕为 0）。 */
    val rollingCodePointCounts: IntArray,
    /** 与 [entries] 平行的前缀最大滚动码点数（`prefixMaxRollingCodePoints[i] = max(rollingCodePointCounts[0..i])`）。 */
    val prefixMaxRollingCodePoints: IntArray,
    /** 本批数据全部滚动弹幕原始显示文本中出现的不重复 Unicode 码点集合（用于按真实内容校准字体宽度上界）。 */
    val uniqueRollingCodePoints: IntArray,
) {

    val size: Int get() = entries.size

    /**
     * 首个「有效入场键 >= [minKey]」的下标；全部键都小于 [minKey] 时返回 [size]（即越界哨兵，调用方据此
     * 判「无后续条目」）。二分：键严格升序（同键相邻），故等价于历史 `indexOfFirst { base >= minKey }`
     * 的线性查找结果，但不重扫前缀。
     */
    fun firstIndexAtOrAfter(minKey: Long): Int {
        var lo = 0
        var hi = effectiveEntryBaseMs.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (effectiveEntryBaseMs[mid] < minKey) lo = mid + 1 else hi = mid
        }
        return lo
    }

    companion object {
        /** 空索引（未装载/已清空数据）。语义等同「没有可发射条目」。 */
        val EMPTY = DanmakuTimelineIndex(
            entries = emptyList(),
            effectiveEntryBaseMs = LongArray(0),
            rollingCodePointCounts = IntArray(0),
            prefixMaxRollingCodePoints = IntArray(0),
            uniqueRollingCodePoints = IntArray(0),
        )

        /**
         * 构建索引。[keyOf] 对每条**只调用一次**（错峰 hash 不在排序与取键之间重复计算）。
         * 排序稳定性来自 Kotlin [sortedBy]（同历史实现），同键条目保持输入相对顺序。
         */
        fun build(source: List<Danmaku>, keyOf: (Danmaku) -> Long): DanmakuTimelineIndex {
            if (source.isEmpty()) return EMPTY
            val keysByInputOrder = LongArray(source.size) { keyOf(source[it]) }
            val sortedInputIndices = source.indices.sortedBy { keysByInputOrder[it] }
            val entries = ArrayList<Danmaku>(source.size)
            val keys = LongArray(source.size)
            val rollingCounts = IntArray(source.size)
            val prefixMaxCounts = IntArray(source.size)
            val asciiSeen = BooleanArray(128)
            var asciiUniqueCount = 0
            val nonAsciiUnique = HashSet<Int>()
            var runningMax = 0
            for (position in sortedInputIndices.indices) {
                val inputIndex = sortedInputIndices[position]
                val danmaku = source[inputIndex]
                entries.add(danmaku)
                keys[position] = keysByInputOrder[inputIndex]
                val cpCount = if (danmaku.location == DanmakuLocation.ROLLING) {
                    val display = danmaku.displayText(convertToSimplified = false)
                    var count = 0
                    forEachCodePoint(display) { cp ->
                        count++
                        if (cp < 128) {
                            if (!asciiSeen[cp]) {
                                asciiSeen[cp] = true
                                asciiUniqueCount++
                            }
                        } else {
                            nonAsciiUnique.add(cp)
                        }
                    }
                    count
                } else {
                    0
                }
                rollingCounts[position] = cpCount
                if (cpCount > runningMax) runningMax = cpCount
                prefixMaxCounts[position] = runningMax
            }
            val uniqueCodePoints = IntArray(asciiUniqueCount + nonAsciiUnique.size)
            var writePos = 0
            for (cp in 0 until 128) {
                if (asciiSeen[cp]) {
                    uniqueCodePoints[writePos++] = cp
                }
            }
            for (cp in nonAsciiUnique) {
                uniqueCodePoints[writePos++] = cp
            }
            return DanmakuTimelineIndex(entries, keys, rollingCounts, prefixMaxCounts, uniqueCodePoints)
        }
    }
}

internal inline fun forEachCodePoint(text: String, action: (Int) -> Unit) {
    var i = 0
    val len = text.length
    while (i < len) {
        val ch = text[i]
        val cp = if (ch.isHighSurrogate() && i + 1 < len && text[i + 1].isLowSurrogate()) {
            val high = ch.code
            val low = text[i + 1].code
            i += 2
            0x10000 + ((high - 0xD800) shl 10) + (low - 0xDC00)
        } else {
            i += 1
            ch.code
        }
        action(cp)
    }
}

internal fun countCodePoints(text: String): Int {
    var count = 0
    forEachCodePoint(text) { count++ }
    return count
}

internal fun codePointToString(codePoint: Int): String =
    if (codePoint <= 0xFFFF) {
        codePoint.toChar().toString()
    } else {
        val offset = codePoint - 0x10000
        val high = ((offset ushr 10) + 0xD800).toChar()
        val low = ((offset and 0x3FF) + 0xDC00).toChar()
        charArrayOf(high, low).concatToString()
    }
