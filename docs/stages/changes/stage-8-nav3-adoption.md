# Stage 8 Change Proposal: 导航实现从自研改为 Navigation 3（Compose Multiplatform）

- 状态: 已授权 / Accepted（用户 2026-07-04 授权「开工：按此全量实现」，其后转入无人值守，Agent 自主完成实现）
- 日期: 2026-07-04
- 相关: `docs/stages/changes/stage-8-per-tab-backstack-and-transitions.md`（其「方案2：扩展自研导航」决策被本文件 Superseded）、`docs/adr/0032-stage-8-per-tab-backstack-and-page-transitions.md`（实现机制将被拟新增 ADR-0033 Superseded，UX 需求保留）、`docs/adr/0006-navigation-state.md`（其「否决引入导航库」为附条件延后，迁移条款由本决策兑现）、`docs/stages/stage-8-ui-navigation-plan.md`、`docs/architecture/01-navigation-map.md`、`docs/adr/0007-feature-state-holder.md`、`docs/adr/0031-stage-8-theme-system.md`

## Stage Change Proposal

### Problem

上一份 Change Proposal（`stage-8-per-tab-backstack-and-transitions.md`）经 Q1–Q10 选定「**方案2：扩展自研导航（不引入库）**」，据此产出已接受的 ADR-0032，并已重写 `AppNavigationState`（per-tab 多栈）+ `AppNavigationStateTest`。

用户随后复核该决策，指出应改用成熟导航库，并认为 Navigation 3 已进入稳定态；要求：**若未采用 Nav3 则将处理目标改为使用 Nav3，仍有疑问则重启 grilling**。

经一手证据核实，「Nav3 已稳定」这一前提**对我们要用的制品不成立**，需重钉：

- 官方 Kotlin 文档《Navigation 3 in Compose Multiplatform》（2026-05-21，`fetch` 取证）自带版本目录为 `org.jetbrains.androidx.navigation3:navigation3-ui = "1.0.0-alpha05"`，通篇「try out the multiplatform implementation」措辞，浏览器历史要到 `1.1.0` 才支持——**多平台 Nav3 仍是 alpha**。稳定的只是 Android-only 制品。
- 真正稳定的**多平台**导航库是 Nav2：`org.jetbrains.androidx.navigation:navigation-compose:2.9.2`（对照官方 CMP 1.10.3 发版表走稳定轨）。最接近我们的同类项目 **Animeko** 的 `gradle/libs.versions.toml` 正是用 `compose-navigation = "2.9.2"`，并把 Nav3 迁移列为未来项。

用户在据此重启的 grilling 中，知悉「多平台 Nav3 = alpha」后仍选定 Nav3。

### Why It Matters

- **反转两条已接受 ADR**：ADR-0006 的自研实现取向 + ADR-0032 的自研实现机制。按 AGENTS.md，这是反转已接受 ADR 的**大变更**，实现前须先立本 Proposal 并经用户授权。
- **上一份 Proposal 曾否决「引入库」**：当时以「序列化改造 / 全 feature Holder 改造 / 桌面成熟度 / 与并行 worktree 冲突」四条为由否决 Option 1。本次须以新证据 + grilling 决策**逐条重估**这些理由是否仍成立（见 Decision 表）。
- **核心层引入 alpha 依赖**：Nav3-MP 为 `1.0.0-alpha05`，API 可能随版本变动；导航是最跨层的壳层，此风险须显式登记并备回退路径（见 Impact 末「alpha 依赖风险登记」）。

### Options（本次重估）

围绕「多栈 + 每条目状态保留 + 可动画宿主」的实现机制，据新证据重估三条路：

1. **保留自研（ADR-0032 现状）**——已接受、已测、`AppNavigationState` 已重写完。库无关边界（ADR-0006）使日后换库便宜。缺点：多栈 / `SaveableStateHolder` 宿主 / Holder 绑定栈条目 / 过渡动画全需自维护。

2. **Nav2（`navigation-compose:2.9.2`，多平台稳定）**——唯一多平台稳定导航库、Animeko 生产验证、原生满足三诉求；顺 ADR-0006 迁移条款。缺点：NavController + graph 模型与我们「一条 route 列表」的 per-tab 心智不如 Nav3 贴合；多回退栈 `saveState/restoreState` 历来较易踩坑。

3. **Nav3（`navigation3-ui:1.0.0-alpha05`，多平台 alpha）**——用户自持 `SnapshotStateList` 与我们的 `tabStacks` 近 1:1，架构最贴；对 Android+Desktop（皆 JVM）反射序列化可用、**不触发 iOS/web 多态序列化负担**；内建状态保留 + 过渡。缺点：核心层 alpha 依赖，API churn 风险；同类项目暂未采用。

### Decision

采用 **Option 3：Navigation 3（Compose Multiplatform，多平台 alpha）**。用户在重启 grilling 中知悉「多平台 Nav3 = alpha、稳定多平台库是 Nav2」后仍选定 Nav3（依据：架构与现有 per-tab 多栈 1:1、我们无 iOS/web 序列化负担、生态方向）。下游三点亦逐条确认：

| # | 决策点 | 结论 |
|---|---|---|
| 库选型 | 导航库 | **Nav3 多平台 alpha**（`navigation3-ui:1.0.0-alpha05`；CMP 1.11.1 ≥ 1.10 兼容，无需升 CMP） |
| D1 | 路由模型 | **A1**：`AppRoute : NavKey` 仅加标记接口；回退栈由壳层以 `SnapshotStateList` 内存持有；**不加 `@Serializable`、不动 domain 参数类型**（无进程死亡恢复需求，与现状一致） |
| D2 | 状态保留 | **A**：壳层持「条目 → Koin Holder」表，push 建 / pop 清；feature 条目从壳层取既有 Holder 而非 `remember{}`。**零新依赖、保 ADR-0007**。滚动 / 翻页位置另由 Nav3 内建 `SaveableStateHolder` + `rememberSaveable` 保留，两者叠加 = 数据 + 位置全保留 |
| D3 | 壳层门面 | **A**：保留 `AppNavigationState`，重构为 **Nav3 背书门面**（`tabStacks` → `SnapshotStateList`、活动栈喂 `NavDisplay`、并入条目键控 Holder 表、`navigateTo/goBack/setActiveServer` 语义与换服务器清栈保留）。feature 仍只调 `nav.navigateTo/goBack`，不碰 Nav3 |

**沿用 ADR-0032 的全部 UX 需求，仅替换其实现机制（自研 → Nav3）**：per-tab 独立栈、切标签不重载、标签互切淡入淡出 / 栈内 push-pop 横向滑动、过渡期动态主题以目标页 seed、`Player` 全屏覆盖层 / `Splash` 前置态例外、换活动服务器清依赖服务器栈。UX 决策不变。

对上一份 Proposal「Option 1 引入库」四条否决理由的重估：

| 旧否决理由 | 本次重估结论 |
|---|---|
| 13 条 `AppRoute` 携带 `MediaRef` 需序列化改造 | **消解**：选 D1-A1，仅加 `NavKey` 标记 + 内存持栈，不序列化、不动 domain 参数类型 |
| 每个 feature 的 Holder 生命周期改造 | **等价成本，非 Nav3 独有**：自研方案（ADR-0032 §2）本就要把子页 Holder 绑定栈条目、动同一批 Route 接线 |
| 桌面成熟度风险（库不成熟） | **显式接受**：Nav3-MP 为 alpha；但只出 Android+Desktop（皆 JVM），反射序列化可用、iOS/web 负担不适用；且项目核心已用 `material3 1.11.0-alpha07` / `lifecycle 2.11.0-beta01`，alpha/beta 风险姿态一致。备回退路径见下 |
| 与并行 worktree 改 `DetailsScreen.kt` 高度重叠 | **仍零冲突**：本方案同样只动导航壳层 + Route 接线，**不进任何 `*Screen.kt` 布局文件** |

### Impact

受影响代码（改动圈在壳层 + Route 接线）:

- 构建：`gradle/libs.versions.toml` 新增 `navigation3-ui`（必要时 `navigation3-runtime`）版本与库项；`shared/app-shell/build.gradle.kts` commonMain 依赖接入 navigation3。**不引入** `lifecycle-viewmodel-navigation3` / `adaptive-navigation3`（D2 选 A，无需）。
- `shared/app-shell/.../route/AppRoute.kt`：`sealed interface AppRoute : NavKey`（仅加标记接口 import；13 条路由与参数类型不动）。
- `shared/app-shell/.../navigation/AppNavigationState.kt`：`tabStacks` 由 `MutableList` → `SnapshotStateList`；暴露活动栈给 `NavDisplay`；新增「条目 → Koin Holder」表（push 建 / pop 清）；`navigateTo / goBack / setActiveServer` 语义与换服务器清依赖服务器栈保留。
- `shared/app-shell/.../App.kt`：裸 `when(currentRoute)` → `NavDisplay`（`entryProvider` 按 `AppRoute` 分发）；栈内 push/pop 用 `NavDisplay` 内建 `transitionSpec / popTransitionSpec` 横向滑动；标签互切在 tab-host 切换边界用 `Crossfade` / `AnimatedContent` 淡入淡出；`Splash` 在 `NavDisplay` 之外做前置门；`Player` 作根层覆盖层（其上再套 push/pop 滑动，退出释放播放资源）；过渡期动态主题 seed 取活动栈顶（目标页）；feature 子页 Holder 改从壳层条目键控表取。
- feature Route 接线（**不碰 `*Screen.kt`**）：`DetailsRoute` / `PersonDetailsRoute` / `LibraryBrowserRoute` / `MediaListRoute` / `SettingsRoute` 等的 Holder 获取从 `remember{}` 改为壳层条目作用域取。
- 测试：重写 `AppNavigationStateTest`（多栈、切标签不清栈、换服务器清依赖服务器栈、`goBack` 停根不跨标签、条目键控 Holder push 建 / pop 清）。

受影响文档:

- 新增 `docs/adr/0033-stage-8-navigation3-adoption.md`（本决策）。
- `docs/adr/0032-*.md`：状态「已接受」→「**实现机制被 ADR-0033 Superseded；UX 需求仍有效**」，加 Revision History / 注记。
- `docs/adr/0006-*.md`：其「否决引入导航库」注记更新为「迁移条款已由 ADR-0033 兑现（路由契约稳定后替换导航库）」。
- `docs/architecture/01-navigation-map.md`：更新为 Nav3 `NavDisplay` + per-tab 多栈模型与过渡约定。
- `docs/stages/stage-8-ui-navigation-plan.md`：Revision History + 任务改为 Nav3。
- `docs/current-status.md`、`docs/stage-follow-ups.md`：按需同步。
- `docs/stages/changes/stage-8-per-tab-backstack-and-transitions.md`：**保留不删**，加注「其方案2决策被本文件 Superseded」。

不直接影响:

- 各 feature 的 `*Screen.kt` 屏幕布局——与并行 worktree 改 `DetailsScreen.kt` 内容布局**零冲突**（本方案不进这些文件）。
- `AppRoute` 携带的领域参数类型（不序列化、不改）。
- Player 播放内核 / 后端、datasource DTO 边界、动态主题取色算法本身（仅过渡期 seed 来源为目标页）。

**alpha 依赖风险登记（AGENTS.md 对新增依赖 / 风险的强制单列）:**

- **触发 / 背景**：多平台 Nav3 制品 `navigation3-ui:1.0.0-alpha05` 为 alpha，API 可能随版本变动。
- **目的**：换取用户自持 backstack 模型（与 per-tab 多栈 1:1）+ 内建状态保留 / 过渡。
- **影响范围**：仅 app-shell 导航壳层 + feature Route 接线；feature 屏幕布局与 domain 不受影响。
- **缓解 / 可回退**：`AppRoute` 经 `NavKey` 标记但语义仍自有，`navigateTo / goBack` 门面隔离 Nav3；若 alpha 稳定性不足，可回退到 Nav2（`navigation-compose:2.9.2` 稳定）或自研 ADR-0032（代码仍在版本历史）。版本集中于 `libs.versions.toml`，可观测、可调。

### Follow-up Tasks

- [x] 用户确认本 Proposal（大变更，实现前须授权）
- [x] 新增 `docs/adr/0033-stage-8-navigation3-adoption.md`
- [x] `docs/adr/0032-*.md` 标记实现机制被 ADR-0033 Superseded（UX 需求保留）+ Revision History
- [x] `docs/adr/0006-*.md` 迁移条款注记更新（由 ADR-0033 兑现）
- [x] 上一份 Change Proposal 加 Superseded 注记
- [x] `gradle/libs.versions.toml` + `shared/app-shell/build.gradle.kts` 接入 navigation3（仅 `navigation3-ui`；runtime 经 ui 传递，见 ADR-0033 §1 v1.1）
- [x] `AppRoute : NavKey`（仅标记）
- [x] `AppNavigationState` 重构为 Nav3 门面 + 条目键控 Koin Holder 表 + 保留换服务器清栈
- [x] `App.kt` per-tab `NavDisplay` 宿主（`AnimatedContent(activeTab)` 淡入淡出 + 按标签 `SaveableStateProvider`）/ 栈内横向滑动 + 目标页 seed + `Splash` 前置门 + `Player` 根覆盖层（见 ADR-0033 §2/§3 v1.1）
- [x] feature 子页 Holder 改壳层条目作用域（不碰 `*Screen.kt`）
- [x] 重写 `AppNavigationStateTest`（含 `backStackFor` / `entryHolder` 生命周期断言，Desktop 全绿）
- [x] 更新 `docs/architecture/01-navigation-map.md`（changelog 指向 ADR-0033）、`docs/stages/stage-8-ui-navigation-plan.md`（Revision History v1.108）；`docs/current-status.md` 本仓库不存在（提案「按需同步」），无需新建
- [x] 验证 Android + Desktop 两目标构建与测试（Windows JBR + `gradlew.bat`）：`:shared:app-shell:compileAndroidMain` BUILD SUCCESSFUL（新 androidLibrary KMP 插件，编译任务为 `compileAndroidMain` 而非 `compileDebugKotlinAndroid`）；`:shared:app-shell:desktopTest --rerun-tasks` 实际重跑 BUILD SUCCESSFUL（`AppNavigationStateTest` 9 用例全绿）
