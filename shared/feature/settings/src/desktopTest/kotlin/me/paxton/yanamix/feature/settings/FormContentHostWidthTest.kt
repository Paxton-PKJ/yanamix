package me.paxton.yanamix.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import me.paxton.yanamix.ui.adaptive.FormContentHost
import me.paxton.yanamix.ui.adaptive.FormContentMaxWidth
import me.paxton.yanamix.ui.adaptive.formContentWidth
import org.junit.Rule
import org.junit.Test

/**
 * 验证 [FormContentHost] + [formContentWidth] 在宽窗下确实把内容列限宽到 [FormContentMaxWidth]，
 * 而非铺满整个可用宽度。
 *
 * 背景：`formContentWidth()` 的 modifier 顺序必须是 `widthIn(max).fillMaxWidth()`。
 * 若写成 `fillMaxWidth().widthIn(max)`，`fillMaxWidth` 先把 minWidth 设为满宽，`widthIn` 只降
 * maxWidth 不降 minWidth，造成 minWidth > maxWidth 的冲突约束，Compose 让 minWidth 赢，
 * 内容仍满宽、限宽与居中都不生效。本测试用 1200dp 宿主（远大于 720dp 上限）锁定该回归。
 */
class FormContentHostWidthTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun contentColumnIsCappedAtMaxWidthInWideHost() {
        rule.setContent {
            Box(Modifier.width(1200.dp).height(600.dp).testTag("host")) {
                FormContentHost {
                    Box(
                        Modifier
                            .formContentWidth()
                            .height(10.dp)
                            .testTag("capped"),
                    )
                }
            }
        }
        rule.onNodeWithTag("capped").assertWidthIsEqualTo(FormContentMaxWidth)
    }
}
