package me.paxton.yanamix.danmaku.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class TraditionalToSimplifiedTest {

    @Test
    fun convertsCommonTraditionalChars() {
        assertEquals("这是弹幕", TraditionalToSimplified.convert("這是彈幕"))
        assertEquals("国家", TraditionalToSimplified.convert("國家"))
        assertEquals("学习", TraditionalToSimplified.convert("學習"))
    }

    @Test
    fun convertsHongKongTaiwanVariantChars() {
        // 港台地区繁体变体字（OpenCC hk2s/tw2s 字符级）：大陆繁体表常缺。
        assertEquals("在线", TraditionalToSimplified.convert("在綫"))
        assertEquals("起床", TraditionalToSimplified.convert("起牀"))
        assertEquals("群体", TraditionalToSimplified.convert("羣體"))
        assertEquals("山峰", TraditionalToSimplified.convert("山峯"))
        assertEquals("因为", TraditionalToSimplified.convert("因爲"))
        assertEquals("里面", TraditionalToSimplified.convert("裏麵"))
        assertEquals("保卫", TraditionalToSimplified.convert("保衞"))
    }

    @Test
    fun leavesSimplifiedAndNonChineseUntouched() {
        // 已是简体 / 英数 / emoji / 标点 原样保留。
        assertEquals("已经是简体 abc 123 🎉!", TraditionalToSimplified.convert("已经是简体 abc 123 🎉!"))
    }

    @Test
    fun mixedTextConvertsOnlyTraditional() {
        assertEquals("简体与繁体混合", TraditionalToSimplified.convert("简体與繁體混合"))
    }

    @Test
    fun returnsSameInstanceWhenNothingToConvert() {
        // 无可转字符时返回原串本身（不分配新对象），渲染热路径友好。
        val input = "all simplified 简体"
        assertSame(input, TraditionalToSimplified.convert(input))
    }

    @Test
    fun emptyStringPassesThrough() {
        assertEquals("", TraditionalToSimplified.convert(""))
    }
}
