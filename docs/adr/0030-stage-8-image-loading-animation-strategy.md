# ADR-0030: Stage 8 图片加载与动画策略

## Status

Accepted

## Context

用户要求统一图片加载体验，核心诉求是「已加载过的内容不要反复进入加载态造成卡顿」，并区分通用页面策略与推荐页专属策略（延续 Stage 8 v1.76 媒体库图片按可见顺序加载、v1.94 推荐页当前页优先预加载）。

现有 `AsyncMediaImage`（`shared/ui/foundation/src/commonMain/kotlin/me/paxton/yanamix/ui/foundation/image/AsyncMediaImage.kt`）使用 Coil3 `SubcomposeAsyncImage`，`loading` slot 为静态 `surfaceVariant` 色块，**没有**加载态到完成态的过渡动画，也**没有**绕过子组合切换的机制。现有 rail 可见性追踪 `rememberVisibleRailImageLoadKeys` 只追加可见 key、不预取窗口外、不追踪加载完成。推荐轮播 `RecommendationPager` 已有逐页链式预加载（`recommendationNextImageLoadIndex` + `RecommendationImagePreloadLayers`），但只在 `onSuccess` 推进链，加载失败会阻塞整条预加载链。

反复进入加载态有三个来源：① 网络/磁盘 IO（Coil 磁盘缓存 512MB 已解决）② 内存解码（内存缓存命中即消除）③ Compose `SubcomposeAsyncImage` 子组合切换闪烁（缓存解决不了，是组件机制本身——即使内存命中也走「挂 loading 子组合 → 异步拿结果 → 切 success 子组合」流程）。「已加载文件持久化」只解决前两层，解决不了第三层。

token 经 HTTP header `X-Emby-Token` 注入（`EmbyImageInterceptor.kt:14`），图片 URL 不含 token、天然稳定，可直接用完整 URL 作缓存 key。

完整决策树见 `docs/research/image-loading-strategy-grilling.md`。本 ADR 只记录最终方案。

## Decision

### 通用页面策略（第 1–3 条）

- **可见性窗口** = 当前视口内可见的 Lazy item（`visibleItemsInfo`）。
- **首次可见性窗口内**所有图片加载完成时播 crossfade（Coil 原生 crossfade，300ms，集中常量 `ImageTransitionSpec`）。
- **窗口外预加载**：可见项加载尝试结束（成功或失败）后，预取视口外两侧各最多 3 项（`railPreloadIndexes(itemCount, visibleIndexes, attemptedIndexes, maxPerSide=3)`）。纵向 LazyColumn 同策略，rail 当前可见卡片完成后预取紧邻视口外的下一个 rail（**注**：横向 per-rail 预加载已在 v1.0 落地；纵向 rail 级预加载因需跨异构 rail 类型提取预加载 URL 与状态上提，登记为 Stage 8 follow-up，见 `docs/stage-follow-ups.md`）。
- **优先级抢占**：视口内新可见项需加载时卸载预加载层（视口内永远最高），视口内完成后再恢复挂载。靠 Compose 生命周期 + 协程取消，不依赖 Coil 优先级 API。
- **追加不回退语义**：`loadImage` 一旦 true 不翻回 false（沿用现有 `rememberVisibleRailImageLoadKeys`）。滚出视口后 LazyList 回收处理合成开销，`loadImage` 不额外翻回——避免来回滑动时「色块↔位图」硬切闪烁。
- **预加载渲染载体**：rail 窗口外预加载用隐形 `AsyncMediaImage` 层（alpha=0，仿 `RecommendationImagePreloadLayers`），复用 `AsyncMediaImage` 全套策略，自身不播动画。

### 推荐页专属策略（第 4–5 条）

- 「推荐页」仅指 `RecommendationPager` 轮播组件；`LibraryContent` 中推荐轮播以外的 rail 走通用策略。
- 加载顺序：当前页优先 → 当前页主视觉图加载尝试结束后逐页链式预取后续页（`recommendationNextImageLoadIndex`）。预加载资源集合 = primary backdrop + logo，维持现有 `RecommendationPageImagePreloader` 不扩展。
- 动画判定复用通用规则（查 Coil 内存缓存），不另起一套。
- 翻页到尚未预加载完成的页 = 立即最高优先级抢占 + 播放 crossfade。

### 动画判定最终规则（方案 C）

Coil 内存缓存为唯一位图权威（保留现有 25% 上限，不另建自管位图缓存）。`AsyncMediaImage` 渲染前同步查 `imageLoader.memoryCache.get(url)`：

| 内存缓存命中 | 渲染分支 | 是否播动画 |
|---|---|---|
| 是（秒开） | `AsyncImagePainter` + `Image(painter)` 直接渲染，绕过 `SubcomposeAsyncImage` loading 子组合 | 否 |
| 否（首次或磁盘解码） | `SubcomposeAsyncImage` + crossfade(300ms) + 退避重试 | 是 |

「内存缓存命中直接渲染」用 `AsyncImagePainter` + `Image(painter)`（Coil3 推荐的同步渲染方式），这是消除第三层子组合闪烁的技术关键。每次重组实查 `memoryCache.get(url)`、不 `remember` 结果（HashMap O(1)，保证反映最新缓存状态）。

分支切换不套 `AnimatedContent`：未命中分支 `SubcomposeAsyncImage` 自身 crossfade 完成淡入后，下次重组查到内存命中切到 `Image(painter)` 渲染同一张位图，视觉无变化。

### 失败处理与退避重试

- 失败不伪造成功：失败后该 URL 仍视为「未加载过」，显示错误占位（现有 `placeholderLabel` 行为，不新增错误图标），下次仍尝试加载。
- 失败不阻塞预加载链：链路推进条件从「成功」改为「加载尝试结束（成功或失败）」，`AsyncMediaImage` 新增 `onError: () -> Unit = {}` 回调，`onSuccess`/`onError` 都推进链。
- 进程级 `FailedImageRegistry` 存 `{url: failureCount}`，经 `LocalFailedImageRegistry` CompositionLocal 在 `YanamixApp` 顶层 provide。
- 退避参数（`ImageRetrySpec` 集中常量，注释写明依据，不暴露为用户设置）：
  - 初始延时 2s，乘数 2（指数退避），上限 30s，最多重试 3 次。
  - 退避计时仅在「该 URL 可见或处于预加载队列中」时运行；组件卸载（LazyList 回收 / 滚出视口）即取消计时。
  - 3 次失败后标记「已放弃」，停止自动重试；组件重新挂载（= 重新可见）时清放弃标记并重新尝试。
  - 加载成功后移除该 url 的失败计数条目（清零，避免历史失败累积误判放弃）。
  - 依据：图片加载失败多为网络抖动或服务端临时不可用，短退避可覆盖瞬时故障；3 次后判为持续性故障，停止以免无效重试占用带宽。正常成功路径不受影响。
- 退避协程在外层、重发请求在 `key(retryNonce) { SubcomposeAsyncImage(...) }` 内层。
- 错误占位视觉：失败到重试期间显示错误占位、不显倒计时；自动重试到点切回 loading 占位；3 次放弃后仍显错误占位、靠自然重新触发；不加手动重试按钮。

### `AsyncMediaImage` 最终渲染状态机

1. 查 `imageLoader.memoryCache.get(url)`（每次重组实查）：
   - 命中 → `Image(painter=AsyncImagePainter)` 直接渲染，无 loading 子组合、无动画。**命中无视 `loadImage`**：位图已在内存，渲染不发请求、无开销，避免纵向快速滚动时 LazyColumn 回收 rail 后重组的首帧因 `loadImage` 暂为 false 而先显示占位色块、下一帧命中后又渲染位图造成的 1 帧闪烁。
   - 未命中 → 走步骤 2。
2. 内存未命中分支才受 `loadImage` 约束（阻止发起新的网络/磁盘加载）：`loadImage=false` → 显示占位、不发请求。
3. 查 `FailedImageRegistry[url]`：已放弃（≥3 次）→ 显示错误占位，不发请求、不退避。
4. `loadImage=true` 且未放弃：`key(retryNonce) { SubcomposeAsyncImage(crossfade=true) }`；`onSuccess` → 调用方 `onSuccess` + 移除失败计数；`error` slot → 调用方 `onError` + 退避协程。

### 数据结构改造

- 保留 `appendVisibleImageLoadKeys` 现有纯函数与测试；新增 `railPreloadIndexes`、`isRailContentLoaded` 等纯函数各配单元测试。
- `imageLoadKeys`（允许加载）与 `attemptedKeys`（已尝试结束，成功或失败）分离。
- 推荐轮播 `primaryImageLoadedIndexes` 对齐为「已尝试结束」语义并接入 `onError`。
- `FailedImageRegistry` / URL 记录集不设上限（字符串/计数开销极小，进程寿命有限）。
- registry key = 完整 URL（token 在 header，URL 天然稳定；无需解析 itemId，fake 数据源 URL 也无 itemId 结构）。

## Consequences

- 已加载图片内存缓存命中时直接渲染、无 loading 子组合闪烁、无动画，满足「已加载过不反复进加载态」。
- 首次加载与磁盘解码（内存缓存被 LRU 淘汰后）仍播 crossfade，符合「首次可见窗口内所有图片要有过渡动画」「磁盘加载需动画」。
- rail 窗口外预加载让滚动一步即命中内存缓存，进入视口直接显示无动画。
- 加载失败不再阻塞预加载链（`onError` 推进）；退避重试覆盖瞬时故障、3 次后停止避免无效占用带宽；用户重新可见自然重新触发。
- `AsyncMediaImage` 内聚动画/退避/失败追踪策略，调用方（`MediaPoster`、各 rail、`RecommendationPage`）只传 `url` + `loadImage` + `onSuccess`/`onError`，不感知策略细节。
- 不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界、不改变媒体数据来源或导航契约。
- 本轮新增的限制类参数（退避 2/4/8/30s、3 次重试、预取 `maxPerSide=3`、动画 300ms）均做成集中常量（`ImageRetrySpec` / `ImageTransitionSpec`）并注释依据，不暴露为用户设置，不改变正常成功路径。`maxPerSide=3` 依据「覆盖 2 次滚动步进」；退避参数依据「覆盖瞬时网络抖动」。

## Superseded

- 方案 B+（自管位图 Map 强引用持有 + 绕过子组合）：与 Coil 内存缓存功能重叠，内存冗余、复杂度高，撤回。改用方案 C（查 Coil 内存缓存 + `AsyncImagePainter` 绕过子组合）。
- `LoadedImageRegistry`（进程级已加载 URL 集合）：方案 C 后动画判定查 Coil 内存缓存、失败追踪用 `FailedImageRegistry`，`LoadedImageRegistry` 无实际职能，撤回。
- 动态分档位图上限（按可用内存分档 30/60/120 张）：随 B+ 撤回，沿用 Coil 25% 内存缓存上限。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-06-29 | v1.0 | 新增图片加载与动画策略决策 | 用户要求统一图片加载体验：首次可见窗口内过渡动画、窗口外预加载、已加载不反复进加载态、推荐页专属策略、失败退避重试；grilling 决策树见 `docs/research/image-loading-strategy-grilling.md` |
| 2026-06-29 | v1.1 | 标注纵向 rail 级预加载为 Stage 8 follow-up | 纵向预加载需跨异构 rail 类型（CategoryRail / WatchHistoryRow / MediaRow）提取预加载图片 URL 并在 LibraryContent 层上提「可见卡片已尝试结束」状态，成本较高；本轮先落地横向 per-rail 预加载，纵向登记到 `docs/stage-follow-ups.md` |
| 2026-06-29 | v1.2 | 修正状态机：内存缓存命中分支移到 `loadImage` 检查之前，命中时无视 `loadImage` 直接渲染 | 纵向快速滚动时 LazyColumn 回收 rail 后重组，`rememberRailImageLoadState` 首帧 `imageLoadKeys` 为空导致 `loadImage=false`，若命中分支在 `loadImage` 检查之后会先显示占位色块、下一帧命中后渲染位图，造成 1 帧闪烁；命中渲染不发请求无开销，应在 `loadImage` 之前 |
