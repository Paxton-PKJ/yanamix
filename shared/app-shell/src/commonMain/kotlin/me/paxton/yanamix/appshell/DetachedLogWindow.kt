package me.paxton.yanamix.appshell

import androidx.compose.runtime.Composable

/**
 * 「把页面弹出为独立窗口」的平台契约（见 ADR-0049）。
 *
 * 职责切分依据 ADR-0020：平台窗口创建限定在 `app/desktop`，desktop window API 不得泄漏到 shared /
 * feature。因此这里只描述「要承载什么」，真正的 `Window(...)` 由桌面入口实现。
 *
 * 关键设计：**状态留在 common、开窗留在平台**。是否弹出、标题、置顶开关、聚焦请求都由 app-shell 持有并
 * 通过 [DetachedWindowSpec] 下发；平台侧是纯渲染器，故「单实例」天然成立——app-shell 最多渲染一个，
 * 平台无需维护注册表，也不会出现两处状态不一致。
 *
 * 不提供该能力的平台（Android / TV）传 null，弹出入口整体不显示——与「播放器后端子页」按能力显隐的
 * 既有口径一致（见 `SettingsScreen.onNavigateToPlayerSettings`）。
 */
typealias DetachedWindowRenderer = @Composable (DetachedWindowSpec) -> Unit

/**
 * 一个独立窗口的完整描述。平台侧据此创建窗口并在其内组合 [content]。
 *
 * [content] 在**主窗口组合树内部**被调用（第二个 `Window` 长在同一棵组合树上），因此继承主窗口的 Koin
 * 容器与调用点所处位置的 CompositionLocal——这是 `DesktopPlayerOverlayWindow` 已验证的既有范式。
 *
 * **但不继承主题与自适应 local**：`MaterialTheme` 由具体的 `YanamixTheme` 调用提供，`AdaptiveScaffold`
 * 的 local 按承载它的窗口宽度算出。承载到另一个窗口后，尺寸语义必须按新窗口重算，故 [content] 须自行
 * 套一层 `YanamixTheme` + `AdaptiveScaffold`；沿用主窗口的值会得到错误的尺寸类。
 *
 * 用 `data class`：平台侧的渲染器以本类型为参数，若无 `equals` 则参数比较退化为引用相等，而调用方每次
 * 重组都会新建实例 → 渲染器永不可跳过 → 第二个窗口的整棵内容树跟着主窗口的重组频率（含主题过渡动画的
 * 每一帧）重组。lambda 成员由 Compose 编译器记忆，故同一份状态下重组产生的实例相等。
 */
data class DetachedWindowSpec(
    /** 窗口标题（用户可见，须已本地化）。 */
    val title: String,
    /** 窗口是否置顶。由窗口内的开关驱动，平台侧映射到原生 always-on-top。 */
    val alwaysOnTop: Boolean,
    /**
     * 聚焦请求计数器。每次业务侧希望把窗口提到前台就自增一次；平台侧观察其变化调用原生置前 + 取焦。
     *
     * 用自增计数而非布尔量：「聚焦」是一次性动作而非状态，布尔量需要复位、会漏掉连续两次请求。
     */
    val focusRequest: Int,
    /** 用户关闭窗口时回调。业务侧据此把页面「收回」主窗口。 */
    val onCloseRequest: () -> Unit,
    /** 窗口内容。 */
    val content: @Composable () -> Unit,
)
