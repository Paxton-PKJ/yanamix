package me.paxton.yanamix.feature.iconmanagement

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import kotlin.test.assertTrue
import me.paxton.yanamix.domain.icon.IconPack
import me.paxton.yanamix.domain.icon.IconPackId
import org.junit.Rule
import org.junit.Test

/**
 * 指示条切换动画的方向与速度断言。
 *
 * 断言方式：停表后逐帧取图，量出横条在标签内的像素跨度（首/末个指示条色像素）。
 * 方向由「哪一端钉住不动、哪一端在移动」判定，速度由「前四分之一时长内走完多少」判定，
 * 都不依赖某个具体时刻的绝对宽度，因此调整缓动曲线不会让断言变脆。
 */
class IconPackIndicatorAnimationDesktopTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun switchingLeftSweepsIndicatorLeftward() {
        val selectedId = mutableStateOf(RightPackId)
        setContent(selectedId)
        composeRule.mainClock.autoAdvance = false
        selectedId.value = LeftPackId
        composeRule.mainClock.advanceTimeByFrame()

        val incomingEarly = advanceAndMeasure(LeftPackId, 20)
        val outgoingEarly = measure(RightPackId)
        val incomingLate = advanceAndMeasure(LeftPackId, 60)
        val outgoingLate = measure(RightPackId)

        // 新横条锚右端向左伸长：右端钉住不动，左端一路向左推进。
        assertTrue(pinned(incomingEarly.last, incomingLate.last), "新横条右端应钉住：$incomingEarly → $incomingLate")
        assertTrue(incomingLate.first < incomingEarly.first, "新横条左端应向左伸长：$incomingEarly → $incomingLate")
        // 旧横条锚左端向左压缩：左端钉住不动，右端一路向左收回。
        assertTrue(pinned(outgoingEarly.first, outgoingLate.first), "旧横条左端应钉住：$outgoingEarly → $outgoingLate")
        assertTrue(outgoingLate.last < outgoingEarly.last, "旧横条右端应向左压缩：$outgoingEarly → $outgoingLate")
    }

    @Test
    fun switchingRightSweepsIndicatorRightward() {
        val selectedId = mutableStateOf(LeftPackId)
        setContent(selectedId)
        composeRule.mainClock.autoAdvance = false
        selectedId.value = RightPackId
        composeRule.mainClock.advanceTimeByFrame()

        val incomingEarly = advanceAndMeasure(RightPackId, 20)
        val outgoingEarly = measure(LeftPackId)
        val incomingLate = advanceAndMeasure(RightPackId, 60)
        val outgoingLate = measure(LeftPackId)

        // 与向左切换镜像：新横条锚左端向右伸长，旧横条锚右端向右压缩。
        assertTrue(pinned(incomingEarly.first, incomingLate.first), "新横条左端应钉住：$incomingEarly → $incomingLate")
        assertTrue(incomingLate.last > incomingEarly.last, "新横条右端应向右伸长：$incomingEarly → $incomingLate")
        assertTrue(pinned(outgoingEarly.last, outgoingLate.last), "旧横条右端应钉住：$outgoingEarly → $outgoingLate")
        assertTrue(outgoingLate.first > outgoingEarly.first, "旧横条左端应向右压缩：$outgoingEarly → $outgoingLate")
    }

    // 钉住端允许 1px 漂移：横条极窄时圆角抗锯齿会让端点像素亮度跨过判定阈值（实测 12 → 13），
    // 这是取样精度而非锚点变化；真正的位移端在同一次断言里是几十像素级别，不会被这 1px 掩盖。
    private fun pinned(early: Int, late: Int): Boolean = kotlin.math.abs(late - early) <= 1

    @Test
    fun indicatorSpeedIsNotLinear() {
        val selectedId = mutableStateOf(RightPackId)
        setContent(selectedId)

        composeRule.mainClock.autoAdvance = false
        selectedId.value = LeftPackId
        composeRule.mainClock.advanceTimeByFrame()

        // 取两段等长时间（各 60ms）内走过的位移。匀速伸缩时两段位移相等，
        // 所以「两段明显不等」就是非线性的判据 —— 与具体时刻、时长、曲线取值都无关。
        // 起点稍微推后 20ms：动画刚开始时新横条宽度为 0，量不到像素。
        composeRule.mainClock.advanceTimeBy(20)
        composeRule.mainClock.advanceTimeByFrame()
        val incoming0 = width(LeftPackId)
        val outgoing0 = width(RightPackId)
        composeRule.mainClock.advanceTimeBy(60)
        composeRule.mainClock.advanceTimeByFrame()
        val incoming1 = width(LeftPackId)
        val outgoing1 = width(RightPackId)
        composeRule.mainClock.advanceTimeBy(60)
        composeRule.mainClock.advanceTimeByFrame()
        val incoming2 = width(LeftPackId)
        val outgoing2 = width(RightPackId)

        val enterFirst = incoming1 - incoming0
        val enterSecond = incoming2 - incoming1
        val exitFirst = outgoing0 - outgoing1
        val exitSecond = outgoing1 - outgoing2

        assertTrue(
            enterFirst > enterSecond * 2,
            "出现动画应为减速曲线，前一段位移要远大于后一段：$enterFirst vs $enterSecond（匀速则相等）",
        )
        assertTrue(
            exitSecond > exitFirst * 3 / 2,
            "消失动画应为加速曲线，后一段位移要明显大于前一段：$exitFirst vs $exitSecond（匀速则相等）",
        )
    }

    /** 标签内指示条的当前像素宽度。 */
    private fun width(packId: String): Int = measure(packId).let { it.last - it.first + 1 }

    /** 推进 [millis] 并渲染该帧，然后量该标签的横条跨度。 */
    private fun advanceAndMeasure(packId: String, millis: Long): IntRange {
        composeRule.mainClock.advanceTimeBy(millis)
        composeRule.mainClock.advanceTimeByFrame()
        return measure(packId)
    }

    /** 标签内指示条所在行的像素跨度（首个与末个指示条色像素的 x）。 */
    private fun measure(packId: String): IntRange {
        val tab = composeRule.onNodeWithTag(iconPackTabTestTag(packId)).captureToImage().toAwtImage()
        val y = tab.height - with(composeRule.density) { 7.dp.roundToPx() }
        val xs = (0 until tab.width).filter { x -> tab.getRGB(x, y) == Indicator.toArgb() }
        assertTrue(xs.isNotEmpty(), "标签 $packId 此刻应当有可见的指示条")
        return xs.first()..xs.last()
    }

    private fun setContent(selectedId: MutableState<String>) {
        composeRule.setContent {
            val selected by selectedId
            MaterialTheme(colorScheme = TestColorScheme) {
                Box(
                    modifier = Modifier
                        .width(640.dp)
                        .height(480.dp)
                        .background(PageBackground),
                ) {
                    IconManagementScreen(
                        mode = IconManagementMode.ManageOnly,
                        state = IconManagementUiState.Content(
                            packs = listOf(pack(LeftPackId, "包甲"), pack(RightPackId, "包乙")),
                            selectedPackId = selected,
                        ),
                        onRetry = {},
                        onBack = {},
                        onUpdatePack = {},
                        onDeleteSelectedPack = {},
                        onSelectPack = {},
                        onReorderPacks = {},
                        onQueryChange = {},
                        onPickIcon = {},
                        onVisibleIconsChanged = { _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun pack(id: String, name: String): IconPack = IconPack(
        id = IconPackId(id),
        sourceUrl = "https://example.test/$id.json",
        name = name,
        description = null,
        icons = emptyList(),
    )

    private companion object {
        const val LeftPackId = "pack-a"
        const val RightPackId = "pack-b"

        val PageBackground = Color(0xFFFF00FF)
        val TabSurface = Color(0xFF0000FF)
        val Indicator = Color(0xFFFF0000)
        val TestColorScheme = lightColorScheme(
            primary = Indicator,
            surfaceContainerHigh = TabSurface,
        )
    }
}
