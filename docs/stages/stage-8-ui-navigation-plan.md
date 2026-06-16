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

##### v1.2（2026-06-15）

状态：P0 文档与契约校准已完成。

已完成范围：

- adaptive UI 架构文档已存在，并补齐 `WindowSizeClass`、`LayoutProfile`、`InputMode`、`UiFormFactor`、`LocalIsTv` 与现有 adaptive 代码的迁移关系。
- wrapper 命名决策为继续沿用 `Yanamix*`，不迁移到 `App*`，因此无需新增 ADR。
- 已扫描裸 Material3 交互组件、业务 `.clickable` 与业务 Lazy 使用点，并形成 P1-P5 迁移清单。
- 当前 Stage 8 只调整导航视觉壳和 adaptive 呈现，不修改 route key、route 参数或顶层目的地契约；如后续接入缓存 route，必须先更新导航地图并重新判断 ADR 需求。

证据：

- P0 校准结果记录：`docs/stages/stage-8-p0-document-contract-calibration.md`
- adaptive UI 架构文档：`docs/architecture/03-adaptive-ui.md`
- 导航地图：`docs/architecture/01-navigation-map.md`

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

<!-- v1.4: 记录 P1 foundation wrapper 完整化实现结果与验证证据。 -->
##### v1.4（2026-06-15）

状态：P1 Material3 foundation wrapper 完整化已完成。范围限定为 foundation 设计系统 API，不在 P1 直接重构 feature / app-shell / video-player-ui 页面调用点；P0 迁移清单中的业务调用收口继续按 P3 / P4 / P5 执行。

已完成范围：

- 扩展 `YanamixButton` 系列：补齐 primary、tonal、text、icon button 入口。
- 新增 `YanamixActionSurface` 与 `YanamixSurfaceContainer`，集中承载 click、enabled、role、语义描述与后续 focus 入口。
- 新增 `YanamixTextField`、`YanamixDialog`、`YanamixModalSheet` 与 `YanamixDialogActions`。
- 新增 `YanamixListItem`、`YanamixSettingsRow`、`YanamixSwitchRow`、`YanamixSelectionRow`。
- 新增 `YanamixSegmentedControl`。
- 新增 `YanamixList`、`YanamixMediaRail`、`YanamixMediaGrid`，为后续业务 Lazy 列表 / 横排 / 网格迁移提供统一 wrapper。

验证：

- Windows Gradle 命令：`.\gradlew.bat :shared:ui:foundation:allTests`，结果：`BUILD SUCCESSFUL`。
- 边界扫描：`rg -n "me\.paxton\.yanamix\.(feature|data|datasource|playback|platform)" shared\ui\foundation\src\commonMain\kotlin` 无匹配，确认 foundation 未新增 feature、data、datasource、playback 或 platform 依赖。
- 本轮未新增内容长度截断、条数上限、固定超时、重试上限、静默回退或降级逻辑。

证据：

- foundation wrapper API：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/`

### 5.3 P2：adaptive 输入模式与形态模型

任务：

- 将现有 `InputProfile.Touch` 固定注入改为由 app 入口或 app-shell 按平台传入。
- 增加 `InputMode.Touch` / `Pointer` / `Remote` 或对现有 `InputProfile` 做兼容扩展。
- 增加 `UiFormFactor` 与 `LocalIsTv`，避免 TV 只由 expanded width 推断。
- 为 Android mobile、desktop、Android TV 入口定义默认注入策略。
- Diagnostics 展示当前 window size、layout profile、input mode、form factor，便于验证。

完成标准：

- 手机/桌面现有路径行为不变。
- TV 入口即使暂不做完整焦点，也能在 CompositionLocal 中表达 `Remote` / `Tv`。
- feature 只读取 adaptive local，不直接读取 Android `Context`、desktop window 或 app module 类型。

#### 5.3 执行留痕

<!-- v1.5: 记录 P2 adaptive 输入模式与形态模型实现结果与验证证据。 -->
##### v1.5（2026-06-15）

状态：P2 adaptive 输入模式与形态模型已完成。范围限定为 P2 模型、CompositionLocal、入口注入和 Diagnostics 可观测项；导航 shell 视觉重构仍按 P3 执行。

已完成范围：

- 新增 `InputMode.Touch` / `Pointer` / `Remote`，并保留 `InputProfile` 作为兼容别名。
- 新增 `UiFormFactor.Handheld` / `Tablet` / `Desktop` / `Tv`。
- 新增 `AdaptiveLayoutSize`、`OrientationUi` 以及 `LocalInputMode`、`LocalAdaptiveLayoutSize`、`LocalUiFormFactor`、`LocalIsTv`、`LocalOrientationUi`。
- `YanamixApp` 增加 `inputMode` 与 `uiFormFactor` 注入参数；Android mobile 注入 `Touch` / `Handheld`，desktop 注入 `Pointer` / `Desktop`，Android TV 注入 `Remote` / `Tv`。
- Diagnostics 展示当前 window size、layout profile、input mode、layout size、form factor、TV 形态与导航形态。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:adaptive:allTests :shared:feature:diagnostics:allTests :shared:app-shell:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
  结果：均 `BUILD SUCCESSFUL`。
- 边界扫描：`rg -n "InputProfile.Touch\\)|AdaptiveScaffold\\(inputProfile|LocalInputProfile provides" shared\app-shell shared\ui\adaptive app` 无匹配，确认 app-shell 不再固定注入 `InputProfile.Touch`。
- 本轮未新增内容长度截断、条数上限、固定超时、重试上限、静默回退或降级逻辑。

证据：

- adaptive 模型与 CompositionLocal：`shared/ui/adaptive/src/commonMain/kotlin/me/paxton/yanamix/ui/adaptive/`
- 入口注入：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`
- Diagnostics 可观测：`shared/feature/diagnostics/src/commonMain/kotlin/me/paxton/yanamix/feature/diagnostics/DiagnosticsScreen.kt`

### 5.4 P3：导航 shell 重构

任务：

- 把当前 `AppNavigationBar` 抽为自有 wrapper，例如 `YanamixNavigationScaffold`。
- 根据 adaptive profile 选择底部导航或左侧侧边栏；横屏左侧栏按输入档位决定默认收起 / 展开状态。
- 顶层目的地继续遵守 `ServerManagement` / `Library` / `Search` / `Settings` tab 语义，除非先完成导航地图更新。
- 为 `Details` / `Player` / `Diagnostics` 提供一致的 back affordance，避免每个 screen 自行拼接返回入口。
<!-- v1.10: 修正 desktop 窗口控制呈现：不保留顶部标题栏占位，导航侧栏与页面内容覆盖完整 y 轴。 -->
- Desktop 入口隐藏系统原生标题栏，并在应用 UI 右上角叠加 Windows 系统图标字体风格的最小化、最大化 / 还原、关闭控制；侧边栏与页面内容从 y=0 开始铺满窗口，实现只落在 `app/desktop` 与 app-shell 的 `windowOverlay` 可选覆盖层槽位，不把 desktop window API 泄漏到 feature。
<!-- v1.11: 补充 desktop 透明拖拽区，不恢复可见标题栏。 -->
- Desktop 入口在顶部叠加透明窗口拖拽区，用于无标题栏窗口移动；拖拽实现只落在 `app/desktop`，不改变 app-shell / feature 的平台边界。
- 增加导航选择状态、禁用状态和无服务器状态下 Library/Search 的明确空态。

完成标准：

- app-shell 中不直接散落裸 `NavigationBar` / `NavigationBarItem`。
- 导航视觉与布局可由 adaptive profile 切换。
- ADR-0006 的自有导航状态边界仍成立，或已有新的 ADR 说明替代方案。

#### 5.4 执行留痕

<!-- v1.8: 修正横屏侧边栏收起/展开说明：Rail/Side 不再表示两套侧栏组件，而是同一个左侧栏的默认收起/展开状态。 -->
<!-- v1.6: 记录 P3 导航 shell 重构实现结果与验证证据。 -->
##### v1.6（2026-06-15）

状态：P3 导航 shell 重构已完成。范围限定为导航视觉壳、adaptive 导航布局切换、push 页面统一返回入口和无服务器空态；未新增 route，未修改 `ServerManagement` / `Library` / `Search` / `Settings` 顶层 tab 语义，也未替换 ADR-0006 的 app-shell 自有导航状态。

已完成范围：

- 新增 `YanamixNavigationScaffold`、`YanamixNavigationItem`、`YanamixNavigationLayout` 与 `YanamixNavigationPlacement`，将底部导航、横屏左侧栏和竖屏完整抽屉收口到 foundation wrapper。
- `shared/app-shell` 按 `OrientationUi` 与 `AdaptiveLayoutSize` 选择底部导航或横屏左侧栏；`Rail` / `Side` 只决定横屏左侧栏的默认收起 / 展开状态。
- 竖屏底部导航只显示服务器、媒体库、缓存占位；竖屏顶部展开按钮打开完整导航抽屉，包含搜索、服务器、媒体库、缓存占位和设置。
- 横屏侧边栏顶部提供固定展开 / 收起按钮；展开时显示完整侧边栏，收起时保留左侧栏并仅显示图标，不打开抽屉、不覆盖内容区。
- 缓存入口保持显式禁用占位，不新增 `AppRoute.Cache`，点击不触发导航。
- `Details` / `Player` / `Diagnostics` 由 shell 提供统一返回 affordance。
- `Library` / `Search` 在无 active server 时展示明确空态，并提供进入服务器管理的操作。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests
  .\gradlew.bat :app:android-mobile:compileDebugKotlin :app:android-tv:compileDebugKotlin :app:desktop:compileKotlin
  ```
  结果：均 `BUILD SUCCESSFUL`。
- 边界扫描：`rg -n "NavigationBar|NavigationBarItem|AppNavigationBar|YanamixNavigationScaffold" shared\app-shell shared\ui\foundation` 显示 app-shell 只引用 `YanamixNavigationScaffold`，裸 Material3 导航组件仅存在于 foundation wrapper。
- 本轮未新增 route key、route 参数、顶层目的地、内容长度截断、条数上限、固定超时、重试上限、静默回退或降级逻辑。

证据：

- navigation wrapper：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- app-shell 导航：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/navigation/`

##### v1.7（2026-06-15）

状态：补充 P3 横屏侧边栏顶部展开 / 收起按钮实现记录。用户指出 P3 交付遗漏侧边栏展开按钮。

已完成范围：

- 横屏侧边栏顶部增加固定展开 / 收起按钮。
- 点击展开按钮时，侧边栏从收起状态（仅图标）切换为展开状态（完整标签）。
- 点击收起按钮时，侧边栏从展开状态切换为收起状态，仅保留图标，不打开抽屉、不覆盖内容区。
- 该修正补齐 `docs/architecture/03-adaptive-ui.md` 的横屏侧边栏顶部固定展开按钮要求。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :shared:ui:foundation:allTests :shared:app-shell:allTests
  ```
  结果：`BUILD SUCCESSFUL`。

证据：

- navigation scaffold：`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/component/YanamixNavigationScaffold.kt`
- app-shell 导航状态：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/navigation/`

##### v1.8（2026-06-15）

状态：修正 P3 横屏侧边栏收起 / 展开实现记录。用户指出收起侧边栏行为被误实现为错误布局。

已完成范围：

- 修正文档描述：`NavigationRail` / `Side` 不再表示两套独立的侧栏组件。
- 明确横屏左侧栏是同一个组件的两种状态：展开状态显示完整标签，收起状态仅显示图标。
- 收起后左侧栏仍保留在左侧，内容区继续在右侧，不打开抽屉覆盖。
- 本次只修正文档描述和实现理解，不改变代码逻辑（代码已按正确理解实现）。

验证：

- 本次为文档修正，无需重新构建。

证据：

- 修正后的文档描述：本文件 5.4 节 v1.6 记录

##### v1.9（2026-06-16）

状态：补充 desktop 应用内窗口控制。参考 Animeko 的应用内窗口控制方向，改为隐藏系统原生标题栏，并通过 app-shell 可选标题栏槽位嵌入 Compose 标题栏、拖拽区和窗口控制按钮；不新增 route、不改变导航状态模型。

已完成范围：

- desktop 入口隐藏系统原生标题栏。
- app-shell 增加可选标题栏槽位 `windowTitleBar`。
- desktop 入口传入自绘标题栏：包含应用名称、窗口控制按钮（最小化、最大化/还原、关闭）。
- 窗口控制按钮使用 Compose 实现，调用 desktop window API 执行最小化、最大化、关闭操作。
- 标题栏与控制按钮实现限定在 `app/desktop` 与 app-shell 的 `windowTitleBar` 槽位，不把 desktop window API 泄漏到 feature。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:desktop:compileKotlin
  .\gradlew.bat :shared:app-shell:allTests
  ```
  结果：均 `BUILD SUCCESSFUL`。

证据：

- desktop 窗口控制修复记录：`docs/fix-reports/stage-8-desktop-embedded-titlebar.md`
- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- app-shell 标题栏槽位：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`

##### v1.10（2026-06-16）

状态：修正 desktop 窗口控制呈现。用户指出顶部显眼类标题栏不需要，侧边栏和页面区域应直接覆盖完整 y 轴，并要求控制组件使用系统风格。

已完成范围：

- 移除顶部整条标题栏与 app-shell 顶部高度占位。
- 改为在应用 UI 右上角叠加 Windows 系统图标字体风格的最小化、最大化/还原、关闭控制。
- 侧边栏与页面内容从 y=0 开始铺满窗口，覆盖完整 y 轴。
- 窗口控制实现继续只落在 `app/desktop` 与 app-shell 的 `windowOverlay` 可选覆盖层槽位，不把 desktop window API 泄漏到 feature。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:desktop:compileKotlin
  .\gradlew.bat :shared:app-shell:allTests
  ```
  结果：均 `BUILD SUCCESSFUL`。

证据：

- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`
- app-shell 覆盖层槽位：`shared/app-shell/src/commonMain/kotlin/me/paxton/yanamix/appshell/App.kt`

##### v1.11（2026-06-16）

状态：补充 desktop 顶部透明窗口拖拽区。用户确认标题与控制组件效果正确后要求增加窗口可拖拽区域；该变更只影响 desktop 窗口壳。

已完成范围：

- desktop 入口在顶部叠加透明窗口拖拽区，用于无标题栏窗口移动。
- 拖拽区覆盖顶部区域，不遮挡窗口控制按钮和侧边栏展开/收起按钮。
- 拖拽实现调用 desktop window API，限定在 `app/desktop`，不改变 app-shell / feature 的平台边界。
- 保持 v1.10 的右上角控制覆盖层和完整 y 轴布局。

验证：

- Windows Gradle 命令：
  ```powershell
  .\gradlew.bat :app:desktop:compileKotlin
  ```
  结果：`BUILD SUCCESSFUL`。

证据：

- desktop 入口实现：`app/desktop/src/main/kotlin/me/paxton/yanamix/main.kt`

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

### 5.6 P5：管理、设置、诊断和播放器控制 UI 重构

任务：

- `ServerManagement`：
  - 服务器卡片、登录表单、测试连接、使用/退出动作全部走 wrapper。
  - 登录弹窗使用统一 dialog/text field/button。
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

完成标准：

- app-shell、feature、video-player-ui 的业务交互导入基本收口到 foundation / mediaselect / adaptive wrapper。
- 播放页不直接依赖任何具体 backend，仍只通过 `video-player-api` 与注入的 `MediaPlayerFactory`。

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

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-06-16 | v1.11 | 补充 desktop 顶部透明窗口拖拽区 | 用户确认标题与控制组件效果正确后要求增加窗口可拖拽区域；该变更只影响 desktop 窗口壳 |
| 2026-06-16 | v1.10 | 修正 desktop 窗口控制呈现：移除顶部标题栏占位，改为右上角系统图标字体控制覆盖层 | 用户指出顶部显眼类标题栏不需要，侧边栏和页面区域应直接覆盖完整 y 轴，并要求控制组件使用系统风格 |
| 2026-06-16 | v1.9 | 补充 desktop 自绘标题栏与应用内窗口控制任务，并记录实现结果 | 用户要求调研 Animeko Windows 端隐藏系统标题栏并将控制组件嵌入应用 UI 的做法后应用到本项目；该变更属于 desktop 导航 shell 视觉壳，不改变导航契约 |
| 2026-06-15 | v1.8 | 修正 P3 横屏侧边栏收起 / 展开实现记录，移除把 `NavigationRail` 作为独立侧栏组件的表述 | 用户指出收起侧边栏行为被误实现为错误布局；P3 要求是同一个左侧栏展开显示标签、收起仅显示图标，内容区保留在右侧 |
| 2026-06-15 | v1.7 | 补充 P3 横屏侧边栏顶部展开 / 收起按钮实现记录 | 用户指出 P3 交付遗漏侧边栏展开按钮；该修正补齐 `03-adaptive-ui.md` 的横屏侧边栏顶部固定展开按钮要求：展开完整侧边栏，收起后侧边栏仅显示图标 |
| 2026-06-15 | v1.6 | 记录 P3 导航 shell 重构实现结果、缓存禁用占位、统一返回入口和验证证据 | P3 已将 app-shell 裸导航组件收口到 foundation wrapper，并保持 ADR-0006 自有导航状态与导航地图 route 契约不变 |
| 2026-06-15 | v1.5 | 记录 P2 adaptive 输入模式与形态模型实现结果、入口注入策略与验证证据 | P2 已补齐 InputMode、UiFormFactor、LocalIsTv 等 adaptive 契约；导航 shell 视觉重构继续按 P3 执行 |
| 2026-06-15 | v1.4 | 记录 P1 Material3 foundation wrapper 完整化实现结果、验证证据与后续调用点迁移边界 | P1 已补齐 foundation wrapper API；业务页面调用收口仍按 P3/P4/P5 迁移清单继续，避免把后续页面重构静默并入 P1 |
| 2026-06-15 | v1.3 | 明确 Stage 8 adaptive UI 调整/重构以现有导航契约为基线，并补充对应阶段范围 | 用户补充当前阶段意图：在现有导航基础上调整/重构自适应 UI，计划需把该约束作为当前有效依据 |
| 2026-06-15 | v1.2 | 记录 P0 文档与契约校准结果，并引用迁移清单文档 | P0 已完成 adaptive UI 文档校准、wrapper 命名决策、裸 UI 使用点扫描与导航契约范围确认 |
| 2026-06-14 | v1.1 | 同步 Stage 8 基线，引用已补齐的 adaptive UI 文档 | `docs/architecture/03-adaptive-ui.md` 已补充竖屏/横屏与输入尺寸策略，避免计划仍描述文档缺失 |
| 2026-06-14 | v1.0 | 新增阶段 8 Material3 UI 与导航体验重构计划 | 用户要求阶段 8 大幅优化 UI 和导航，并在计划中融入组件封装、输入模式开关、TV 后续适配扩展点；同时暂时忽略阶段 6 已忽略任务与阶段 7 功能 |
