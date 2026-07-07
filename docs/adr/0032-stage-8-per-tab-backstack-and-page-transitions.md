# ADR 0032: 各顶层标签独立回退栈 + 页面切换动画与状态保留

- 状态: 已接受；**实现机制**自 2026-07-04 起被 ADR-0033 Superseded（导航改用 Navigation 3 Compose Multiplatform 承载）。本 ADR 的 **UX 需求全部沿用有效**：per-tab 独立回退栈、切标签不重载（数据+界面位置全保留）、标签互切淡入淡出 / 栈内 push-pop 横向滑动、过渡期动态主题以目标页 seed、`Player` 覆盖层 / `Splash` 前置态例外、换活动服务器清依赖服务器栈。仅「自研实现（不引入导航库）」被反转。
- 日期: 2026-07-03
- 相关: `docs/adr/0033-stage-8-navigation3-adoption.md`（Superseds 本 ADR 的实现机制，UX 需求保留）、`docs/adr/0006-navigation-state.md`（决策第 4 条被本 ADR Superseded）、`docs/stages/changes/stage-8-per-tab-backstack-and-transitions.md`、`docs/stages/changes/stage-8-nav3-adoption.md`、`docs/stages/stage-8-ui-navigation-plan.md`、`docs/architecture/01-navigation-map.md`、`docs/adr/0007-feature-state-holder.md`、`docs/adr/0031-stage-8-theme-system.md`

## 背景

ADR-0006 为阶段 2 定下 `shared/app-shell` 自研的**单一全局扁平回退栈**导航：四个顶层目的地按 tab 语义切换、**不互相堆后退栈**，切到任一顶层目的地会清空整栈；Details / Player / Diagnostics 作为 push 目的地返回来源。当时导航需求小，该模型足够。

阶段 8 进入完整体验打磨后，出现两项该模型无法承载的用户诉求：

1. **为所有页面添加切换动画。** 当前内容区渲染是裸 `when (currentRoute)`（`App.kt:527`），同一时刻只组合一个路由，无任何页面切换动画，也不具备过渡期「两屏同时在场」的能力——层级 push/pop 的横向滑动无法实现。
2. **媒体库及其子页在切到其它标签后保留导航栈，返回父页不需要重新加载（数据 + 界面位置全保留）。** 当前切顶层即 `backStack.clear()`（`AppNavigationState.kt:24-29`），媒体库 `Library → LibraryBrowse → MediaList → Details` 深层栈在切标签时被整体销毁；且除媒体库根页 Holder 上提到壳层外，子页 Holder 均在各自 Route 内 `remember`，离开组合即销毁，返回父页会重建 Holder 并触发 `init` 重新加载，界面滚动 / 翻页位置也全部丢失。

诉求 2 与 ADR-0006 决策第 4 条「顶层不互相堆后退栈 + 切顶层清栈」正面冲突，须反转该子决策。按 AGENTS.md，此为反转已接受 ADR 的大变更，已先经 `docs/stages/changes/stage-8-per-tab-backstack-and-transitions.md` Change Proposal 并由用户逐条授权（Q1–Q10）。

## 决策

在**不引入导航库**（沿用 ADR-0006 的自研模型与库无关边界）的前提下，扩展 `shared/app-shell` 自研导航，补齐多栈 / 状态保留 / 切换动画能力。

### 1. 各顶层标签独立回退栈（Superseds ADR-0006 决策第 4 条）

- `AppNavigationState` 从单一 `backStack` 改为 **per-tab 多栈**：每个顶层标签（Search / Library / Settings / ServerManagement）各持有一条独立回退栈，外加「当前活动标签」指针。
- 切换顶层标签**不再清空任何栈**，只切换活动栈指针；离开的标签栈原样保留（含其全部 push 层级）。
- push 目的地入当前活动标签栈；`goBack()` 只弹当前活动标签栈。
- 系统返回键语义：**停在当前栈根、不跨标签**；当前活动栈已到根时 `goBack()` 返回 false，交还系统（Android 退桌面）。标签之间平级、无前进 / 后退方向，不维护跨标签访问历史。

### 2. 状态保留（数据 + 界面位置）

- 导航宿主为每个栈条目引入 `SaveableStateHolder` 保存该条目子树的界面状态（滚动 / 翻页位置等），条目在栈中即保留、出栈即释放。
- feature 子页 Holder 从「Route 内 `remember`、离开组合即销毁」改为**绑定栈条目作用域**：同一栈条目在返回时复用既有 Holder，不重建、不触发 `init` 重新加载。媒体库根页 Holder 既有的「上提到壳层、返回不重载」行为并入统一的栈条目作用域模型。
- **回收策略**：入栈保留、出栈释放，**不设人为条数上限或超时回收**（禁止无依据的兜底清理，见 AGENTS.md）。图片等大资源由 Coil 内存缓存独立管理，不依赖本层持有。

### 3. 页面切换动画（区分层级关系）

- **平级标签互切** = 淡入淡出（fade through，无方向）。
- **同一标签栈内 push / pop** = 横向滑动（push 从右滑入、pop 反向），过渡期「来源页 + 目标页」两条目同时出图。
- 动画为纯 UI 呈现，时长为 UI 呈现参数（与 ADR-0031 对时长参数的定性一致），非功能限制 / 超时。

### 4. 动态主题场景 seed 在过渡期的来源（衔接 ADR-0031）

- 页面过渡期间两条目同时在场时，动态主题场景 seed 以**过渡目标页**为准（过渡一开始即切向目标页 seed），避免中途来回抖。与 ADR-0031「滑过一半即换色」的取向一致。

### 5. 非标签路由例外

- **`Player`**：作为覆盖在标签之上的**独立全屏层**，不纳入 per-tab 栈、不做界面状态保留；push / pop 仍走层级横向滑动，但退出即销毁并释放播放资源，不保留挂起的播放器子树。
- **`Splash`**：app 级前置态，不参与标签栈、不保留；选完服务器切出后不再回来，过渡用简单淡出即可。
- `AppearanceSettings` / `Diagnostics` / `IconManagement`：归入**设置标签栈**的 push 层级，按第 2 节全保留，无特殊处理。
- `ServerManagement`：本就是顶层标签，作为正常标签栈对待；其「无活动服务器时的引导落点」身份用「初始选中该标签」表达，不额外造特例。

### 6. 换活动服务器时清依赖服务器的标签栈

- 切换活动服务器时，**清空依赖服务器的标签栈**（Library / Search 回各自根、丢弃保留的子页条目）；Settings / ServerManagement 栈不依赖具体服务器，不清。
- 依据：旧服务器的详情 / 列表 / 媒体数据对新服务器无效，继续复用等于展示错服务器的数据——属**数据正确性要求**，非无依据兜底清理。

## 后果

正面:

- 各标签独立栈 + 状态保留，切标签往返不丢深层浏览进度、不重新加载，符合用户诉求。
- 页面切换有区分层级的动画，交互层级关系可感知。
- 改动圈在 app-shell 导航壳层：`AppRoute` 密封模型、DI 接线、feature 公开入口与屏幕布局 composable 基本不动；ADR-0006 库无关边界与「未来可替换导航库、feature 改动面小」的初衷仍成立。
- 与并行 worktree 改 `DetailsScreen.kt` 内容布局零冲突（本方案不进屏幕布局文件）。

成本 / 取舍:

- app-shell 需自行维护 per-tab 多栈、`SaveableStateHolder` 宿主、Holder 绑定栈条目作用域与过渡动画，壳层复杂度上升。
- 保留栈会常驻多条目 Holder 与界面快照；按第 2 节纯栈生命周期释放，深度由用户浏览行为天然限制，不设人为上限——若未来出现实测内存问题，再依据证据引入可观测的回收策略（届时补 ADR）。
- 反转 ADR-0006 决策第 4 条，须同步导航地图、stage-8 计划与相关文档。

## 验证

- `:shared:app-shell` 编译 / 测试通过（Windows JBR + `gradlew.bat`）；重写 `AppNavigationStateTest` 覆盖：切标签不清栈、各标签独立栈、`goBack` 到根不跨标签、换服务器清依赖服务器栈。
- Android + Desktop 两目标构建与测试通过。
- 运行期需实跑确认：
  - 媒体库深入子页后切到其它标签再切回，栈与界面位置保留、无重新加载。
  - 标签互切为淡入淡出；栈内 push / pop 为横向滑动；过渡期动态主题以目标页 seed 换色、不回抖。
  - 系统返回停在当前栈根、不跨标签；栈空交还系统。
  - Player 全屏进出正常、退出释放播放资源；Splash 切出不回。
  - 换活动服务器后 Library / Search 回根、Settings / ServerManagement 栈不受影响。
