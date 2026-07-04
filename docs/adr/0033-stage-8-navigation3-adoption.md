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

- 过渡期两条目同时在场时，场景 seed 以**过渡目标页**为准（取活动栈顶路由的场景 seed），避免中途回抖。

### 6. 非标签路由例外（沿用 ADR-0032 §5）

- **`Splash`**：app 级前置态，置于 `NavDisplay` 之外做前置门；选完服务器切出后不回，简单淡出。
- **`Player`**：根层全屏覆盖层，盖在标签 `NavDisplay` 之上；push / pop 走横向滑动，退出即销毁并释放播放资源，不保留挂起的播放器子树。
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
| 2026-07-04 | v1.0 | 初版：Stage 8 导航实现改用多平台 Navigation 3，承载 ADR-0032 既定 per-tab 多栈 / 状态保留 / 切换动画 UX | 见「背景」「决策」 |
| 2026-07-04 | v1.1 | 实现细节校正（小变更，落地时经一手证据发现）：①§1 依赖——JetBrains 端口无同组 `navigation3-runtime`，`runtime.*` 类型由 `navigation3-ui` 以 `api` 传递引入 Google 组 `androidx.navigation3:navigation3-runtime:1.0.0-rc01`，只声明 ui 一项；`entry<T>` 为 `EntryProviderScope` 成员不可 import。②§2/§3/§4 宿主结构——由「单个 `NavDisplay` + 切活动栈指针」改为「`AnimatedContent(activeTab)` 内每标签各自 `NavDisplay` + 按标签 `SaveableStateHolder`」，且根页 Holder 上提壳层 `appScope`、子页 Holder 走 `entryHolder` 条目作用域 | 单一 `NavDisplay` 切标签会重置内建 `SaveableStateHolder`，离屏标签界面位置无法保留；伪 runtime 坐标 alpha05 解析 404。经 `:shared:app-shell` Desktop 编译 + `desktopTest` 全绿验证 |
