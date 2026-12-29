package me.paxton.yanamix.videoplayer.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * [parseVideoDrawLayer] 的**纯函数**回归（desktopTest，仅 JVM）。
 *
 * 边界：本文件只覆盖启动诊断属性值的纯解析契约——`null` 默认 `true`、显式 `true`/`false`、
 * 去空白 / 大小写、以及非法值（含空 / 全空白）**显式报错且错误含属性名**。它**不**读全局系统属性、**不**组合
 * 任何 Composable、**不**需要窗口 / 截图 / graphics context，也**不**断言真实绘制层是否生效——「视频节点是否真的
 * 获得独立绘制层缓存」无法在本夹具内证明，必须由用户在真实设备上对照，见
 * `docs/work/72373f00-00b8-4d2c-a8d6-d826fdf78759-danmaku-frame-pacing/video-draw-layer-experiment.md`。
 */
class VideoDrawLayerExperimentTest {

    @Test
    fun unsetPropertyDefaultsToTrue() {
        assertTrue(parseVideoDrawLayer(null), "未设置属性必须默认启用独立视频绘制层")
    }

    @Test
    fun explicitTrueAndFalseAreParsed() {
        assertTrue(parseVideoDrawLayer("true"))
        assertFalse(parseVideoDrawLayer("false"))
    }

    @Test
    fun parsingTrimsWhitespaceAndIgnoresCase() {
        assertTrue(parseVideoDrawLayer("TRUE"))
        assertTrue(parseVideoDrawLayer("  True  "))
        assertTrue(parseVideoDrawLayer("\tTRUE\n"))
        assertFalse(parseVideoDrawLayer("FALSE"))
        assertFalse(parseVideoDrawLayer("  false  "))
    }

    @Test
    fun illegalValuesFailExplicitlyAndMessageContainsKey() {
        // 属性名必须与 app/desktop/build.gradle.kts 透传的 -P 名、JVM 系统属性名一致；一并钉住常量字面值。
        assertEquals("yanamix.experiment.videoDrawLayer", VIDEO_DRAW_LAYER_PROPERTY)
        // 空串 / 全空白是**显式设置**的非法值，与写错的 token 同等对待，不得静默回退到默认。
        for (raw in listOf("", "   ", "\t\n", "yes", "no", "1", "0", "on", "off", "tru", "truee")) {
            val error = assertFailsWith<IllegalArgumentException>("非法值 '$raw' 必须显式报错") {
                parseVideoDrawLayer(raw)
            }
            assertTrue(
                error.message?.contains(VIDEO_DRAW_LAYER_PROPERTY) == true,
                "错误信息必须含属性名 $VIDEO_DRAW_LAYER_PROPERTY，实际：${error.message}",
            )
        }
    }
}
