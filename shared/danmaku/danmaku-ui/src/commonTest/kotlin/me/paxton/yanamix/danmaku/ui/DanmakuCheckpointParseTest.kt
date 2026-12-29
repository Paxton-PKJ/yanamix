package me.paxton.yanamix.danmaku.ui

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [parseDanmakuCheckpoints] 的严格解析回归：未设置 → 关闭；`true`/`false`（去空白、大小写不敏感）→ 对应值；
 * **空/全空白/其他任何显式值** → 显式抛错，绝不静默回退到「未设置」。纯逻辑，无平台 IO/窗口。
 */
class DanmakuCheckpointParseTest {

    @Test
    fun null_keepsDisabled() {
        assertFalse(parseDanmakuCheckpoints(null))
    }

    @Test
    fun trueEnables_falseDisables() {
        assertTrue(parseDanmakuCheckpoints("true"))
        assertFalse(parseDanmakuCheckpoints("false"))
    }

    @Test
    fun trimsAndIsCaseInsensitive() {
        assertTrue(parseDanmakuCheckpoints("  TRUE "))
        assertFalse(parseDanmakuCheckpoints("False"))
    }

    @Test
    fun blank_failsExplicitly_notTreatedAsUnset() {
        assertFailsWith<IllegalArgumentException> { parseDanmakuCheckpoints("") }
        assertFailsWith<IllegalArgumentException> { parseDanmakuCheckpoints("   ") }
    }

    @Test
    fun illegal_failsExplicitly() {
        for (bad in listOf("yes", "1", "0", "on", "true,false", "tru", "TRUEish")) {
            assertFailsWith<IllegalArgumentException>("'$bad' 应被拒绝") { parseDanmakuCheckpoints(bad) }
        }
    }
}
