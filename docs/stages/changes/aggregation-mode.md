# Stage Change Proposal: 服务器聚合模式（Server Aggregation Mode）

- 状态: 已授权 / Accepted（用户经 grilling 逐题确认设计树，随后授权开工；本文档先于代码落地，记录设计与授权）
- 日期: 2026-07-09
- 相关:
  - `docs/stages/stage-1-supplement-cross-server-identity.md`（跨服务器身份/判同基座；本 Proposal 是其第 4 节「推迟到后续阶段」的落地）
  - `docs/adr/0042-server-aggregation-mode.md`（本 Proposal 决策的 ADR 落档）
  - `docs/architecture/01-navigation-map.md`（新增「聚合历史」顶层目的地 + 详情页「其他服务器同一部」跨 server 跳转由后续阶段转为本阶段落地）
  - `docs/architecture/03-adaptive-ui.md`（第 6 个顶层目的地的窄屏降级）
  - `docs/01-initial-project-structure.md`（`shared/data` 聚合/判同 use-case、每服务器聚合标记落 `ServerProfile`）
  - `docs/protocols/01-emby.md`（`AnyProviderIdEquals` 强键查询能力核实）

## Stage Change Proposal

### Problem

`stage-1-supplement-cross-server-identity.md` 已把「跨服务器找同一部」所需的**身份与比较键**（`MediaRef`、`MediaDetail.externalIds`、`ExternalIdSource`）在契约期定形，并把**行为实现**（多 server 扇出、聚合搜索 use-case、分区结果模型、详情判同 use-case、聚合开关 UI、详情「同一部」区块 UI）显式推迟到「多 server 真实可用之后」的后续阶段（该文 §4）。

现需把这批推迟项落地为一个完整的、边界清晰的用户特性——**服务器聚合模式**：开启后，搜索、收藏跨「已标记参与聚合」的服务器聚合展示；新增一个独立的「聚合历史」顶层页；媒体详情页展示「同一部媒体在各参与聚合服务器上」的卡片区。**明确不聚合媒体库首页**（保留「当前激活 Server」app 级状态模型不动）。

该特性此前只有身份契约、没有行为契约与 UI 契约，且触及领域模型（新增每服务器聚合标记 + 分区/判同结果类型）、数据流（新增跨数据源聚合/判同 use-case）、导航契约（新增第 6 个顶层目的地 + 跨 server 详情跳转）与自适应 UI（顶层目的地从 5 增至 6）。按 AGENTS.md，跨多个此类边界属**大变更**，实现前须先立本 Proposal。

### Why It Matters

- **触及领域模型**：`ServerProfile` 新增 `participatesInAggregation`；新增 `ServerPartitioned<T>` / `ServerPartition<T>` / `PartitionStatus` / `MediaMatch` / `MatchConfidence` 等 domain 类型。
- **触及数据流**：新增 `shared/data` 层跨数据源聚合/判同 use-case，组合既有单服务器 `RealMediaRepository` 方法；不改 `datasource-api` 既有契约。
- **触及导航契约**：新增「聚合历史」第 6 个顶层目的地；把 `01-navigation-map.md` 中原「后续阶段」的「Details →（其他服务器同一部）→ Details」跨 server 跳转转为本阶段落地。
- **触及自适应 UI**：顶层目的地从 5 增至 6（外加保留未接入的「缓存」slot），须定窄屏（手机竖屏底部栏）承载方式，守 `03-adaptive-ui.md` 底部栏密度约束。
- **依赖一项外部能力核实**：强键判同（按 provider id 精确查其他 server）依赖 Emby API 支持按 provider id 过滤——本 Proposal 立项前已核实（见 Decision「强键查询能力核实」）。

### Options

本特性的边界与形态经与用户逐题 grilling（Q1–Q17）确定，各关键分支均在 `docs/adr/0042-server-aggregation-mode.md` 记录候选与选择。此处仅列最顶层的两个方向性抉择：

1. **是否聚合媒体库首页**——聚合 vs 不聚合。聚合媒体库首页需重做「当前激活 Server」app 级状态模型（`LibraryScreen` / 侧边栏 / 换服务器清栈逻辑全部牵动），成本高、风险大。
2. **聚合历史的呈现层级**——设置子页 vs 独立顶层目的地。

### Decision

- **不聚合媒体库首页**（Q1/Q2）：聚合模式只影响搜索、收藏、聚合历史、详情「同一部」四个界面；`LibraryScreen` 与「当前激活 Server」模型不动。
- **两个独立开关**（Q3，分离模型）：
  - 全局「聚合模式」总开关 → 设置页，存 `SettingsRepository.aggregationEnabled`。
  - 每服务器「参与聚合」标记 → 服务器管理页右上角「聚合服务器管理」弹窗内勾选，存 `ServerProfile.participatesInAggregation`。
- **少于 2 个参与服务器时**（Q4/Q6）：聚合开关 ON 但参与服务器 < 2，各聚合界面回退到单服务器 + 显式提示；「聚合历史」顶层项仍显示但带提示（不隐藏、不静默降级）。
- **聚合搜索**（Q13）：同一查询扇出到各参与服务器，结果**按服务器分区**展示，不去重、不判同（搜索结果不需要 external id，与 stage-1 §2 一致）。
- **聚合收藏**（Q8）：外层按类型 tab（沿用收藏页现有五标签），内层按服务器分区；演员不去重。
- **聚合历史**（Q5/Q7/Q14/Q15）：
  - 独立的**第 6 个顶层目的地**；内容**仅「继续观看」**，按服务器分区。
  - 语义上是一等顶层目的地，但窄屏（手机竖屏底部栏）**降级为二级入口**（呈现位置让步、顶层语义保留），守 `03-adaptive-ui.md` 底部栏 ≤ 5 项约束。
  - 聚合模式 OFF → 顶层项隐藏 + 该 tab 独立后退栈清空；因每 tab 独立后退栈（ADR-0032/0033），不存在「停在栈内被关闭」问题，无需特殊撤离逻辑。
- **详情页「其他服务器同一部」卡片区**（Q11/Q12）：
  - **包含当前服务器**在内，永不为空，当前服务器卡片打标记。
  - 进详情页自动触发判同；聚合模式 OFF 时整个区隐藏。
  - 强键（provider id）→ 弱键（归一化标题 + 制作年份容差 + 类型 + 置信度）兜底；弱键命中打「可能是」标签（阈值实现期标定并记入 ADR-0042）。
  - 判同粒度：剧集级（series-level），与 stage-1 §2 一致。
- **部分失败**（Q9）：某服务器扇出失败 → 该分区**显式降级**展示（`PartitionStatus.Degraded(reason)` 区分网络失败 / 状态码错误 / 服务端异常），不加新超时、不静默吞错（AGENTS.md 合规）。
- **数据层归属**（Q10）：判同/聚合 use-case 住 `shared/data`，组合既有单服务器 `RealMediaRepository` 方法（其签名不变）；**不改 `datasource-api` 既有契约**。「按外部 id 查询」作为**可选**数据源能力，Emby 映射 `AnyProviderIdEquals`，不支持的源自动退化到弱键。
- **新增 domain 类型**（Q16）：`ServerPartitioned<T>` / `ServerPartition<T>` / `PartitionStatus(Loading / Success / Degraded(reason))` / `MediaMatch(ref, server, confidence)` / `MatchConfidence(Strong / Weak)`；use-case 命名 `AggregateSearchUseCase` / `AggregateFavoritesUseCase` / `AggregateContinueWatchingUseCase` / `FindSameMediaAcrossServersUseCase`。
- **持久化**（Q17）：
  - 每服务器标记 → `ServerProfile.participatesInAggregation: Boolean = false` + `ServerRecordDto` 新字段（`encodeDefaults=false` + 反序列化默认值 = **零迁移**、向后兼容）+ `ServerRepository.updateServerParticipatesInAggregation`，照抄 `updateServerCustomIcon` 读-map-copy-写回范式。
  - 全局开关 → `SettingsRepository.aggregationEnabled: StateFlow<Boolean>` + `setAggregationEnabled`，与 `dynamicColorEnabled` 同构。
- **强键查询能力核实**（Q13 附加要求）：已核实 Emby `GET /Users/{UserId}/Items` 等条目端点原生支持 `AnyProviderIdEquals` 查询参数（`docs/external/emby-sdk/Resources/OpenApi/openapi_v2.json:307`），格式 `prov.id`（如 `imdb.tt123456`），多值逗号分隔，语义 OR（「match at least one」）。强键路径**无需**退化为拉全量本地比对，弱键仅作强键无命中兜底。

### Impact

**受影响的层 / 文件 / 契约：**

- `shared/domain`：
  - `server/ServerProfile.kt` — 新增 `participatesInAggregation: Boolean = false`。
  - `repository/ServerRepository.kt` — 新增 `updateServerParticipatesInAggregation(serverId, participates)`。
  - 新增聚合/判同结果类型区（`ServerPartitioned` / `ServerPartition` / `PartitionStatus` / `MediaMatch` / `MatchConfidence`）。
- `shared/data`：
  - `server/RealServerRepository.kt` — 实现新仓库方法 + `ServerRecordDto` 新字段。
  - `settings/SettingsRepository`（真实实现）— 新增 `aggregationEnabled` + `setAggregationEnabled`。
  - 新增聚合/判同 use-case（`AggregateSearchUseCase` / `AggregateFavoritesUseCase` / `AggregateContinueWatchingUseCase` / `FindSameMediaAcrossServersUseCase`），组合既有 `RealMediaRepository` 单服务器方法。
- `datasource-api` / `datasource/emby`：新增**可选**「按外部 id 查询」能力；Emby 实现映射 `AnyProviderIdEquals`。既有接口方法签名不变。
- `shared/feature`：
  - `search` — 聚合 scope 下按服务器分区展示。
  - `favorites` — 类型 tab 外层 + 服务器分区内层。
  - 新增 `aggregate-history`（或并入现有 feature，实现期定）聚合历史顶层页。
  - `details` — 「其他服务器同一部」卡片区。
  - `settings` — 聚合模式总开关。
  - `server-management` — 「聚合服务器管理」弹窗。
- `shared/ui`：三个聚合内容界面（搜索/收藏/历史）共用「服务器分区列表」骨架组件。
- `shared/app-shell`：第 6 个顶层目的地接线（`AppNavigationState` / 顶层集合 / 窄屏降级）。
- 文档：`01-navigation-map.md`、`03-adaptive-ui.md`、`01-initial-project-structure.md`、`stage-1-supplement-cross-server-identity.md`（标注其 §4 推迟项已落地）。

**i18n：** 所有新增用户可见文本（聚合开关标题/副标题、聚合服务器管理弹窗、聚合历史页标题、分区标题、降级提示、「可能是」标签等）必须走 `AppLanguageSettings.lockedDisplayLanguage` / `AppDisplayLanguage` 分支，不硬编码单一语言（AGENTS.md 全局前提）。

**无依据限制登记（AGENTS.md 合规）：** 本特性**不**新增任何超时 / 条数上限 / 重试上限 / 截断 / 静默降级 / 判同缓存（Q13）。扇出失败一律显式暴露为 `Degraded(reason)`，区分用户取消 / 网络失败 / 状态码错误 / 服务端异常。未来若确需引入判同缓存或上限，走 ADR 记录背景、触发条件、影响范围。

### Follow-up Tasks

- [x] 更新 Stage Plan（本特性归属阶段：stage-1 补充的落地，实现期确认具体 stage 归属）— 归属 Stage 8，见 `stage-8-ui-navigation-plan.md` §3.1 v1.137 + `stage-8-ui-navigation-history.md` v1.137
- [ ] 更新 Current Status（本项目暂无 `current-status.md`，如后续创建须登记）— 项目当前无该文档，不为此特性单独新建；待项目建立 current-status 机制时再登记
- [x] 更新 ADR-0042（含弱键置信度阈值标定结果）— 见 ADR-0042 §7 + Revision History v1.1（弱键为确定性判等，无魔法阈值）
- [x] 更新 `01-navigation-map.md`（第 6 顶层目的地 + 跨 server 详情跳转转本阶段）— 已含六顶层目的地、聚合搜索/收藏/历史分区、跨 server 详情跳转（lines 14/33-35/114-116/122/131-132）
- [x] 更新 `03-adaptive-ui.md`（第 6 顶层目的地窄屏降级）— 见 v1.21（§4 条件顶层入口 + 竖屏降级为侧边栏二级入口、§5 排序）
- [x] 更新 `01-initial-project-structure.md`（聚合标记 + use-case 归属确认）— 见 v1.5（`shared/data` 四界面 + 两开关 + 弱键确定性判等）
- [x] 更新 `stage-1-supplement-cross-server-identity.md`（标注 §4 推迟项落地入口）— §4 末尾已加「落地入口（回填）」段，逐项指向 ADR-0042 / 实现 / API 核实
