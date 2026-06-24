# Yanamix 阶段 8：Material3 UI 与导航体验重构开发计划

本文基于 `docs/01-initial-project-structure.md`、`docs/02-development-order.md`、`docs/architecture/01-navigation-map.md`、`docs/architecture/03-adaptive-ui.md`、ADR-0006、ADR-0007、ADR-0012 与 `docs/stage-follow-ups.md` 制定阶段 8 计划。

## 1. 阶段目标

阶段 8 的核心目标是把阶段 2 到阶段 6 形成的可运行界面升级成一套可长期维护的 Material3 设计系统和导航体验，同时为后续 TV 适配预埋低成本扩展点。

### 1.1 当前有效计划

<!-- v1.3: 明确 adaptive UI 调整/重构以现有导航契约为基线。 -->
Stage 8 当前有效计划是：在 `docs/architecture/01-navigation-map.md` 已定义的 route key、route 参数、顶层目的地和 ADR-0006 app-shell 自有导航状态边界之上，调整 / 重构 `shared/ui/adaptive` 的形态与输入策略、导航 shell 的响应式呈现，以及核心页面的 layout policy。换言之，本阶段优先重构“同一套导航在不同窗口、输入和形态下如何呈现”，而不是把 adaptive UI 重构解释为新增 route、改顶层目的地、替换导航状态模型或引入新的导航库。

如果后续为了 adaptive 体验确需改变导航契约，必须先更新 `docs/architecture/01-navigation-map.md`，并按影响范围判断是否需要 ADR；在文档完成前，不把该类变更混入普通 UI 重构任务。

完成后应满足：

- 所有可交互 Material3 组件、可点击行为和媒体横排/列表都经过 Yanamix 自有封装层，业务 feature 不再散落裸 `Button`、`Card`、`Surface`、`.clickable {}`、`LazyRow` 等调用点。
- `shared/ui/adaptive` 具备明确的输入模式与形态模型，至少提供 `LocalInputMode` 与 `LocalIsTv` 或等价 CompositionLocal；手机端、桌面端先作为 no-op / 策略输入，不提前实现完整 TV 焦点系统。
- 自适应 UI 重构以现有导航契约为起点：先调整导航呈现、adaptive local、页面 layout policy 和诊断可观测项，不静默改变 route key、route 参数、顶层目的地或 back stack 语义。
- 屏幕层保留按形态切换 layout 的扩展点，尤其 `Library` / `Search` / `Details` 这类浏览页不能只靠 WindowSizeClass 拉宽。
- 顶层导航改为 Material3 响应式导航：紧凑触摸使用底部导航，中大屏/桌面使用左侧侧边栏，侧边栏支持展开完整标签与收起仅图标两态，TV 先保留十英尺布局入口，不在本阶段强行完成遥控器全量体验。
- 播放页、详情页、媒体库、搜索、服务器管理和设置页完成一次一致的视觉、信息密度和交互梳理。
- `docs/stage-follow-ups.md` 中 Stage 8 已登记事项纳入计划：收藏状态通用建模、弱设备播放性能 gating 评估。

本阶段执行时按用户当前要求：暂时忽略阶段 6 中已被标记为忽略/延期的任务；不展开阶段 7 的缓存、离线与下载功能。

## 2. 当前基线

已存在：

- `shared/ui/foundation` 已有 `YanamixTheme`、`YanamixButton`、`YanamixCard`、`MediaPoster`、三态组件等 Material3 基础封装。
- `shared/ui/adaptive` 已有 `WindowSizeClass`、`LayoutProfile`、`InputProfile` 与 `AdaptiveScaffold`，但当前输入模式由 app-shell 固定传入 `InputProfile.Touch`。
- `shared/app-shell` 使用 ADR-0006 的自有导航状态，顶层目的地仍是 `ServerManagement` / `Library` / `Search` / `Settings`，`Details` / `Player` / `Diagnostics` 为 push。
- 代码中仍存在大量 feature 直接 import Material3 组件、直接 `.clickable {}`、直接 `LazyRow` / `LazyColumn` 的情况。
<!-- v1.1: 同步 adaptive UI 文档已补齐后的当前基线。 -->
- `docs/architecture/03-adaptive-ui.md` 已补齐 Stage 8 当前策略：先分竖屏 UI / 横屏 UI，再按 `touch` / `pointer` / `remote` 布局尺寸选择导航与页面布局。

阶段 8 开发前必须先确认这些基线，不得把已有 wrapper 或 ADR 决策当成空白重做。

## 3. 开发边界

### 3.1 本阶段要做

<!-- v1.3: 将“基于现有导航重构 adaptive UI”落到本阶段范围。 -->
- 基于现有导航契约做 adaptive UI 重构：
  - 保留 `ServerManagement` / `Library` / `Search` / `Settings` 顶层目的地、`Details` / `Player` / `Diagnostics` push 语义，以及 `MediaRef` 路由参数边界。
  - 重构 adaptive 策略注入、导航 shell 呈现、页面 layout policy 与诊断展示。
  - 若任何实现任务需要改 route key、route 参数、顶层目的地集合或 ADR-0006 导航状态模型，先暂停该实现并按 Stage Plan 变更流程补文档。
- 完善 `shared/ui/foundation` 的 Material3 设计系统封装：
  - `YanamixButton` / icon button / text button / tonal button。
  - `YanamixCard` / media card / list item / surface container。
  - `YanamixTextField` / dialog / sheet / segmented control / switch row / settings row。
  - `YanamixClickable` 或 `YanamixActionSurface`，统一承载点击、enabled、role、语义和未来 focus 修饰。
  - `YanamixMediaRail` / `YanamixLazyList` / `YanamixGrid` 等列表和横排 wrapper。
- 完善 `shared/ui/adaptive`：
  - 在现有 `InputProfile` 基础上确定 `InputMode` 命名与迁移策略。
  - 增加形态模型，例如 `UiFormFactor.Handheld` / `Tablet` / `Desktop` / `Tv`。
  - 提供 `LocalInputMode`、`LocalUiFormFactor`、`LocalIsTv` 或等价 CompositionLocal。
  - 让 app 入口按平台与窗口注入形态/输入策略，业务屏幕只读 adaptive local。
- 规划并落地 Material3 响应式导航 shell：
  - 紧凑触摸：底部导航。
- 平板/桌面：左侧侧边栏，支持展开完整标签与收起仅图标两态。
  - TV：保留横向浏览与十英尺 layout 入口，不把 TV 当成“手机 + 焦点”。
- 重构核心页面：
  - `Library`：首页化媒体浏览，使用统一 media rail/grid，保留 TV 横向排布局扩展点。
  - `Search`：从空壳/基础搜索升级为可扫描的结果页，保留当前 server / 聚合搜索入口的导航语义。
  - `Details`：重排详情 hero、播放动作、收藏动作、剧集列表和外部 ID 诊断信息。
  - `ServerManagement`：把添加、登录、切换、退出动作纳入统一表单与操作组件。
  - `Settings` / `Diagnostics`：用统一 settings row、section、状态组件表达运行态。
  - `Player` / `video-player-ui`：播放器控制层继续使用 Material3 与 `ui/mediaselect`，控制差异通过输入模式入口预留。
- 纳入 Stage 8 follow-ups：
  - 收藏状态通用建模、展示与写入能力。
  - 弱设备播放性能 gating 评估，优先建模和可观测信息，不在无依据时加入硬编码转码阈值。
- 补齐阶段 8 相关文档：
  - 新建或更新 `docs/architecture/03-adaptive-ui.md`。
  - 如果修改路由 key、参数或顶层目的地，同步更新 `docs/architecture/01-navigation-map.md`。
  - 如果设计系统封装层、输入模式、导航职责发生中等以上契约变更，新增 ADR。

### 3.2 本阶段不做

- 不实现 Stage 7 的下载任务、离线详情、离线播放、本地缓存完整体系。
- 不恢复 Stage 6 已延期/忽略的 Linux libmpv runtime sourcing、surface binding 或真实播放验证。
- 不引入 Jellyfin、WebDAV、TMDB 刮削等 datasource 扩展。
- 不把 feature 目录按 phone/tablet/tv/desktop 拆分。
- 不在本阶段完成完整 Android TV DPAD 焦点体验、焦点记忆、focusGroup 边界、遥控器特殊按键或复杂页面的 focus-as-state 兜底。
- 不新增无依据的固定超时、列表上限、文本截断、重试上限或静默回退。

## 4. 总体设计约束

- **全部 UI 基于 Material3。** 业务页面可以使用 `Text`、`Row`、`Column`、`Box` 等 Compose 基础布局，但可交互控件和容器必须通过 Yanamix wrapper 间接使用 Material3。
- **组件过壳。** feature、app-shell、video-player-ui 不直接使用裸 `Button`、`Card`、`Surface`、`IconButton`、`TextButton`、`Switch`、`RadioButton`、`AlertDialog`、`.clickable {}` 承载业务操作；统一走 `shared/ui/foundation` 或更高层 wrapper。
- **列表/横排过壳。** 媒体 rail、设置列表、搜索结果、剧集列表应使用统一 wrapper，让后续焦点、间距、滚动行为和 TV 横向浏览策略可以集中调整。
- **一个逻辑操作等于一个可聚焦单元。** 卡片上的多个独立动作必须有清晰分组；不要让一张媒体卡同时暴露多个互相竞争的 clickable。
- **形态切 layout，而不是只拉宽。** `WindowSizeClass` 可用于桌面/平板尺寸分支，但 TV 需要 `UiFormFactor.Tv` 或 `LocalIsTv` 参与决策。
- **TV 能力分阶段叠加。** 本阶段只建立 wrapper、输入模式和 layout 扩展点；获焦视觉、初始焦点、焦点记忆、DPAD 按键等留给后续 TV 深化阶段。
- **路由契约仍以导航地图为准。** 不新增屏幕或改路由参数时，不修改 `docs/architecture/01-navigation-map.md`；一旦改动，先更新文档再实现。
- **错误显式表达。** 收藏、搜索、详情、播放性能评估等新增能力失败时要暴露真实错误原因，不伪造空数据或默认成功。

## 5. 开发顺序

### 5.1 P0：文档与契约校准

任务：

- 新建 `docs/architecture/03-adaptive-ui.md`，定义 Stage 8 采用的 `WindowSizeClass`、`LayoutProfile`、`InputMode`、`UiFormFactor`、`LocalIsTv` 与 layout policy 规则。
- 做一次 wrapper 命名决策：沿用现有 `Yanamix*` 命名，或迁移到 `App*` 命名。若迁移会影响公共 API，应记录 ADR。
- 扫描当前裸 Material3 与 `.clickable {}` 使用点，形成迁移清单。
- 确认导航是否只改视觉壳，还是要改顶层目的地/路由参数。若改导航契约，先更新 `docs/architecture/01-navigation-map.md` 并记录 ADR。

完成标准：

- adaptive UI 架构文档存在，并被 Stage 8 plan 引用。
- wrapper 命名和导入边界明确。
- Stage 8 的 route 变更范围明确；无静默修改导航契约。

#### 5.1 执行留痕

<!-- v1.61: 详细执行留痕已迁移到 docs/stages/stage-8-ui-navigation-history.md；本计划只保留版本号与日期索引。 -->
详细留痕见：`docs/stages/stage-8-ui-navigation-history.md`。

| Version | Date |
|---|---|
| v1.2 | 2026-06-15 |

### 5.2 P1：Material3 foundation wrapper 完整化

任务：

- 在 `shared/ui/foundation` 补齐按钮、图标按钮、卡片、surface、list item、settings row、text field、dialog/sheet、segmented control、selection row 等 wrapper。
- 增加 `YanamixActionSurface` / `YanamixClickable`，集中处理 click、enabled、role、语义描述、未来 focus modifier。
- 增加 `YanamixMediaRail`、`YanamixMediaGrid`、`YanamixList` 这类结构 wrapper，内部仍使用 Compose Lazy 组件。
- 让 wrapper 使用现有 Material3 theme、shape、typography、colorScheme；不在 feature 内散落局部色值和圆角。
- 给 wrapper 增加 focused/pressed/disabled 的参数入口，但本阶段可先不实现 TV 获焦视觉。

完成标准：

- 新增或重构后的业务交互点均通过 foundation wrapper。
- `shared/ui/foundation` 不依赖 feature、data、datasource、playback 或平台实现。
- wrapper 不引入无依据的内容长度截断、条数上限或固定超时。

#### 5.2 执行留痕

<!-- v1.61: 详细执行留痕已迁移到 docs/stages/stage-8-ui-navigation-history.md；本计划只保留版本号与日期索引。 -->
详细留痕见：`docs/stages/stage-8-ui-navigation-history.md`。

| Version | Date |
|---|---|
| v1.4 | 2026-06-15 |

### 5.3 P2：adaptive 输入模式与形态模型

任务：

- 将现有 `InputProfile.Touch` 固定注入改为由 app 入口或 app-shell 按平台传入。
- 增加 `InputMode.Touch` / `Pointer` / `Remote` 或对现有 `InputProfile` 做兼容扩展。
- 增加 `UiFormFactor` 与 `LocalIsTv`，避免 TV 只由 expanded width 推断。
- 为 Android mobile、desktop、Android TV 入口定义默认注入策略。
- Diagnostics 展示当前 window size、layout profile、input mode、form factor，便于验证。
<!-- v1.12: 补充 Android 方向切换时保持 Activity / Compose 内容树，只更新 adaptive 布局。 -->
- Android mobile 与 Android TV 入口声明处理方向相关配置变化，使屏幕方向切换不重新创建应用内容、不重新加载数据，只由窗口尺寸变化触发布局更新。

完成标准：

- 手机/桌面现有路径行为不变。
- TV 入口即使暂不做完整焦点，也能在 CompositionLocal 中表达 `Remote` / `Tv`。
- feature 只读取 adaptive local，不直接读取 Android `Context`、desktop window 或 app module 类型。

#### 5.3 执行留痕

<!-- v1.61: 详细执行留痕已迁移到 docs/stages/stage-8-ui-navigation-history.md；本计划只保留版本号与日期索引。 -->
详细留痕见：`docs/stages/stage-8-ui-navigation-history.md`。

| Version | Date |
|---|---|
| v1.5 | 2026-06-15 |
| v1.12 | 2026-06-16 |

### 5.4 P3：导航 shell 重构

任务：

- 把当前 `AppNavigationBar` 抽为自有 wrapper，例如 `YanamixNavigationScaffold`。
- 根据 adaptive profile 选择底部导航或左侧侧边栏；横屏左侧栏按输入档位决定默认收起 / 展开状态。
- 顶层目的地继续遵守 `ServerManagement` / `Library` / `Search` / `Settings` tab 语义，除非先完成导航地图更新。
- 为 `Details` / `Player` / `Diagnostics` 提供一致的 back affordance，避免每个 screen 自行拼接返回入口。
<!-- v1.54: 补充 Android 系统返回键接入 app-shell 自有导航返回栈。 -->
- Android mobile 与 Android TV 入口将系统返回键通过可注入槽位交给 app-shell；push 页面优先调用 `AppNavigationState.goBack()` 返回来源，顶层页面保留 Android 默认退出行为。
<!-- v1.55: 修正 Android runtime 不兼容的返回栈弹出实现。 -->
- `AppNavigationState.goBack()` 不得使用会在 Android 字节码中解析为 `java.util.List.removeLast()` 的调用；返回栈弹出使用 Android 兼容的索引删除路径。
<!-- v1.10: 修正 desktop 窗口控制呈现：不保留顶部标题栏占位，导航侧栏与页面内容覆盖完整 y 轴。 -->
- Desktop 入口隐藏系统原生标题栏，并在应用 UI 右上角叠加 Windows 系统图标字体风格的最小化、最大化 / 还原、关闭控制；侧边栏与页面内容从 y=0 开始铺满窗口，实现只落在 `app/desktop` 与 app-shell 的 `windowOverlay` 可选覆盖层槽位，不把 desktop window API 泄漏到 feature。
<!-- v1.11: 补充 desktop 透明拖拽区，不恢复可见标题栏。 -->
- Desktop 入口在顶部叠加透明窗口拖拽区，用于无标题栏窗口移动；拖拽实现只落在 `app/desktop`，不改变 app-shell / feature 的平台边界。
<!-- v1.24: v1.9-v1.11 的 undecorated + Compose 透明拖拽方案已废弃 / Superseded；改为保留系统窗口框架 + JNA 窗口过程接管，见 ADR-0020。 -->
- Desktop 入口改为保留标准（非 undecorated）窗口框架，通过 JNA 自定义窗口过程隐藏标题栏（`WM_NCCALCSIZE` 返回 0）并把拖拽 / 缩放命中交回系统（`WM_NCHITTEST`），从而恢复系统级最小化 / 最大化 / 还原动画、Aero Snap、阴影与原生边缘缩放；窗口控制按钮继续由 `windowOverlay` 自绘并上报 bounds，标题可拖拽区用几何命中、左上角导航控件固定让位。该实现替代 v1.9–v1.11 的 undecorated + 透明拖拽方案，仍只落在 `app/desktop` 与 app-shell `windowOverlay`，不把 desktop window API 泄漏到 feature。见 ADR-0020。
<!-- v1.39: 修正 desktop 窗口 chrome 的 app/shared 边界；v1.24 中“窗口控制按钮视觉仍落在 app/desktop”的表述已废弃 / Superseded。 -->
- Desktop 窗口 chrome 当前边界：`app/desktop` 只保留 Compose Desktop `Window` 创建、Windows JNA / Win32 窗口过程接管、窗口状态回调与命中状态适配；窗口控制按钮视觉、hover、语义、bounds 上报组件放在 `shared/ui/foundation`，desktop window chrome overlay 与 adaptive 让位几何放在 `shared/app-shell`。`app/desktop` 不直接依赖 Compose Material3 / foundation 视觉组件，不保留非必要 UI 代码。见 ADR-0020 v1.39 修订。
<!-- v1.25: 修复 v1.24 JNA 方案运行期窗口拖拽 / 边缘缩放失效、控制按钮悬停反馈、内容与控制组件重合、竖屏侧边栏遮罩。 -->
- Desktop 窗口拖拽与原生边缘缩放修复：v1.24 的窗口过程在子渲染窗口未及时安装命中过程时会被 Compose / Skiko 子窗口独吞鼠标，导致标题拖拽与边缘缩放失效；改为延迟并在父窗口 `WM_WINDOWPOSCHANGED` 中重复安装子窗口命中过程，直到成功一次为止（子窗口可能在窗口首帧后才创建）。
- Desktop 窗口控制按钮最小化 / 最大化（还原）补齐灰色悬停高亮：悬停背景改用 `onSurface` 半透明叠加（跟随浅 / 深色主题），与关闭按钮红色悬停一致提供可见反馈。
- Desktop 内容顶部安全区：为页面内容预留与窗口控制按钮等高的顶部 inset（经 `YanamixApp.windowContentTopPadding` → app-shell → `YanamixNavigationScaffold.contentTopInset` 注入），避免横屏 / 竖屏内容与右上角窗口控制组件重合。
- 竖屏侧边栏展开呈现：展开侧边栏与遮罩停在底部导航栏上方（不延伸到导航栏之后），并为非侧边栏覆盖区域加浅灰色遮罩，明确展开态并保留点击 / 拖动收起；遮罩不显示焦点高亮、ripple 或点击动画。
- 增加导航选择状态、禁用状态和无服务器状态下 Library/Search 的明确空态。
<!-- v1.13: 调整竖屏 Android 导航呈现，不使用标题栏和全屏覆盖抽屉。 -->
- 竖屏 UI 取消顶部标题栏；左上角导航按钮以浮层按钮呈现，展开后显示定宽侧边栏，不使用全屏覆盖式导航页。
<!-- v1.14: 补充竖屏悬浮按钮融合与侧边栏过渡动画。 -->
- 竖屏左上角导航按钮保持悬浮可见，展开时与定宽侧边栏顶部控制融合；竖屏侧边栏出现 / 退出和横屏侧边栏展开 / 收起均使用过渡动画。
<!-- v1.15: 补充竖屏标题避让与横屏侧边栏标签显示时机。 -->
- 竖屏 UI 存在左上角浮层导航 / 返回按钮时，导航 shell 为页面内容预留顶部安全空间，确保任意页面标题不与按钮重合；横屏侧边栏展开时，完整标签在宽度过渡完成后再显示，避免窄宽度下文本竖排换行。
<!-- v1.16: v1.15 的横屏标签延后显示方案已废弃 / Superseded；改为横排裁剪式露出。 -->
- 横屏侧边栏展开时，完整标签从展开开始保持单行横排渲染，由侧边栏当前宽度裁剪，并随着宽度扩大逐步露出完整文本。
<!-- v1.17: 补充横屏收起时横排标签逐步收入与图标稳定。 -->
- 横屏侧边栏收起时，宽度动画期间继续保持单行横排标签并随宽度缩小逐步收入；收起态图标与动画期间图标保持一致的起点对齐，避免图标弹跳。
<!-- v1.18: v1.17 的收起态图标起点对齐方案已废弃 / Superseded；收起态图标改为按钮内居中。 -->
- 横屏侧边栏收起完成后的仅图标按钮中，图标必须位于按钮中心。
<!-- v1.19: 补充横屏侧边栏图标随宽度动画同步移动。 -->
- 横屏侧边栏打开 / 收起过程中，图标应随侧边栏宽度动画在展开态图标位置与收起态按钮中心之间同步移动。
<!-- v1.20: v1.19 中用当前侧边栏宽度作为收起态端点的实现已废弃 / Superseded；改为固定端点插值，避免左右弹跳。 -->
- 横屏侧边栏打开 / 收起过程中，图标位置必须只在固定的收起态按钮中心与固定的展开态图标槽位之间插值：展开时从收起态按钮中心略微左移到展开态位置，收起时从展开态位置略微右移回收起态按钮中心。
<!-- v1.21: 补充侧边栏中段入口布局与竖屏展开关闭交互。 -->
- 侧边栏中段入口不再通过上下弹性留白垂直居中，改为紧跟顶部入口区排列；底部入口仍固定在底部。
- 竖屏 UI 侧边栏展开后，点击非侧边栏覆盖页面区域应收起侧边栏；在展开侧边栏内向左滑动也应收起侧边栏。
<!-- v1.22: 细化竖屏侧边栏拖动关闭与外部点击层反馈。 -->
- 竖屏 UI 展开侧边栏的拖动关闭不得在拖动过程中立即触发；用户长按或拖动停顿时保持展开，松手时按最后一段水平拖动方向决定：最后向左则关闭，最后向右或无水平拖动则保持展开。
- 竖屏 UI 展开侧边栏外部覆盖区域的点击关闭层不显示焦点高亮、ripple 或点击动画。
<!-- v1.23: 补充竖屏侧边栏拖动过程位置跟随。 -->
- 竖屏 UI 展开侧边栏在水平拖动过程中应跟随手指移动；松手后仍按最后一段水平拖动方向决定关闭或保持展开。

完成标准：

- app-shell 中不直接散落裸 `NavigationBar` / `NavigationBarItem`。
- 导航视觉与布局可由 adaptive profile 切换。
- ADR-0006 的自有导航状态边界仍成立，或已有新的 ADR 说明替代方案。

#### 5.4 执行留痕

<!-- v1.61: 详细执行留痕已迁移到 docs/stages/stage-8-ui-navigation-history.md；本计划只保留版本号与日期索引。 -->
详细留痕见：`docs/stages/stage-8-ui-navigation-history.md`。

| Version | Date |
|---|---|
| v1.6 | 2026-06-15 |
| v1.7 | 2026-06-15 |
| v1.8 | 2026-06-15 |
| v1.9 | 2026-06-16 |
| v1.10 | 2026-06-16 |
| v1.11 | 2026-06-16 |
| v1.13 | 2026-06-16 |
| v1.14 | 2026-06-16 |
| v1.15 | 2026-06-16 |
| v1.16 | 2026-06-16 |
| v1.17 | 2026-06-16 |
| v1.18 | 2026-06-16 |
| v1.19 | 2026-06-16 |
| v1.20 | 2026-06-16 |
| v1.21 | 2026-06-16 |
| v1.22 | 2026-06-16 |
| v1.23 | 2026-06-16 |
| v1.24 | 2026-06-16 |
| v1.25 | 2026-06-17 |
| v1.26 | 2026-06-17 |
| v1.27 | 2026-06-17 |
| v1.28 | 2026-06-17 |
| v1.29 | 2026-06-17 |
| v1.30 | 2026-06-17 |
| v1.38 | 2026-06-17 |
| v1.39 | 2026-06-18 |
| v1.54 | 2026-06-22 |
| v1.55 | 2026-06-22 |

### 5.5 P4：核心浏览页面 UI 重构

任务：

- `Library`：
  - 媒体 rail / grid 全部走 wrapper。
  - compact 使用纵向 section + 横向 rail；desktop/tablet 使用更高信息密度布局；TV 预留大海报横向排布局。
  - 媒体卡只暴露一个主点击单元，二级动作进入详情或统一 action menu。
- `Search`：
  - 搜索输入、scope 切换、结果列表/网格走 wrapper。
  - 当前 server / 聚合搜索的 UI 入口与导航语义保持清晰，不改变当前激活 server。
- `Details`：
  - 详情 hero、播放按钮、收藏按钮、剧集列表、元数据区重新组织。
  - 收藏功能作为 Stage 8 follow-up 落地时，状态和写入经 data/domain/datasource-api 边界，不在 UI 写 `if (emby)`。
  - 外部 ID 等诊断性信息默认放入低优先级区域，不抢主要观看路径。

完成标准：

- 三个页面在 compact、expanded、desktop profile 下都有可扫描布局。
- TV layout 入口存在，但完整遥控器焦点体验不作为本阶段完成标准。
- Details 收藏动作具备明确 loading/error/success 表达。

#### 5.5 执行留痕

<!-- v1.61: 详细执行留痕已迁移到 docs/stages/stage-8-ui-navigation-history.md；本计划只保留版本号与日期索引。 -->
详细留痕见：`docs/stages/stage-8-ui-navigation-history.md`。

| Version | Date |
|---|---|
| v1.40 | 2026-06-18 |
| v1.41 | 2026-06-19 |
| v1.45 | 2026-06-20 |
| v1.46 | 2026-06-20 |
| v1.47 | 2026-06-20 |
| v1.48 | 2026-06-20 |
| v1.50 | 2026-06-21 |
| v1.51 | 2026-06-22 |
| v1.52 | 2026-06-22 |
| v1.53 | 2026-06-22 |

### 5.6 P5：管理、设置、诊断和播放器控制 UI 重构

任务：

  - `ServerManagement`：
  - 服务器卡片、登录表单、登录时连接校验、使用/退出动作全部走 wrapper。
  - 登录弹窗使用统一 dialog/text field/button，并在弹窗内直接展示连接/认证失败信息，不再提供独立测试连接按钮。
- `Settings`：
  - 使用统一 settings section、settings row、switch row、selection row。
  - 播放语言设置继续使用现有 data 层偏好，不引入 Stage 7 缓存功能。
- `Diagnostics`：
  - 增加 adaptive/profile 与 backend 信息的可扫描分组。
  - 保持诊断信息显式，不把真实错误伪装成正常无数据。
- `Player` / `video-player-ui`：
  - 控制按钮、进度条、轨道选择入口走 wrapper。
  - 按 `InputMode` 预留 touch/pointer/remote 控制层布局入口。
  - 不在本阶段新增 DPAD 特殊按键、焦点记忆或复杂 focus state。
<!-- v1.57: 用户补充播放器区域不覆盖侧边栏。 -->
  - Desktop 播放页当前有效呈现：不做播放器独占整窗；mpv `--wid` child window 只绑定在 app-shell 页面内容区域内，播放器区域不得覆盖横屏侧边栏；播放器控制组件仍通过透明 overlay 叠加在视频上，但 overlay bounds 只跟随播放器页面区域，并继续保留 app-shell 提供的页面返回按钮、窗口控制、窗口拖拽和边缘缩放。
<!-- v1.58: 已废弃 / Superseded。旧方案让 overlay bounds 使用 Compose scene bounds 与 owner client physical size 换算；后续排查确认该方案仍会混用 Compose 渲染根窗口、顶层 owner client 与 AWT child window 的坐标/刷新节奏。 -->
<!-- v1.59: 已废弃 / Superseded by v1.60。该方案以 mpv 实际 AWT child window HWND 为单一几何权威；后续确认 overlay UI 应跟随主应用窗口客户区内的播放器内容 bounds，避免依赖子窗口 HWND rect 的刷新节奏。 -->
<!-- v1.60: 记录 desktop player overlay 改用主窗口客户区坐标定位。 -->
  - Desktop 播放页 overlay 当前有效行为：透明 overlay window 只作为播放器控件叠加层，不能被鼠标单独拖动或触发自身缩放；其位置与尺寸跟随 Compose 页面内容区在主窗口客户区内的 `PlayerContentBounds`。`DesktopPlayerSurfaceContent` 通过 `onGloballyPositioned` 获取播放器内容区相对主窗口的坐标与尺寸，overlay sync 层持有 owner HWND 并用 `ClientToScreen(ownerHwnd, topLeft)` 转换为屏幕坐标后定位 overlay；不再由 `PlayerSurfaceHost` 发布 child window `sourceHwnd`，也不再在 overlay 同步路径中读取 child HWND `GetWindowRect`。`WM_WINDOWPOSCHANGED` 仍作为主窗口移动 / 缩放后的补充同步触发。若从竖屏 UI 点击播放，desktop 入口将窗口宽度提升到横屏 UI 断点，Player 进入时横屏侧边栏初始收起。
<!-- v1.62: 补充 Windows 原生拖拽 resize 期间的 overlay 同步策略。 -->
  - Desktop 播放页 overlay 在 Windows 主窗口原生边缘拖拽 / AltSnap resize 期间的同步策略：`WM_WINDOWPOSCHANGED` 只作为触发信号，几何以 `GetClientRect(ownerHwnd)` 与 `ClientToScreen(ownerHwnd, POINT(...))` 为准。`WM_ENTERSIZEMOVE` 保存该次拖拽开始时 `lastBounds.leftPx/topPx`，拖拽中用该起始偏移与实时 owner client 尺寸计算 overlay bounds；`WM_EXITSIZEMOVE` 先按同一路径做最终同步，再等 Compose relayout 纠正响应式断点变化。已知限制：拖拽过程中跨响应式布局断点时，overlay 按起始偏移定位，`WM_EXITSIZEMOVE` 后 relayout 纠正，可能视觉跳变。最小化期间用 `IsIconic(ownerHwnd)` 跳过几何同步。
<!-- v1.63: 修正 overlay resize flags，移除会抑制透明 overlay 重绘的 SWP_NOREDRAW。 -->
  - Desktop 播放页 overlay 原生定位使用 `SetWindowPos(overlayHwnd, null, x, y, width, height, SWP_NOACTIVATE | SWP_NOZORDER | SWP_NOCOPYBITS)`。不再传 `SWP_NOREDRAW`：实测用户反馈显示，只有 overlay 刚被鼠标唤出并存在动画 / 交互 invalidation 时才偶现跟手，说明抑制 redraw 会让透明 Compose overlay 的 resize relayout 缺少稳定绘制触发。

完成标准：

- app-shell、feature、video-player-ui 的业务交互导入基本收口到 foundation / mediaselect / adaptive wrapper。
- 播放页不直接依赖任何具体 backend，仍只通过 `video-player-api` 与注入的 `MediaPlayerFactory`。

#### 5.6 执行留痕

<!-- v1.61: 详细执行留痕已迁移到 docs/stages/stage-8-ui-navigation-history.md；本计划只保留版本号与日期索引。 -->
详细留痕见：`docs/stages/stage-8-ui-navigation-history.md`。

| Version | Date |
|---|---|
| v1.63 | 2026-06-24 |
| v1.62 | 2026-06-24 |
| v1.60 | 2026-06-23 |
| v1.59 | 2026-06-23 |
| v1.58 | 2026-06-23 |
| v1.56 | 2026-06-23 |
| v1.57 | 2026-06-23 |
| v1.31 | 2026-06-17 |
| v1.32 | 2026-06-17 |
| v1.33 | 2026-06-17 |
| v1.35 | 2026-06-17 |
| v1.36 | 2026-06-17 |
| v1.37 | 2026-06-17 |

### 5.7 P6：Stage 8 follow-ups 落地

任务：

- 收藏状态：
  - 在 domain 中建模通用收藏状态。
  - 在 datasource-api 中增加用户数据写入能力，Emby 实现核对 `POST` / `DELETE /Users/{UserId}/FavoriteItems/{Id}`。
  - 在 data 层提供 facade，Details 通过 facade 读写收藏。
  - feature 不出现 `if (emby)`。
- 弱设备播放性能 gating：
  - 先定义评估信息来源，例如平台形态、播放器能力、媒体编码/分辨率/HDR、实际播放错误或诊断事件。
  - 不在无证据时加入固定 HEVC/4K 阈值或强制转码规则。
  - 如需要 gating 策略，先形成 ADR，说明触发条件、目的、影响范围和可调整方式。

完成标准：

- `docs/stage-follow-ups.md` 中 Stage 8 对应事项只有在实现、测试、文档完成后才能标记为完成。
- 收藏失败能向 UI 暴露真实错误。
- 性能 gating 若未进入实现，应保留为设计结论或后续 follow-up，不伪装成已完成。

## 6. 验证计划

文档与静态检查：

- `rg "import androidx.compose.material3.(Button|Card|Surface|IconButton|TextButton|Switch|RadioButton|AlertDialog|NavigationBar|NavigationBarItem)" shared\app-shell shared\feature shared\video-player\video-player-ui`
- `rg "\.clickable\s*\{" shared\app-shell shared\feature shared\video-player\video-player-ui`
- `rg "LazyRow|LazyColumn|LazyVerticalGrid|LazyHorizontalGrid" shared\feature shared\video-player\video-player-ui`
- 核对 `docs/architecture/01-navigation-map.md` 与实际路由契约一致。
- 核对 `docs/architecture/03-adaptive-ui.md` 与 `shared/ui/adaptive` 实现一致。

构建与测试使用 Windows 侧 Gradle wrapper：

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:PATH = "${env:JAVA_HOME}\bin;$env:PATH"
.\gradlew.bat :shared:ui:foundation:allTests :shared:ui:adaptive:allTests :shared:app-shell:allTests :shared:feature:library:allTests :shared:feature:details:allTests :shared:feature:settings:allTests
```

人工冒烟：

- Android mobile：启动、切换四个顶层目的地、Library -> Details -> Player -> Back。
- Desktop：调整窗口宽度，确认 bottom navigation / rail / side layout 切换稳定。
- Android TV 入口：确认 `InputMode.Remote` / `LocalIsTv` 注入和 TV layout 分支可观测；不把完整遥控器体验作为本阶段验收。

## 7. 完成标准

- Stage 8 相关文档存在且互相一致：本计划、adaptive UI 文档、必要 ADR、必要导航地图更新。
- Material3 可交互组件和 clickable 行为已通过 Yanamix wrapper 收口。
- 核心页面完成 UI 和信息架构重构，compact / tablet / desktop 至少有合理布局；TV 有布局扩展点。
- 业务 feature 不按平台拆目录，不直接依赖平台 API。
- 收藏状态 follow-up 已完成或明确记录未完成原因与后续阶段。
- 弱设备播放性能 gating 已完成评估；若新增任何 gating 限制，必须有 ADR、注释、测试和风险说明。
- 阶段 7 下载/离线功能未被混入本阶段。

## Revision History

<!-- v1.61: 详细 Revision History 已迁移到 docs/stages/stage-8-ui-navigation-history.md；本计划只保留版本号与修改日期。 -->
详细修订说明见：`docs/stages/stage-8-ui-navigation-history.md`。

| Date | Version |
|---|---|
| 2026-06-24 | v1.63 |
| 2026-06-24 | v1.62 |
| 2026-06-24 | v1.61 |
| 2026-06-23 | v1.60 |
| 2026-06-23 | v1.59 |
| 2026-06-23 | v1.58 |
| 2026-06-23 | v1.57 |
| 2026-06-23 | v1.56 |
| 2026-06-22 | v1.55 |
| 2026-06-22 | v1.54 |
| 2026-06-22 | v1.53 |
| 2026-06-22 | v1.52 |
| 2026-06-22 | v1.51 |
| 2026-06-20 | v1.48 |
| 2026-06-21 | v1.50 |
| 2026-06-21 | v1.49 |
| 2026-06-20 | v1.47 |
| 2026-06-20 | v1.46 |
| 2026-06-20 | v1.45 |
| 2026-06-20 | v1.44 |
| 2026-06-19 | v1.43 |
| 2026-06-19 | v1.42 |
| 2026-06-19 | v1.41 |
| 2026-06-18 | v1.39 |
| 2026-06-17 | v1.38 |
| 2026-06-17 | v1.37 |
| 2026-06-17 | v1.36 |
| 2026-06-17 | v1.35 |
| 2026-06-17 | v1.34 |
| 2026-06-17 | v1.33 |
| 2026-06-17 | v1.32 |
| 2026-06-17 | v1.31 |
| 2026-06-17 | v1.30 |
| 2026-06-17 | v1.29 |
| 2026-06-17 | v1.28 |
| 2026-06-17 | v1.27 |
| 2026-06-17 | v1.26 |
| 2026-06-17 | v1.25 |
| 2026-06-16 | v1.24 |
| 2026-06-16 | v1.23 |
| 2026-06-16 | v1.22 |
| 2026-06-16 | v1.21 |
| 2026-06-16 | v1.20 |
| 2026-06-16 | v1.19 |
| 2026-06-16 | v1.18 |
| 2026-06-16 | v1.17 |
| 2026-06-16 | v1.16 |
| 2026-06-16 | v1.15 |
| 2026-06-16 | v1.14 |
| 2026-06-16 | v1.13 |
| 2026-06-16 | v1.12 |
| 2026-06-16 | v1.11 |
| 2026-06-16 | v1.10 |
| 2026-06-16 | v1.9 |
| 2026-06-15 | v1.8 |
| 2026-06-15 | v1.7 |
| 2026-06-15 | v1.6 |
| 2026-06-15 | v1.5 |
| 2026-06-15 | v1.4 |
| 2026-06-15 | v1.3 |
| 2026-06-15 | v1.2 |
| 2026-06-14 | v1.1 |
| 2026-06-14 | v1.0 |
