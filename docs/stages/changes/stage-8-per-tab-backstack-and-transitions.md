# Stage 8 Change Proposal: 页面切换动画 + 各标签独立回退栈与状态保留

- 状态: 其「方案2：扩展自研导航（不引入库）」决策自 2026-07-04 起被 `stage-8-nav3-adoption.md` Superseded（导航实现改用 Navigation 3 Compose Multiplatform）。本文件的 Problem 与用户十项 UX 决策（Q1–Q10）**仍为需求来源、继续有效**，保留存档不删；仅「实现机制 = 自研」一项被反转。
- 日期: 2026-07-03
- 相关: ADR-0006（将被部分 Superseded）、拟新增 ADR-0032、`docs/architecture/01-navigation-map.md`、`docs/stages/stage-8-ui-navigation-plan.md`

## Stage Change Proposal

### Problem

当前 `shared/app-shell` 自研导航（ADR-0006）为**单一全局扁平回退栈**：

- `AppNavigationState.backStack` 只有一个（`AppNavigationState.kt:20`）；切到任一顶层目的地会 `backStack.clear()`（`AppNavigationState.kt:24-29`），媒体库的 `Library → LibraryBrowse → MediaList → Details` 深层栈在切标签时**被整体销毁**。
- 内容区渲染是裸 `when (currentRoute)`（`App.kt:527`），同一时刻只组合一个路由，**无任何页面切换动画**，也不具备"两屏同时在场"的过渡能力。
- 除媒体库根页 Holder 上提到壳层（`App.kt:427-429`，返回不重载）外，`LibraryBrowse` / `MediaList` / `Details` 等子页 Holder 均在各自 Route 内 `remember`（如 `DetailsRoute.kt:70`、`LibraryBrowserRoute.kt:28-30`、`MediaListRoute.kt:55-57`），离开组合即销毁，**返回父页会重建 Holder 并触发 `init` 重新加载**，界面滚动/翻页位置也全部丢失。

用户诉求：为所有页面添加切换动画；媒体库及其子页在切到其它导航栏标签后**保留其导航栈**，点返回回到父页时**不需要重新加载**（数据 + 界面位置全保留）。

### Why It Matters

- **与 ADR-0006 栈语义正面冲突**：ADR-0006 决策第 4 条明确「四个顶层目的地按 tab 语义切换，**不互相堆后退栈**」，且切顶层即清栈。要实现"切标签保留栈"，必须反转这条子决策——属反转已接受 ADR 的**大变更**，AGENTS.md 要求实现前先出本 Proposal 并经用户授权。
- **动画依赖组合模型改造**：层级 push/pop 的横向滑动需要过渡期"来源页 + 目标页"两条目同时出图，现有单路由 `when` 瞬切无法承载，须引入可动画导航宿主 + 按栈条目的 `SaveableStateHolder`。
- **返回不重载依赖 Holder 生命周期改造**：要让返回父页不重载，子页 Holder 必须从"Route 内 remember、离开即销毁"改为"绑定栈条目、出栈才释放"。
- **并行开发冲突面**：存在并行 worktree 正在修改媒体详情页**内容布局**（`DetailsScreen.kt`）。实现机制的选择直接决定合并冲突面（见 Options）。

### Options

围绕「多栈 + 每条目状态保留 + 可动画宿主」的实现机制：

1. **引入成熟导航库**（Jetpack Navigation Compose Multiplatform / Nav3）
   - 优点：多栈、转场动画、状态保留、predictive back 近乎开箱即用。
   - 缺点：迁移横跨构建接线、13 条 `AppRoute`（携带 `MediaRef` 等领域对象的路由需序列化改造）、宿主替换、**每个 feature 的 Holder 生命周期改造（须动 `DetailsRoute.kt` 等所有 Route 接线）**、测试重写、桌面成熟度风险，且与并行 worktree 改详情布局**高度重叠**冲突面大。属彻底推翻 ADR-0006 的宽面迁移。

2. **扩展自研导航**（保留 ADR-0006 的自研模型与库无关边界，仅补齐多栈 / 保留 / 动画能力）
   - 优点：`AppRoute` 密封模型、DI 接线、多数测试与 feature 公开入口基本不动；改动**圈在 app-shell 导航壳层**；ADR-0006 为**加扩展注记而非整体推翻**（第 19 行子决策 Superseded）；与并行 worktree 改 `DetailsScreen.kt` 布局**零冲突**（本方案不进屏幕布局文件，仅接线层微调）。
   - 缺点：多栈、`SaveableStateHolder` 宿主、Holder 绑定栈条目、过渡动画需自行实现，工作量集中在壳层。

3. **只给媒体库开特例**（其余标签维持切走清栈）
   - 优点：改动最小。
   - 缺点：与用户"各标签独立保留栈"的明确选择不符；特例化导致栈语义不一致、后续维护成本高。否决。

### Decision

采用**方案 2：扩展自研导航**。用户已在设计澄清（grilling）中逐条确认以下十项决策：

| # | 决策点 | 结论 |
|---|---|---|
| Q1 | 栈保留范围 | 四个顶层标签（Search / Library / Settings / ServerManagement）**各自独立保留栈** |
| Q2 | 实现机制 | **扩展自研导航**，不引入导航库 |
| Q3 | 保留粒度 | **数据 + 界面位置全保留**：每栈条目 `SaveableStateHolder` 快照 + Holder 绑定栈条目复用 |
| Q4 | 动画区分层级 | 标签互切 = **淡入淡出**（fade through，无方向）；栈内 push/pop = **横向滑动**（有方向，进入右滑入 / 返回反向） |
| Q5 | 过渡期场景 seed | 两页同时在场时，动态主题场景 seed 以**过渡目标页**为准 |
| Q6 | 标签层级 + 返回键 | 标签间平级无方向；系统返回**停在当前栈根、不跨标签**，栈空交还系统（Android 退桌面） |
| Q7 | Player | **独立全屏覆盖层**，不纳入 per-tab 栈、不做状态保留、退出即释放播放资源 |
| Q8 | Splash / 非标签路由 | `Splash` = app 级前置态（切出不回、简单淡出）；`ServerManagement` = 正常标签栈；`AppearanceSettings` / `Diagnostics` / `IconManagement` = 设置标签栈子层 |
| Q9 | 回收策略 | **入栈保留、出栈释放**，无人为条数上限 / 超时回收（图片资源由 Coil 内存缓存独立管理） |
| Q10 | 换活动服务器 | **清空依赖服务器的标签栈**（Library / Search 回各自根、丢弃子页条目）；Settings / ServerManagement 栈不动。依据：旧服务器的详情 / 列表数据对新服务器无效，属数据正确性要求，非无依据兜底 |

模型最终形态：**四个标签栈**（各自独立、可保留、互切淡入淡出）+ **两个例外**（`Splash` app 级前置态、`Player` 全屏覆盖层）。栈内 push/pop 横向滑动；系统返回停根不跨标签。

### Impact

受影响代码（改动圈在壳层）:

- `shared/app-shell/.../navigation/AppNavigationState.kt`：单一 `backStack` → **per-tab 多栈**（每标签一条栈 + 当前活动标签指针）；`navigateTo` 顶层目的地不再 `clear()`，改为切换活动栈；`goBack()` 只弹当前活动栈、到根不跨标签；新增换服务器清依赖服务器标签栈。
- `shared/app-shell/.../App.kt`：`when(currentRoute)` 裸切 → 包一层**可动画导航宿主**（`SaveableStateHolder` + `AnimatedContent` / 自管过渡：标签淡入淡出、栈内横向滑动，过渡期两条目同时出图并按 Q5 定 seed 来源）；各 feature Holder 获取方式从"App.kt new / Route 内 remember"改为**绑定栈条目作用域**（返回不重载）。
- `shared/app-shell/.../route/AppRoute.kt`：沿用密封模型；可能新增"非标签路由"标记（`Splash` / `Player`）与"所属标签"归类。
- feature 接线层微调（**不碰屏幕布局文件**）：`DetailsRoute.kt`、`LibraryBrowserRoute.kt`、`MediaListRoute.kt`、`SettingsRoute.kt` 等的 Holder 获取方式。
- 测试：重写 `AppNavigationStateTest`（多栈、切标签不清栈、换服务器清依赖服务器栈、返回停根不跨标签）。

受影响文档:

- `docs/adr/0006-navigation-state.md`：决策第 4 条「顶层不互堆后退栈 / 切顶层清栈」标记为 Superseded，指向 ADR-0032。
- `docs/adr/0032-*.md`（拟新增）：记录 per-tab 多栈 + 状态保留 + 页面切换动画 + 返回键语义 + Player/Splash 例外 + 换服务器清栈决策。
- `docs/architecture/01-navigation-map.md`：更新为 per-tab 多栈模型与过渡动画约定。
- `docs/stages/stage-8-ui-navigation-plan.md`：新增 Revision History 与对应任务。
- `docs/current-status.md`（若存在）、`docs/stage-follow-ups.md`：按需同步。

不直接影响:

- 各 feature 的屏幕布局 composable（`*Screen.kt`）——与并行 worktree 改 `DetailsScreen.kt` 内容布局**零冲突**（本方案不进这些文件）。
- `AppRoute` 携带的领域参数类型（沿用 domain 类型，无需序列化改造）。
- Player 播放内核 / 后端、datasource DTO 边界、动态主题取色算法本身（仅调整过渡期 seed 来源为目标页）。

### Follow-up Tasks

- [ ] 用户确认本 Proposal（大变更，实现前须授权）
- [ ] 新增 ADR-0032（per-tab 多栈 + 保留 + 动画 + 返回键 + Player/Splash 例外 + 换服务器清栈）
- [ ] 标记 ADR-0006 决策第 4 条为 Superseded，指向 ADR-0032
- [ ] 更新 `docs/architecture/01-navigation-map.md`
- [ ] 更新 `docs/stages/stage-8-ui-navigation-plan.md`（Revision History + 任务）
- [ ] 更新 `docs/current-status.md`（若存在）
- [ ] 实现 `AppNavigationState` per-tab 多栈 + 换服务器清栈
- [ ] 实现可动画导航宿主（`SaveableStateHolder` + 标签淡入淡出 / 栈内横向滑动 + 过渡期目标页 seed）
- [ ] 将 feature 子页 Holder 绑定栈条目作用域（返回不重载）
- [ ] `Player` 独立全屏覆盖层 / `Splash` app 级前置态归类
- [ ] 重写 `AppNavigationStateTest` 覆盖多栈 / 不清栈 / 换服务器清栈 / 返回停根
- [ ] 验证 Android + Desktop 两目标构建与测试
