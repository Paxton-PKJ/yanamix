# Stage 8 Fix Report：推荐区 Hero 两段速翻页与背景优先预加载全量重构

关联：Stage Plan v1.224、`docs/stages/stage-8-ui-navigation-history.md` v1.224；沿用 ADR-0031（§4.3 主导页取色）、ADR-0035（过滤重定位）、ADR-0036 v1.4（`latest()` 数据源）既有契约，均不废弃。

## Problem

用户要求对媒体库顶部推荐区 Hero（`RecommendationPager` 及其子组件）做全量重构，落实十节规格。原实现（含分支上在途的半成品）存在：

- 翻页是「整页平移 / 交叉淡出 / 硬切」，不满足规格 §五「两段速」（图片与遮罩两种速度、缝不钉在几何中线）。
- 图片加载与预热逻辑分散在 `RecommendationPageImagePreloader` / `recommendationNextImageLoadIndex` / `recommendationDiskProbeIndexes` / `recommendationNetworkPreloadIndex` 等多个入口，未按「背景优先」统一排序，也无并发窗口约束（§三/§九）。
- 左下内容（Logo/标题、信息行、简介）随整页平移，无跟随揭示边界的错峰滑入/滑出（§六）；信息行顺序为「评分在前」，与规格 §六「年份 · 类型 · 类别 · 分级 · 评分」不符。
- 翻页/拖拽/吸附/列表刷新的竞态由多个 offset 状态拼接，存在动画堆叠与最终态不确定风险（§八）。

## Root Cause

原 pager 用「按位移 offset 直接摆放当前/上一/下一页」的位置模型，动画语义与资源调度耦合在渲染节点里，无法表达「两层背景共存 + 遮罩独立于图片推进」的两段速，也难以对竞态给出单一可证明的最终态。

## Decision

把渲染与动画重写为**「舞台 / 角色」纯函数状态机**（实现于 `LibraryScreen.kt`，全部动画量由按进度 `p∈[0,1]` 的纯函数计算，可单测）：

- **舞台**：静止 `Rest(index)` 只渲染当前页；过渡 `Transition(from,to,direction,progress)` 叠放**离场页 Outgoing**（下层）与**入场页 Incoming**（上层）。`recommendationStagePlacements` / `recommendationDominantIndex` 派生落位与取色主导页。
- **两段速（§五）**：背景图按 `recommendationImageShiftFraction(p)=p²(3−2p)`（smoothstep，图片慢）做**单侧视差**平移；入场页背景由 `recommendationRevealFraction(p)=1−(1−p)^2.2`（k=2.2>1，遮罩快）推进的裁剪边界从来向缘扫过。数学不变量 `reveal(p) ≥ imageShift(p)`（端点相等、内部严格领先）由单测在 0..1 全程校验，保证缝始终领先图片、不钉在几何中线。单侧视差使背景露边恒落在「被裁掉」或「被入场层覆盖」区域，无穿帮。
- **左下三层内容（§六）**：不被背景裁剪（避免切字），由 `recommendationContentTranslationPx` / `recommendationContentAlpha` 按错峰延迟 `[0, 0.08, 0.16]` 跟随揭示边界滑入 + 交叉淡入淡出，旧层反向滑出。信息行 `recommendationMetaLine` 顺序改为**年份 · 类型 · 类别 · 分级 · 评分**，缺失字段不加入、`joinToString("  ·  ")` 天然无空段/双分隔符。
- **资源加载背景优先（§三）**：可见页（当前页 + 过渡入场页）走渲染路径直接加载；离屏页由 `RecommendationBackgroundFirstPreloader` 按 `recommendationPreloadQueue` 生成的 `[当前bg,当前logo,下页bg,下页logo,其余bg…,其余logo…]` 队列，经 `RecommendationSlotWarmer` 先 `CacheOnlyProbe` 探磁盘（命中零网络复用）、未命中转 `Standard` 网络加载并复用既有 `FailedImageRegistry` 重试/退避。
- **竞态（§八）**：唯一 `Animatable` 进度 + 单驱动协程串行消费按钮 `pendingDelta`（同一时刻至多一个过渡）；拖动按下即 `animProgress.stop()` 打断按钮动画并接管，松手按剩余行程吸附/回弹；每次提交经 `Snapshot.withMutableSnapshot` + `animTransition` 归属校验，避免旧过渡误提交；`items` 过滤重组后用 `currentMediaId` 重定位并重置在途过渡（ADR-0035）。
- **取色**：沿用 ADR-0031 §4.3，过渡过半即认定目标页主导，`onCurrentPagePrimaryLoaded` 对主导页触发并覆盖「先加载后主导」时序。

## Added Limit

本次仅引入**两处**有边界的行为，均按 AGENTS.md 在代码注释、本报告和最终总结中说明其依据、触发条件、影响范围与可调性；二者都不改变正常成功路径、不静默截断合法内容、不把长输出判失败。

1. **离屏预热并发窗口 `RecommendationPreloadConcurrency = 3`**（`LibraryScreen.kt`，`recommendationPreloadActiveSlots` 消费）。
   - 依据：规格 §三 明确要求「合理并发上限」、§九 要求「避免把全部背景一次性放进 DOM」。
   - 触发条件：离屏「未终态」槽位数 > 3 时，只取优先级队列前 3 个进入活跃预热，其余等已激活槽位成功或彻底失败（标终态）后顺延。
   - 影响范围：**仅约束离屏页的离屏预热调度顺序**；当前页与过渡入场页由可见渲染路径直接加载，不受此窗口限制，正常显示路径不变。
   - 可观测/可调：每个活跃槽位经 `AsyncMediaImage` 的 `Standard` 路径自带 `FailedImageRegistry` 计数/退避；窗口值为单一具名常量，后续可直接调整或提为配置项。

2. **吸附时长退化保护 `coerceAtLeast(1)`**（`recommendationSettleDurationMillis`）。
   - 依据：`tween` 的 `durationMillis` 必须为正整数；松手位置极其接近目标/起点时按剩余行程等比缩放会得到 0ms。
   - 触发条件：仅当剩余行程 `remaining≈0`（如 `magnitude=1` 且 complete、或 `magnitude=0` 且回弹）时退化为 1ms（≈即时）。
   - 影响范围：属**退化输入保护**，非产品限制；不改变正常吸附（remaining>0 时按 `fullDuration×remaining` 线性缩放）。
   - 可观测/可调：函数为纯函数，单测覆盖退化输入返回 1。

未新增任何固定超时、文本长度截断、条数/分页上限、重试次数上限或静默 fallback；动画时长常量 `RecommendationTransitionDurationMillis=420` 等均为纯 UI 呈现参数（沿用旧「减缓滑动」定性），不作为功能限制。

## Implementation

- `LibraryScreen.kt`：
  - 新增常量/枚举/数据类：`RecommendationTransitionDurationMillis` / `RecommendationRevealExponent` / `RecommendationImageParallaxFraction` / `RecommendationContentEnterTravel` / `RecommendationContentStaggerDelays` / `RecommendationDragCommitFraction` / `RecommendationPreloadConcurrency`；`RecommendationStageRole` / `RecommendationPreloadImageRole` / `RecommendationPreloadSlot` / `RecommendationStage(Rest/Transition)` / `RecommendationStagePlacement` / `RecommendationRevealBounds`。
  - 重写 `RecommendationPager`：舞台派生、单驱动协程、拖拽/吸附、可见资源就绪门控、按 `key(media.ref)` 渲染 `placements`、挂载 `RecommendationBackgroundFirstPreloader`、悬停箭头与 `PagerIndicator`。
  - 新增 `RecommendationStageLayer` / `RecommendationPageBackground` / `RecommendationBackdropImage` / `RecommendationPageContent` / `RecommendationContentRow` / `RecommendationLogoOrText` / `RecommendationBackgroundFirstPreloader` / `RecommendationSlotWarmer`。
  - 新增 14 个纯函数：`recommendationSlotUrl` / `recommendationPreloadQueue` / `recommendationPreloadActiveSlots` / `recommendationStagePlacements` / `recommendationDominantIndex` / `recommendationImageShiftFraction` / `recommendationRevealFraction` / `recommendationContentRevealFraction` / `recommendationImageTranslationPx` / `recommendationIncomingRevealBounds` / `recommendationContentTranslationPx` / `recommendationContentAlpha` / `recommendationSettleDurationMillis` / `recommendationMetaLine`；保留 `recommendationVisibleResourcesReady`、`Int.floorMod`。
  - 删除旧 `RecommendationPage` / `RecommendationPageLayer` / `RecommendationPageImagePreloader` 及旧位置模型纯函数（`RecommendationPagerPosition` 系列、`recommendationNextImageLoadIndex`、`recommendationDiskProbeIndexes`、`recommendationNetworkPreloadIndex` 等）。
- 数据源（Suggestions 优先、空回退 Latest、仅 Movie/Series、按 Id 去重、按 mediaTypes 客户端收敛）由 ADR-0036 v1.4 已在数据层落地，本次未改动。
- 未新增用户可见硬编码文案：信息行经 `AppLanguageSettings.lockedDisplayLanguage` 的 `AppDisplayLanguage` 分支（`recommendationMetaLine(media, language)`），保留 i18n 唯一入口；箭头 `contentDescription` 沿用既有文案未改。

## Validation

- `LibraryRecommendationPagerDragTest` 重写（`commonTest`），覆盖全部新纯函数：
  - 舞台落位（Rest 单页 / Transition 离场下入场上 / 进度 coerce / 同索引降级）与主导页（Rest / 过渡过半切换）。
  - 两段速核心：`imageShift`/`reveal` 端点与中段值，及 **0..1 全程 `reveal(p) ≥ imageShift(p)`（内部严格）+ 两者单调不减**不变量。
  - 内容错峰揭示（延迟前保持 0、延迟后重标定、progress=1 全入场、后层剩余偏移 ≥ 前层、越界层沿用末层延迟）。
  - 视差位移（未测量/当前页为 0、入场从来向侧收敛、离场反向漂移）、揭示裁剪边界（双向扫过）、内容位移/透明交叉淡入淡出。
  - 吸附时长等比缩放 + 退化输入 `≥1`。
  - 背景优先预热队列（空列表、近端交替 + 远端先全 bg 后全 logo、按 currentIndex 环绕）与并发窗口（跳过已渲染页/已终态槽位、cap 到 3、concurrency=0 空）。
  - 可见资源就绪门控、信息行顺序与缺字段无多余分隔符、类型本地化标签。
- Gradle 经 Windows `gradlew.bat` + Android Studio JBR（`C:\Program Files\Android\Android Studio\jbr`）执行：`:shared:feature:library:desktopTest`、`:shared:feature:library:compileKotlinDesktop`、`:shared:feature:library:compileAndroidMain`，`GRADLE_EXIT=0` 全绿。
  - `LibraryRecommendationPagerDragTest` 28/28 通过（0 failures/errors/skipped）；同模块 `LibraryMediaCardSubtitleTest` 6/6、`LibraryStateHolderTest` 10/10、`LibraryWholePageWarmPlannerTest` 8/8 均未受影响。
  - 首轮编译暴露：`RecommendationImageParallaxFraction` / `RecommendationPreloadConcurrency` 原为 `private`（文件私有），`commonTest` 无法访问。按「测试即契约」将两常量放宽为 `internal`（与其余被测符号一致），仅可见性调整、不改变取值与行为；已在源码注释标注放宽原因。
- 运行时视觉/竞态（动画手感、视差与遮罩速度差观感、预热时序、快速连点/自动轮播 vs 手动等）需真机 / 桌面 `run` 复验，已记入 `docs/stage-follow-ups.md` Stage 8。

## Follow-up Fix (2026-07-19)：入场层不透明占位底（修复翻页"上一页残留 + 右侧纯深色 + 闪现铺满"）

### 现象

亮色模式下翻页时：指示器与左下角信息已到位，但**上一页仍占据大部分页面**、**下一页纯深色图片在右侧只露一点**、随后**直接闪现铺满整个推荐区**。用户无法判断该深色是图片本身还是深色占位。

### 根因（对原 Decision「无穿帮」前提的修正）

原 Decision 称「单侧视差使背景露边恒落在『被裁掉』或『被入场层覆盖』区域，无穿帮」。该结论**隐含假设入场层不透明**，但 `RecommendationPageBackground` 的根 `Box` 原本只有 `fillMaxSize()`、**无不透明底色**，假设并未被代码保证：

- 入场层在 `loadImages=false` 的帧窗口（拖拽 `LaunchedEffect(incomingIndex)` 触发前的首帧）、或图片成功后 `PendingWhenVisible` 的 alpha 0→1 淡入段，**层是半透明/透明的** → 透出下层旧页（"上一页仍占据大部分"）。
- 离场页视差左移在右侧露出的缝，被半透明入场层放过 → 露出翻页容器 `Color.Black.copy(alpha = 0.85f)`（亮色模式下即用户看到的"纯深色"）。
- 图片真正解码后 alpha 0→1 淡入（冷缓存）或内存命中瞬现（`AsyncMediaImage` 的 `cached` 快路径无淡入）铺满 → "闪现铺满"。

### 修复

给 `RecommendationPageBackground` 的根 `Box` 加不透明 `MaterialTheme.colorScheme.surfaceVariant` 底（与 `AsyncMediaImage` 内部 `ImagePlaceholder` 同色），使每页恒有不透明占位面：

- 入场层始终不透明 → 不透出旧页、不露容器黑缝 → "上一页仍占大部分"与"右侧纯深色"消除。
- 亮色模式下占位为浅 `surfaceVariant` → 直接回答用户"浅色占位"的疑问（占位与图片由此可区分：浅灰即占位、深色即图片内容）。
- 图片淡入/瞬现在稳定 `surfaceVariant` 底上发生，而非在旧页或容器黑上 → "闪现"变为色连续的柔和淡入。
- 使 `reveal(p) ≥ imageShift(p) ⇒ 无穿帮` 不变量在入场层图片未就绪时也真正成立。

未新增超时/截断/重试上限/静默 fallback；`surfaceVariant` 为既有主题色只读引用，非新限制。未改 `RecommendationTransitionDurationMillis` 等呈现参数，揭示速度不变（"上一页缓慢退场"仍属 §五 两段速设计，非 bug）。

### 验证

- 代码改动为 `RecommendationPageBackground` 根 `Box` 单点：`Modifier.fillMaxSize()` → `Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant)` + 说明注释。
- 纯函数与不变量未变，`LibraryRecommendationPagerDragTest` 28/28 仍应通过（待重建确认）。
- 运行时观感（亮色模式下翻页无深色闪现、占位为浅色）需真机 / 桌面 `run` 复验，并入 `docs/stage-follow-ups.md` Stage 8 既有"运行时视觉"项。

## Follow-up Feature (2026-07-19→2026-07-20 修订)：推荐改为本地推算 + 随机精选，屏蔽不重算

### 需求

用户要求重构推荐列表生成（详见 Stage Change Proposal `docs/stages/changes/stage-8-recommendation-local-synthesis-from-watch-history.md`）：

1. **无继续观看记录** → 从本地未屏蔽媒体库分类中**伪随机精选**填满 10。
2. **存在继续观看记录**（不含被本地屏蔽内容）→ **完全由继续观看记录推算**推荐：从继续观看所属媒体库分类中、命中在看 `genres`/`tags`/题材的候选按亲和度排序优先，不足回退到同库其他条目 / 其他可见分区继续按亲和度排序补齐填满 10；**不再使用端点 `latest()` 的结果**。
3. 两种模式均填满 10；推荐内容**不得包含被屏蔽媒体库的内容**。
4. 已加载完成后被屏蔽的媒体库推荐页**立即从推荐列表消失**（就地剔除，**不重新生成整张推荐列表**），只在**下次加载该媒体库时**才生成新列表。

### Decision（本地推算定稿池 + 过滤剔除，不再调用端点；中变更）

> 变更（2026-07-20）：原「端点 `latest()` 打底 + 本地合成补齐（2026-07-19 修订）」方案**整体废弃**——用户明确不再使用 `latest` 端点。推荐改为**完全本地推算**：有继续观看时由继续观看推算、无继续观看时伪随机精选，均在「真加载」时一次性定稿为 `recommendationDraft`。ADR-0036 → Superseded，ADR-0035 v1.2 补述推荐侧改为「定稿池 + 过滤剔除」。

`LibraryStateHolder` 重写推荐链路（纯本地、无网络）：

- **移除** `allLatest` 字段与 `load()` 中的 `mediaRepo.latest(...)` 调用；`LibraryStateHolder` 不再依赖 `MediaRepository.latest()`（`MediaDatasource.latest()` / `EmbyDatasource.latest()` 数据源能力本身保留，其他模块若用不受影响）。
- 新增定稿池字段 `recommendationDraft: List<MediaItem>`，由 `buildRecommendationDraft()` 在**真加载**时（`load`/`forceRefresh`/`reloadWatchHistory`）一次性生成，结果缓存；此后屏蔽切换**不重算、不重抽**。
- `buildRecommendationDraft()`：
  - **候选来源**：**全部分区**（含被屏蔽库，刻意包含——屏蔽触发的是过滤剔除而非重算）全部条目（已 Movie/Series、CreatedAt 降序），按 `ref` 去重、剔除正在继续观看项。
  - **有继续观看**：**完全由继续观看推算**。按近期衰减 `w=1/(1+i)` 累积题材权重 `genreWeight` 与库亲和权重 `libraryWeight`；候选打分 `score = Σ命中题材权重 + RecommendationLibraryAffinityFactor×归属库权重`，排序 `score↓ → communityRating↓ → 候选原序`。**聚焦候选优先**——继续观看所属媒体库分类中、命中任一在看 `genres`/`tags` 的条目按亲和度排序在前，其后接其他候选按亲和度排序继续补齐（聚焦项不重复入选）；无口味信号或聚焦为空时回退到全量候选亲和度排序。
  - **无继续观看**：从候选池**伪随机精选**。伪随机为**确定性**——以 `ref.mediaId.value` 稳定 String hashCode 为种子的 Fisher-Yates 洗牌（xorshift 推进，`(seed and Long.MAX_VALUE).toInt() % (i+1)` 取模落点），不依赖 `Math.random` / 平台时间，保证同一候选集合在多次加载间结果稳定且可单测复现。
  - 返回**完整定稿池**（不截断）；候选不足时有多少给多少（不重复填充、不伪造）。
- `buildContentState()`：推荐改为 `recommendationDraft.filter{isItemVisible(it,visibleIds)}.take(RecommendationMaxPages)`——按当前可见库集合就地过滤（被屏蔽库条目剔除）并按定稿序补满 10，**不重算**。可见分区为空时上游返回 `LibraryUiState.Empty`。
- 归属判定（`resolvedLibraryId` / `isItemVisible` 的可解析-否则保留规则）与继续观看一致不变（ADR-0035 v1.1）。

场景 (a) 屏蔽某库：被屏蔽库条目从定稿池就地剔除、从池内其他可见项按定稿序补满 10；**不移除推荐区、不重新生成列表**。场景 (b) 无候选：推荐列表为空，UI 渲染 `RecommendationEmptyPlaceholder`，推荐区仍存在、不造数据。「全部分类被屏蔽」时 `visibleSections` 为空、上游返回 `LibraryUiState.Empty`，不进入本路径。

### Added Limit

本次仅引入**一处**既存硬上限，沿用不变，按 AGENTS.md 在代码注释、本报告、最终总结说明：

1. **推荐区页数硬上限 `RecommendationMaxPages = 10`**（`LibraryStateHolder.kt`）。
   - 依据：用户 2026-07-19 明确要求「任何情况下推荐区页数限制为 10」，本次重构沿用该用户既定约束。
   - 触发条件：`buildContentState` 从定稿池过滤后 `take(10)` 截断；定稿池生成时返回完整池（不截断），截断只发生在出口过滤补满环节。
   - 影响范围：仅约束推荐区页数；不影响分区导轨、继续观看行。
   - 可调：单一具名常量，后续可直接调整或提为配置项。

> 原方案中的「推荐端点 `latest` 请求条数 = 10」限制**已随本次重构移除**（`LibraryStateHolder` 不再调用 `latest()`，该请求条数约束在媒体库功能内不再适用，端点能力本身保留）。

`RecommendationLibraryAffinityFactor=0.5` 与衰减 `w=1/(1+i)` 为**排序权重**（非硬阈值/非截断）；伪随机为确定性算法（非随机源、无种子上限/截断）。未新增超时、文本截断、重试上限或静默 fallback；空态为显式占位而非伪造成功/伪造数据。

### 验证

- `LibraryStateHolderTest` 推荐用例重写为 6 例（端点打底相关用例删除/改写）：可见性过滤 + 无归属保留、有继续观看时按亲和度推算（命中题材项 `c-scifi`/`c-drama` 排序在前）、**无继续观看时伪随机精选（结果集=全候选且不重复、forceRefresh 后序列稳定复现）**、页数硬上限（25 候选截为 10）、空态（无候选时推荐列表空、分区不受影响）、**屏蔽剔除不重算（屏蔽 lib-b 后从 lib-a 补满 10、再切回 lib-b 恢复后序列与初始逐项一致——证明定稿池未重算）**、聚焦候选优先（命中在看所属库+题材项 `c-focal` 先于他库高评分项入选）。
- Gradle 经 Windows `gradlew.bat` + Android Studio JBR 执行 `:shared:feature:library:desktopTest --tests LibraryStateHolderTest --rerun-tasks`：`BUILD SUCCESSFUL in 36s`；TEST XML `TEST-me.paxton.yanamix.feature.library.LibraryStateHolderTest.xml`：`tests="16" skipped="0" failures="0" errors="0"`。desktopTest 已连带编译 `commonMain`。
- 运行时观感（无继续观看时随机精选呈现、有继续观看时亲和度推断主观质量、屏蔽某库后推荐即时剔除不重算的稳定性）需真机 / 桌面 `run` 复验，并入 `docs/stage-follow-ups.md` Stage 8 既有"运行时视觉"项。
