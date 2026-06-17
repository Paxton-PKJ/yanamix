# ADR 0022: 横屏返回入口移出左侧栏，改为内容区左上角浮层

- 状态: 已接受
- 日期: 2026-06-17
- 相关: `docs/stages/stage-8-ui-navigation-plan.md`（v1.38）、`docs/architecture/03-adaptive-ui.md`（v1.19）、`docs/adr/0020-stage-8-windows-custom-titlebar-windowproc.md`

## 背景

此前横屏（`Rail` / `Side` 布局）下，`YanamixNavigationScaffold` 把页面返回入口（`backLabel` / `onBack`）传入左侧栏 `SideNavigation`，由侧栏顶部的 `SideNavigationBackItem` 渲染为返回项。即：拥有返回的页面（Details / Player / Diagnostics）会把返回按钮放进侧边栏。

用户提出明确的横屏 UI 规则：

> 横屏 UI 下，拥有返回按钮的页面不允许把返回按钮加入侧边栏中；且之后除非用户指定，任何按钮不准加入侧边栏中。

复核现状发现：当前各页面自身并未渲染返回按钮（如 `DetailsContent` 接收 `onBack` 但未使用），横屏下侧栏返回项是**唯一**返回途径。因此不能直接删除侧栏返回项，必须同时为横屏提供新的返回入口。用户选择把横屏返回入口放在**内容区左上角浮层**（与竖屏左上角浮层一致）。

## 决策

横屏导航形态下：

- 左侧栏（`SideNavigation`）只承载导航入口与侧边栏自身的展开 / 收起控件，**不再渲染页面返回按钮**。横屏分支调用 `SideNavigation` 时传 `backLabel = null` / `onBack = null`。
- 页面返回入口改为**内容区左上角浮层**（`YanamixIconButton`，锚定内容 `BoxWithConstraints` 的 `Alignment.TopStart`）。有返回时为页面内容预留顶部安全空间，避免页面标题与返回浮层重合，与竖屏浮层避让保持一致。
- **标准约束（沿用并固化用户规则）：** 未经用户明确指定，不得向横屏侧边栏新增返回按钮或任何其他动作按钮；侧边栏内容仅限导航入口与侧边栏自身控件。

与 ADR-0020 桌面自定义标题栏的交互（关键约束）：

- 桌面（`app/desktop`）标题可拖拽区为「顶部 `captionHeight` 高、且位于左侧让位区 `LandscapeNavReservedWidth = 220dp` 右侧」的区域；落在该区域内的 Compose 内容会被窗口过程判为标题区而**不可点击**。
- 因此横屏返回浮层的 `top` 锚定在 `contentTopInset`（桌面 = 标题栏高度）之下，落在标题拖拽带以外，保证浮层可点击；浮层水平位于内容区（让位区右侧），无需额外让位。
- 侧栏顶部在移除返回项后仍保留整宽**展开 / 收起**控件，故 `LandscapeNavReservedWidth = 220dp` 让位区**保留有效**，数值不变；仅更新其注释措辞（“展开 / 返回控件” → “展开 / 收起控件”）。

## 后果

正面:

- 横屏侧边栏回归“纯导航”，返回入口与竖屏一致（左上角浮层），交互模型统一。
- 固化“侧边栏不放动作按钮”的标准，避免后续把动作按钮无依据地塞进侧边栏。

成本 / 取舍:

- 横屏有返回的页面，内容顶部新增一段返回浮层避让空间（`contentTopInset + 间距 + 48dp` 按钮高度），与竖屏避让一致。
- 返回浮层与桌面标题拖拽带存在文档化耦合：浮层必须保持在 `contentTopInset` 之下；若未来调整标题栏高度或让位区，需一并复核浮层位置（见 ADR-0020）。
- 不改变导航 route、顶层目的地、导航栈或 ADR-0006 导航状态边界；仅改变返回入口的**呈现位置**。

## 验证

- `:shared:ui:foundation` 与 `:shared:app-shell` 编译 / 测试通过（Windows JBR + `gradlew.bat`）。
- 运行期需实跑确认：
  - 横屏侧边栏不再出现返回项，仅有展开 / 收起与导航入口。
  - 横屏 Details / Player / Diagnostics 内容区左上角出现返回浮层，点击可返回来源。
  - 桌面横屏下返回浮层位于标题栏之下、可点击，不被标题拖拽带吞没；窗口拖拽 / 控制按钮不受影响。
  - 页面标题不与返回浮层重合。
