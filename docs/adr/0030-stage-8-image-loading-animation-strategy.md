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
- 动画判定复用通用规则（查 Coil 内存缓存），不另起一套。**v1.3：该句对推荐轮播已废弃 / Superseded；推荐页按真实 `DataSource` 仅对 NETWORK 完成播放过渡。**
- 翻页到尚未预加载完成的页 = 立即最高优先级抢占 + 播放 crossfade。

### 动画判定最终规则（方案 C）

Coil 内存缓存为唯一位图权威（保留现有 25% 上限，不另建自管位图缓存）。`AsyncMediaImage` 渲染前同步查 `imageLoader.memoryCache.get(url)`：

| 内存缓存命中 | 渲染分支 | 是否播动画 |
|---|---|---|
| 是（秒开） | `AsyncImagePainter` + `Image(painter)` 直接渲染，绕过 `SubcomposeAsyncImage` loading 子组合 | 否 |
| 否（首次或磁盘解码） | `SubcomposeAsyncImage` + crossfade(300ms) + 退避重试 | 是（v1.3：推荐轮播的 DISK/local 例外为直显） |

> **v1.12 修订**：上表「未命中」分支的 `SubcomposeAsyncImage` 已替换为
> `rememberAsyncImagePainter` + 就地按 `painter.state` 分支 + `Image(painter)`。
> 决策语义（何时播动画、何时直显、退避重试、占位）**全部不变**，变的只是承载组件：
> `SubcomposeAsyncImage` 的子组合唯一职责是「按布局约束解析请求尺寸」，而本项目 v1.10 起
> 所有请求都固定 `Size.ORIGINAL`，该职责不成立，那层 `SubcomposeLayout` 纯属每张图额外的
> 子组合与独立测量通道。两条渲染分支由此收敛为同一种承载（都是 `Image(painter)`），
> 原先「命中走 Image、未命中走子组合」的分支差异（含 clipToBounds 差异）随之消失。
> 实测见 `docs/fix-reports/stage-8-transition-frame-work.md`。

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

> **v1.12 修订**：步骤 4 的承载改为
> `key(retryNonce) { rememberAsyncImagePainter(request) }` + 按 `painter.state` 分支
> （`Success` → `Image(painter, alpha)`；`Error` / 其余 → `Box(modifier) { 占位 }`）。
> 成功 / 失败副作用改由 `LaunchedEffect(state)` 驱动（原先是 `SubcomposeAsyncImage` 的
> `onSuccess`/`onError` 回调），语义与触发时机等价；`crossfade(300ms)` 仍由请求本身携带。
> loading/error 占位仍包一层带 `modifier` 的 `Box`——原先占位落在承载 `modifier` 的外层子组合盒子里，
> 直接裸调会让靠 `modifier` 定尺寸的调用点塌成 0 尺寸。

### 数据结构改造

- 保留 `appendVisibleImageLoadKeys` 现有纯函数与测试；新增 `railPreloadIndexes`、`isRailContentLoaded` 等纯函数各配单元测试。
- `imageLoadKeys`（允许加载）与 `attemptedKeys`（已尝试结束，成功或失败）分离。
- 推荐轮播 `primaryImageLoadedIndexes` 对齐为「已尝试结束」语义并接入 `onError`。
- `FailedImageRegistry` / URL 记录集不设上限（字符串/计数开销极小，进程寿命有限）。
- registry key = 完整 URL（token 在 header，URL 天然稳定；无需解析 itemId，fake 数据源 URL 也无 itemId 结构）。


### v1.3 推荐轮播数据来源动画与本地持久化

推荐轮播从通用 non-memory crossfade 中分离，原因是用户明确要求：页面打开后应后台持久化推荐图片；已经位于内存、磁盘或本地文件的资源翻页时必须直接显示，只有翻到资源尚在等待网络请求的页面时，网络完成才播放过渡。

- 页面打开后继续采用当前页优先、其余页面逐张顺序预加载；不改为全部全尺寸图片并发请求。
- 预加载与可见渲染继续共享 full-size memory/disk identity，网络成功由 Coil 写入本地 disk cache。
- `ImageTransitionPolicy.NetworkOnly` 根据 Coil `SuccessResult.dataSource` 判定：仅 `DataSource.NETWORK` 使用既有 300ms 过渡；`MEMORY_CACHE`、`MEMORY`、`DISK` 和本地文件直显。
- 通用图片调用点默认仍为 `Standard`，保持 v1.0–v1.2 行为；本修订只改变推荐轮播主视觉、Logo 与其预加载调用。
- 不通过延迟、文件存在猜测或自维护“网络完成”状态判断来源；以 Coil 实际结果为准。


### v1.4 推荐轮播按“可见时是否 pending”判定动画

v1.3 的 `NetworkOnly` 判定已废弃 / Superseded。用户进一步明确：动画条件不是最终 `DataSource`，而是目标页进入可见范围时图片是否已经加载完成。

- 预加载在页面打开后继续顺序执行；预加载调用使用 `Preload` policy，不产生用户可见动画。
- 推荐页可见调用使用 `PendingWhenVisible`：如果同步 memory hit，直接显示；只有进入异步 loading 分支时，后续 success 才播放既有 300ms 过渡。
- 异步 success 无论最终来源是 NETWORK、DISK、MEMORY 或本地文件都动画，因为用户看到的是“可见后才完成”。
- 如果网络/磁盘预加载在页面进入可见范围前已经完成并进入 memory cache，则可见调用走同步命中，翻页过程中无缝直显。
- 不维护额外 URL loaded registry，不以 DataSource、耗时或页面成为 current 的时刻猜测完成状态；以可见 composable 首帧是否同步 memory hit 为唯一分支。

### v1.5 推荐轮播两阶段启动预热

v1.4 的动画判定继续有效，但其中“网络与磁盘统一顺序预加载”的调度部分已废弃 / Superseded。真实运行证明应用启动后内存为空时，串行 `Size.ORIGINAL` 磁盘解码无法领先于连续翻页，导致每一页首次可见都进入 pending 动画。

- 页面打开后，对全部非当前推荐主视觉同时发起 `CacheOnlyProbe`；该请求允许 memory/disk、明确禁用 network。
- cache-only 命中会完成全尺寸解码并写入同一 scoped memory key，使目标页可见前即可同步直显。
- cache-only miss 是调度事实，不计入 `FailedImageRegistry`、不退避重试，也不伪装成图片成功。
- 全部磁盘 probe 得出结果后，仅对 miss 项继续按既有推荐顺序执行标准网络预加载；不并发发起全部 `Size.ORIGINAL` 网络请求。
- 当前可见页仍可独立优先加载，不等待后台 probe 阶段。

### v1.7 MediaRow 显式 Rail-local prefetch

普通 MediaRow 从 0dp 隐形 composable 迁移到纯 PrefetchPlan 与显式可取消 handle。首次/静止默认向下，滚动跟随方向，仅准备一个相邻 MediaRow 的实测首屏；MediaRow 原横向左右各 3 项也进入同一 planner。可见 owner 优先，相同 scoped identity 合并 owner，最后 owner 消失才取消。speculative failure 不消耗 visible retry。CategoryRail/WatchHistory 暂留兼容路径，验证后迁移并删除旧机制。

### v1.8 媒体库整页 Rail 链式预热

v1.7 中“仅准备方向相邻的一条 MediaRow 首屏、后续 Rail 排除、Category/WatchHistory 延后”的调度范围已废弃 / Superseded。用户最终目标是：当前可见内容优先完成后，媒体库页面继续后台预热当前 UI 实际会渲染的全部图片，使成功预热的目标在后续滚动/翻页时不等到成为活动窗口才发起请求。

- 保留 v1.7 的 Rail-local pure plan、显式可取消 handle、scoped identity、多 owner promotion、隐私安全事件、真实目标尺寸和 speculative failure 隔离；不引入跨页面全局 scheduler。
- 遍历顺序：当前可见优先 → 从当前视口向页面末尾逐 Rail 推进 → 回绕顶部补齐；推荐从当前项向后再回绕。
- 纵向每次推进一个 Rail，Rail 内当前 UI 实际会渲染的全部图片交给 Coil 既有 dispatcher；推荐每项的主视觉与 Logo 为一个逻辑单元。无新增固定并发数。
- 新可见未完成请求抢占后台优先级并复用相同 scoped identity/in-flight work；完成后从最新视口锚点恢复。离开页面或 server/user/loader revision 变化时释放最终 speculative owner，已完成 Coil cache 写入不回滚。
- 不强持有全部位图；接受 Coil LRU 淘汰。成功目标至少进入 disk cache，内存淘汰后允许从磁盘重新解码，但有效缓存身份不得重复网络下载。
- 刷新/重排保留 identity 未变化的成功完成状态；新增/变更 identity 入队，移除项退出页面状态；手动刷新重新开放既有 speculative failure 的后台尝试，不改变 visible retry/backoff 常量。
- speculative failure 显式结束本轮单元且不阻塞后续工作、不消耗 visible failure budget；不得伪造成 ready/success。
- 推荐页继续保留 v1.5 cache-only probe、顺序 network miss、v1.6 keyed sibling 与 `PendingWhenVisible` 行为。

### v1.10 服务端缩略图 + 绘制期高质量缩小（约束图清晰度修复）

v1.0–v1.9 只解决「是否播动画/是否反复进加载态」，未处理**约束图清晰度**。真机（Desktop/Skia）证据显示：媒体库网格海报等约束卡片常态发糊，而 hero 大图（`fullSize=true` → `Size.ORIGINAL`）清晰。

根因（运行时诊断确证，非推测）：

- 约束图此前请求**原图**（`imageUrl` 只拼 `Tag`，无尺寸参数），Coil 在**解码期**把原图降采样到显示框像素。Desktop/Skia 解码期降采样质量低，产出的位图本身就软；之后 1:1 绘制无补救机会。
- 对照 hero：`Size.ORIGINAL` 全分辨率解码 → 交给 Skia 在**绘制期** GPU 高质量缩小 → 锐利。差别在「降采样发生在解码期（软）还是绘制期（锐）」，不在缩放比。
- 诊断数据：网格 `Constrained bitmap=140×210 = box scale=1.0` 却糊；hero `Full bitmap=3840×2160 box=1352×933 scale=2.84` 却锐利。
- 曾试 `fullSize=true` 于网格：既未变锐利又极卡——对每张小卡解码整张原图（内存/CPU 爆炸），且一步大比例缩小仍走低质量绘制滤波。证明瓶颈是「解码期低质量降采样」，非位图分辨率不足。

对应参考应用（其它 Emby 客户端）清晰的原因：它们请求**服务端缩略图**（Emby 官方 API 支持 `MaxWidth/MaxHeight/Quality`，见本地 `docs/external/emby-sdk/.../openapi_v2_noversion.json` 的 `GET /Items/{Id}/Images/{Type}`），而非拉原图客户端降采样。

决策：

- **图片双 URL**：`MediaImage` 新增 `fullSizeUrl`（原图，无尺寸参数）。`url` 改为服务端按图片类型限尺寸的缩略图（`MaxWidth/MaxHeight` + `Quality=90`），供约束卡片使用；`fullSizeUrl` 供 hero/全幅大图/离屏预热使用。二者互不干扰，从源头消除「同一 kind 同一 URL 被 Full 与 Constrained 共用」的冲突。
- **服务端尺寸档位（数据源层注入）**：`EmbyMediaMapper.imageUrl` 按 `MediaImageKind` 固定 2× 最大约束显示框（给高 DPI / 悬浮 1.06× 放大留余量）：Primary 280×420、Backdrop/Thumbnail 560×316、Banner 720×180、Logo/LogoLight 不限（原图）；章节图 560×316。数值依据见各处代码注释。
- **绘制期高质量缩小**：`buildYanamixImageRequest` 约束图统一按 `Size.ORIGINAL` 解码（源已是服务端小缩略图，开销低），`AsyncMediaImage` 两条渲染路径（内存命中 `asPainter` / `SubcomposeAsyncImage`）均设 `FilterQuality.Medium`，复刻 hero 锐利配方。统一 ORIGINAL 解码也让预热与在屏路径产出同尺寸位图，消除「尺寸无关 memory key + 先解码者定尺寸」的旧污染（见 ADR-0045）。
- **hero 消费点改用 `fullSizeUrl`**：详情页/库首页 hero backdrop/primary、hero logo、整页毛玻璃背景、推荐离屏预热共 7 处，改读 `fullSizeUrl` 取原图，保证 hero 不被缩略图尺寸上限限制。
- **持久化双 URL**：`CachedMediaImage` 表新增 `full_size_url` 列（`ALTER TABLE ADD COLUMN` 迁移，旧行读取回退 `url`），避免重启后从磁盘缓存恢复时 hero 退化成缩略图。
- **缓存失效**：`libraries`/`latest`/`browse` 列表缓存 key 版本递增（v3/v10/v7），使旧的无尺寸 URL 行立即失效重拉，升级后首次进库即带新双 URL，而非等 12h TTL。

约束图悬浮锯齿（独立小问题）：悬浮 `graphicsLayer(scaleX/Y=1.06)` 缩放整卡时，圆角 `clip` 若在缩放图层内会丢失边缘抗锯齿。统一改为把缩放 + 圆角 clip 合并进同一 `graphicsLayer{}` 并启用 `CompositingStrategy.Offscreen`（圆角以带抗锯齿 alpha 蒙版合成），与详情页 hero 既有做法一致；~~仅悬浮态一次离屏合成开销，常态不受影响~~。覆盖 `MediaPoster`/`ContinueWatchingCard`/详情页季集演员章节卡/收藏·浏览·搜索横版卡。

> **v1.14（2026-08-24）范围扩展到全部 9 处同形站点**：v1.13 只落地了主诉路径上的三处，其余 6 处（详情页季集/演员/章节卡 4 处、收藏横版卡、搜索横版卡）当时以「无前后实测数据」为由暂缓。现两个顾虑均已解除：① **静止态圆角已由用户真机目视确认无劣化**——那 6 处与已落地三处是同一渲染形状、同一套圆角与半径，确认的正是该形状在纯 `clip` 下的静止态表现；② 机制已证明且方向不可能为负（静止态少一个离屏缓冲不存在使绘制变慢的路径）。反之，留 6 处与本 ADR 声称行为不符的实现本身构成隐患（同一模式两套写法）。故统一按 `if (imageScale != 1f) Offscreen else Auto` 落地全部 9 处。仍**不涉及**没有 `imageScale` 的两处独立 `Offscreen`（`DetailsScreen` / `LibraryScreen` 的 hero 底部渐变），其离屏为 alpha 蒙版合成所必需。验证：details / favorites / search / library-browser / foundation 五模块 `desktopTest` 除 4 例既有 `ResolveColorSchemeTest` 失败外全绿。

> **v1.13（2026-08-24）离屏合成改为只在缩放态挂（中变更）**：上一段删除线部分「仅悬浮态一次离屏合成开销，常态不受影响」**与实现不符**——`compositingStrategy` 当时是**无条件**设置的，于是每张卡片在静止态也一直持有离屏缓冲。真机实测（`docs/fix-reports/stage-8-page-transition-jank-ledger.md` §一之四）：整窗海报网格首次绘制时这笔常态开销约 **28ms**，占「进入分区浏览」那一帧首绘成本 86ms 的三分之一。当前规则：`compositingStrategy = if (imageScale != 1f) Offscreen else Auto`——**行为回到 v1.10 的原意**，静止态圆角走普通 `clip`（不缩放故不丢抗锯齿），缩放态照旧离屏合成；整窗网格里同时只有一张卡片处于缩放态，故峰值开销恒为 1 份而非 N 份。本次落地范围限于主诉路径上的三处（`MediaPoster` / `LibraryBrowserScreen` 横版卡 / `ContinueWatchingCard`），因为只有该路径有前后实测数据；详情页季集演员章节卡与收藏/搜索横版卡是同一形状的同一问题，已登记 follow-up 待同样验证后再改。**不涉及**没有 `imageScale` 的两处独立 `Offscreen`（`DetailsScreen` / `LibraryScreen` 的 hero 底部渐变），那两处的离屏是 alpha 蒙版合成所必需，功能相关、不得按本条修改。解码策略、`Size.ORIGINAL`、`FilterQuality.Medium`、尺寸档位与动画判定一字不改。

范围约束：`Logo/LogoLight` 与所有 `fullSize=true` 消费点仍取原图，不受服务端限尺寸影响。本修订不改变动画判定、预热调度、失败退避等既有策略。

**用户可选质量档位（v1.11）**：尺寸档位已做成用户设置「媒体图片质量（高/中/低）」，见 domain `MediaImageQuality`（High 2× / Medium 1.5× / Low 1×，相对各图片类型的基准显示框）。设置页新增「媒体库」子页承载三档单选选择器；`SettingsRepository.mediaImageQuality` 持久化（key `media_image_quality`，默认 Medium）。数据源层经 domain 抽象 `ImageSizeTierProvider`（app 组装层用 `SettingsRepository` 实现后注入 Koin，datasource 只依赖抽象、不依赖 shared:data）在 URL 生成瞬间同步读取档位，按 `基准显示框 × 档位倍率` 生成服务端 `MaxWidth/MaxHeight`。切换档位时清 SQL 媒体列表缓存 + 图片内存缓存（App 顶层观察 `mediaImageQuality` 变更，跳过首帧），使新档位即时生效而非等 12h TTL；图片磁盘缓存不清（URL 变化天然产生新 disk key，旧字节由 Coil LRU 自然淘汰）。Phase A 的固定值等价于 High 档。

## Consequences

- 已加载图片内存缓存命中时直接渲染、无 loading 子组合闪烁、无动画，满足「已加载过不反复进加载态」。
- 首次加载与磁盘解码（内存缓存被 LRU 淘汰后）仍播 crossfade，符合通用页面策略。**v1.3：推荐轮播不再沿用“磁盘加载需动画”；其 DISK/local 结果直显，仅 NETWORK 完成时过渡。**
- rail 窗口外预加载让滚动一步即命中内存缓存，进入视口直接显示无动画。
- 加载失败不再阻塞预加载链（`onError` 推进）；退避重试覆盖瞬时故障、3 次后停止避免无效占用带宽；用户重新可见自然重新触发。
- `AsyncMediaImage` 内聚动画/退避/失败追踪策略，调用方（`MediaPoster`、各 rail、`RecommendationPage`）只传 `url` + `loadImage` + `onSuccess`/`onError`，不感知策略细节。
- 不新增 route、不改变顶层目的地、不改变 ADR-0006 导航状态边界、不改变媒体数据来源或导航契约。
- 本轮新增的限制类参数（退避 2/4/8/30s、3 次重试、预取 `maxPerSide=3`、动画 300ms）均做成集中常量（`ImageRetrySpec` / `ImageTransitionSpec`）并注释依据，不暴露为用户设置，不改变正常成功路径。`maxPerSide=3` 依据「覆盖 2 次滚动步进」；退避参数依据「覆盖瞬时网络抖动」。

## Superseded

- 方案 B+（自管位图 Map 强引用持有 + 绕过子组合）：与 Coil 内存缓存功能重叠，内存冗余、复杂度高，撤回。改用方案 C（查 Coil 内存缓存 + `AsyncImagePainter` 绕过子组合）。
- `LoadedImageRegistry`（进程级已加载 URL 集合）：方案 C 后动画判定查 Coil 内存缓存、失败追踪用 `FailedImageRegistry`，`LoadedImageRegistry` 无实际职能，撤回。
- 动态分档位图上限（按可用内存分档 30/60/120 张）：随 B+ 撤回，沿用 Coil 25% 内存缓存上限。

### v1.9 整页预热实现状态

已落地循环 planner、Rail ledger、显式 Coil executor、Category/WatchHistory/全部 MediaRow 迁移及推荐主视觉+Logo 完成门控；可见 Rail 仅在既有自动重试真实终止后才向 ledger 上报失败。自动化测试、Android/Desktop 编译和 SQLDelight migration verification 已通过。显式 multi-owner handle / attach-detach-promotion 事件与真实双平台全页遍历、无重复网络和磁盘复用证据仍未完成，故 v1.8 产品验收尚不标记为全部完成。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-24 | v1.14 | 「仅缩放态离屏」范围由主诉路径三处扩展到全部 9 处同形站点（+ 详情页季集/演员/章节卡 4 处、收藏横版卡、搜索横版卡） | v1.13 暂缓这 6 处的两个理由均已解除：静止态圆角已由用户真机目视确认无劣化（同一渲染形状/圆角/半径），且方向不可能为负；留两套写法本身是隐患。五模块 `desktopTest` 除 4 例既有失败外全绿 |
| 2026-08-24 | v1.13 | 卡片级 `CompositingStrategy.Offscreen` 改为只在缩放态挂（`if (imageScale != 1f) Offscreen else Auto`），落地 `MediaPoster` / `LibraryBrowserScreen` 横版卡 / `ContinueWatchingCard` 三处；v1.10 中「仅悬浮态一次离屏合成开销，常态不受影响」一句标记删除线 | 该断言与实现不符：`compositingStrategy` 当时无条件设置，每张卡片静止态也一直持有离屏缓冲。真机实测整窗网格首绘时这笔常态开销约 28ms，占该帧 86ms 的三分之一。门控后行为回到 v1.10 原意，静止态不缩放故不丢抗锯齿，缩放态照旧；峰值恒为 1 份。不涉及无 `imageScale` 的 hero 渐变两处（其离屏为 alpha 蒙版所必需）。见 `docs/fix-reports/stage-8-page-transition-jank-ledger.md` §一之四 |
| 2026-08-23 | v1.12 | `AsyncMediaImage` 未命中分支从 `SubcomposeAsyncImage` 迁到 `rememberAsyncImagePainter` + `Image(painter)`，副作用改由 `LaunchedEffect(painter.state)` 驱动；loading/error 占位包一层带 modifier 的 Box 以保尺寸 | 那层 `SubcomposeLayout` 的唯一职责是按布局约束解析请求尺寸，而 v1.10 起所有请求固定 `Size.ORIGINAL`，职责不成立；实测栈内 push 每帧壁钟 p50 12.28→7.62ms、worst 64.82→44.48ms，动画期计数不变（属降本非去失效）。见 `docs/fix-reports/stage-8-transition-frame-work.md` |
| 2026-08-02 | v1.11 | 尺寸档位做成用户设置「媒体图片质量（高/中/低）」：domain MediaImageQuality（2×/1.5×/1×）+ SettingsRepository 持久化 + 设置页「媒体库」子页三档选择器 + 数据源经 ImageSizeTierProvider 抽象读档位 + 切档清 SQL 媒体缓存/图片内存缓存即时生效 | 让用户按带宽/内存偏好自选清晰度档位；数据源依赖 domain 抽象而非 shared:data，保持分层 |
| 2026-08-02 | v1.10 | 约束图改为「服务端缩略图 URL（MaxWidth/MaxHeight/Quality，按图片类型 2× 显示框）+ 绘制期 Size.ORIGINAL 解码 + FilterQuality.Medium 高质量缩小」；MediaImage 新增 fullSizeUrl 供 hero 取原图；CachedMediaImage 加 full_size_url 列 + 迁移；列表缓存 key 递增；悬浮锯齿改 CompositingStrategy.Offscreen | 真机证据：约束图请求原图后 Coil 解码期低质量降采样导致常态发糊（hero 因 Size.ORIGINAL + 绘制期缩小而锐利）。对齐其它 Emby 客户端的服务端缩略图做法（Emby API 支持尺寸/质量参数），从源头消除解码期降采样；见 ADR-0045 缓存身份 |
| 2026-07-12 | v1.9 | 记录 v1.8 实现与验证状态：整页 Rail 调度、terminal-visible 门控和推荐 primary+Logo 门控已自动化通过；multi-owner handle 与真实运行仍开放 | 防止把 Compose effect + Coil 当前行为误报为已完成显式 promotion-without-restart 契约 |
| 2026-07-12 | v1.8 | 将 v1.7 单相邻 MediaRow tracer 范围标记为 Superseded，改为媒体库当前可见优先后的整页逐 Rail 链式预热 | 用户明确最终目标是页面实际渲染的全部图片在后台完成预热，而不是轮到活动窗口才请求；保留 Rail-local ownership，不扩张为跨页面全局 scheduler |
| 2026-07-11 | v1.7 | MediaRow 采用 Rail-local PrefetchPlan、显式 handle、方向感知相邻 Rail 首屏准备 | 成熟体验要求纵向进入前首屏 ready，同时保持滚动即时、请求可取消可观测 |
| 2026-07-11 | v1.6 | 推荐 previous/next/current 改为统一 keyed sibling 集合，pending 目标页跨 settle 保持节点身份 | 相同 key 位于不同 positional 调用点仍会 remount，造成占位背景在 settle 完成时闪一下 |
| 2026-07-11 | v1.5 | 推荐启动预加载拆为全部磁盘 cache-only 并行预热与 miss 项顺序网络加载；v1.4 动画判定保持 | 真实运行发现统一串行磁盘解码落后于首次连续翻页，导致磁盘已有页面仍逐页进入 pending 动画 |
| 2026-07-11 | v1.4 | 推荐轮播动画从 NetworkOnly 修订为 PendingWhenVisible；预加载完成前可见的任何异步来源 success 均过渡，预加载已完成则同步直显 | 用户明确唯一动画条件是翻页到该页时图片尚未从网络/磁盘加载完成，而不是最终 DataSource；v1.3 已废弃 / Superseded |
| 2026-07-11 | v1.3 | 推荐轮播改为仅 NETWORK 完成播放过渡，MEMORY/DISK/local 直显；页面打开后维持顺序后台持久化 | 用户明确本地资源翻页应直接显示，只有目标页网络请求尚未完成时才在网络成功后过渡；避免磁盘命中重复黑到图片动画，同时不引入全量并发下载 |
| 2026-06-29 | v1.0 | 新增图片加载与动画策略决策 | 用户要求统一图片加载体验：首次可见窗口内过渡动画、窗口外预加载、已加载不反复进加载态、推荐页专属策略、失败退避重试；grilling 决策树见 `docs/research/image-loading-strategy-grilling.md` |
| 2026-06-29 | v1.1 | 标注纵向 rail 级预加载为 Stage 8 follow-up | 纵向预加载需跨异构 rail 类型（CategoryRail / WatchHistoryRow / MediaRow）提取预加载图片 URL 并在 LibraryContent 层上提「可见卡片已尝试结束」状态，成本较高；本轮先落地横向 per-rail 预加载，纵向登记到 `docs/stage-follow-ups.md` |
| 2026-06-29 | v1.2 | 修正状态机：内存缓存命中分支移到 `loadImage` 检查之前，命中时无视 `loadImage` 直接渲染 | 纵向快速滚动时 LazyColumn 回收 rail 后重组，`rememberRailImageLoadState` 首帧 `imageLoadKeys` 为空导致 `loadImage=false`，若命中分支在 `loadImage` 检查之后会先显示占位色块、下一帧命中后渲染位图，造成 1 帧闪烁；命中渲染不发请求无开销，应在 `loadImage` 之前 |
