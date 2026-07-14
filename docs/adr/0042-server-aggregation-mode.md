# ADR-0042: 服务器聚合模式（跨服务器搜索 / 收藏 / 继续观看 / 详情判同）

## Status

Accepted

用户经 `/grilling` 逐问定稿（Q1–Q17），并授权开工实现。

- 兑现 [`stage-1-supplement-cross-server-identity.md`](../stages/stage-1-supplement-cross-server-identity.md) §4
  推迟到「多 server 真实可用之后」的聚合 / 判同**行为**层，其身份基座（`MediaRef` / `MediaDetail.externalIds` /
  `ExternalIdSource`）已在 stage-1 补充阶段落地，本 ADR 不回改。
- 沿用 [ADR-0032](0032-stage-8-per-tab-backstack-and-page-transitions.md) /
  [ADR-0033](0033-stage-8-nav3-adoption.md) 的 per-tab 独立回退栈模型（聚合历史作为新顶层 tab）。
- 复用 [ADR-0037](0037-stage-8-favorites-page.md) 的收藏页五标签分段控件与卡片布局（聚合收藏在其上加服务器分区）。
- 关联导航契约 [`docs/architecture/01-navigation-map.md`](../architecture/01-navigation-map.md)、
  自适应呈现 [`docs/architecture/03-adaptive-ui.md`](../architecture/03-adaptive-ui.md)、
  变更提案 [`docs/stages/changes/aggregation-mode.md`](../stages/changes/aggregation-mode.md)。

## Context

需求（用户原话）：「开启聚合模式后，搜索、收藏显示内容为已标记聚合模式的服务器，同时提供单独的聚合历史页面，
同时媒体详情页能够显示出其他已标记聚合模式的服务器的相同媒体的卡片。」

现状：所有内容读取都绑定单一「当前激活 Server」（app 级状态，见导航地图 §1）。`RealMediaRepository`
每个方法都以 `readSession(query.serverId)` 网关到单服务器。跨服务器身份基座已在 stage-1 补充阶段就位，
但聚合 / 判同的**行为**尚未实现。

本 ADR 把该行为落地为一个**可开关的聚合模式**，影响四个界面，**明确不聚合媒体库首页**（保留 active server 模型不动，
避免其大范围返工）。

## Decision

### 1. 特性边界（Q1/Q2）

聚合模式开启后仅影响四个界面：**搜索、收藏、独立的「聚合历史」顶层页、媒体详情页的「其他服务器同一部」卡片区**。
**不聚合媒体库首页**——媒体库继续只反映当前激活 Server。

### 2. 两个独立开关（Q3，分离模型）

聚合能力由两个正交的开关共同决定，**不合并**为单一标记：

- **全局「聚合模式」总开关**：app 级布尔，落 `SettingsRepository.aggregationEnabled: StateFlow<Boolean>`
  + `setAggregationEnabled(Boolean)`，与既有 `dynamicColorEnabled` 同构；入口在**设置页**。
- **每服务器「参与聚合」标记**：`ServerProfile.participatesInAggregation: Boolean = false`，落
  `ServerRecordDto` 新字段（`Json { encodeDefaults = false }` + 反序列化默认值 = 旧数据零迁移）；
  仓库方法 `ServerRepository.updateServerParticipatesInAggregation(serverId, participates)` 照抄
  `updateServerCustomIcon` 的「读全部记录 → map 时对目标 id copy 单字段 → 写回」范式；入口在
  **服务器管理页右上角「聚合服务器管理」弹窗**内勾选。

「参与聚合的服务器集合」= `servers().filter { it.participatesInAggregation }`。

### 3. 少于 2 个参与服务器时的回退（Q4/Q6）

聚合开关 ON 但参与聚合的服务器 < 2 时：各聚合界面**回退到单服务器 + 显式提示**（不静默假装聚合）；
「聚合历史」顶层项**仍显示**并带同样提示。这是显式暴露状态、非静默降级（符合 AGENTS.md 错误处理原则）。

### 4. 聚合搜索（Q13）

同一查询**扇出**到各参与服务器，结果**按服务器分区**呈现，**不去重、不判同**（与 stage-1 补充 §2 一致，
搜索结果不需要 external id）。

### 5. 聚合收藏（Q8）

**外层按类型 tab**（复用 ADR-0037 五标签），**内层按服务器分区**；演员不去重。

### 6. 聚合历史（Q5/Q7/Q14/Q15）

- **第 6 个顶层目的地** `AppRoute.AggregateHistory`（+ `NavTab.AggregateHistory`）。
- 内容**仅「继续观看」**（Emby `GET /Users/{UserId}/Items/Resume`），**按服务器分区**。
- **顶层语义 + 窄屏降级**：语义上是一等顶层目的地；窄屏（手机竖屏底部栏，Material ≤5 项约束）**降级为二级入口**，
  呈现位置让步、顶层语义保留（Q14）。具体降级承载位置由 `03-adaptive-ui.md` 定，实现期细化。
- **动态显隐**：跟随聚合开关；OFF → 顶层项隐藏 + 该 tab 独立回退栈清空。因每 tab 独立回退栈（ADR-0032），
  切设置关开关时人已不在该 tab，**不存在「停在栈内被关闭」问题**，无需特殊撤离逻辑（Q15）。
  TV / 多窗口双视图同屏为边角场景，不为其加特殊分支。

### 7. 详情页「其他服务器同一部」卡片区（Q11/Q12）

- **包含当前服务器**在内，**永不为空**（详情页一定归属某服务器，该服务器卡片也显示并**打标记**）。
- 进详情页**自动触发**判同；聚合模式 OFF 时整个区**隐藏**。
- **判同分层**（沿用 stage-1 补充 §2）：
  - **强键**：外部 provider id（TMDB / TVDB / IMDb）。经核实 Emby 条目端点原生支持
    `AnyProviderIdEquals`（`prov.id` 前缀小写、逗号分隔、语义 OR，见 §API 核实），故强键路径**无需**「拉全量再本地比对」。
  - **弱键回退**：归一化标题 + 制作年份（容差）+ 类型 + 置信度；弱键命中打**「可能是」**标签。
  - **粒度：剧（series）层**。
  - 优雅降级：无 provider id 不报错也不硬猜，降级弱键并标注置信度。
- 弱键判定规则实现期标定，标定结果如下（见 [Revision History](#revision-history) v1.1，实现见
  `shared/data/.../aggregation/RealFindSameMediaAcrossServersUseCase.kt`）。标定放弃「模糊打分 + 判定门限」路线，
  改为**确定性判等**（无任何魔法阈值数值，符合 AGENTS.md「禁止无依据的硬编码阈值」）：候选与源**同时**满足以下三项才判同——
  1. **类型相同**：`candidate.type == detail.type`。
  2. **归一化标题相等**：`normalizeTitle(candidate.title) == normalizeTitle(detail.title)`，其中
     `normalizeTitle = 去首尾空白 + 小写 + 内部连续空白合并为单空格`（`trim().lowercase().replace(Regex("\\s+"), " ")`）。
     **刻意不剥离标点**——过度归一会把不同作品误并，宁缺毋滥。
  3. **年份兼容**：`yearsCompatible(detail.productionYear, candidate.productionYear)` = 两侧都有制作年份时须**相等**；
     任一缺失则不以年份排除（仅凭类型 + 标题判定），避免因缺年份漏掉真命中。

  即「年份容差」标定为 **0（严格相等）**，而非任意区间；无年份不作为排除条件。命中即打「可能是」标签（`MatchConfidence.Weak`）。

### 7.1 选中单集质量对照与自动优选展示标记（v1.2）

原 §7 的 **series 级判同继续有效**：先确定各参与聚合服务器上的同一部，再在详情 surface 内按当前比较单集补充只读质量评估。该增量不废弃、不替换强键/弱键判同。

- **比较对象**：Series 详情由用户当前选中单集决定；尚未手动选集时使用既有 `playbackTargetRef`，并在 UI 明示具体 SxxExx。电影/单集详情以当前媒体本身为比较对象。
- **跨服同集 identity**：在已匹配 series 的 episodes 中按 `seasonNumber + episodeNumber` 定位；缺集或季/集号不足时显式展示不可评估，不使用标题模糊猜测后参与推荐。
- **展示信息**：其他服务器来源卡显示本次连接/媒体解析状态、Direct/Transcoded、分辨率、真实 HDR/SDR 字段、视频编码/码率、音频编码/声道；字段缺失保持未知，不伪造默认值。
- **自动优选范围**：只在 `isCurrentServer=false` 的其他服务器可用候选中产生，最多一个；当前服务器卡保留「当前」标记但不参评。
- **比较规则**：分层字典序为「本次评估可用 → Direct 优先于 Transcoded → 有效分辨率 → 视频码率 → ServerRepository 持久化顺序」。不使用加权总分；HDR、bit depth、codec 首版只展示，不脱离设备能力判断优劣。
- **连接状态语义**：仅表达本次对应单集媒体信息解析的 Checking / Available / Unavailable(reason) / Unknown，不把 `loggedIn` 伪装成实时在线，不展示或排名单次检测耗时，不新增固定超时。
- **纯展示边界**：自动优选只是一张其他服务器来源卡上的解释性标记及原因；不写 `playbackTargetRef`、`UserTrackSelection.preferredSourceId`、播放 session 或 active server，不改变主播放按钮、onPlay 参数、卡片点击导航和实际播放来源。
- **切集一致性**：评估结果携带源 `selectedEpisodeRef`；切集后旧请求即使完成也不得覆盖新集结果。

### 8. 部分失败（Q9）

某服务器扇出失败 → 该分区**显式降级展示**，`PartitionStatus.Degraded(reason)` 区分
**网络失败 / 状态码错误 / 服务端异常**（对应 AGENTS.md「区分用户取消 / 网络失败 / 状态码错误 / 服务端异常」）；
**不加新超时、不静默吞错**。

### 9. 数据层归属（Q10）

- 判同 / 聚合 **use-case 住 `shared/data`**，组合既有单服务器 `RealMediaRepository` 方法（其单服务器签名不变）。
- **不改 datasource-api 既有契约**。「按外部 id 查询」作为**可选**数据源能力（stage-1 补充 §4 已列可推迟）：
  Emby 实现映射 `AnyProviderIdEquals`；不支持该能力的数据源返回「不支持」，由 `shared/data` 判同 use-case
  自动退化到弱键路径。
- 禁止：判同逻辑下沉 `datasource/*` 或上浮 `feature`；UI 出现 `if(emby)`；把 Emby `ProviderIds`
  原始字段名 / DTO 暴露到 datasource-api 以上（沿用 stage-1 补充 §5）。

### 10. 新增 domain 类型（Q16，纯 `shared/domain`，不含任何 Emby 字段）

- `ServerPartitioned<T>` = `List<ServerPartition<T>>`（搜索 / 收藏 / 历史三界面共用骨架）。
- `ServerPartition<T>` = `{ server: ServerProfile, items: List<T>, status: PartitionStatus }`。
- `PartitionStatus` = `Loading` / `Success` / `Degraded(reason)`。
- `MediaMatch` = `{ ref: MediaRef, server: ServerProfile, confidence: MatchConfidence }`。
- `MatchConfidence` = `Strong` / `Weak`（Weak → 「可能是」标签）。
- use-case：`AggregateSearchUseCase`、聚合收藏 / 聚合继续观看用例、`FindSameMediaAcrossServersUseCase`（详情页用）。

### 11. 无依据限制（AGENTS.md 合规，Q13）

判同**不加缓存、不加条数 / 超时 / 重试上限**。未来若确需，须先走 ADR 记录触发条件、目的、影响与可配置性。

## API 核实（强键判同前提）

`docs/external/emby-sdk/Resources/OpenApi/openapi_v2.json` 核实：`GET /Users/{UserId}/Items`
等条目端点均带查询参数 `AnyProviderIdEquals`（openapi_v2.json:307）——
"result will be filtered to contain only items which match at least one of the specified IDs.
Each provider ID must be in the form 'prov.id', e.g. 'imdb.tt123456'. This allows multiple, comma
delimeted value pairs."。此语义正合强键判同：详情页拿到当前媒体 `externalIds` 后，对每个参与服务器发一次
`AnyProviderIdEquals=tmdb.12345,imdb.tt678&...`，服务端只回命中项，任一 id 命中即视为同一部。该参数在 15+
条目端点重复出现，另有 `HasTmdbId` 布尔过滤。故强键路径原生受支持，弱键仅作强键无命中兜底。

## v1.3：服务器管理卡片统计与隐私展示增量（2026-07-12）

服务器管理 Grid 卡片改为固定 `176.dp` 高度与统一列宽；v1.2 中“当前使用、已登录/未登录、带类型前缀状态标签”的卡片展示已废弃 / Superseded。当前卡片不展示地址、当前使用或登录文字；服务器类型作为名称下副标题，“参与聚合/已固定”精简为“聚合/钉住”。用户名由每服务器独立偏好控制，只有已保存登录会话且 `currentUser` 成功返回非空用户名时，才连同用户名之前的绿色会话圆点一起显示。圆点不代表实时在线。

媒体统计新增 `MediaRepository.collectionCounts(serverId)` / datasource 可选能力。Emby 通过一次 `GET /Items/Counts?UserId=<current user>` 获取当前用户可见的 `MovieCount` 与 `SeriesCount`；字段缺失保留 `null`，明确返回 `0` 才展示 `0`。未登录、加载、Unsupported、网络或解析失败均保留真实内部状态，卡片数字统一显示“—”，不得伪造为零。Jellyfin/WebDav/Local 当前没有 datasource 实现，沿用默认 Unsupported。 生产环境实际绑定的 `CachingMediaRepository` 必须显式委托该能力到 datasource；只在 `RealMediaRepository` 实现会落入接口默认 Unsupported，表现为所有卡片恒为“—”。该概览请求不进入媒体缓存。

为满足“所有 Grid 卡片大小相同”的明确产品要求，Grid 名称、类型、用户名和状态使用单行 ellipsis；该限制仅影响视觉呈现，不截断领域数据或持久化值。卡片内边距和状态 chip padding 减半，Leading 图标从 `48.dp` 调整为 `36.dp`。

## v1.4：服务器管理卡片内容行与上次观看天数（2026-07-12）

名称和服务器类型构成一体标题块。用户名不再属于标题块，而是卡片内容第一行；标题块与内容之间保留明确间距。同一内容行可显示距上次观看的时间，展示文案只保留整天数。用户名与上次观看时间分别使用每服务器独立偏好，均在服务器选项菜单中即时保存；任一设置保存失败只回滚自身开关并显式展示错误。

Grid 卡片状态胶囊位于倒数第二行，Movie/Series 数量始终位于最后一行。上次观看数据复用 `MediaRepository.lastPlayedDate(serverId)`；未登录、未请求、加载、Unsupported、网络/解析失败或服务端无历史日期时不伪造展示值。若服务端日期因时钟偏差晚于客户端当前时间，“距离上次观看”按 `0` 天展示，避免产生语义无效的负天数；该归零仅影响展示，不修改原始时间数据。

## v1.5：服务器卡片实机复验修复（2026-07-12）

v1.4 的卡片行序不变，但状态标签必须使用具有可辨识容器与轮廓的半透明胶囊 Surface，而不是仅给文字叠加低对比 background；胶囊与最后的 Movie/Series 数量行保留 `10.dp` 间距。

最近观看单请求修正为 `/Users/{UserId}/Items?Recursive=true&SortBy=DatePlayed&SortOrder=Descending&Limit=1&Fields=UserDataLastPlayedDate`。`UserDataLastPlayedDate` 是 Emby `ItemFields` 的合法字段；不发送 `Filters=IsPlayed`，因为该过滤器会排除尚未完整看完但实际最近播放的 resumable 条目。仍只发一次请求，不增加 fallback、超时或重试。

本地自定义服务器 Logo 在 Leading/Background/图标管理等不同尺寸调用点统一使用 Full 原图解码，避免共享 constrained memory identity 时把先前小尺寸位图放大。该策略仅作用于用户选择的本地 Logo 文件；普通媒体图片继续使用既有约束解码和缓存策略。

## Consequences

正面：跨服务器搜索 / 收藏 / 继续观看 / 详情判同一次成型；三内容界面共用 `ServerPartitioned<T>` 骨架；
active server 模型零改动；datasource-api 契约不破。

代价 / 风险：
- 顶层目的地由 5 增至 6（+ 预留「缓存」slot），窄屏底部栏密度需 `03-adaptive-ui.md` 配合降级。
- 扇出为 N 服务器 × 每次请求；不加人为上限，部分失败显式降级。
- 弱键判定规则已于实现期标定并回填（见 §7 与 Revision History v1.1）：确定性判等（类型 + 归一化标题 + 年份严格相等/缺失豁免），无魔法阈值。
- 「按外部 id 查询」可选能力仅 Emby 实现；其余数据源自动走弱键。

## i18n

聚合模式全部新增用户可见文案（聚合开关标题 / 副标题、「聚合服务器管理」入口与弹窗、聚合历史标题、
「可能是」标签、部分失败降级提示、当前服务器标记、少于 2 服务器提示等）必须走
`AppLanguageSettings.lockedDisplayLanguage` / `AppDisplayLanguage` 分支，不得硬编码单一语言（AGENTS.md i18n）。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-07-12 | v1.5 | 实机复验修复：增强状态胶囊容器/轮廓与数量间距；修正最近观看 ItemFields 和 resumable 过滤；自定义 Logo 使用 Full 原图解码。 | 用户确认 v1.4 三项呈现仍未达标；红灯测试定位协议参数与图片解码策略根因，胶囊通过组件结构修正。 |
| 2026-07-12 | v1.4 | 增补服务器管理卡片内容层级：名称+类型为一体标题，用户名移入内容第一行并可同行显示上次观看整天数；用户名/上次观看各自独立按服务器保存；Grid 胶囊倒数第二行、数量最后一行。 | 用户继续审阅服务器管理网格并明确行序、间距与独立隐私开关；属于既有卡片展示契约的小范围增量。 |
| 2026-07-12 | v1.2 | 在 §7 后增补选中单集级跨服质量对照：按季号+集号定位其他服务器同集，展示本次连接/播放解析状态与媒体质量，并以可用性 → delivery → 分辨率 → 码率 → 持久化顺序产生唯一「自动优选」展示标记；明确当前服务器不参评、检测耗时不展示、播放与导航链路完全不变。 | 用户审阅并确认服务器管理与聚合详情全部决策；原 ADR 仅定义 series 级判同与海报卡，需补充 episode 级展示契约和纯展示边界。 |
| 2026-07-09 | v1.1 | 回填 §7 弱键判定规则标定结果：由「模糊打分 + 判定门限」改为**确定性判等**（类型相同 + 归一化标题相等 + 年份兼容），年份容差标定为 0（严格相等，缺失豁免），无任何魔法阈值数值；同步更新 Consequences「弱键阈值待标定」一项。 | 兑现 ADR 原文「弱键阈值实现期标定并回填本 ADR」承诺；实现见 `RealFindSameMediaAcrossServersUseCase.kt`，规则符合 AGENTS.md「禁止无依据的硬编码阈值」。 |
