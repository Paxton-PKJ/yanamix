# Stage 8 Desktop Embedded Title Bar Report

## Background

用户要求调研 `D:\code\animeko-5.3.1` Windows 端隐藏系统原生标题栏并将控制组件嵌入应用 UI 的做法，并应用到 Yanamix 当前 `new-ui` 分支。

## Animeko Findings

- `app/desktop/src/main/kotlin/window/WindowFrame.kt` 按平台分派窗口框架；Windows 走 `WindowsWindowFrame`。
- `WindowsWindowFrame.kt` 在 Compose 层绘制 caption button row，并通过 title bar / caption button insets 把应用内容与标题栏区域协调起来。
- `WindowsWindowProc.kt` 与 `WindowsWindowUtils.kt` 通过 DWM、`WM_NCCALCSIZE`、`WM_NCHITTEST`、窗口样式和 SkiaLayer hit-test 保留原生窗口拖拽、边缘 resize、caption button hit-test 和系统菜单等行为。
- Animeko 的核心设计是“内容延伸到标题栏区域 + Compose 绘制窗口控制 + Windows hit-test 还给系统处理窗口行为”。本次没有复制 Animeko 的 AGPL 代码。

## Yanamix Decision

Yanamix 当前目标是先完成 Windows desktop 应用内窗口控制，不引入完整 Win32/JNA 窗口过程接管。因此本次采用 Compose Desktop 原生能力，并按用户反馈移除顶部整条类标题栏：

- `Window(undecorated = true)` 隐藏系统原生标题栏。
- `app/desktop` 内在右上角叠加最小化、最大化 / 还原、关闭按钮，按钮使用 Windows 系统图标字体字形与 caption hover 行为，不再复用 Yanamix / Material 图标按钮外观。
- `app/desktop` 内在顶部叠加透明拖拽区，通过 Compose pointer drag 移动 AWT 窗口；当前 Compose Desktop 版本未提供可用的 `WindowDraggableArea` API。拖拽位置按按下时的鼠标屏幕坐标与窗口坐标计算，避免窗口移动后 Compose 局部坐标变化导致抽动和跟随偏差。
- `shared/app-shell` 只暴露可选 `windowOverlay` 覆盖层槽位，不再为标题栏预留高度，feature 不接触 desktop window API。
- 侧边栏与页面内容从 y=0 开始铺满窗口；desktop 横向侧栏布局保留 `Scaffold` 容器背景，但不再向 `Scaffold` 传入 `TopAppBar`，push 页返回入口移入侧栏自身。

## Changed Files

- `app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- `app/desktop/build.gradle.kts`
- `shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- `shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- `docs/stages/stage-8-ui-navigation-plan.md`

## Verification

- `.\gradlew.bat :app:desktop:compileKotlin` passed with Windows `JAVA_HOME=C:\Program Files\Android\Android Studio\jbr`.
- `.\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests` passed with Windows `JAVA_HOME=C:\Program Files\Android\Android Studio\jbr`.
- After adding the transparent drag area, `.\gradlew.bat :app:desktop:compileKotlin` passed again with Windows `JAVA_HOME=C:\Program Files\Android\Android Studio\jbr`.
- After switching drag movement from local pointer deltas to absolute screen-position deltas, `.\gradlew.bat :app:desktop:compileKotlin` passed again with Windows `JAVA_HOME=C:\Program Files\Android\Android Studio\jbr`.
- Gradle reported the existing Skiko dependency version compatibility warning from Coil / Compose desktop classpaths; it did not fail the build.

## Risks

- 当前实现不接管 Win32 `WM_NCHITTEST`，因此没有复制 Animeko 的原生边缘 resize、系统菜单和 DWM caption 颜色同步能力。
- 移除顶部拖拽条后，当前窗口拖拽能力不再由一条可见标题栏承担；如后续需要“无可见标题栏但仍有原生拖拽 / resize / 系统菜单”，应单独评估 Windows native hit-test 接管。
- 若后续需要更接近 Windows 原生窗口行为，应单独评估是否引入 JNA / Win32 窗口过程接管，并按 Stage Plan 变更规则记录 ADR 或变更提案。

## Guardrail Audit

本次未新增固定超时、长度上限、条数上限、重试上限、截断逻辑、静默降级或隐藏回退逻辑。
