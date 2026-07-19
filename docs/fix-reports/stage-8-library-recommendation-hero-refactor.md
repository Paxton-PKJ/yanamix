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
