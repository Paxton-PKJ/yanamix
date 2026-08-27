# ADR 0033: Stage 8 导航实现改用 Navigation 3（Compose Multiplatform）

- 状态: 已接受
- 日期: 2026-07-04
- 相关: `docs/adr/0032-stage-8-per-tab-backstack-and-page-transitions.md`（其**实现机制**被本 ADR Superseded，UX 需求保留）、`docs/adr/0006-navigation-state.md`（其「路由契约稳定后可替换导航库」迁移条款由本 ADR 兑现）、`docs/stages/changes/stage-8-nav3-adoption.md`、`docs/adr/0007-feature-state-holder.md`、`docs/adr/0031-stage-8-theme-system.md`、`docs/architecture/01-navigation-map.md`、`docs/stages/stage-8-ui-navigation-plan.md`

## 背景

ADR-0032 在**不引入导航库**的前提下，自研扩展了 `shared/app-shell` 导航：per-tab 多栈 + 状态保留 + 页面切换动画，并已重写 `AppNavigationState`（per-tab 多栈）+ `AppNavigationStateTest`。

用户随后复核该决策，要求改用成熟导航库，并认为 Navigation 3 已稳定。经一手证据核实（`fetch` 官方 Kotlin 文档《Navigation 3 in Compose Multiplatform》2026-05-21 + Animeko `gradle/libs.versions.toml`）：

- **多平台 Nav3 仍是 alpha**：官方版本目录为 `org.jetbrains.androidx.navigation3:navigation3-ui = "1.0.0-alpha05"`，通篇「try out」措辞；稳定的只是 Android-only 制品。
- **稳定的多平台导航库是 Nav2**：`org.jetbrains.androidx.navigation:navigation-compose:2.9.2`，Animeko 生产在用，其 Nav3 迁移仅列为未来项。

用户知悉「多平台 Nav3 = alpha、稳定多平台库是 Nav2」后**仍选定 Nav3**（依据：Nav3 用户自持 `SnapshotStateList` 与我们的 per-tab 多栈近 1:1；只出 Android+Desktop 皆 JVM，无 iOS/web 多态序列化负担；生态方向）。

本 ADR 记录**实现机制反转**（自研 → Nav3）；ADR-0032 的**全部 UX 需求沿用不变**。反转两条已接受 ADR 属大变更，已先经 `docs/stages/changes/stage-8-nav3-adoption.md` Change Proposal 并由用户授权（库选型 C + 下游 D1/D2/D3 逐条确认）。

## 决策

在 CMP 1.11.1（≥ 1.10，无需升级）上引入多平台 Navigation 3，承载 ADR-0032 既定的 per-tab 多栈 / 状态保留 / 切换动画 UX。

### 1. 依赖与路由模型（Change Proposal D1 = A1）

- 依赖 `org.jetbrains.androidx.navigation3:navigation3-ui:1.0.0-alpha05`。**不引入** `lifecycle-viewmodel-navigation3` / `adaptive-navigation3`（下述状态保留自管，无需）。
  - **v1.1 校正**：JetBrains 多平台端口仅发布 `navigation3-ui`（及各平台变体），**无同组 `navigation3-runtime`**；`androidx.navigation3.runtime.*`（`NavKey` / `entryProvider` / `EntryProviderScope.entry`）由 `navigation3-ui` 以 `api` 依赖传递引入 Google 组 `androidx.navigation3:navigation3-runtime:1.0.0-rc01`（经 `google()` 仓库，`settings.gradle.kts` 已含 `androidx` 组）。故只声明 `navigation3-ui` 一项即可，`libs.versions.toml` 不再声明伪 `org.jetbrains.androidx.navigation3:navigation3-runtime`（该坐标不存在、alpha05 解析 404）。`entry<T>` 是 `EntryProviderScope` 成员，经 `entryProvider {}` 接收者可见，**不可 `import`**。
- `AppRoute` 改为 `sealed interface AppRoute : NavKey`，**仅加标记接口**：不加 `@Serializable`，不改动其携带的 domain 参数类型（`MediaRef` 等）。
- 回退栈**内存持有**（`SnapshotStateList<AppRoute>`），不做序列化——与自研导航现状一致，无「进程被杀后恢复导航栈」需求；该能力如未来需要再依据证据引入（届时补 ADR）。

### 2. per-tab 多栈映射到 Nav3（Superseds ADR-0032 §1 的自研实现，语义不变）

- 壳层 `AppNavigationState` **保留**并重构为 **Nav3 门面**：持 `Map<NavTab, SnapshotStateList<AppRoute>>`（每标签一条独立栈，栈底恒为该标签 root）+ `activeTab` 指针 + `playerOverlay` + `activeServer`。
- **v1.1 校正（每标签一 `NavDisplay`）**：不再用「单个 `NavDisplay` + 切活动栈指针」，而是 `AnimatedContent(activeTab)` 内**每个标签渲染各自的 `NavDisplay`**（`backStack = nav.backStackFor(tab)`）。原因：单一 `NavDisplay` 在切标签时会重置其内建按条目 `SaveableStateHolder`，离屏标签的界面位置无法保留；每标签独立 `NavDisplay` + 外层按标签 `rememberSaveableStateHolder().SaveableStateProvider(tab)` 才能在切走→切回时恢复离屏标签的滚动 / 翻页位置（见第 3 节）。切换顶层标签 = 切 `activeTab`，`AnimatedContent` 淡入淡出跨标签边界，**不清任何栈**；离开的标签栈原样保留。
- push 子页压入当前活动标签栈；`goBack()` 只弹当前活动标签栈，到根不跨标签，栈空交还系统。四个标签**共用同一 `entryProvider`**（登记全部可入栈路由），各标签 `NavDisplay` 仅渲染其自身栈内条目。
- feature 仍只调 `nav.navigateTo / goBack`，**不直接依赖 Nav3**（守 ADR-0006 库无关边界）。

### 3. 状态保留：数据 + 界面位置（Superseds ADR-0032 §2 的自研实现，目标不变；Change Proposal D2 = A）

- **界面位置**（滚动 / 翻页）：由 `NavDisplay` 内建的按条目 `SaveableStateHolder` + 各屏 `rememberSaveable`（`rememberLazyListState` / `rememberPagerState` 自带 Saver）保留，条目在栈中即保留、出栈即释放。**v1.1 补充（跨标签保留）**：`AnimatedContent(activeTab)` 会销毁离屏标签的 `NavDisplay` 子树，故在每个标签 `NavDisplay` 外层再套一层按标签的 `rememberSaveableStateHolder().SaveableStateProvider(tab)`——离屏标签子树的 `rememberSaveable`（含其 `NavDisplay` 内建 `SaveableStateHolder` 持有的条目滚动 / 翻页位置）被保存，切回时恢复。
- **数据不重载**：`NavDisplay` 只组合栈顶（及过渡中）条目，非栈顶条目被 dispose，故子页 Holder **必须上提出 Route**，否则返回时 `remember` 重建 = 重新加载。分两级持有：
  - **根页 Holder**（ServerManagement / Library / Search / Settings）用壳层 `remember(deps) + appScope` 记忆——活在 `AnimatedContent` **之上**，切标签不销毁。
  - **子页 Holder**（Details / PersonDetails / LibraryBrowse / MediaList / Appearance / IconManagement）经 `nav.entryHolder(条目键) { scope -> ... }` 以栈条目为键懒建、随出栈 `disposeEntry` 释放。返回父页复用同一 Holder，不触发 `init` 重新加载。
  - **保持 ADR-0007 的 Koin state holder 取向**，不引入 androidx ViewModel。
- **回收策略**：入栈保留、出栈释放，**不设人为条数上限 / 超时**（禁止无依据兜底，见 AGENTS.md）。图片等大资源由 Coil 内存缓存独立管理。

### 4. 页面切换动画（Superseds ADR-0032 §3 的自研实现，UX 不变）

- **同一标签栈内 push / pop** = `NavDisplay` 内建 `transitionSpec` / `popTransitionSpec` 横向滑动（push 右滑入、pop 反向），过渡期来源页 + 目标页同时出图。
- **平级标签互切** = 顶层 `AnimatedContent(activeTab)` 在各标签 `NavDisplay` 子树之间淡入淡出（无方向）；`activeTab == null` 分支渲染 `Splash`。
- 动画为纯 UI 呈现，时长为呈现参数，非功能限制 / 超时（与 ADR-0031 定性一致）。

### 5. 动态主题场景 seed（衔接 ADR-0031 / ADR-0032 §4）

> **v1.8（2026-08-24）门控补上「登记空档」判定（中变更）**：v1.7 的门控在**离开场景页方向**上完全失效，用户真机四档单变量已证明这是「媒体库 → 分区浏览」掉帧的主因（关闭封面取色即流畅，见 `docs/fix-reports/stage-8-page-transition-jank-ledger.md` §六之一）。根因是时序而非机制：`PageTransitionRegistry` 经 `DisposableEffect` 登记，比组合**晚一帧**，因此路由刚变的那一两帧里 `running == false` 并不表示「没有过渡」，而表示「还不知道」。v1.7 认定栈内滑动无此风险，理由是「新页要等数据 + 图片 + 取色才上报 seed，早已过首帧」——**该理由已废弃 / Superseded**：它只覆盖「新种子到来」这一种目标变化，漏掉了另一种——`App.kt` 的 `LaunchedEffect(currentRoute, currentSceneDynamicEnabled) { sceneSeed = null }` 在离开场景动态上下文时清空种子，**不等任何数据**，就落在这一帧空档里，于是新目标被抢先提交、480ms 全色板动画贯穿整段滑动。当前规则：`PageTransitionRegistry` 增设 `registrationEpoch`（每次登记/注销真正应用时自增），协调器 `targetFor` 增收 `route` 与 `registrationEpoch`，判据为「**路由变化之后 epoch 须先变过一次，`transitionRunning` 才算权威**」。不引入帧计数、超时或轮询：判据是「条目的 `Register` 效应已跑过一轮」这一事实本身；也不会永久冻结——即便某次路由变化压根没有过渡动画，新条目仍会组合并应用其 `Register`，epoch 照样自增（已由单测钉住）。480ms / 300ms 节奏、毛玻璃语义、全部功能开关与视觉一字不改。

> **v1.7（2026-08-23）主题目标门控扩展到栈内 push / pop（中变更；「栈内滑动无此风险」一句已由 v1.8 废弃）**：v1.6 的门控**只覆盖平级顶层 tab fade**，明确把「NavDisplay 栈内 push/pop」排除在外。但 §4 已写明栈内滑动同样「过渡期来源页 + 目标页同时出图」——v1.6 所依据的乘法成本机制（480ms 全色板逐帧动画 × 两棵 live 页面树）对栈内滑动同样成立，只是当时未纳入范围。用户反馈媒体库→详情、媒体库→分区浏览等栈内切换掉帧，即此缺口。当前规则：门控条件由「顶层 `Transition<NavTab?>` running」扩展为「**任一页面过渡 running**」，两类过渡共用一张计数式登记表 `PageTransitionRegistry`（`shared/ui/foundation/.../transition/`）：顶层标签由 app-shell 登记既有 `tabTransitionRunning`；栈内滑动由各条目在 `entryProvider` 包装内读 Nav3 提供的 `LocalNavAnimatedContentScope.transition` 就地登记（壳层拿不到 `NavDisplay` 内部那个 `Transition`）。进场与离场两个条目会同时在动，故计数而非布尔。协调器随之更名 `TabTransitionThemeTargetCoordinator` → `PageTransitionThemeTargetCoordinator`，逻辑不变。判定仍只来自真实 `Transition` 的 running/idle，不使用 delay、超时、轮询或静默降级；300ms 滑动 / 300ms fade / 480ms 主题节奏、毛玻璃与全部功能开关不变。登记经 `DisposableEffect` 生效、比组合晚一帧，故顶层标签那一路仍显式或上 `tabTransitionRunning`（标签互切时目标色与切换同帧变化，差一帧门控即失效；栈内滑动的新页要等数据 + 图片 + 取色才上报 seed，早已过首帧，无此风险）。

> **v1.6（2026-08-19）顶层标签过渡与主题动画错峰（中变更；范围已由 v1.7 扩展）**：以下旧规则“过渡期直接采用目标页 seed”已废弃 / Superseded。Windows Desktop 真实窗口四组合、单变量探针与 JFR 已证明：480ms 全 `ColorScheme` 逐帧动画若在 300ms 顶层 tab fade 期间启动，会让来源页与目标页两棵 live 页面树同时消费每帧更新的 `MaterialTheme.colorScheme`，形成稳定乘法成本。当前规则改为：app-shell 显式持有顶层标签切换的同一个 `Transition<NavTab?>`，由它同时驱动 `AnimatedContent` 和主题目标门控；`transition.isRunning || currentState != targetState` 为 true 时保持切换开始前已提交主题目标，只有 transition 真正 idle、来源页退出后，才把当时**最新**场景目标提交给现有 480ms `animateColorSchemeAsState`。运行期中间目标不排队、不补播。~~该规则只作用于平级顶层 tab fade；同一 tab 内推荐图/封面 seed 变化及 NavDisplay 栈内 push/pop 仍沿用原语义。~~（栈内 push/pop 部分已由 v1.7 纳入门控；同一 tab 内 seed 变化在过渡 idle 时仍立即提交，不变。）`sceneSeed` 仍可在过渡期按目标页上报并保持 latest-wins，ADR-0031 的加载态/失败保留规则不变；延迟的只是全色板动画目标提交。300ms fade、480ms 主题节奏、毛玻璃与功能开关均不变，不使用 delay、超时、轮询或静默降级。证据见归档 Trellis 调查 `08-19-glass-dynamic-theme-navigation-jank/research/findings.md`。

- **已废弃 / Superseded by v1.6**：过渡期两条目同时在场时，场景 seed 以**过渡目标页**为准（取活动栈顶路由的场景 seed），避免中途回抖。

### 6. 非标签路由例外（沿用 ADR-0032 §5）

- **`Splash`**：app 级前置态，置于 `NavDisplay` 之外做前置门；选完服务器切出后不回，简单淡出。
- **`Player`**：**内容区内覆盖层**——渲染在 scaffold 内容槽**内部**，盖在当前标签 `NavDisplay` 之上、侧边栏 / 底部导航之内。窗口态下侧边栏与返回入口仍可见、播放画面只占内容区；全屏态由 `showNavigation=false` 收起导航骨架 + `windowOverlay` 隐藏标题栏使画面铺满客户区（桌面端另经 `onPlayerFullscreenChanged` 移窗 + canvas reparent）。状态仍是 `playerOverlay`（不入任何标签栈），退出即销毁并释放播放资源、不保留挂起子树；换集原地换源（ADR-0029）。进入播放器时经 `sideNavigationResetSignal` 一次性收起侧边栏。见 v1.2（对齐 try-mpv-overlay 合并前行为）。
  - **窗口态覆盖层为不透明**（v1.3）：覆盖层整块内容区铺「页面背景色」（外层应用主题 `background`），盖住底下标签栈顶页面（如详情页），消除桌面端播放画面按内容 padding 内嵌后、边距处透出下层内容的问题。返回浮层用 `PageBackAction` 与其他次级页面**同位同式**（内容区左上角，横屏避开侧边栏与 ADR-0020 桌面标题拖拽带，随页面呈现），`backLabel="退出播放"`。播放主体必须套 `PageBackAction` 下发的 `backAwarePadding`（把播放画面整块下推到返回按钮下缘之外），**不可**用原始 `padding`——桌面端 mpv `--wid` 原生子窗口会盖住其边界内一切 Compose 内容（含更高 zIndex 的返回按钮），只有下推嵌入区、让返回按钮落在其上方的背景区才不被盖。
  - **全屏态不铺背景、不加 `PageBackAction`**（v1.3）：画面铺满客户区，退出全屏 / 播放走播放器自身叠加控制条；系统返回仍直接退出播放器（保持合并版行为）。
  - **播放主体必须单一稳定调用点**（v1.4）：窗口态 / 全屏态**共用同一 `PlayerRoute` 调用点**，恒处组合树同一位置（外层 `Box` → 内层包裹 `Box` 的首子节点），全屏切换只改**修饰符取值**（`background` 铺色开关、嵌入区 `padding`）并只在窗口态**追加 / 移除尾部兄弟节点** `PageBackButton`。**不得**按 `fullscreenActive` 分成两个结构不同的调用点——那会让全屏切换时 Compose 从一分支销毁 `PlayerRoute`、在另一分支重建，导致 mpv 播放器 / surface 绑定 / `Win32PlayerFullscreenController` 整体拆毁重建（画面重载 + 全屏错乱）。返回避让顶距与 `PageBackAction` 同口径（`pageBackAvoidanceTop`），窗口态以两段 `padding` 叠加等价 `PageBackAction` 内部的 `TopAddedPaddingValues`。对齐 try-mpv-overlay 合并前的单 `when` 调用点结构。
  - **进出覆盖层的横向滑动过渡**（v1.5）：`Player` 覆盖层用 `AnimatedContent(targetState = playerRoute)`（`slideInHorizontally { it }` 入 / `slideOutHorizontally { -it }` 出，同 `NavDisplay` 栈内 push 方向）承载进出过渡，取代原 `if (playerRoute != null)` 直接增删子树的硬切。
    - **进入方向**动画作用于纯 Compose 图层：进入初期 `PlayerRoute` 内部先渲染主题背景 `Box` + 「正在准备播放…」加载态，桌面端 mpv `--wid` 原生子窗口与透明 overlay 窗口须待 `ownerWindow != null && contentBounds > 0` 方创建（见 `DesktopPlayerSurfaceContent`），故滑入期屏幕上只有 Compose 图层、无原生窗口，`graphicsLayer` 平移可正常作用、无撕裂。
    - **退出方向对称造窗口期**：`goBack()` 置空 `playerOverlay` → `playerRoute` 变 `null`，`AnimatedContent` 将旧内容子树**留在组合中**播放滑出；同一重组内 `targetState==null` 分支渲染一块**同尺寸 `Color.Black` Box** 顶替 `PlayerRoute`，`PlayerRoute` 随即离开组合触发既有 `onDispose`——mpv `--wid` 与 overlay 原生窗口按 `PlayerSurfaceHost` 的 `awaitCancellation`+`finally` unbind 拆除、`DesktopPlayerSurfaceContent` 的 `DisposableEffect` `unregisterHandles`。滑出期作用于这块纯 Compose 黑块，无原生窗口跟不上导致的撕裂。从「活动视频」切到「黑块」仍是一次内容硬切（视频最后一帧不抓帧转贴图，成本高、无依据不做——见 AGENTS.md 禁止无依据兜底），但其后有横向滑出兜住，观感远好于整块视频「啪」地消失。
    - **不破坏 v1.4 单一稳定调用点**：`AnimatedContent` 的 `targetState` 仅在**进 / 出播放器**（`playerRoute` 从 `null`↔非 `null`）时切换；全屏切换 `playerRoute` 恒为同一非空实例，`AnimatedContent` 不重建子树，`PlayerRoute` 仍处同一 slot。仅改壳层 `App.kt` 覆盖层外层包装，`PlayerRoute` / `AppNavigationState` / `DesktopPlayerSurfaceContent` / 导航测试不动。
    - 动画为纯 UI 呈现，时长为呈现参数、非功能限制 / 超时（与 §4 / ADR-0031 定性一致）。
- `AppearanceSettings` / `Diagnostics` / `IconManagement`：归入**设置标签栈**的 push 层级，按第 3 节全保留。
- `ServerManagement`：正常顶层标签栈；「无活动服务器时的引导落点」用「初始选中该标签」表达。

### 7. 换活动服务器时清依赖服务器的标签栈（沿用 ADR-0032 §6）

- 切换活动服务器时，清空依赖服务器的标签栈（Library / Search 回各自根、丢弃保留子页条目及其 Holder）；Settings / ServerManagement 栈不依赖具体服务器，不清。
- 依据：旧服务器的详情 / 列表 / 媒体数据对新服务器无效——**数据正确性要求**，非无依据兜底。

## 后果

正面:

- 复用成熟库的 backstack / 状态保留 / 过渡能力，自研壳层的 `SaveableStateHolder` 宿主与过渡动画不再手写。
- Nav3 用户自持 `SnapshotStateList` 与既有 per-tab 多栈 1:1，`AppNavigationState` 多数逻辑平移复用。
- 改动圈在 app-shell 导航壳层 + feature Route 接线；`AppRoute` 密封模型、feature 屏幕布局 composable（`*Screen.kt`）、domain 参数类型不动；与并行 worktree 改 `DetailsScreen.kt` 零冲突。
- 兑现 ADR-0006「路由契约稳定后替换导航库」的迁移初衷。

成本 / 取舍:

- **核心层引入 alpha 依赖** `navigation3-ui:1.0.0-alpha05`，API 可能随版本变动。已登记于 Change Proposal；缓解：`AppRoute` 经 `NavKey` 标记但语义仍自有、`navigateTo / goBack` 门面隔离 Nav3；若 alpha 稳定性不足，可回退 Nav2（`navigation-compose:2.9.2` 稳定）或自研 ADR-0032（代码仍在版本历史）。版本集中于 `libs.versions.toml`，可观测可调。
- 反转 ADR-0006 + ADR-0032，须同步导航地图、stage-8 计划与相关文档。

## 验证

- `:shared:app-shell` 编译 / 测试通过（Windows JBR + `gradlew.bat`）；重写 `AppNavigationStateTest` 覆盖：切标签不清栈、各标签独立栈、`goBack` 到根不跨标签、换服务器清依赖服务器栈、条目键控 Holder push 建 / pop 清。
- Android + Desktop 两目标构建与测试通过。
- 运行期需实跑确认（同 ADR-0032 清单）：
  - 媒体库深入子页后切到其它标签再切回，栈与界面位置保留、无重新加载。
  - 标签互切为淡入淡出；栈内 push / pop 为横向滑动；过渡期动态主题以目标页 seed 换色、不回抖。
  - 系统返回停在当前栈根、不跨标签；栈空交还系统。
  - Player 全屏进出正常、退出释放播放资源；Splash 切出不回。
  - 换活动服务器后 Library / Search 回根、Settings / ServerManagement 栈不受影响。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-24 | v1.8 | 主题目标门控补上「登记空档」判定（中变更）：`PageTransitionRegistry` 增设 `registrationEpoch`，协调器 `targetFor` 增收 `route` + `registrationEpoch`，路由变化后 epoch 未变则视为过渡中。v1.7 中「栈内滑动无此风险」一句标记 Superseded | 登记经 `DisposableEffect` 晚一帧，离开场景页时 `sceneSeed = null` 不等数据、恰落在该空档，新目标被抢先提交、480ms 全色板动画贯穿整段滑动。用户真机四档单变量（毛玻璃 × 封面取色）证明这是主诉路径掉帧主因；已补 `StackTransitionThemeFreezeDesktopTest.leavingASceneRoute...` 复现并钉死。不引入帧计数/超时，且不会永久冻结 |
| 2026-08-23 | v1.7 | 主题目标门控范围由「顶层标签 fade」扩展到「一切页面过渡」（中变更）：新增 `PageTransitionRegistry` 计数式登记表，顶层标签登记既有 `tabTransitionRunning`、栈内 push/pop 由各条目经 `LocalNavAnimatedContentScope.transition` 就地登记；协调器更名 `PageTransitionThemeTargetCoordinator`，判定逻辑与 480ms/300ms 节奏、毛玻璃语义均不变 | v1.6 明确把 NavDisplay 栈内 push/pop 排除在门控外，但 §4 已写明栈内滑动同样两页同时出图，v1.6 所依据的乘法成本机制对其同样成立；用户反馈媒体库→详情、媒体库→分区浏览掉帧即此缺口。仍只用真实 Transition 的 running/idle，不引入固定等待 |
| 2026-08-19 | v1.6 | 顶层标签过渡与全色板动画错峰（中变更）：显式持有同一个 `Transition<NavTab?>` 驱动 tab `AnimatedContent` 与主题目标门控；running 时冻结已提交目标，真正 idle 后只提交最新场景目标。旧“过渡期直接采用目标页 seed”规则标记 Superseded；同 tab sceneSeed、NavDisplay push/pop、300ms/480ms 节奏与毛玻璃语义不变（push/pop 部分已由 v1.7 纳入门控） | Windows Desktop 两轮四组合、两轮单变量与 JFR 证明全色板逐帧 CompositionLocal 更新和双 live 页面树 fade 形成乘法成本；按归档调查建议用真实 transition 状态错峰，保留全部视觉功能且不引入固定等待 |
| 2026-07-04 | v1.0 | 初版：Stage 8 导航实现改用多平台 Navigation 3，承载 ADR-0032 既定 per-tab 多栈 / 状态保留 / 切换动画 UX | 见「背景」「决策」 |
| 2026-07-04 | v1.1 | 实现细节校正（小变更，落地时经一手证据发现）：①§1 依赖——JetBrains 端口无同组 `navigation3-runtime`，`runtime.*` 类型由 `navigation3-ui` 以 `api` 传递引入 Google 组 `androidx.navigation3:navigation3-runtime:1.0.0-rc01`，只声明 ui 一项；`entry<T>` 为 `EntryProviderScope` 成员不可 import。②§2/§3/§4 宿主结构——由「单个 `NavDisplay` + 切活动栈指针」改为「`AnimatedContent(activeTab)` 内每标签各自 `NavDisplay` + 按标签 `SaveableStateHolder`」，且根页 Holder 上提壳层 `appScope`、子页 Holder 走 `entryHolder` 条目作用域 | 单一 `NavDisplay` 切标签会重置内建 `SaveableStateHolder`，离屏标签界面位置无法保留；伪 runtime 坐标 alpha05 解析 404。经 `:shared:app-shell` Desktop 编译 + `desktopTest` 全绿验证 |
| 2026-07-07 | v1.2 | §6 `Player` 例外校正（中变更）：播放器渲染位置由「根层全屏覆盖层（scaffold 之上、盖住侧边栏）」改回「内容区内覆盖层（scaffold 内容槽内、侧边栏可见）」，并还原「进播放器收起侧边栏」与「竖屏进播放器回调」。`playerOverlay` 状态语义与换集原地换源不变，仅改壳层 `App.kt` 渲染位置，`AppNavigationState` / 导航测试不动。全屏返回键保持合并版「直接退出播放器」，未还原 try 的「先退全屏」层（对 try 的有意偏离，经用户确认） | 合并 try-mpv-overlay 时误取 new-ui 的「scaffold 之上覆盖层」渲染，导致进播放器盖住侧边栏 / 返回入口，与 try 合并前「嵌入式播放器、侧边栏可见」预期不符。以 try 合并前（`6d64bfd`）行为为准还原。经 `:shared:app-shell` `compileCommonMainKotlinMetadata` + `allTests` 全绿验证 |
| 2026-07-07 | v1.3 | §6 `Player` 窗口态覆盖层补背景与返回浮层（中变更，延续 v1.2）：①窗口态覆盖层整块内容区铺不透明「页面背景色」（外层应用主题 `background`），盖住底下标签栈顶页面，消除桌面端 mpv 视频区按内容 padding 内嵌后、边距处透出下层详情页的问题；②窗口态用 `PageBackAction` 包裹播放器（内容区左上角返回浮层，横屏避开侧边栏与 ADR-0020 桌面标题拖拽带），与其他次级页面同位同式，`backLabel="退出播放"`；播放主体必须套 `PageBackAction` 下发的 `backAwarePadding`（非原始 `padding`），把画面下推到返回按钮下缘之外——否则桌面端 mpv `--wid` 原生子窗口会盖住其边界内的返回浮层（原生窗口层级高于任何 Compose zIndex）。全屏态维持铺满客户区、不铺背景、不加返回浮层。仅改壳层 `App.kt` 覆盖层渲染，`PlayerRoute` / `AppNavigationState` / 导航测试不动 | 用户反馈进播放器窗口态：①除播放器嵌入窗口外区域透出媒体详情页（应为页面背景色）；②非嵌入区未渲染返回按钮（应与其他页面返回按钮同位同式）。经 `/grilling` 逐条确认：覆盖层铺不透明页面背景、用 `PageBackAction` 包裹、仅窗口态加。经 `:shared:app-shell` `compileKotlinDesktop` + `compileAndroidMain` + `allTests` 全绿验证 |
| 2026-07-07 | v1.4 | §6 `Player` 覆盖层重构为**单一稳定调用点**（中变更，修 v1.3 引入的回归）：v1.3 按 `fullscreenActive` 分成 `if/else` 两个结构不同的 `PlayerRoute` 调用点，导致点全屏按钮时 Compose 从一分支销毁 `PlayerRoute`、在另一分支重建——mpv 播放器 / surface 绑定 / `Win32PlayerFullscreenController` 整体拆毁重建（桌面端被拆的控制器 `unregisterHandles()` 退出原生全屏、新建控制器 `_isFullscreen=false` 与壳层 `playerFullscreen=true` 失步），表现为画面重载 + 全屏错乱。改为窗口态 / 全屏态共用同一 `PlayerRoute` 调用点，恒处组合树同一位置（外层 `Box`→内层包裹 `Box` 首子节点），全屏切换只改修饰符取值（`background` 铺色开关、嵌入区 `padding`）并只在窗口态追加 / 移除尾部兄弟节点 `PageBackButton`。从 `PageBackAction` 提取公开 `pageBackAvoidanceTop()` + `PageBackButton()`（`YanamixNavigationScaffold.kt`），窗口态以两段 `padding` 叠加等价原 `TopAddedPaddingValues`。仅改壳层 `App.kt` 与 foundation 提取，`PlayerRoute` / `AppNavigationState` / 导航测试不动 | 用户反馈点全屏按钮后行为不符 try-mpv-overlay 合并前分支且存在严重问题。经 `/grilling` 逐条确认症状（画面重载 + 全屏错乱）与方案（单调用点 + 兄弟节点叠加、提取 `PageBackButton` 复用）。对齐 try 合并前单 `when` 调用点结构。经 `:shared:app-shell` `compileKotlinDesktop` + `compileAndroidMain` + `allTests` + `:shared:ui:foundation:allTests` 全绿验证 |
| 2026-07-07 | v1.5 | §6 `Player` 覆盖层新增**进出横向滑动过渡**（中变更，衔接 §4 栈内 push/pop 滑动方向）：覆盖层由原 `if (playerRoute != null)` 硬切改为 `AnimatedContent(targetState = playerRoute)`（`slideInHorizontally { it }` 入 / `slideOutHorizontally { -it }` 出）。进入方向动画作用于纯 Compose 图层——桌面端 mpv `--wid` 原生子窗口与透明 overlay 须待 `ownerWindow != null && contentBounds > 0` 才创建，滑入期屏上只有主题背景 + 加载态 Compose 图层、无原生窗口，`graphicsLayer` 平移无撕裂。退出方向对称造窗口期：`playerRoute` 变 `null` 时 `AnimatedContent` 留旧子树滑出，同帧 `null` 分支渲染同尺寸 `Color.Black` Box 顶替，`PlayerRoute` 离组合触发既有 `onDispose` 拆 mpv/overlay 原生窗口（`PlayerSurfaceHost` `awaitCancellation`+`finally` unbind、`DesktopPlayerSurfaceContent` `DisposableEffect` `unregisterHandles`），滑出期作用于纯 Compose 黑块无撕裂。全屏切换 `playerRoute` 恒为同一非空实例、`targetState` 不变，`AnimatedContent` 不重建子树，守 v1.4 单一稳定调用点。仅改壳层 `App.kt` 覆盖层外层包装，`PlayerRoute` / `AppNavigationState` / `DesktopPlayerSurfaceContent` / 导航测试不动。「活动视频→黑块」仍有一次内容硬切（不抓帧转贴图，成本高且无依据，见 AGENTS.md），其后有滑出兜住 | 用户反馈进出窗口化播放器页面无过渡动画（硬切突兀），选定「加横向滑动过渡」。经逐条核实桌面端播放器由两原生 Win32 窗口（mpv `--wid` Canvas + SetWindowPos 同步的透明 overlay）构成、不受 Compose 变换驱动，横向滑动无法直接施于原生窗口；确认进入天然有纯 Compose 期、退出可用「留 route 滑出 + 黑块顶替 + 离组合拆窗口」对称造纯 Compose 期。经 `:shared:app-shell` `compileKotlinDesktop` + `compileAndroidMain` + `allTests` 全绿验证 |
