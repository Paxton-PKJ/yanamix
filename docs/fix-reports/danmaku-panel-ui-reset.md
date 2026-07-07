# Fix Report: overlay 弹幕设置面板 UI 优化 + 条形设置复位按钮

## Background

播放器内 overlay 弹幕控制面板（`DanmakuControlPanel`）此前所有条目用等距列表 + 裸 `HorizontalDivider`
平铺，条形（滑块）设置只显示标签、看不到当前数值，改动后也无法一键还原到默认值。需要：

1. 给每个条形设置（透明度、字号、速度、显示区域占比、描边粗细、时间轴偏移）增加**复位按钮**。
2. 整体优化面板 UI：数值可见、分组清晰、动作区更紧凑。

## Change

`DanmakuControlPanel.kt`（`shared/feature/player`）：

### 条形设置数值显示 + 复位

- `SliderRow` 新增 `defaultValue` 与 `valueFormat` 参数：标签行右侧显示当前格式化数值（如 `85%` / `1.20x` / `2.0`），
  再跟一个「复位」按钮。复位按钮在**当前值等于默认值时禁用**，点击写回默认值。
- `OffsetRow`（时间轴偏移）同样在标题行右侧显示 `x.xs` 数值 + 复位按钮，复位回 `0.0s`。
- 复位基准统一取 `private val DEFAULT_CONFIG = DanmakuConfig()` 的字段默认值，与设置页/持久化默认**单一来源**，
  不再各处硬编码。
- 复位按钮用 `YanamixTextButton`（foundation 既有文字按钮），**不引入** material-icons-extended 依赖
  （feature:player 未依赖图标库，避免为一个复位按钮扩依赖）。

### 整体 UI 优化（重构为分组悬浮半透面板）

面板不再是一整块不透明容器，而是拆成若干**独立的半透明圆角卡片**，卡片间留间隙让视频从缝隙透出，
形成"悬浮分组"观感：

- **宿主容器透明化**：`PlayerOverlayContent.kt` 的 `PlayerOverlayDropdownMenu` 新增 `transparentContainer`
  参数；弹幕面板走该分支——不再包一层不透明 `Surface`（去背景/阴影/内边距），仅保留 `Box` 承载滚动与
  宽/高约束。其它下拉菜单（音轨/字幕/清晰度）默认 `false`，仍是原单块不透明容器，不受影响。
- **分组卡片**：`DanmakuControlPanel.kt` 新增 `GroupCard`（圆角 `Surface`，底色
  `surface.copy(alpha = GROUP_CARD_ALPHA=0.72)`，可选分组小标题）。面板按
  「命中+总开关 / 显示 / 类型 / 时间轴 / 匹配」拆为 5 张卡，主 Column 用 `spacedBy(10dp)` 留出卡间隙。
- 原裸 `HorizontalDivider` + `SectionHeader` 平铺结构移除，改由卡片边界 + 卡内小标题表达分组。
- 「重新匹配」「手动选择」两个动作按钮并排（各占一半宽度）。

新增用户可见文本（复位、分区标题）均走 `localizedAppText(simplifiedChinese=..., english=...)`，遵守 i18n 唯一入口。

### 时间轴按钮图标化

时间轴偏移的 `-0.5s` / `+0.5s` 文字按钮改为图标按钮：`YanamixIconButton` + `Icons.Filled.Remove` / `Add`
（feature:player 依赖从 material-icons-core 改为与 video-player-ui / ui-foundation 一致的 material-icons-extended，
因为 `Remove` 不在 core 集）。按钮在偏移已到范围端点时禁用（`offsetMs > OFFSET_MIN_MS` / `< OFFSET_MAX_MS`），
`contentDescription` 走 i18n 双语。

### 面板 + 分组出现/消失动画（横向弹性 + 进出顺序相反）

- **整体保活**：`PlayerOverlayDropdownMenu` 的 `transparentContainer` 分支用 `MutableTransitionState` 保活
  Popup——`expanded` 变 false 后不立即卸载，靠 `fadeOut(tween(PANEL_HOLD_MS=700))` 让 Popup 存活到最后一张卡
  退场结束再卸载（面板整体几乎不做视觉动画，`fadeIn(tween(1))`）。普通下拉菜单仍 `!expanded return` 硬切换。
  公共滚动 Column / Popup 提取为 `DropdownScrollColumn` / `PlayerOverlayMenuPopup` helper，两分支复用。
- **展开目标下发**：新增 public `LocalPanelExpandTarget: CompositionLocal<Boolean>`（video-player-ui），
  宿主用 `CompositionLocalProvider` 把 `transitionState.targetState` 下发给面板内容，供跨模块的
  `DanmakuControlPanel.GroupCard` 读取（true=展开中卡片弹入，false=收起中卡片弹出）。
- **分组横向弹性 + 顺序相反**：`GroupCard` 每张卡自带 `MutableTransitionState`，`LaunchedEffect(expandTarget)`
  按方向相反的错峰延迟后翻转可见状态——**展开自上而下**（延迟 `index × STAGGER`），**收起自下而上**
  （延迟 `(COUNT-1-index) × STAGGER`，`GROUP_CARD_COUNT=5`）。横向位移用 `slideInHorizontally/slideOutHorizontally`
  （从右侧弹入、向右侧弹出），`spring(dampingRatio=MediumBouncy/LowBouncy, stiffness=Low/Medium)` 提供
  **回弹波浪弹性**；透明度用 `fadeIn/fadeOut(tween(GROUP_ANIM_MS=160))` 平滑。

## Limits / Guards

未新增任何超时、长度/条数/重试上限、截断、降级或静默回退。复位按钮仅在"当前值≠默认值"时可用，
点击写回 `DanmakuConfig()` 默认值，走既有 `onConfigChange` 即时下发 + 持久化链路，不改任何数值语义或范围。

新增一个 UI 常量 `GROUP_CARD_ALPHA = 0.72f`（分组卡片底色透明度）：这是纯视觉参数，非行为限制、不影响任何
数据或成功路径；取值 0.72 为"可读性 vs 透视感"折中，已在代码注释写明理由，后续可直接调整。`transparentContainer`
仅弹幕面板启用，默认 false 不影响其它下拉菜单。

动画常量（`PANEL_HOLD_MS=700`、`GROUP_ANIM_MS=160`、`GROUP_ANIM_STAGGER_MS=55`、`GROUP_CARD_COUNT=5`）
与 spring 参数同为纯视觉参数：只影响进出过渡观感，不改任何数据流、不阻塞交互、不引入超时或失败路径。
`PANEL_HOLD_MS` 是 Popup 退场保活时长（需 ≥ 最慢一张卡的退场总时长），到期由 `MutableTransitionState`
自然卸载、不泄漏；`GROUP_CARD_COUNT` 需与实际分组数一致，新增/删减分组时同步调整（已在注释标注）。
时间轴按钮禁用条件是范围端点的客观边界（沿用既有 `OFFSET_MIN_MS`/`OFFSET_MAX_MS`），非新增限制。

## Test Plan

- `:shared:feature:player:compileKotlinDesktop` / `compileAndroidMain` → `BUILD SUCCESSFUL`
- `:shared:video-player:video-player-ui:compileKotlinDesktop` / `compileAndroidMain` → `BUILD SUCCESSFUL`
- Windows / Android 真机冒烟（待用户复测）：
  - 弹幕面板呈若干独立半透明圆角卡片，卡片间隙可见下方视频（非一整块不透明面板）。
  - 打开面板时各分组卡片**自上而下**逐个从右侧横向弹入，带回弹波浪弹性；关闭时各卡**自下而上**逐个向右侧弹出
    （进出顺序相反），弹出播完后 Popup 才卸载（非硬切）。
  - 时间轴偏移用 −/＋ 图标按钮调整，到端点时对应按钮禁用；数值与复位正常。
  - 各条形设置右侧显示当前数值，拖动实时更新；改动后复位按钮可用、点击回默认并即时生效；等于默认值时禁用。
  - 音轨/字幕/清晰度等其它下拉菜单外观与开合不变（仍为单块不透明容器、无进出动画）。
