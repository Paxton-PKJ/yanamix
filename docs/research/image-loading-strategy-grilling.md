# 图片加载与动画策略决策树（grilling 记录）

> 本文件记录 2026-06-29 针对「页面图片加载态/完成态过渡动画 + 可见性窗口预加载 + 推荐页专属策略」的 grilling 决策树。后续实现以本决策树与 ADR-0030 为依据。
> 本文件只承载决策过程与依据；不替代 Stage Plan 当前有效计划，不承载代码现状。

## 用户原始诉求

1. 某页面在应用生命周期内的首次可见性窗口内，所有图片资源都要有加载态到完成态的过渡动画。
2. 可见窗口外的图片在可见窗口内资源加载完成后进行加载；滑动时已完成加载的直接显示，还处于加载态且可见时加载完成的需过渡动画。
3. 应用周期内首次进入某页面均按以上策略加载，非首次进入时已经加载过的内容不能再次加载。
4. 媒体页顶部推荐页不属于以上「页面」；推荐页视为媒体页的组件，非应用页面。
5. 推荐页优先加载当前显示页面内容，当前页面加载完成后预加载后续页面内容；当前页从加载态到完成态需动画，预加载完成页面变为当前页时直接显示、不得存在过渡动画。

## 决策清单

### Q1：判定「已加载过」的缓存层级基准
- **决定**：以进程寿命 / 内存缓存寿命为准（一次 App 进程运行）。用一个进程内「已完成 URL 集合」追踪「已加载过」；磁盘缓存命中但内存未命中归入「需要加载」（有解码过程，应有过渡动画），与「首次可见窗口内所有图片都要有过渡动画」一致。

### Q2：「已加载过」追踪集合作用域
- **决定**：进程级单例（全局 key=URL）。跨页面复用同一图片资源是常态，进程级判定最贴合「应用周期内」语义。
- **边界**：URL 在集合中但 Coil 内存缓存被 LRU 淘汰时，仍按「已加载过」处理（选 A）——「加载过」语义优先于「内存是否命中」。

### Q3：动画形态
- **3a** crossfade（淡入淡出），Coil `SubcomposeAsyncImage` 原生支持。
- **3b** 时长 300ms（`tween(300)`）。
- **3c** 占位态保留现有 `surfaceVariant` 色块外观，随 crossfade 淡出。
- **3d** 动画时长做成集中常量（`ImageTransitionSpec`），不暴露为用户设置（动画时长是 UI 呈现参数非功能限制，无「误伤正常路径」风险）。

### Q4：可见性窗口与 rail 滚动触发边界
- **4a** 「可见性窗口」= 当前视口内可见的 Lazy item（`visibleItemsInfo`），与现有 `rememberVisibleRailImageLoadKeys` 一致。
- **4b** 第 2 条 = 主动预取窗口外项（用户否决了我「只不主动预取」的推荐）。

### Q5：窗口外预加载范围与优先级
- **5a** 选 B：视口外两侧各预取最多 3 项（`maxPerSide=3`）。依据：覆盖 2 次滚动步进。
- **5b** 选 A：视口内新可见项立即抢占优先级（视口内永远最高），预加载暂停/降级。
- **5c** 纵向 LazyColumn 也预取紧邻视口外的下一个 rail，与横向同策略。

### Q6：预加载完成进入视口的显示策略
- **6a** 选 A：预加载已完成的卡片进入视口直接显示、无过渡动画（本进程内该 URL 已记入「已加载过」，按 Q2 规则直接显示）。
- **6b** 预加载用隐形渲染层（alpha=0）、自身不播动画。

### Q7：推荐轮播与通用规则的衔接
- **7a** 「推荐页」仅指 `RecommendationPager` 轮播组件；`LibraryContent` 中推荐轮播以外的 rail（分类/观看历史/分区）仍走第 1–3 条通用规则。
- **7b** 推荐轮播动画判定复用进程级 registry，第 5 条只规定加载顺序（当前页优先 → 完成后预取后续页），动画判定不另起一套。

### Q8：推荐轮播预加载步进
- **8a** 保持现状逐页链式 A（当前页完成后只预取下一页，链式再预取下下一页）。推荐轮播是循环 pager、顺序翻，逐页链式足够；一次预取多页会同时发起多个大图 backdrop 请求。
- **8b** 「当前页面内容」= primary backdrop + logo，维持现有 `RecommendationPageImagePreloader` 资源集合，不扩展。
- **8c** 翻页到尚未预加载完成的页 = 立即最高优先级抢占 + 播放动画（该 URL 未在 registry → placeholder + crossfade）。

### Q9：加载失败的阻塞与恢复
- **9a** 失败不写入 registry；失败后该 URL 仍视为「未加载过」，下次仍走 placeholder + crossfade + 尝试加载（不伪造成功）。
- **9b** 选 A：失败不阻塞预加载链。链路推进条件从「成功」改为「加载尝试结束（成功或失败）」，需接入 `onError` 回调。
- **9c** 退避重试 + 多次失败后停止 + 自然重新触发：
  - 9c-1 时间退避（非「等其他图片加载完」）。
  - 9c-2 初始 2s × 2 指数、上限 30s、最多 3 次；仅「该 URL 可见或处于预加载队列中」时运行退避计时；用户离开/滚出视口取消计时。
  - 9c-3 `FailedImageRegistry`（与 `LoadedImageRegistry` 对偶，3 次失败后标记「已放弃」）；用户滚动让它重新可见时清除「已放弃」标记并重新尝试。
  - 9c-4 退避参数做成 `ImageRetrySpec` 集中常量（可调、注释写明依据），不暴露为用户设置。
  - 依据（写入注释）：图片加载失败多为网络抖动或服务端临时不可用，短退避可覆盖瞬时故障；3 次后判为持续性故障，停止以免无效重试占用带宽。正常成功路径不受影响。

### Q10：`AsyncMediaImage` 组件 API 改造
- **10a** 选 A：策略内聚进 `AsyncMediaImage`（crossfade 动画、registry 写入、退避重试都内聚），调用方只传 `url` + `loadImage` 开关。
- **10b** 选 A：用 CompositionLocal（`LocalFailedImageRegistry`）在 `YanamixApp` 顶层 provide。退避协程用组件内 `rememberCoroutineScope()`。
- **10c** 保留 `loadImage` 开关，含义为「是否允许发起加载」。

### Q11：预加载渲染载体
- **11a** 选 A：rail 窗口外预加载用隐形 `AsyncMediaImage` 层（仿 `RecommendationImagePreloadLayers`），复用 `AsyncMediaImage` 全套策略，逻辑不分叉。
- **11b** 预加载参与退避重试（统一规则）。
- **11c** 预加载层卸载即取消退避计时（`LaunchedEffect` 协程取消）。

### Q12：registry 容量与淘汰 / key
- **12a/12b** URL 记录集 / `FailedImageRegistry` 不设上限（字符串/计数开销极小，进程寿命有限）。
- **12c** registry key = 完整 URL。token 通过 HTTP header `X-Emby-Token` 注入（`EmbyImageInterceptor.kt:14`），URL 不含 token、天然稳定；无需解析 itemId（fake 数据源 URL 也无 itemId 结构）。

### Q13：可见性检测统一机制
- **13a** 两层可见性追踪：纵向 LazyColumn 追踪可见 rail item，每个 rail 内部再追踪可见卡片；rail 进入纵向视口启动其横向可见项加载。
- **13b** 「rail 完成」= 该 rail 当前可见卡片全部加载完成（成功或失败），即触发纵向预取下一个 rail。
- **13c** 优先级抢占实现 = 卸载预加载层（视口内有新项需加载时卸载预加载层、视口内完成后再恢复挂载）。靠 Compose 生命周期 + 协程取消，不依赖 Coil 优先级 API。

### Q14：可见性追踪数据结构改造
- **14a** 纯函数分块：保留 `appendVisibleImageLoadKeys` 现有测试；新增 `railPreloadIndexes` / `isRailContentLoaded` 等纯函数各配单元测试。
- **14b** `imageLoadKeys`（允许加载）与 `attemptedKeys`（已尝试结束，成功或失败）分离。
- **14c** 推荐轮播 `primaryImageLoadedIndexes` 对齐为「已尝试结束」语义并接入 `onError`。

### Q15：错误占位与失败重试视觉
- **15a** 失败到重试期间显示错误占位，不显倒计时；自动重试到点切回 loading 占位。
- **15b** 3 次失败放弃后仍显错误占位，靠自然重新触发；不加手动重试按钮。
- **15c** 错误占位保持现有 `placeholderLabel` 行为（显示标题），不新增错误图标。

### Q16：crossfade 与 Compose 重组 / 动画判定最终规则
- **16a** 用 Coil 原生 crossfade（`SubcomposeAsyncImage` 的 crossfade 模型属性），不在 Compose 层手写 Crossfade。
- **16b/16c 修正（用户否决了「registry 命中即不播动画」）**：磁盘加载必须播动画。最终动画判定规则：

  | registry 命中 | Coil 内存缓存命中 | 是否播动画 |
  |---|---|---|
  | 否（首次） | 否 | 是 |
  | 是 | 是（秒开） | 否（直接显示） |
  | 是 | 否（磁盘解码） | 是 |

  即：**播动画 ⟺ Coil 内存缓存未命中**。动画判定以 Coil 内存缓存为准。

### Q16-关键转折：为什么不用「已加载文件持久化」消除反复加载
- 用户核心诉求：「已加载过的内容不要反复进加载态造成卡顿」。
- 反复进加载有 3 层来源：① 网络/磁盘 IO（Coil 磁盘缓存已解决）② 内存解码（内存缓存命中即消除）③ Compose `SubcomposeAsyncImage` 子组合切换闪烁（缓存解决不了，是组件机制本身）。
- 「已加载文件持久化」只解决 IO/解码，解决不了第 3 层子组合闪烁。

### Q17-Q25：方案 B+ → C 的演化（撤回 B+）
- **撤回 B+**：用户质疑「既然存在 Coil 内存缓存为什么还要再做一个内存缓存」。B+ 的自管位图 Map 与 Coil 内存缓存功能重叠，收益不抵复杂度与内存冗余。
- **改用方案 C（最终方案）**：
  - Coil 内存缓存为唯一位图权威（保留，沿用 25% 上限，不再自设动态分档上限——撤回 12a 动态分档修正、17a/17b/17c）。
  - `AsyncMediaImage` 渲染前同步查 `imageLoader.memoryCache.get(url)`：
    - 命中 → `AsyncImagePainter` + `Image(painter)` 直接渲染，**绕过 `SubcomposeAsyncImage` 的 loading 子组合**，无闪烁、无动画（消除第 3 层）。
    - 未命中 → `SubcomposeAsyncImage` + crossfade + 退避，成功后 Coil 内存缓存自动填充。
  - LRU 淘汰后再次显示 → 内存未命中 → 磁盘解码 + crossfade（Q16c 确认磁盘加载需动画）。
- **撤回 `LoadedImageRegistry`**（Q25a 选 B）：方案 C 后动画判定 = 查 Coil 内存缓存；失败追踪 = `FailedImageRegistry`；`LoadedImageRegistry` 无实际职能，撤回。
- **`FailedImageRegistry` 职责（Q25b/25c）**：存 `{url: failureCount}`，3 次放弃；`LocalFailedImageRegistry` CompositionLocal 在 `YanamixApp` 顶层 provide。

### Q18：命中查询实现细节
- **18a** 取 Coil3 全局单例 `ImageLoader`（`setSingletonImageLoaderFactory` 已在 `App.kt:260` 设置），无新增注入。
- **18b** 沿用 URL 作 Coil cache key（现有 `model = url` 无自定义 cacheKey）。
- **18c** 每次重组实查 `memoryCache.get(url)`、不 `remember` 结果（HashMap O(1) 开销可忽略，保证反映最新缓存状态）。

### Q19：命中直接渲染的参数一致性
- **19a** 命中分支用同 modifier / contentScale / contentDescription。
- **19b** 用 `AsyncImagePainter` + `Image(painter)`（Coil3 推荐的同步渲染方式，内存命中时 painter 同步拿到 `Image`，不挂 loading 子组合）。这是方案 C 能真正绕过子组合闪烁的技术关键。

### Q20：命中/未命中分支切换
- **20a** 接受极端横跳（LRU 秒级淘汰刚加载的图）不防抖——合理 Coil 缓存尺寸下不会发生，且横跳本身受退避节流。
- **20b** 分支切换无 `AnimatedContent`：未命中分支 `SubcomposeAsyncImage` 自身 crossfade 完成淡入后，切到命中分支 `Image(painter)` 渲染同一张位图，视觉无变化。
- **20c** 依赖 Coil3 重组稳定性，不额外加状态锚定。

### Q21：退避重试协程实现
- **21a** 退避用 `key(retryNonce) { SubcomposeAsyncImage(...) }` 让重试 = 重组重发请求。
- **21b** 退避协程在外层、重发请求在 `key` 内层。
- **21c** 进程级 `FailedImageRegistry` 计数；`loadImage` false→true 清失败标记。

### Q22：`loadImage` 与命中渲染交互
- **22a（撤回方案 A，保留追加语义 + 实现期修正）**：现有 `rememberVisibleRailImageLoadKeys` 是「追加不回退」——一个 key 一旦可见过就永久留在 `imageLoadKeys`，滚出视口后仍 `loadImage=true`。**不存在「已渲染/未渲染切换」抖动**。撤回我提的「未可见翻回 false」（会引入来回滑动时色块↔位图硬切闪烁）。视口外合成开销靠 LazyList 回收处理。
- **实现期修正（2026-06-29，纵向快速滑动闪烁）**：追加语义只保证「key 一旦加入不回退」，但纵向 LazyColumn 回收 rail 后 `rememberRailImageLoadState` 重建为空状态，重组首帧 `imageLoadKeys` 仍为空 → `loadImage=false`。若内存缓存命中分支在 `loadImage` 检查之后，首帧会先显示占位色块、下一帧 `snapshotFlow` 填充 key 后命中渲染位图，造成 1 帧闪烁。修正：**内存缓存命中分支移到 `loadImage` 检查之前，命中时无视 `loadImage` 直接渲染**——位图已在内存，渲染不发请求无开销，`loadImage` 的职责是阻止「内存未命中时发起新加载」，不应阻止「内存已有位图渲染」。见 ADR-0030 v1.2。
- **22b** 预加载隐形层 `loadImage=true`，命中内存缓存时 no-op。

### Q23：rail 预加载纯函数
- **23a** `railPreloadIndexes(itemCount, visibleIndexes, attemptedIndexes, maxPerSide=3): List<Int>`，返回视口外未尝试项、向两侧各扩展最多 3 项。
- **23b** 纯函数算索引、上层管挂载/卸载做抢占。
- **23c** 纵向 LazyColumn rail 预加载复用同一纯函数。

### Q24：推荐轮播与通用预加载统一
- **24a** 保持两套预加载模型：推荐轮播逐页链式（`recommendationNextImageLoadIndex`），rail 视口外 N 项（`railPreloadIndexes`）。交互模型不同，强行统一会引入不匹配。
- **24b** 推荐轮播接入 `onError` 推进链。
- **24c** `AsyncMediaImage` 新增 `onError: () -> Unit = {}`。

### Q26：`AsyncMediaImage` 最终渲染状态机
1. 查 `FailedImageRegistry[url]`：已放弃（≥3 次）→ 显示错误占位，不发请求、不退避。
2. 查 `imageLoader.memoryCache.get(url)`（每次重组实查）：
   - 命中 → `Image(painter=AsyncImagePainter)` 直接渲染，无 loading 子组合、无动画。
   - 未命中 → 走步骤 3。
3. 未命中分支（`loadImage=true`）：`key(retryNonce) { SubcomposeAsyncImage(crossfade=true) }`；`onSuccess` → 调用方 `onSuccess` + 移除该 url 失败计数条目；`error` slot → 调用方 `onError` + 退避协程（`FailedImageRegistry[url]++`，<3 按退避延时后 `retryNonce++`，≥3 标记放弃停止）。
4. `loadImage=false`（首次未可见）：不挂 `SubcomposeAsyncImage`，显示占位；但已 true 的项不翻回（追加语义）。
- **26a** 状态机完整。
- **26b** 成功后移除该 url 的失败计数条目（清零，避免历史失败累积误判放弃）。
- **26c** 组件重新挂载时清放弃标记（在追加语义下，重新挂载 = 重新可见；不依赖 `loadImage` 翻转）。

### Q27：文档同步（AGENTS.md 合规）
- **27a** 中变更（影响 `ui/foundation/image` 模块边界、图片加载数据流）。
- **27b** 新建 ADR-0030 + 更新 Stage Plan revision history + `docs/current-status.md`（如涉及）。
- **27c** 已读 Stage Plan 确认本任务属 Stage 8（延续 v1.76 图片加载顺序、v1.94 推荐页加载顺序）。
- 另：本决策树完整记录到 `docs/research/`。

## 撤回 / Superseded 决策

- **撤回 B+（自管位图 Map）**：与 Coil 内存缓存功能重叠，收益不抵复杂度与内存冗余。改用方案 C。
- **撤回 12a 动态分档上限**：方案 C 后无自管 Map，无需自设上限，沿用 Coil 25%。
- **撤回 17a/17b/17c**：自管 Map 为权威、转移、自管 LRU 全部随 B+ 撤回。
- **撤回 `LoadedImageRegistry`（Q25a）**：方案 C 后动画判定查 Coil 内存缓存，`LoadedImageRegistry` 无实际职能。
- **撤回 Q22a「未可见翻回 false」**：会引入来回滑动时已渲染/未渲染硬切闪烁；保留现有追加不回退语义。
- **修正 Q16c**：「registry 命中即不播动画」改为「内存缓存命中才不播动画；磁盘解码需动画」。
