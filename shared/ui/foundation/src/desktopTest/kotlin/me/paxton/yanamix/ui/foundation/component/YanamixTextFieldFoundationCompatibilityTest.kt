package me.paxton.yanamix.ui.foundation.component

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test

/**
 * 组合 + measure 关卡：本项目的文本输入入口能否在**当前解析到的 compose-foundation** 上完成
 * attach / 首次布局 / detach。
 *
 * 为什么值得测：`material3` 与 `foundation`/`ui` 是**独立版本化**的，构建期不保证二者 ABI 一致
 * （本工作记录 `docs/work/da978573-f0a8-4bf3-8ccb-33a1151a45c8-windows-text-field-crash/record.md`
 * 记为未拦截）。已证实的失败组合是 Material3 1.11.0-alpha07 与 Foundation 1.12.0：前者的文本框
 * style lambda SAM 为 applyStyle(StyleScope)，后者通过 CustomStyle 调用
 * applyStyle(CustomStyleScope)，因此在 StyleInnerNode.onAttach 抛 AbstractMethodError。
 * Material3 1.12.0-alpha03 的 SAM 已匹配；本测试用于验证实际组合路径。
 *
 * 本测试只断言“**能组合并完成一次真实 measure 与 detach**”——这正是缺陷发生时最早暴露的那一段；
 * 它不依赖真实服务器、网络或媒体，几秒内可运行，是本模块内最小的自动接缝。
 *
 * 边界（不夸大）：
 * - 断言失败只会指向“该组合路径在当前依赖下不成立”，不证明材料文本框的全部交互、输入法或
 *   焦点链路都正确。
 * - 旧的失败实证是本文件 `sharedTextFieldComposesAgainstTheResolvedComposeFoundation` 在
 *   material3 1.11.0-alpha07 + foundation 1.12.0 下抛 `AbstractMethodError`。真机日志中
 *   AbstractMethodError 之后的布局/detach 异常属于次生候选，本测试不据此断言其因果。
 * - 直接使用 Material3 `OutlinedTextField` 的页面（MpvLogViewer、MpvOptionsEditor）与
 *   `BasicTextField` 页面走的是不同组合路径；以下用例只覆盖前者的代表性形态。
 *
 * 旧红态只覆盖原始用例（`sharedTextFieldComposesAgainstTheResolvedComposeFoundation`）；
 * 新增形态用例不继承其红态证据。
 */
class YanamixTextFieldFoundationCompatibilityTest {
    @get:Rule
    val composeRule = createComposeRule()

    /**
     * 生产 `YanamixTextField`（本模块唯一 Material3 `OutlinedTextField` 封装）在真实
     * `MaterialTheme`/`Surface` 中组合、完成首次布局后标签可见。
     *
     * 这是本缺陷的原始红态用例，函数体与断言保持缺陷发现时的原样，不据修订后的实现反写成“从未红过”。
     */
    @Test
    fun sharedTextFieldComposesAgainstTheResolvedComposeFoundation() {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 480.dp, height = 200.dp)) {
                    var value by remember { mutableStateOf("") }
                    YanamixTextField(
                        value = value,
                        onValueChange = { value = it },
                        label = "搜索番名",
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("搜索番名").assertIsDisplayed()
    }

    /**
     * 直连 `OutlinedTextField` 的空值单行形态，对齐 `MpvLogViewerScreen` 的搜索框参数
     * （`singleLine` + leadingIcon + placeholder + `ImeAction.Search`）。
     */
    @Test
    fun directOutlinedTextFieldComposesEmptySingleLineAndMeasures() {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 480.dp, height = 120.dp)) {
                    OutlinedTextField(
                        value = "",
                        onValueChange = {},
                        modifier = Modifier.fillMaxSize().testTag(directSingleLineTag),
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        placeholder = { Text("搜索占位符") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(directSingleLineTag).assertIsDisplayed()
        composeRule.onNodeWithText("搜索占位符").assertIsDisplayed()
    }

    /**
     * 直连 `OutlinedTextField` 的非空多行形态，对齐 `MpvOptionsEditorScreen` 的参数
     * （`minLines` 固定高、无标签）。
     */
    @Test
    fun directOutlinedTextFieldComposesNonEmptyMultilineAndMeasures() {
        val content = "vo=gpu\nhwdec=auto-safe\nkeep-open=yes"
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 480.dp, height = 320.dp)) {
                    OutlinedTextField(
                        value = content,
                        onValueChange = {},
                        modifier = Modifier.fillMaxSize().testTag(directMultilineTag),
                        minLines = 12,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(directMultilineTag).assertIsDisplayed()
        composeRule.onNodeWithText(content).assertExists()
    }

    /**
     * `YanamixTextField` 的错误态，覆盖 `isError` + `supportingText` 分支的组合与布局。
     */
    @Test
    fun sharedTextFieldComposesErrorStateAndMeasures() {
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 480.dp, height = 200.dp)) {
                    YanamixTextField(
                        value = "invalid",
                        onValueChange = {},
                        label = "地址",
                        isError = true,
                        supportingText = "必须是合法地址",
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("地址").assertIsDisplayed()
        composeRule.onNodeWithText("必须是合法地址").assertIsDisplayed()
    }

    /**
     * 状态驱动地把文本框从组合树移除，覆盖 attach 之后的 detach / 释放路径（不触发任何点击或输入）。
     */
    @Test
    fun sharedTextFieldRemovalCompletesDetachLifecycle() {
        val fieldVisible = mutableStateOf(true)
        composeRule.setContent {
            MaterialTheme {
                Surface(Modifier.size(width = 480.dp, height = 200.dp)) {
                    if (fieldVisible.value) {
                        YanamixTextField(
                            value = "",
                            onValueChange = {},
                            label = "搜索番名",
                            modifier = Modifier.testTag(detachTag),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(detachTag).assertExists()

        fieldVisible.value = false
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(detachTag).assertDoesNotExist()
    }

    private companion object {
        const val directSingleLineTag = "compat-direct-singleline"
        const val directMultilineTag = "compat-direct-multiline"
        const val detachTag = "compat-detach"
    }
}
