# ADR-0042: 服务器聚合模式（跨服务器搜索 / 收藏 / 继续观看 / 详情判同）

## Status

Accepted

用户经 `/grilling` 逐问定稿（Q1–Q17），并授权开工实现。

- 兑现 [`stage-1-supplement-cross-server-identity.md`](../stages/stage-1-supplement-cross-server-identity.md) §4
  推迟到「多 server 真实可用之后」的聚合 / 判同**行为**层，其身份基座（`MediaRef` / `MediaDetail.externalIds` /
  `ExternalIdSource`）已在 stage-1 补充阶段落地，本 ADR 不回改。
- 沿用 [ADR-0032](0032-stage-8-per-tab-backstack-and-page-transitions.md) /
  [ADR-0033](0033-stage-8-navigation3-adoption.md) 的 per-tab 独立回退栈模型（聚合历史作为新顶层 tab）。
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
- ~~进详情页**自动触发**判同~~ **已废弃 / Superseded（2026-08-25，ADR-0055）**：改为**仅用户点击触发**。
  一次判同要 `externalIds` + 每台参与聚合服务器各一次搜索，是详情页最贵的一片扇出，而它服务的是
  「对照别处有没有、哪个版本更好」这种**主动比较**意图，不是进页面就要看的主信息。新增
  `CrossServerMatchState.Idle` 承载「聚合开、本次访问未发起」，渲染说明 + 按钮、零请求。
  聚合模式 OFF 时整个区**隐藏**这一半**不变**（`Hidden` 仍是唯一隐藏入口）。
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

### 7.2 两阶段质量选择与可配置服务器优选（v1.6）

v1.2 中“当前服务器不参评”以及“delivery → 分辨率 → 视频码率”的服务器间固定比较契约已废弃 / Superseded。当前有效方案仍保持只读展示边界，但把单服务器内部版本选择与服务器间推荐拆为两个互不影响的阶段：

- **服务器内部固定选择**：每个 source 先按“用户为该媒体/单集保存的音轨 → 应用有效默认语言组最佳 → 默认标记组最佳 → 第一条音轨”选代表音轨；语言组与默认组内部固定按音频编码类别 → 声道 → 音频码率。随后在该服务器全部 source 中固定按分辨率 → HDR → 帧率 → 视频码率 → 音频编码 → 声道 → 音频码率 → 播放方式选择，完全持平时保留服务端原始 source 顺序。该阶段不读取基础/详细设置，也不写回真实选轨。
- **当前服务器参评**：Details 等待当前 source 解析到终态后，把已经解析的全部 source 与持久化用户选择交给评估；不得为当前服务器发起第二次播放解析。当前解析失败时仍保留当前身份卡，质量为未知且不虚构推荐资格。
- **服务器间可配置比较**：可用性先固定过滤，再按用户选择的八项字典序比较：播放方式、分辨率、HDR、帧率、视频码率、音频编码、声道、音频码率；视频编码不参与比较。全部八项持平后才使用 `ServerRepository` 持久化顺序。当前服务器与其他服务器共同参加，最多一个赢家；当前服务器胜出时同时展示当前勾与优选大拇指标识。
- **基础/详细模式**：基础模式提供画质优先、直放优先、音频优先三个完整无权重预设；详细模式始终保留全部八项，只调整优先顺序，并支持拖拽、上移/下移和恢复画质默认。详细顺序只影响服务器间排名，不能改变服务器内部选择。
- **缺失与分类语义**：任一维度已知值优于未知，双方未知继续下一项；HDR 优于 SDR，各 HDR 类型彼此持平；音频编码只分无损、有损、未识别三类，同类继续比较声道和码率。未知不得伪造为 0、SDR 或低质量，不使用加权总分。
- **设置与本地重排**：Settings 新增栈内“聚合与优选”子页，迁入既有聚合总开关并保留 `aggregation_enabled`；新增默认开启的自动优选开关、模式、基础预设和详细顺序独立快照。自动优选关闭时仍解析各服务器内部最佳版本并展示三栏信息，但不产生优选大拇指标识/理由；设置变化对已加载候选只做本地重排，不重复远端解析，也不改变真实播放。
- **推荐理由**：理由取赢家相对次优候选的首个决定性维度；仅一个可用候选时领域理由为 `OnlyAvailable`，八项完全相同时为服务器顺序。理由用于无障碍描述，不恢复完成态文字容器。

### 7.3 逐行分辨率与 HDR/音频子顺序（v1.7）

v1.6 中“分辨率比较像素总数”“HDR 只读取 `videoRangeType ?: videoRange` 且各类型永久持平”“音频仅分无损/有损/未识别”“详细模式不能编辑 criterion 内部类型顺序”的语义已废弃 / Superseded。当前有效增量为：

- **分辨率同源投影**：width/height 均为有效正数时取短边逐行值，3840×2160 显示并比较为 `2160p`、1920×1080 为 `1080p`；比较器直接比较该数字，不再比较像素总数。
- **HDR 识别修复**：同时检查 `videoRangeType` 与 `videoRange`，识别 Dolby Vision（含 `dolbyvision`、DOVI、DVHE）、HDR10+、HDR10、HLG、通用 HDR、SDR；任一字段确认 HDR 时不得被另一字段或缺省优先级吞掉。默认仍为 HDR > SDR > 未识别/缺失，HDR 类型彼此持平。
- **固定内部音频等级**：无损 > 现代有损（E-AC-3、AAC、Opus）> 核心有损（DTS-HD HRA、DTS Core、Vorbis）> 传统有损（AC-3、MP3、MPEG Audio）> 已提供但未识别 > 缺失。该等级用于语言组/default 组音轨选择与服务器内部 source 选择，不受设置影响。
- **Detailed 子顺序**：HDR 与音频编码 criterion 各可保存一份完整类型顺序。自定义顺序只在 Detailed 的服务器间排名中生效；Basic 与服务器内部选择继续使用固定默认语义。空顺序表示未自定义；一旦开始自定义，必须覆盖全部已识别类型且无重复后才能保存。
- **设置交互**：HDR/音频行提供编辑按钮；弹窗上半为已排序列表、下半为 remaining 标签，支持标签拖入、列表拖拽、上下按钮、移除回标签区和清除自定义。已保存顺序在 criterion 名称后以可换行标签展示。所有新增文本继续按 `AppDisplayLanguage` 提供简中/英文。

### 7.4 类型顺序弹窗跨区拖拽（v1.8）

v1.7 中“标签长按拖入、松手后才切换显示”的交互已废弃 / Superseded。当前有效行为是：标签按下即可拖动；进入上半列表区立即以临时列表项显示并从标签区隐藏，移出立即恢复为标签；松手才提交加入或移除。列表项同样可直接拖出恢复标签；点击标签、上下按钮和既有列表拖拽手柄继续作为 Pointer/TV/无障碍替代路径。详细 criterion 的名称与标签使用垂直居中的 FlowRow 对齐。

### 7.5 拖拽手势统一与按位置实时重排（v1.9）

v1.8 中列表项仍保留独立的 Reorderable 手柄路径，导致手柄拖动可能绕过跨区 draft 更新。当前有效实现统一由列表行的按下即拖手势承载：列表项、拖拽手柄和待排序标签都在指针移动的每一帧依据根坐标 y 位置更新 draft；进入列表区立即渲染为临时列表项并按行中心插入/重排，移出立即恢复为标签，取消恢复拖拽开始时的 draft，松手才结束本次临时状态。列表项位置变化使用稳定的 LazyColumn item animation 让其他行实时让位，不再由另一套长按 Reorderable 手势竞争同一指针事件。

### 7.6 浮动拖拽项跟手展示（v1.10）

v1.9 中 draft 已按位置实时更新，但拖拽中的视觉仍复用列表行或标签自身的布局节点，跨区后会出现列表项固定在插入位置、标签固定在标签流位置而脱离指针。当前有效实现将拖拽视觉提取为编辑器根 Box 上方的独立浮动项：源列表行和源标签只保留透明的手势占位，浮动项以拖拽开始时的抓取锚点跟随根坐标指针移动；仅根据是否位于列表区切换为列表行样式或标签样式。列表 draft 和其他项目的让位仍实时更新，但不再承担拖拽视觉跟手职责。

### 7.7 冻结槽位坐标系的确定性让位（v1.11）

v1.9 的“列表行承载手势 + LazyColumn item animation”以及 v1.10 中“当前 preview 行中心继续作为让位几何权威”的部分已废弃 / Superseded。根 `Box` 是唯一手势宿主，显式 DragHandle bounds 只负责起点命中，完整卡片 bounds 负责抓取 anchor 与浮层中心；列表行不启用 placement animation。

拖拽开始且 preview 尚未提交时，从已提交的 `LazyListState.layoutInfo.visibleItemsInfo` 捕获一个参考槽位的 absolute index、中心与槽距，并在 session 中保存移除活动项后的原始候选槽位索引。拖拽期间 insertion resolver 只能使用浮动卡片中心、冻结槽位几何和累计自动滚动位移；当前 preview 的 key、offset、center 或重组世代不得重新进入目标计算。同一卡片中心必须得到同一 absolute insertion slot，与 pointer 事件到达速度、preview 是否完成重测量以及整列瞬态偏移无关。

自动滚动只把 `scrollBy` 返回的实际 consumed delta 累加到 session，并用该位移整体平移冻结槽位；不重新读取滚动后的 preview 行中心。普通 pointer 更新每帧只消费最新快照，但不限制一次可跨越的合法槽位；松手前同步消费尚未进入下一帧的最终快照。首项 stable-key 双阶段视口锚定、按钮隔离和取消恢复 `startDraft` 保持不变。

### 7.8 顶部恢复 pointer 边缘触发（v1.12）

v1.11 中“浮动卡片中心越过列表顶部、约 50% 移出后才允许上滚”的规则已废弃 / Superseded。顶部和底部均以 pointer 进入各自 48dp edge 区作为自动滚动触发，并按 pointer 深入 edge 区的距离线性增加每帧增量；顶部 edge 区起点为零，越过列表顶部后达到最大负增量。卡片视觉中心仍只用于 insertion resolver，不再参与自动滚动触发。

### 7.9 类型顺序让位与释放归位动画（v1.13）

真实拖拽期间，非活动列表行允许使用 `animateItem()` 平滑让位；活动项由独立浮动 overlay 承载，resolver 继续只读取冻结槽位几何，不能读取动画后的布局位置。按钮上下移动路径不启用 placement animation，避免稳定 key 视口锚定再次表现为页面移动。

拖拽结束或取消后，目标列表卡片/标签在真实最终 bounds 可用前保持隐藏，浮动 overlay 从松手位置以无弹跳 spring 归位到目标 bounds；动画完成后才清除 overlay 与隐藏状态。列表目标必须匹配最终 insertion slot，标签目标使用实际 tag bounds；取消时恢复拖拽开始时的顺序与所属区域。该动画只改变渲染时序，不改变 draft、持久化或排序 resolver 契约。

### 7.10 快速释放让位连续性与拖拽缩放提示（v1.14）

v1.13 中 placement animation 只在 `activeDrag != null` 时存在，快速换位并立即松手会在第二项动画尚未推进时移除 `animateItem()`，使新首项直接闪现到最终槽位。当前 release overlay 存续期间，除 release 目标外的列表行必须继续保留 placement animation；归位完成后再统一结束本次拖拽视觉事务。按钮路径仍不启用该动画。

列表卡片与标签的拖拽态提示不再依赖高阴影。浮动 overlay 按抓取锚点轻微放大到 `1.03x`，松手/取消归位期间以无弹跳 spring 恢复到 `1x`；列表卡片只保留普通行的基础 elevation，标签不新增 elevation。缩放只作用于绘制，不改变测量 bounds、抓取锚点或 insertion resolver。

### 7.11 首项相邻让位的独立视觉轨道（v1.15）

**已废弃 / Superseded by v1.16。** v1.14 只修复了快速松手截断 placement animation；按住首项在 0/1 槽之间快速反复跨越时，第二项仍可能闪现。逐帧红灯确认：慢拖会先组合出已挂载 placement modifier 的原槽状态，快速拖拽则可能在动画建立前连续改变 Lazy 行槽位；尝试常驻 `animateItem` 节点不能消除首帧端点，关闭首项视口锚点也无效且会恢复视口移动。对实际行叠加 translation 又会因 Lazy 行已换槽、modifier 仍持有上一目标而产生一帧 `275→339` 坐标错配。

当前拖拽 absolute 首项时，冻结原第二项的真实卡片 bounds。该让位项的实际 Lazy 行保持最终槽位、透明且清除语义，只负责布局和测量；根层以普通列表行样式渲染独立 overlay，用 `Animatable` 从冻结 top 直接动画到当前目标槽 top。快速反向只更新 overlay 的 target，动画从当前值改向，不再依赖 LazyColumn 当前帧布局或 placement modifier 的启动时机。其他列表项继续使用 `animateItem`；首项视口锚定、冻结 insertion resolver 和 release 归位不变。

### 7.12 全列表统一冻结让位视觉轨道（v1.16）

v1.15 按 absolute 首项/原第二项建立专用分支的设计已废弃 / Superseded。拖拽开始时统一遍历当前 draft 中所有已测量的非活动列表项，为每项冻结 `startIndex + startBounds`。这些项一律由同一种根层普通行 overlay 渲染；实际 Lazy 行透明、清除语义并继续负责最终槽位、bounds 上报和测量。每个 overlay 的目标 top 都按自身 `startBounds.top + (targetIndex - startIndex) * slotExtent - consumedScroll` 计算，并用独立可中断 `Animatable` 从当前视觉位置改向。

该机制不检查“首项”“第二项”或任何具体索引身份；列表项是否进入统一轨道只取决于拖拽开始时是否具有真实测量 bounds。未测量/后续进入视口的行继续使用既有 Lazy placement 输出。活动拖拽项与 release 目标仍由拖拽 overlay 承载，按钮路径仍不启用让位动画；冻结 insertion resolver 不读取任何 overlay 坐标。

### 7.13 位移轨道限定为 committed 可见行并裁剪到列表视口（v1.17）

v1.16 中“所有已测量非活动行”的范围已废弃 / Superseded。`onGloballyPositioned` bounds Map 会保留曾进入视口、随后被 LazyColumn 回收的行；滚动往返后开始拖拽时，冻结这些陈旧 root bounds 会生成幽灵 overlay。由于 overlay 位于弹窗根层而非 LazyColumn 内部，它不会自动继承列表裁剪，最终可绘制到分隔线和标签区，并可能与当前坐标快照中的卡片重叠。

当前 session 只冻结拖拽开始帧 committed `visibleItemsInfo` 中真实可见且具有 `contentBounds` 的非活动行。全体位移 overlay 仍使用相同 index 差、slot extent、consumed scroll 和可中断 `Animatable`，但统一放入按 `orderedAreaBounds` 定位、定尺寸并 `clipToBounds()` 的宿主。该修订不引入任何具体条目/index 分支，也不改变 insertion resolver、活动拖拽 overlay、release 归位或按钮即时排序。

### 7.14 自动滚动与让位动画使用正交视觉变换（v1.18）

v1.17 将 `startTop + indexDelta * slotExtent - consumedScroll` 整体作为 `Animatable` target，在不滚动时表现正常，但边缘自动滚动每帧都改变 target，spring 会持续落后于立即移动的 LazyColumn。拖拽开始时未测量、滚动后才进入视口的实际行又继续使用 `animateItem` placement，于是冻结 overlay 与新 Lazy 行形成两套不同步的动画坐标；停止拖拽后才有时间收敛。

当前让位 spring 只动画 scroll-independent 的 `startTop + indexDelta * slotExtent`，累计实际滚动量在 Layout placement 阶段即时减去，使所有冻结 overlay 与列表视口刚性同步。只要 session 已建立至少一条冻结位移轨道，滚动后新进入视口的未冻结行直接使用当前 Lazy 槽位，不再启用第二套 placement animation；仅在没有任何冻结轨道时保留 placement fallback。该修订不改变冻结 insertion resolver、边缘滚动速度、首项锚点、release overlay 或任何具体条目/index 行为。

### 7.15 根层 overlay 成为唯一让位动画权威（v1.19）

v1.18 中“未冻结的新进入视口行直接布局、无冻结轨道时允许 Lazy placement fallback”的双机制边界已废弃 / Superseded。历史证据已经证明 Lazy `animateItem` 在快速释放、快速反向和自动滚动中均可能与根层 overlay 生命周期或坐标不同步，因此 TypeOrder 不再注册任何 placement animation。

拖拽开始时从一个 committed 可见参考槽位取得完整卡片 bounds、absolute index 和固定 slot extent，并解析整个 draft 中所有非活动行（包括视口外行）的 `startIndex + startBounds`。根层 overlay 从 session 开始即拥有全列表轨道；视口外副本由 `orderedAreaBounds` 裁剪宿主隐藏，自动滚动进入视口后继续沿同一 Animatable 轨道出现。实际 Lazy 行只承担最终布局、稳定 key、滚动、测量及 release target 上报。若参考几何不可用，该次拖拽直接显示真实布局且不播放让位动画，不切换到另一动画系统。

### 7.16 按钮换位复用唯一 overlay 动画（v1.20）

v1.13-v1.19 中“按钮换位即时落槽”的规则已废弃 / Superseded。上移/下移按钮现在创建一次 `TypeOrderButtonAnimation`：从当前 committed 参考槽位冻结包含被移动项在内的全 draft 轨道，经 `applyDragState` 提交最终顺序并执行首项视口锚定，然后由同一个 `TypeOrderDisplacementOverlay`/`TypeOrderDisplacementAnimation` 将所有受影响行移动到新 index。每条轨道完成后报告 item，全部 keys 完成才原子清除事务并重新显示真实 Lazy 行。

按钮事务不创建 drag session、活动跟手浮层、跨区形态或自动滚动；它只复用根层让位系统，因此 TypeOrder 仍只有一种换位动画实现。移除、添加标签和恢复默认不属于相邻槽位换位，继续按各自状态操作直接布局。

### 7.17 类型顺序弹窗改用 live Lazy 状态与行内让位（v1.24）

v1.11-v1.20 中“拖拽开始冻结 absolute 槽位、累计 consumed scroll、根层复制全部非活动行并让按钮复用同一 displacement overlay”的技术契约已废弃 / Superseded。长期实测证明该系统同时维护 pointer、冻结几何、滚动位移、根层副本、release 副本、按钮副本和首项锚点，任一修补都会把错位、闪现或越界转移到另一条轨道；它也无法让滚动后新进入视口的真实 Lazy 行自然成为当前目标权威。

当前 `TypeOrderEditorDialog` 提取为 `feature:settings` 内的独立 deep module，并由编辑器根 `Box` 作为列表手柄与下方标签的唯一 pointer 生命周期所有者。列表只允许显式 DragHandle 起拖，标签整块直接起拖；形态继续以真实分割线为边界。拖拽期间 `draft` 保持已提交弹窗草稿，`startOrder` 作为稳定 Lazy keyed 顺序，`previewOrder` 只负责视觉目标与最终结果；取消返回 `startOrder`，正常结束在归位完成后只提交一次 final draft，持久化仍仅由“保存”触发。

插入目标只读取当前 `LazyListState.layoutInfo.visibleItemsInfo`。活动项不参与候选；候选使用当前真实 Lazy 槽位中心和移除活动项后的 `baseIndex`，浮动卡片中心越过哪个真实候选就得到哪个 insertion。列表来源留在上方时源行保持真实高度但透明，目标计算不得把后续真实槽位人为上移一格；移到下方时源行折叠为零高。标签进入上方时只在 Lazy 末尾增加一个固定透明测量占位，以提供真实卡片高度和新增滚动范围。

非活动行不再复制到根层。每个真实 Lazy item 在自身节点内使用一个可中断 `Animatable<Float>` 和 `graphicsLayer.translationY`，目标为 preview index 与当前布局 index 的槽位差；滚动、裁剪、节点回收和新行进入视口继续由真实 LazyColumn 负责。活动项仍由根层唯一 overlay 跟手及归位，但 overlay host 必须使用 `matchParentSize()` 覆盖既有根容器，不能用 `fillMaxSize()` 参与父测量并在拖拽开始时撑高、重心移动整个弹窗。

交互阶段显式分为 Idle、Dragging、Settling 与 ButtonMoving。Settling 等待当前可见受影响行及活动 overlay 完成后再原子提交/回滚，不使用固定延迟；单项列表可使用当前活动 Lazy 槽位作为归位目标。按钮上移/下移复用同一真实行 translation，完成后经首项 `requestScrollToItem` + post-commit `scrollToItem` 提交。外部 `initialOrder` 只在其值真实变化且当前事务空闲时同步，交互完成本身不得用未变化的旧输入覆盖本地 draft。

边缘滚动继续保留既有 48.dp 触发区与 4.dp/帧最大增量。每次实际 `scrollBy` 后重新读取当前 live layout 解析 insertion；离开 edge、跨到标签区、松手、取消或到达边界后停止。未引入新的超时、重试、条数上限、截断、降级或隐藏 fallback。

### 7.18 归位 overlay 使用真实物理槽与 Lazy viewport 原点（v1.25）

v1.24 的 insertion resolver 与 release target 虽都读取 live Lazy geometry，但两者不能共用同一 index-space 外推。insertion 比较的是移除 active item 后的 `baseIndex` 与当前真实候选中心；release 则必须把 active overlay 落到提交后真实卡片的物理槽。列表源在上方仍以 `startOrder` 占全高槽位，若 release 从后续真实行中心出发却继续按其 `baseIndex` 外推，会再次跨过 source slot：向下相邻移动实测多落一槽。release target 现在优先从 active source 当前物理槽按 `(insertionIndex - originIndex) * slotExtent` 推导；source 离开视口时，参考行先把 `baseIndex` 映射为是否包含全高 source 的 physical slot，再外推 target。该修正只用于归位，不反馈 insertion resolver。

`LazyListItemInfo.offset` 使用 Lazy viewport 坐标，转为 root 坐标时还必须减去 `layoutInfo.viewportStartOffset`。当前列表存在 4px before-content padding，旧 release center 因漏掉该原点修正而统一比真实卡片中心高 4px。修复不是硬编码 4px：使用实时 `-viewportStartOffset`，内容 padding 或滚动状态变化时仍保持同一坐标契约。

生产 Compose 红灯逐帧记录 overlay 消失前最后 `boundsInRoot` 并与提交后真实行比较：修复前向下相邻移动偏低 60px，向上偏高 4px；修复后向下、向上与原位 release 的两个 Rect 零容差完全相等。未改变 preview、edge scroll、真实行 translation、首项锚点、Settling gate、保存语义或动画规格，也未新增固定延迟、方向分支或固定像素补偿。

### 8. 部分失败（Q9）

某服务器扇出失败 → 该分区**显式降级展示**，`PartitionStatus.Degraded(reason)` 区分
**网络失败 / 状态码错误 / 服务端异常**（对应 AGENTS.md「区分用户取消 / 网络失败 / 状态码错误 / 服务端异常」）；
**不加新超时、不静默吞错**。

### 8.1 逐服务器渐进加载与重试（v1.21）

v1.0-v1.20 的实现虽然定义了每分区 `Loading / Success / Degraded`，但列表型聚合仍由
`async + awaitAll()` 等待全部服务器后一次性返回，详情判同也把单服务器失败与明确未命中都压成“没有卡片”。
当前有效增量修订为：

- 聚合搜索、收藏、历史以及详情判同均先按 `ServerRepository` 持久化顺序建立全部服务器骨架，再按服务器请求完成顺序逐分区提交；快服务器不得等待慢服务器。
- 列表型聚合与详情判同共用 `ServerPartitioned<T>` 快照。详情判同中 `Success + one MediaMatch` 表示命中，`Success + empty` 表示请求成功且明确未匹配，`Degraded` 表示确定性错误或自动重试耗尽。
- 详情当前服务器继续包含在 rail 中并立即 Success；其他参与服务器初始为 Loading。明确未匹配的卡片保留并移动到 rail 末尾，多个未匹配卡片仍按原服务器顺序排列。
- 单服务器 `DomainError.ExternalFailure` 使用既有 `RetrySpec` 做 UI 内容级退避，等待期间保持该分区/卡片 Loading；`NotFound / Unauthorized / Unsupported / Validation` 不自动重试。预算耗尽后显式展示 Degraded 和单服务器手动重试，不永久 Loading、不伪造空结果。
- query、收藏 tab、详情媒体或整页刷新变化必须使用 Job + generation 的 latest-wins；旧请求即使忽略取消并稍后完成，也不得覆盖新意图。
- force refresh 保留旧 items，并按服务器完成顺序渐进替换；失败耗尽时允许旧 items 与 Degraded 同时存在，避免把刷新失败伪装为正常空数据。
- 详情匹配成功卡可先展示服务器、Primary 海报和匹配状态；既有跨服务器单集质量选择、排名与纯展示边界不变。
- 跨服 Primary 海报使用既有 `ImageTransitionPolicy.PendingWhenVisible` / `ImageTransitionSpec`：异步 pending 完成播放统一过渡，同步内存命中直接显示。

本增量不新增固定超时、服务器条数上限、并发上限或后台轮询。

### 8.2 详情卡片状态分组与过渡（v1.22）

v1.21 只规定明确未匹配卡后置，Loading 与 Degraded 仍可能夹在成功匹配卡之间；v1.6/v1.21 的优选星视觉也被本增量取代。当前有效详情 rail 呈现为：

- 成功匹配卡在前；所有非匹配状态按 `Loading → Degraded → NotFound（Success + empty）` 分组后置。每组内部保持 `ServerRepository` 持久化顺序，不按服务器名、完成时间或错误类型二次排序。
- 分区仍只在 `Success + non-empty` 时参与 episode evaluation；Degraded 即使刷新时保留旧 items，也不能伪装成成功匹配卡。
- 卡片使用稳定 server id key。状态跨组时使用既有 Lazy item placement animation 平滑换位；同一服务器卡片在固定尺寸内以详情页既有 fade in/out 过渡 Loading / Match / Degraded / NotFound，不改变 rail 测量尺寸。
- Loading 状态保留服务器名作为上部身份信息，加载圈和本地化提示直接显示在其下方剩余区域的中部，不放入 pill 或额外状态容器。
- 自动优选右上角主题圆标由星改为大拇指；当前服务器勾、推荐理由、赢家判定和纯展示边界不变。当前服务器同时胜出时仍并排显示勾与优选标识。

本增量只调整 `feature:details` 的状态投影和 Compose 呈现，不修改聚合请求、RetrySpec、自动优选算法、播放目标、选轨、active server 或导航契约，也不新增动画时长常量。

### 8.3 缺集状态、终态统一布局与显式手动重试（v1.23）

v1.22 的 `Match → Loading → Degraded → NotFound` 只读取 partition 状态，已匹配 series 在当前目标集缺集或单集评估失败时仍留在 Match 卡片中；v1.21 的手动重试入口也只在 Degraded 暴露。当前有效增量为：

- 详情卡片展示状态同时读取 partition 与 episode evaluation，完整稳定顺序改为 `Match → Loading → Missing → Degraded → NotFound`；同组继续保持服务器持久化顺序。
- 其他服务器的单集 evaluation `Checking` 投影为 Loading；`Unavailable(MissingEpisode)` 投影为 Missing；其他 `Unavailable` 与 evaluation `Failed` 投影为 Degraded；当前服务器 partition 成功命中时保持 Match。
- Missing 文案改为“缺少该集”；`Success + empty` 的 NotFound 文案改为“服务器未收录该剧”。简中与英文继续通过 `AppDisplayLanguage` 唯一分支提供。
- Missing、Degraded、NotFound 使用同一固定卡片骨架：上部服务器身份、状态类型图标、统一位置的提示文本、底部重试图标按钮。Loading 继续只显示加载圈与提示，不显示错误图标或手动重试。
- 三类终态的底部按钮都复用既有单服务器手动重试入口。NotFound 与 Missing 仍不获得自动重试资格；点击后仅目标 partition 进入 Loading，并沿用 generation + partition token latest-wins。Loading 暂时移除目标 success match，成功返回后重新加入，因此当前集 evaluation 会按既有 match-ref 变化规则重跑。
- 匹配卡媒体信息在分辨率、视频、音频之外增加真实帧率行；`frameRate == null` 时整行省略，整数去 `.0`、非整数保留原值，不四舍五入、不伪造默认值。

本增量只调整 `feature:details` 展示投影、Compose 呈现及既有手动重试入口的可达性；不修改 domain 类型、data 判同/评估算法、自动 RetrySpec 资格或预算、推荐、播放、选轨、active server 与导航，也不新增限制参数。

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

判同**不加缓存、不加条数 / 超时上限**。v1.21 经用户明确授权复用既有 `RetrySpec` 的连续失败预算，
其触发条件仅为单服务器 `ExternalFailure`，目的为覆盖用户正在浏览时的瞬时网络/服务端故障；正常首次成功路径不变，
达到预算后显式 Degraded + 手动重试。Emby safe GET transport 自身已有三次总尝试（2s/4s），UI 内容级预算会在持续
瞬时故障时叠加多轮 transport 尝试；该影响必须在 fix report、代码注释与最终总结中保持可观测。未来若新增另一套
缓存、上限或退避参数，仍须先走 ADR 记录触发条件、目的、影响与可配置性。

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
| 2026-07-18 | v1.26 | 合并并行开发的聚合渐进加载 / 详情状态体验与 TypeOrder / UI quickfix 修订；保留聚合线 v1.21-v1.23，并将并行 TypeOrder v1.21-v1.22 顺延为 v1.24-v1.25。 | 两条分支从同一 ADR v1.20 基线独立追加修订，合并时出现版本号碰撞；本次只统一编号并完整保留两边决策，不改变功能语义。 |
| 2026-07-18 | v1.25 | TypeOrder release target 改用 startOrder 物理槽映射并应用实时 `-viewportStartOffset` root 修正；新增向下、向上、原位归位末端与最终真实行 bounds 零容差回归。 | 用户实测 finalIndex ≥ originIndex 时归位严重偏离、向上时仍有细微跳动；生产红灯定位为 baseIndex 重复跨 source slot 与 Lazy viewport 原点缺失两项叠加。 |
| 2026-07-17 | v1.24 | 将 TypeOrder 重构为单一根手势、稳定 startOrder、当前真实 Lazy 可见槽位解析、真实行内 translation 与显式 settle/button 事务；删除冻结槽位、scroll displacement 和根层全列表副本动画。 | 用户要求参考服务器管理的真实 Lazy 自动滚动经验重构跨区弹窗；新生产测试发现旧/首版 overlay 会参与父测量并整体移动弹窗，且旧 `initialOrder` 同步可回滚已完成草稿。当前方案直接移除这些反馈环与双重几何权威。 |
| 2026-07-17 | v1.23 | 新增 Missing 独立组并形成 Match → Loading → Missing → Degraded → NotFound；Missing/Degraded/NotFound 统一图标、提示与底部手动重试；更新缺集/未收录文案并增加真实帧率行。 | 用户明确缺集属于 !Match 且位于 Degraded 前，并要求所有 !Match 终态统一布局、均提供底部重试图标按钮；本增量不改变自动重试资格与预算。 |
| 2026-07-17 | v1.22 | 详情跨服卡片改为 Match → Loading → Degraded → NotFound 稳定分组；状态内容 crossfade、跨组 placement animation；Loading 提示移至卡片中下部；优选星改为大拇指。 | 用户要求除匹配外的状态按类型后置，并让服务器信息完成、重试和跨组换位具备过渡，同时调整检测提示布局与优选图标；该变更只影响详情 UI 投影与呈现。 |
| 2026-07-17 | v1.21 | 聚合搜索/收藏/历史与详情判同改为逐服务器渐进分区；单服务器 ExternalFailure 复用既有 RetrySpec 自动退避，耗尽后显式错误和手动重试；详情未匹配卡保留并移至 rail 末尾，跨服海报使用 pending-visible 过渡。 | 用户明确要求快服务器不等待慢服务器、详情自动搜索立即展示全部参与卡片，并确认失败期间保持 Loading 自动退避、明确未找到移至末尾；现有 `awaitAll` 与最佳努力吞错无法表达该体验。 |
| 2026-07-16 | v1.20 | 上移/下移按钮换位接入唯一根层 displacement overlay 事务，全部轨道完成后再显示最终真实行。 | 用户明确要求按钮换位也具有换位动画；不得恢复已删除的 Lazy placement，因此复用 v1.19 的单一动画权威。 |
| 2026-07-16 | v1.19 | 删除 TypeOrder 的全部 Lazy placement 动画与回退；从单个 committed 可见参考槽位推导全 draft 非活动行轨道，使根层 overlay 成为唯一让位动画权威。 | 用户明确要求合并两套动画且只保留一种；历史回归已证明 Lazy placement 与 overlay 在快速释放、反向和滚动场景存在结构性冲突。 |
| 2026-07-16 | v1.18 | 将自动滚动量从让位 spring target 中拆出并在 placement 阶段即时应用；存在冻结轨道时关闭新进入视口行的第二套 Lazy placement 动画。 | 实机发现非滚动换位正常，但边缘滚动后其他卡片持续错位到松手。保持按下的 Compose 红灯证明 overlay 与滚动后新 Lazy 行处于不同槽位相位。 |
| 2026-07-16 | v1.17 | 将统一位移轨道限定为拖拽开始帧 committed 可见行，并把位移 overlay 放入有序列表视口裁剪宿主。 | 实机发现 v1.16 会冻结 LazyColumn 离屏行的陈旧 bounds，根层 overlay 因脱离列表裁剪而越界显示并与当前行重叠。滚动往返 Compose 红灯稳定复现。 |
| 2026-07-16 | v1.16 | 将 v1.15 的首项/第二项专用让位 overlay 重构为全列表统一机制：冻结所有已测量非活动行的 startIndex/bounds，每项以同一根层 Animatable 轨道移动。 | 用户明确禁止针对某一个列表项做任何特殊设定；统一机制消除索引身份分支，同时保留快速反向连续性。 |
| 2026-07-16 | v1.15 | 为首项拖拽时的原第二项增加根层独立让位 overlay，以冻结 bounds 和可中断 Animatable 驱动 0/1 槽快速反向；实际行透明并清除语义。 | 用户确认快速松手已解决，但按住首项快速来回跨越第二项时仍闪现。逐帧红灯与探针证明问题来自 Lazy 实际行换槽和动画视觉状态不同步，而非 release 或视口锚点。 |
| 2026-07-16 | v1.14 | release 阶段继续保留非目标行的 placement animation，修复首项快速换位时第二项闪现；拖拽浮层由高阴影改为按抓取锚点轻微放大并在归位时恢复。 | 用户实测发现慢拖正常、快速首项换位时第二项闪现，并要求列表卡片/标签统一以略微放大表达拖拽态。逐帧红灯确认快速释放会移除 `animateItem()` 并截断动画。 |
| 2026-07-16 | v1.13 | 新增类型顺序拖拽让位动画，以及列表卡片/标签释放或取消后的 spring 归位动画；按钮换位继续保持即时落槽。 | 用户确认排序功能已满足需求，追加让位与归位动效；动画限定在渲染层，避免重新引入首项视口移动与快拖让位问题。 |
| 2026-07-16 | v1.12 | 移除顶部“卡片中心越界约 50% 后才上滚”的非对称规则，恢复顶部与底部均由 pointer 进入 edge 区渐进触发；卡片中心继续只用于插入槽位计算。 | 用户真实复测确认冻结槽位让位已基本稳定，但顶部 50% 越界规则产生不符合预期的滚动手感，明确要求去除。 |
| 2026-07-16 | v1.11 | 重构类型顺序卡片让位为拖拽开始时冻结 absolute 槽位坐标系；运行中只按卡片中心、冻结槽位和实际自动滚动位移解析目标，停用 preview `visibleItemsInfo` 反馈与 placement animation，并保留根手势、首项锚点、快速松手和边缘滚动契约。 | 用户持续复测确认动态 preview 几何在快拖时仍会让第二、第三项同时让位；纯几何红灯证明同一 pointer 仅因 LazyColumn 整列瞬态偏移就会从 insertion 1 漂移到 2。 |
| 2026-07-15 | v1.10 | 将类型顺序弹窗拖拽视觉重构为独立浮动项，保持抓取锚点跟随指针，并在列表项/标签形态之间实时切换；底层节点仅作为透明手势占位。 | 用户反馈跨区后拖拽视觉脱离鼠标，允许重构列表拖拽/展示代码以满足跟手目标。 |
| 2026-07-15 | v1.9 | 统一类型顺序弹窗的列表项/拖拽手柄/标签手势，按指针 y 位置实时跨区切换与重排；移除旧手柄竞争路径并保留列表动画让位。 | 用户要求拖拽过程中即依据位置变化标签/列表项；Desktop 复验发现旧手柄路径未触发跨行实时重排。 |
| 2026-07-15 | v1.8 | 修订 HDR/音频类型顺序弹窗为按下即拖与跨区即时临时显示；列表项支持拖出恢复标签，详细行标签垂直居中。 | 用户 Desktop 实测反馈 v1.7 的长按门槛、拖动中显示滞后和行内标签未居中；不改变算法、保存门或持久化格式。 |
| 2026-07-15 | v1.7 | 分辨率展示/比较统一为短边逐行 `p` 数字；修复 `dolbyvision` 与双 range 字段 HDR 识别；固定内部音频编码细分为无损 + 三档有损；Detailed 增加 HDR/音频完整自定义子顺序及编辑弹窗。 | 用户实测 HDR 优先时 Dolby Vision 仍可能败给 SDR，并要求更细的固定音频等级与可编辑服务器间类型顺序；属于既有 Stage 8 中变更的增量，不改变两阶段边界。 |
| 2026-07-15 | v1.6 | 将跨服单集评估修订为固定服务器内部版本选择 + 可配置服务器间排名；当前服务器复用已有全部 source 参评；新增基础/详细策略、“聚合与优选”设置子页、自动优选独立开关和本地重排契约。v1.2 的当前服务器排除与旧比较顺序标记为 Superseded。 | 用户明确每服务器可能有多个版本并要求先内部选优再跨服比较；详细顺序仅控制服务器间排名，音轨层级与内部质量顺序固定，视频编码不参与；属于 Stage 8 中变更。 |
| 2026-07-12 | v1.5 | 实机复验修复：增强状态胶囊容器/轮廓与数量间距；修正最近观看 ItemFields 和 resumable 过滤；自定义 Logo 使用 Full 原图解码。 | 用户确认 v1.4 三项呈现仍未达标；红灯测试定位协议参数与图片解码策略根因，胶囊通过组件结构修正。 |
| 2026-07-12 | v1.4 | 增补服务器管理卡片内容层级：名称+类型为一体标题，用户名移入内容第一行并可同行显示上次观看整天数；用户名/上次观看各自独立按服务器保存；Grid 胶囊倒数第二行、数量最后一行。 | 用户继续审阅服务器管理网格并明确行序、间距与独立隐私开关；属于既有卡片展示契约的小范围增量。 |
| 2026-07-12 | v1.2 | 在 §7 后增补选中单集级跨服质量对照：按季号+集号定位其他服务器同集，展示本次连接/播放解析状态与媒体质量，并以可用性 → delivery → 分辨率 → 码率 → 持久化顺序产生唯一「自动优选」展示标记；明确当前服务器不参评、检测耗时不展示、播放与导航链路完全不变。 | 用户审阅并确认服务器管理与聚合详情全部决策；原 ADR 仅定义 series 级判同与海报卡，需补充 episode 级展示契约和纯展示边界。 |
| 2026-07-09 | v1.1 | 回填 §7 弱键判定规则标定结果：由「模糊打分 + 判定门限」改为**确定性判等**（类型相同 + 归一化标题相等 + 年份兼容），年份容差标定为 0（严格相等，缺失豁免），无任何魔法阈值数值；同步更新 Consequences「弱键阈值待标定」一项。 | 兑现 ADR 原文「弱键阈值实现期标定并回填本 ADR」承诺；实现见 `RealFindSameMediaAcrossServersUseCase.kt`，规则符合 AGENTS.md「禁止无依据的硬编码阈值」。 |
