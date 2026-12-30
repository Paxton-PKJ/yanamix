# Root Transition & Global Theme Animation

<!-- agent-docs {"kind":"guide","status":"accepted","scope":["ui/root-transition-theme"]} -->

来源：旧 `.trellis/spec/frontend/root-transition-theme-animation.md`，SHA-256 `2a77784c19c89f8abd57f6299a5f84b8ff347717fb79044da67ae7d1e0264d85`；原件保留只读，逐文件映射见迁移工作记录。迁移仅整理已有约束，不代表重新执行了文中业务测试。

## 1. Scope / Trigger

当 Compose 页面 transition 需要同时保留来源页与目标页两棵 live 页面树，并且根级主题等值会逐帧变化时，使用本规范，也处理登记尚未应用的空档。当前范围包括顶层 tab fade及NavDisplay栈内push/pop；页面内部内容切换是否登记必须按实际接线核对，不把“一切页面过渡”外推到所有AnimatedContent。

原因：旧Windows真窗口调查记录全色板更新与双live树重叠的热点及相对成本；本批未重新解析JFR，不将“乘法成本”当作所有设备/输入的定量公式。门控解决已接受的运行区间冲突，不用历史p50保证当前每轮性能改善。

本规则只协调两个动画的运行区间，不授权缩短动画、关闭视觉功能或增加性能阈值。

## 2. Signatures

当前app-shell内部seam（2026-10-03在`f48c85a3`核对；原顶层接口见下方历史说明）：

```kotlin
internal class PageTransitionThemeTargetCoordinator<T>(initialTarget: T) {
    fun targetFor(
        latestTarget: T,
        route: Any?,
        registrationEpoch: Int,
        transitionRunning: Boolean,
    ): T
}
```

真实顶层 transition：

```kotlin
val tabTransition = updateTransition(activeTab, label = "tab-switch")
val transitionRunning = tabTransition.isRunning ||
    tabTransition.currentState != tabTransition.targetState
```

同一个 `tabTransition` 必须调用 `tabTransition.AnimatedContent { ... }`；不得另建第二个 transition 只供门控。

栈内信号来自条目读`LocalNavAnimatedContentScope.current.transition`并Register到同一个PageTransitionRegistry；App主题读取`tabTransitionRunning || pageTransitions.running`及registrationEpoch。登记表按同时active调用点计数，不是单一布尔覆盖；Register即使active=false及注销也递增epoch。它是任何登记/注销的应用计数，不是特定路由ID或持久化版本。

## 3. Contracts

- running：返回切换开始前已提交目标，忽略运行期中间 latest 值。
- 已无登记空档的idle：直接提交当前调用方传入的latest；不维护pending队列，不补播中间目标。
- 单个Transition的idle为`!isRunning && currentState == targetState`；路由刚变时registry.running=false还可能是登记空档。协调器保存变化时epoch，未变化则继续冻结；只有epoch已动且无已知过渡running才提交latest。不得用delay、timeout、帧数或轮询代替登记事实。
- 全局动画 hook（如 `animateColorSchemeAsState`）始终无条件调用，调用顺序稳定；门控的是 target，不是 hook 是否存在。
- 传给协调器的目标应是结构稳定的解析输入，避免把每次重组新建的 `ColorScheme` 等对象写回 Compose state。
- 门控当前接线的顶层与栈内页面过渡；同tab目标变化在无登记空档且过渡idle时立即提交。原“栈内无首帧风险”被离开场景时sceneSeed=null反证推翻，不能等待新图取色这一方向来解释所有目标变化。
- feature 的 seed/状态生产、加载态保留、错误语义不因性能协调而改变。

2026-10-03校准依据：[顶层报告](../../fix-reports/stage-8-navigation-theme-transition-overlap.md)、[栈内报告](../../fix-reports/stage-8-stack-transition-theme-freeze.md)、[后续总账](../../fix-reports/stage-8-page-transition-jank-ledger.md)，关联[Nav3决定](../../adr/0033-stage-8-navigation3-adoption.md)§5 v1.6→v1.7→v1.8。旧TabTransitionThemeTargetCoordinator两参接口、“只管顶层/同tab立即提交”属于原spec版本，保留于只读原件、Git及本批before；当前规范不复制旧排除项。

当前单元六例用字符串目标/人工epoch，栈内三例为同构NavDisplay seam，第三例才覆盖离开场景的登记空档；它们不组合整个App或实际ColorScheme动画。helper KDoc仍留“生产无此风险”，与第三例和后续报告不一致，不能按注释撤回空档规则。App实际接线已静态核对，本批未跑测试/真机或验证所有中断。

## 4. Validation & Error Matrix

| 条件 | 正确行为 | 错误表现 |
|---|---|---|
| transition running，latest 变化一次 | 输出仍为 committed | 全局动画与双树同时启动 |
| running 期间 latest B→C→D | 三次输出均为 committed | B/C/D 被排队或逐个补播 |
| 登记已应用且transition变idle | 输出立即为当时latest | 最终目标丢失或继续冻结 |
| 同 tab、已无登记空档且页面过渡idle | latest 立即成为输出 | 同页动态主题停止响应 |
| 路由已变、child登记未应用 | epoch门控保持committed；顶层可用直读Transition | 仅看registry.running=false即提交 |
| hook 调用点 | 每次 composition 无条件存在 | 条件分支导致 hook 顺序变化 |

## 5. Good / Base / Bad Cases

- Good：Library → Settings 的 tab fade 期间保留 Library 已提交主题；fade idle 后向全局目标启动既有主题动画。
- Good：快速 Library → Search → Settings → Details，只在最终 idle 后提交 Details 最新目标。
- Base：媒体库同页推荐主导图换色，登记已权威且无页面过渡，按原节奏立即动画。
- Bad：`LaunchedEffect { delay(300); target = latest }`。时长与真实 transition 生命周期会漂移，快速改向时还会提交陈旧目标。
- Bad：`if (!transitionRunning) animateColorSchemeAsState(target)`。这会改变 Compose hook 调用顺序。
- Bad：页面 `AnimatedContent` 与主题门控各自 `updateTransition(activeTab)`。两个状态机不是同一权威。

## 6. Tests Required

协调器行为测试至少覆盖：

1. running 冻结、idle 提交 latest。
2. 离开动态场景与切回动态场景两个方向。
3. 快速连续 tab、运行期目标再次变化、最终目标不丢失。
4. running 期间输出目标不发生多次变化。
5. 同 tab / 顶层 idle 时目标立即提交。

集成验证：

- Desktop 与 Android commonMain 编译。
- 静态确认同一 `Transition` 同时驱动 `AnimatedContent` 和门控。
- 若性能根因来自真实窗口，使用真窗口、同进程四组合与跨独立进程相对排序；不得新增绝对产品毫秒阈值。
- 临时 probe、fixture 和测试依赖在证据持久化后删除。

## 7. Wrong vs Correct

### Wrong

```kotlin
AnimatedContent(targetState = activeTab) { ... }

LaunchedEffect(activeTab) {
    delay(300)
    animatedTarget = latestTarget
}
```

### Correct

```kotlin
val transition = updateTransition(activeTab, label = "tab-switch")
val tabRunning = transition.isRunning || transition.currentState != transition.targetState
registry.Register(tabRunning) // 栈内另由实际 NavEntry wrapper 登记同一个 registry
val committed = coordinator.targetFor(
    latestTarget, currentRoute, registry.registrationEpoch,
    tabRunning || registry.running,
)
val animatedValue = animateValueAsState(committed) // unconditional

transition.AnimatedContent { ... }
```
