# Yanamix 阶段 1 补充开发方案：跨服务器内容身份与判同基座

stage-1 核心契约（见 `stage-1-core-contract-plan.md`）已完成。本文是其上的一个**附加阶段**，针对「跨服务器找同一部剧」这一新需求，定义需要增量补充的契约，并把功能实现推迟到对应后续阶段。**核心契约计划保持冻结、不回改；本附加阶段的所有契约变更都以本文为准。** 对应的结构性描述已同步进 `01-initial-project-structure.md`；导航契约的对应改动见 `01-navigation-map.md`（Details / Player 入参改为 `MediaRef`、搜索注明聚合 scope）。

## 1. 背景与需求

需求：从某 server 的一部剧，快速找到其他 server 上的**同一部剧**。两个 UX 出口：

- 出口 A：详情页底部展示「其他服务器上的同一部」。
- 出口 B：搜索页提供「聚合搜索」开关。

结论：两者都做，但分工不同，且**都是晚期功能**——搜索本身按计划在阶段 4，跨 server 判同还要更晚（需要多个 server 真实可用）。本阶段 **不实现功能**，只把身份/契约塑造成将来能支持它的形状。

## 2. 关键设计结论（讨论定稿）

- **聚合搜索 = 向多 server 扇出同一查询，结果按 server 分区展示**；不判同、不去重，搜索结果**不需要** external id。
- **判同只发生在详情页**：用源条目（已打开的 `MediaDetail`）的 external id 去其他 server 精确查找。这是针对一个已知条目的定向查询，不是对一堆搜索结果做两两比对。
- **判同策略分层**：
  - 强键：外部 provider id（TMDB / TVDB / IMDb）。两 server 的剧若 provider id 相同，几乎可断定同一部。
  - 弱键回退：归一化标题 + 制作年份（容差）+ 类型；带**置信度**，UI 区分「精确 / 可能」。
  - 粒度在**剧（series）层**，不在集层。
  - 优雅降级：无 provider id 不报错也不硬猜，降级弱键并标注置信度；匹配不到显示「未找到」。
- **Emby API（概念，确切参数正式实现时核对真实 API）**：
  - 详情通常自带 ProviderIds → 源条目 id 无需额外请求。
  - 去其他 server **按 provider id 过滤查询**；查不到再**按名搜索 + 打分**回退。
  - 搜索结果**不**批量取 id（分区搜索用不上，省请求与性能）。

## 3. 阶段 1 契约增量

阶段 1 只补两样「贵且贯穿」的数据形状，其余全部推迟。

### 3.1 内容身份 `MediaRef(serverId, mediaId)`

- 含义：唯一标识「哪台 server 上的哪个条目」，并可用于导航与取详情/播放。
- 为什么现在就要定：身份会流经每一层、出现在每一条结果里；事后把全工程的 `mediaId` 换成 `MediaRef` 是大范围返工，属于「贵、贯穿」类改动，必须在契约期定形。
- 用法：列表项（`MediaItem`）与详情（`MediaDetail`）都以 `MediaRef` 定位、跳转；server **上下文**仍是 app 级状态，不进路由。
- 放置：`shared/domain` 的 id / 身份区。`MediaItem` / `MediaDetail` 以 `MediaRef` 作为对外身份字段。

### 3.2 `MediaDetail.externalIds`

- 含义：跨 server 判同的**比较键**。通用形态 `externalIds: Map<ExternalIdSource, String>`（或等价），`ExternalIdSource` 为最小枚举：`TMDB` / `TVDB` / `IMDB` / `OTHER`。
- **非任何具体 datasource 专有字段名**：各 `datasource/*`（emby）在内部把自家 ProviderIds 归一化成 `externalIds`，DTO 不出 datasource 边界。
- **只挂 `MediaDetail`**：判同从「打开的那个详情」发起，需要它的 id；**`MediaItem`（搜索/列表项）不强制携带 externalIds**，保持列表轻量、避免无谓字段。
- 放置：`shared/domain` 的 media 区，挂在 `MediaDetail` 上；`ExternalIdSource` 同区。

### 3.3 复用既有字段（不新增契约）

- 弱键回退用的「标题 / 年份 / 类型」已在最小媒体模型里；只需确保 `MediaDetail`（必要时 `MediaItem`）含有 `productionYear` 与 `MediaType`，无需新增类型。

### 3.4 错误 / 结果（不新增契约）

- 判同与聚合的错误沿用既有 `DatasourceResult` / `DomainResult`，不为此功能引入新的 result 类型。

### 3.5 新增 / 变更的 domain 类型（速查，本附加阶段以本文为准）

由于核心契约计划冻结，这些增量不回写该计划，直接以本表为准、增量应用到已建好的 `shared/domain`：

- 新增 `MediaRef(serverId: ServerId, mediaId: MediaId)`（放 id / 身份区）。
- 新增 `ExternalIdSource` 枚举：`TMDB` / `TVDB` / `IMDB` / `OTHER`（放 media 区）。
- `MediaDetail` 新增字段 `externalIds: Map<ExternalIdSource, String>`。
- `MediaItem` / `MediaDetail` 对外身份改用 `MediaRef`（用于导航与跨 server 定位）。
- 确认 `MediaDetail`（必要时 `MediaItem`）含 `productionYear` 与 `MediaType`（弱键回退用，通常为既有字段，无则补）。
- 不新增 result / error 类型，不新增 datasource-api 接口。

## 4. 明确推迟到后续阶段（不进阶段 1）

| 内容 | 归属层 | 落地时机 |
|---|---|---|
| 多 server 扇出查询、聚合搜索 use-case、分区结果模型 | `shared/data` | 搜索落地之后（阶段 4 之后） |
| 详情判同 use-case（强键 + 弱键 + 置信度 + 去其他 server 查） | `shared/data` | 多 server 真实可用之后 |
| datasource-api「按外部 id 查询」能力 | `datasource-api` + 各 datasource | 可选、可推迟；落地时再加（局部、低风险） |
| 搜索聚合开关 UI、详情「同一部」区块 UI | `shared/feature`（search / details） | 晚期 |

推迟理由：这些都是**行为**，且属于「局部、加起来便宜」的改动（加一个 use-case、给一个接口加方法、加一段 UI），事后补不会动到 domain/datasource-api 的核心契约——前提是 §3 的身份与比较键现在就备好。

> **落地入口（回填）：** 本节全部推迟项已由 [ADR-0042 服务器聚合模式](../../adr/0042-server-aggregation-mode.md) 承接并落地：
> - 「多 server 扇出查询、聚合搜索 use-case、分区结果模型」→ ADR-0042 §4 / §10（`ServerPartitioned<T>` + `AggregateContentUseCase`，`shared/data`）。
> - 「详情判同 use-case（强键 + 弱键 + 置信度 + 去其他 server 查）」→ ADR-0042 §7，实现见
>   `shared/data/.../aggregation/RealFindSameMediaAcrossServersUseCase.kt`（弱键改为**确定性判等**，标定结果见 ADR-0042 §7 与 Revision History v1.1）。
> - 「datasource-api『按外部 id 查询』能力」→ 经核实 Emby 条目端点原生支持 `AnyProviderIdEquals`（ADR-0042 §API 核实），
>   无需扩 datasource-api 契约，强键路径直接复用现有查询能力。
> - 「搜索聚合开关 UI、详情『同一部』区块 UI」→ ADR-0042 §1（四界面边界）+ 导航地图 `01-navigation-map.md`。
>
> 本补充文档的身份基座（§3）不回改；上述行为层均在其上叠加，未触碰 domain / datasource-api 核心契约。

## 5. 分层归属与禁止

- `shared/domain`：`MediaRef`、`ExternalIdSource`、`MediaDetail.externalIds`。
- `datasource-api`：阶段 1 不加判同相关接口；将来可选增「按外部 id 查询」能力。
- `shared/data`：扇出、判同 use-case、分区/置信度策略（晚期）。
- `shared/feature`：搜索聚合开关、详情「同一部」区块（晚期）。
- 禁止：判同逻辑下沉到 `datasource/*` 或上浮到 `feature`；UI 出现 `if (emby)` 等数据源分支；把 Emby 的 `ProviderIds` 原始字段名/DTO 暴露到 `datasource-api` 以上。

## 6. 对阶段 1 完成标准的补充

在已完成的阶段 1 完成标准之上，本附加阶段追加：

- `shared/domain` 能表达 `MediaRef(serverId, mediaId)` 与 `MediaDetail.externalIds`（含最小 `ExternalIdSource`），且仍独立编译。
- 未引入任何 Emby 专有 id 字段名；`externalIds` 是通用映射、`ExternalIdSource` 是通用枚举。
- fake datasource 能产出带 `externalIds` 的 `MediaDetail` 与带 `MediaRef` 的条目，供后续阶段联调。
- **不**实现判同 / 聚合 / 扇出的任何行为；确认它们落在第 4 节列出的后续阶段。

## 7. 同步点与冻结声明

- **`stage-1-core-contract-plan.md` 冻结、不回改**：stage 1 已完成，本附加阶段的契约增量（§3.5）只以本文为准、增量应用到已建模块，不回写核心计划，也不要求其文件树与本文逐字一致。
- 已同步到 `01-initial-project-structure.md`：
  - `shared/domain` 段：新增「`MediaRef` 作为跨 server 内容身份」「`MediaDetail.externalIds` 作为判同比较键、`MediaItem` 不强制携带」。
  - `shared/data` 段：新增「聚合搜索 = 扇出 + 分区（不判同）」「详情判同用 `externalIds`」「扇出与判同 use-case 属本层」。
  - `datasource/*` 段：新增「将来可选增『按外部 id 查询』能力、非初期必须、缺省用按名搜索回退」。
- 已同步到 `01-navigation-map.md`：`DetailsRoute` / `PlayerRoute` 入参由 `mediaId` 改为 `mediaRef: MediaRef`；搜索注明「当前 server / 聚合」scope 且聚合结果各带 serverId；新增「Details →（其他服务器同一部）→ Details」为后续阶段跨 server 导航。
