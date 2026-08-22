package me.paxton.yanamix.feature.iconmanagement

import kotlin.test.Test
import kotlin.test.assertEquals

class IconPackIndicatorPivotTest {
    @Test
    fun switchingLeftCompressesOldBarLeftwardAndGrowsNewBarLeftward() {
        // 向左切换：旧横条锚左端（右端往左压缩消失），新横条锚右端（左端往左伸长出现）。
        assertEquals(0f, iconPackIndicatorPivotX(selected = false, switchingLeft = true), "旧横条应锚左端")
        assertEquals(1f, iconPackIndicatorPivotX(selected = true, switchingLeft = true), "新横条应锚右端")
    }

    @Test
    fun switchingRightMirrorsTheDirection() {
        assertEquals(1f, iconPackIndicatorPivotX(selected = false, switchingLeft = false), "旧横条应锚右端")
        assertEquals(0f, iconPackIndicatorPivotX(selected = true, switchingLeft = false), "新横条应锚左端")
    }
}
