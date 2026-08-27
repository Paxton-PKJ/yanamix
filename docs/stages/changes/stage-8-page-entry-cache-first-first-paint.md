# Stage Change Proposal: 首屏 cache-first ——「先显示本地已有内容，刷新完成后更新」

- 日期：2026-08-24
- 分支：`perf/page-transition-jank`
- 变更等级：**大变更**（跨 4+ feature 模块的 UiState 模型 + 仓储返回契约）
- 调查依据：`docs/fix-reports/stage-8-page-entry-loading-state-investigation.md`（五层根因、行号证据）
- 状态：**Decision 三项已由用户确认（2026-08-24），Option 1 已落地并通过真机验收**（`a0c672c2` / `287c2dc1`）。
  后续由 ADR-0052 / 0053 / 0054 / 0055 / 0056 / 0057 / 0058 逐页扩展，最新进展见下方「已知未覆盖」。

---

## Problem

用户主诉（2026-08-24）：

> 为什么即使本地已经存在页面资源的缓存内容了进入页面还是需要显示加载态，比如媒体库页面 /
> 媒体库详情页面 / 媒体详情页面，即使需要回源，也应该是先显示本地已有内容，再在刷新完成后更新页面吧

这个预期**本来就是既定决策**（ADR-0043 §2「重读期间保留旧内容不闪 Loading」、ADR-0041 §4.5、
`.trellis/spec/backend/network-retry-cache-governance.md` §4「Default stale snapshot → Return stale
value and launch one background refresh」）。但该契约只接到了**手动刷新**与**可见性重读**两条路径，
从未接到**首次进入**路径。有三处结构性障碍使它在今天无法表达：

1. **类型层表达不了「有内容 + 正在加载」。** 四个页面的 `Loading` 都是不带载荷的 `data object`
   （`LibraryUiState.kt:19-29`、`LibraryBrowserUiState.kt:36`、`DetailsUiState.kt:24-26`、
   `LibraryBrowserUiState.kt:41-52`），缓存内容无处安放。唯一通道 `Content.isRefreshing` 只由
   `forceRefresh()` 点亮，而首次加载时手里没有 `Content` 可 `copy`。
   UI 侧也只看标记不看数据（`LibraryBrowserScreen.kt:254-257`）。

2. **仓储层拿不到 freshness，且后台刷新结果永不回传。** `MediaRepository` 全是
   `suspend fun → DomainResult<T>`、零 `Flow`；`cachedLoad`（`CachingMediaRepository.kt:318-351`）
   单值返回，`launchBackgroundRefresh`（`:397-450`）的结果只写 SQLite。
   ⇒ **主诉后半句「刷新完成后更新页面」目前根本不存在**：页面会一直显示陈旧数据直到下次重进。
   ADR-0045 §2 曾明文要求 `Miss` / `Hit(value, freshness)` / `Corrupt(reason)`
   （`docs/adr/0045-...md:31`），**从未落地**——`readCached` 至今返回裸 `T?`，
   `null` 同时表示 miss 与 corrupt。**故本项是补既有 ADR 的欠账，不是新增架构。**

3. **子页 Holder 出栈即销毁 ⇒ 每次进入都是「首次加载」。** `disposeEntry` 在 pop 后 400ms 执行
   （`AppNavigationState.kt:262-265`）。该处注释已自陈团队撞过这个坑：
   「立即释放会导致正在滑出的页面 Holder 被销毁，状态变回 Loading，用户看到"正在加载详情..."」
   ——当时只治了 pop 方向的症状。

## Why It Matters

- 这是**用户主诉里唯一还没被解决的部分**。同轮已落地的 ADR-0051（存储离开主线程）
  只缩短加载态**时长**，不消除加载态**本身**；已落地的详情页去冗余请求只减半详情页首屏延迟。
- 磁盘缓存能力其实已经建好了（SQLite、`CacheScope(serverId, userId)`、完整 query identity、
  12h TTL + SWR、原子快照替换），**只差把 freshness 暴露给上层，以及让 UiState 能承载它**。
- `CachePolicy.CacheOnly` 已存在且语义正好是「命中即返回、保证零网络」
  （`CachingMediaRepository.kt:334`、`:345-346`），但**全仓生产代码零调用**（只有测试在用）。
  即最难的那半已经写好且有测试，缺的是接线与状态建模。

## 已在本轮落地的相邻项（本提案不重复覆盖）

| 项 | 内容 | 落点 |
|---|---|---|
| ① | 详情页 `resolveInitialTarget` 复用手里的 `detail`，去掉冗余的第二次 `details()`（剧集首屏 6 个串行 HTTP → 3 个） | `ResolvePlaybackTargetUseCase` 新增纯函数重载；红→绿回归测试 `DetailsStateHolderTest.seriesFirstLoadResolvesResumeTargetFromTheDetailItAlreadyHas` |
| ② | 仓储读写离开 Compose 主线程 | **ADR-0051**；`CachingMediaRepository.storageContext` |

## ③ 的范围更正（**重要：原拟定的一半是错的**）

原先拟定 ③ 为「媒体库页解串 + **分区页缓存键对齐**」。核对两处 `browse` 调用点后，
**「缓存键对齐」这一半不成立，特此作废**：

| 调用方 | 参数 | 产品用途 |
|---|---|---|
| 根媒体库页 `LibraryStateHolder.kt:256-266` | 每库一次，`sort = CreatedAt/Desc`，`page = PageRequest(limit = 15)`，`recursive` 未传 | 首页每库一条 rail，只要**最新 15 条** |
| 分区浏览页 `LibraryBrowserStateHolder.kt:216-225` | `recursive = true`，`sort = null`，`limit = null` | 整库网格，要**全部条目** |

两个查询**在产品语义上就该不同**，把键改成一样必然改变某一页显示的内容。
调研报告 §4.1 的**事实认定仍然成立**（`browseCacheKey` 把 `recursive` / `sort` / `page.limit`
全编进键 ⇒ 首次进入任何库分区必然 MISS + 真联网），但**结论指向的手段是错的**。
真正的选项只有两条，都不便宜：

- **(a) 根页加载后预取分区页那条查询**：等于为用户可能永远不打开的页面拉整个媒体库，
  违反 AGENTS.md「禁止无依据的保护/预备逻辑」，且放大网络与 DB 写入；**不建议**。
- **(b) 改成「条目仓库 + 客户端排序/截取」**：让整库快照成为唯一事实源，首页 rail 从它派生。
  这才是根治，但它推翻 ADR-0045 §1「canonical endpoint key 由 endpoint semantic version、scope
  和 repository 接受的全部 query/filter/sort/pagination 参数组成」的现行快照模型，属独立大变更。

⇒ 本提案**只保留 ③ 中真正成立的那一半**（媒体库页的串行与失败语义），并把它归入下面的 Phase 2，
因为它需要与 Phase 1 同一套「部分内容」状态建模，单独做会把 UiState 改两遍。

`(b)` 另行登记，不在本提案范围。

## Options

### Option 1 —— 只做「陈旧命中即渲染」（最小可用）

仓储返回值携带 freshness；各 Holder 首次加载在**缓存命中**时直接进 `Content`，
并在 stale 时置 `isRefreshing = true`；后台刷新完成后**通过一个可观察出口**把新值推给 Holder。

- 覆盖：媒体库页（libraries / browse 部分）、分区浏览页（全部 / 类型页签）。
- 不覆盖：媒体详情页（`details` 是实时端点、**无缓存可显示**）、继续播放 / 收藏 / 标签页签。
- 改动面：`MediaRepository` 4 个缓存方法的返回类型 + `CachingMediaRepository` 的 `readCached`
  + 3 个 UiState + 3 个 Holder 的首次加载分支。
- 风险：后台刷新的「可观察出口」是新机制，需定清所有权（谁订阅、何时取消、与
  `DataChangeBus` 的关系）。

### Option 2 —— Option 1 + 媒体详情页的「摘要先渲染」

在 Option 1 之上，让详情页首屏先用**列表页已有的摘要**画出 hero，再用真详情替换。
两条现成路径：

- **(a) 路由多带一个可空 `MediaItem`**。`AppRoute` 刻意不加 `@Serializable`
  （ADR-0033:28，内存 `SnapshotStateList`、无进程死亡恢复需求）⇒ 无序列化障碍。
  但 15 处调用点都要传（`App.kt:1393…1796`），且 `entryHolders` 以路由**值**为键
  ⇒ 摘要进入 key 会改变 holder 复用语义（**必须让摘要不参与 equals/hashCode，否则同一条目
  从不同来源进入会变成两个 holder**）。
- **(b) 给仓储加 `cachedItem(ref): MediaItem?` 直读 `CachedMediaItem` + `CachedMediaImage`**。
  表和 PK `(server_id, user_id, media_id)` 都已就位（`CachedMediaItem.sq:1-23`），只缺一条
  `selectById` 与一个接口方法。但该表语义上是**列表快照的附属表**，
  `deleteUnreferencedByScope`（`:32-39`，调用于 `CachingMediaRepository.kt:707`）会删掉不被任何
  查询快照引用的行 ⇒ 需先决定它是否升格为独立条目缓存（**这会动 ADR-0045 §3 的
  reference-safe cleanup 决策**）。

覆盖面最广（三个主诉页面全覆盖），但引入的决策点也最多。

### Option 3 —— Option 1 + 让子页 Holder 跨 pop 存活

在 Option 1 之上改 `entryHolder` 的释放策略，使「返回后再次进入同一路由」复用已有内容。

- 顺带能修掉 §三 记的 400ms 竞态（pop 后 400ms 内重新 push 同一路由值会拿到正排队等 cancel 的旧
  holder）。
- 但要定「什么时候才真的释放」——不设条数上限/超时是 ADR-0033 §45 的明确决策
  （「入栈保留、出栈释放，不设人为条数上限 / 超时」），改成常驻就必须给出新的回收依据，
  否则就是新的内存增长埋雷。
- 且会撞上既有失败测试 `AppNavigationStateTest.entryHolderScopeCancelledOnPopAndRecreatedFresh`
  （`AppNavigationStateTest.kt:308-325`，它编码的是 `db313377` 之前的旧契约）——那个测试**必须
  在本项中一并更正**，不能继续挂着。

## Decision

**已由用户确认（2026-08-24）。**

1. **取 Option 1**：先做媒体库页与分区浏览页两个列表页。
   **媒体详情页的加载态待后续单独解决**——它是实时端点、本地无缓存，Option 2 的两条路径
   （路由带摘要 / `CachedMediaItem` 升格）各自都要动既有决策，不并入本轮。
   > **后续已完成（2026-08-25，ADR-0053）**：走 Option 2 的候选 (b)。补记两点当时的判断偏差——
   > ① 「本地无缓存」不准确：`details` 端点不缓存，但条目的**摘要行**一直在 `CachedMediaItem` 里；
   > ② 「`CachedMediaItem` 升格要动既有决策」没有发生：只加了读路径，ADR-0045 §3 的
   > reference-safe cleanup 一字未改，行被清掉时接口返回 `NotFound`、页面退回加载态。
2. **freshness 走 sealed `CacheRead`**：落地 ADR-0045 §2 原文
   `CacheRead { Miss; Hit(value, freshness); Corrupt(reason) }`，替掉 `readCached` 现在的裸 `T?`
   （`null` 同时表示 miss 与 corrupt）。
3. **后台刷新结果复用 `DataChangeBus` 回传**：刷新成功后发一类「缓存已刷新」事件，
   订阅方按 cache 身份匹配后重读。**不**给缓存端点加 `Flow`——避免 `MediaRepository`
   出现 suspend / Flow 两套读法，也不必改全部 fake。多一次 DB 读的代价由 ADR-0051
   （读已离开主线程）抵掉。

## Impact

> **⚠️ 落地时的范围收窄（2026-08-24，实施中发现，比本节原估计**小**）**：
> 原估计要改 `MediaRepository` 4 个缓存方法的返回类型以携带 freshness。核对调用面后作废——
> 那 4 个方法有 **12 处生产调用点、跨 6 个模块**（`RealAggregateContentUseCase` / `FavoritesRoute` /
> `SearchRoute` / `ServerManagementStateHolder` / 两个 library holder / `MediaListStateHolder`），
> 其中四处根本不关心 freshness。而**改签名并非必需**：
> - 「命中即刻拿到内容」`cachedLoad` **本来就做到了**（`:346-357` 命中直接 `return Success(cached)`），
>   页面之所以还转圈，是因为 Holder `_state` 初值是 `Loading` 且 `load()` 是协程；
> - 「这次是不是缓存命中」调用方用**已存在的** `CachePolicy.CacheOnly` 即可判定
>   （命中 `Success` / 未命中 `Failure(NotFound)`）；
> - 「刷新完成了」由 Decision 3 的 `DataChangeBus` 送达，不需要返回值携带。
>
> ⇒ **公开签名不变，12 处调用点与全部 fake 均不受影响。** `CacheRead` 按 Decision 2 落在
> **data 层内部**（`shared/data/.../cache/CacheRead.kt`），修掉 `readCached` 返回裸 `T?`、
> `null` 同时表示 miss 与 corrupt 的隐患。
>
> 与 ADR-0045 §2 原文的一处偏离已记在 `CacheRead.kt` 的 KDoc：`Hit` **不带** freshness，
> 因为 freshness 要再查一次 `CacheMetadata`，而 `cachedLoad` 本就按 `CachePolicy` 决定要不要查
> （`CacheOnly` 从不判陈旧），塞进 `Hit` 会无条件多查一次、改变既有查询次数。

**受影响 Stage / 文档**：Stage 8；ADR-0045（§2 落地、可能动 §3）、ADR-0041（若走 `DataChangeBus`
回传则需 Amendment）、ADR-0043（`forceRefresh` 与新首屏路径的关系）、ADR-0033（若取 Option 3）。

**受影响模块 / 文件**（按 Option 1 计）：

| 层 | 文件 |
|---|---|
| domain | `repository/MediaRepository.kt`（4 个缓存方法返回类型）、可能新增 `media/CacheRead.kt` |
| data | `media/CachingMediaRepository.kt`（`cachedLoad` / `readCached*` / `launchBackgroundRefresh`） |
| feature | `library/LibraryUiState.kt` + `LibraryStateHolder.kt`；`library-browser/LibraryBrowserUiState.kt` + `LibraryBrowserStateHolder.kt` + `MediaListStateHolder.kt` |
| ui | `library/LibraryScreen.kt`、`library-browser/LibraryBrowserScreen.kt` 的加载分支 |

Option 2 追加 `app-shell/route/AppRoute.kt` + `App.kt` 15 处调用点（或 domain/data 的
`cachedItem`）+ `feature/details/*`。
Option 3 追加 `app-shell/navigation/AppNavigationState.kt` + `AppNavigationStateTest.kt`。

**契约影响**：`MediaRepository` 是 domain 层接口，改返回类型会波及全部 fake
（`data/fake/FakeRepositories.kt` 以及各 feature 测试里的内联 fake，至少 6 处）。

## Follow-up Tasks

- [x] 用户确认 Decision 三项（2026-08-24）
- [x] 落地 Decision 2：data 层内部 `CacheRead{Miss|Hit|Corrupt}`
- [x] 落地 Decision 3：`DataChangeEvent.CachedContentRefreshed(serverId, kind)` +
      `launchBackgroundRefresh` 成功后 emit
- [x] 三个 holder 接线（`LibraryStateHolder` / `LibraryBrowserStateHolder` / `MediaListStateHolder`）：
      收到事件后以 `CacheOnly` 静默重读（零网络），不进 Loading、不置 `isRefreshing`
- [x] 三处进页面 spinner 加 `visibilityDelay = 150ms`（沿用 `ServerManagementScreen` 既有约定与同一数值）
- [x] 更新 Stage Plan（`docs/stages/stage-8-ui-navigation-plan.md`）Revision History（v1.240，
      详细留痕见 `stage-8-ui-navigation-history.md`）
- [x] ~~更新 `docs/current-status.md`~~ — 本仓无此文件，状态留痕统一走 `stage-8-ui-navigation-history.md`
- [x] **真机验收（2026-08-24，用户确认通过）**：进入媒体库 / 分区浏览时缓存命中不再闪转圈；
      陈旧数据在后台刷新完成后就地更新（不闪、不转圈）。⇒ **主诉那句话的两半在这两个页面上都成立了。**
- [x] ③ 折入项的**首屏时机那一半已做**（2026-08-25，ADR-0052）：`watchHistory` 转为「缓存 + TTL=0」，
      媒体库页冷启动/切服务器不再整页转圈。**失败语义那一半仍未做**（见下方「已知未覆盖」第 1 条）
- [x] `LibraryStateHolder` 补 `loadJob` / `loadGeneration`（`.trellis/spec/frontend/request-ownership.md`，
      与 ADR-0052 同轮落地）
- [x] 单独登记选项 (b)「条目仓库 + 客户端排序/截取」，勿与本提案混做 —— 已登记于
      `docs/stage-follow-ups.md`「待分配阶段」，条目原文含「须单独立项」与「不要用『根页预取分区页那条查询』代替」两条边界

## 落地记录（2026-08-24）

| 项 | 落点 |
|---|---|
| `CacheRead` | `shared/data/.../cache/CacheRead.kt`；三个 `readCached*` + `cachedLoad` 改为消费三态 |
| 事件 | `DataChangeEvent.CachedContentRefreshed` + `CachedContentKind{Libraries,Latest,Browse,Genres}`（domain 层） |
| emit | `CachingMediaRepository.launchBackgroundRefresh` 成功分支 |
| 媒体库页 | `LibraryStateHolder.observeDataChanges` 新增分支 + `reloadFromCacheSilently()` + 抽出 `sectionQuery()` |
| 分区浏览页 | `LibraryBrowserStateHolder` 注入 bus + `reloadSelectedTabFromCacheSilently()` + `LibraryBrowserTab.cachedContentKind()` |
| 下钻列表页 | `MediaListStateHolder` 注入 bus + 抽出 `buildQuery()` + `reloadFromCacheSilently()` |
| spinner | `LibraryScreen`（1 处）+ `LibraryBrowserScreen`（3 处），常量 `PageEntryLoadingIndicatorDelay` |
| 其余四处 `when` | `DetailsStateHolder` / `FavoritesRoute` / `AggregateFavoritesRoute` / `AggregateHistoryRoute` 补显式 `false`/`Unit` 分支——它们读的都是实时端点，与缓存刷新无关 |

**收敛方式**：每个 holder 一个 `cacheReloadJob`，「已在重读中就不再启动」。
一次 `load()` 会触发 N 条同类查询各自的后台刷新、于是来 N 个事件，靠这个自然收敛。
**未引入任何时间阈值、次数上限或节流**（AGENTS.md 禁止）。

**三处刻意的收窄（媒体库页）**：① 静默路径完全不碰 `watchHistory`——它是实时端点且**忽略
`cachePolicy`**，走它就会发网络请求；② 不重读 `libraries`、不重跑 `reconcile`——后者在 `changed` 时
会**回写偏好**，静默路径不该带写副作用；③ 任一库读不到缓存就整体放弃，不做部分替换，
避免某几个 rail 换新、其余留旧的错位。

> **2026-08-25 更正（ADR-0052）**：上面的收窄 ① **已作废**。`watchHistory` 转为缓存端点后，
> `CacheOnly` 读它同样零网络，故静默路径改为**把每库 rail 与继续观看当作同一份快照一起读回、一起提交**。
> 必须一起提交而非只换 rail：继续观看是推荐定稿池的输入（`推荐 → hero → coverSeed → 场景主题`），
> 两者不同步会让推荐轮播跳变、进而触发 480ms 全色板动画（缺陷 B-2 一族）。收窄 ②③ 不变。

### 验证

- **Passed** — `:shared:data` 227、`:shared:feature:library` 81、`details` 63、`favorites` 22 全绿；
  `:shared:app-shell:compileKotlinDesktop`、`:shared:data:compileAndroidMain`、
  `:shared:feature:library-browser:compileAndroidMain` 通过。
- **Passed（含变异验证）** — 新增
  `LibraryStateHolderTest.cachedContentRefreshedSilentlyReplacesRailsWithoutLoadingOrNetwork`：
  断言事件到达后 rail 换成新快照、状态**始终停在 Content**（不回 Loading、`isRefreshing` 仍为 false）、
  `browse` 走的是 `CacheOnly`、且 `watchHistory` 调用次数**未增加**。
  把 `CacheOnly` 改成 `Default` 该例即失败 ⇒ 它确实钉住了「零网络」这条语义。
  一并修正 `TestDataChangeBus` 的 `extraBufferCapacity`（原为 0，`tryEmit` 会静默丢事件、
  使任何依赖投递的测试假绿）。
- **既有失败** — `AppNavigationStateTest.entryHolderScopeCancelledOnPopAndRecreatedFresh`
  （编码 `db313377` 之前的旧契约），本轮未碰 `AppNavigationState`。
- **✅ Passed — 真机验收（2026-08-24，用户确认）**：缓存命中进页面不再闪转圈；
  停留在页面上时陈旧数据在后台刷新完成后就地更新。这两条正是主诉「先显示本地已有内容，
  再在刷新完成后更新页面」的两半，在媒体库页与分区浏览页上均已成立。

### 已知未覆盖（本轮**没有**解决的部分）

1. ~~**媒体库页首屏仍等 `watchHistory`**（③ 折入项）~~ — **首屏时机那一半已由 ADR-0052 解决**
   （2026-08-25）：`watchHistory` 转为「缓存 + TTL=0」，冷启动/切服务器可从磁盘立刻取得整条依赖链的输入。
   ~~**仍未解决的是失败语义**：`load()` 任一步失败依旧整页 `Error`、丢掉缓存里已有的分区——
   要修它需要「部分内容」这一状态形态，与首屏时机是两件事。~~ **已于 2026-08-26 解决**：
   多库加载时成功分区进入 `LibraryUiState.Partial` 并保留，失败分区错误显式展示；全部分区失败仍为整页 `Error`。
2. ~~**媒体详情页完全未动**（Decision 1 明确排除）：`details` 是实时端点、本地无任何缓存。~~
   — **已由 ADR-0053 解决**（2026-08-25）。本条的理由**只有前半句成立**：`details` 端点确实仍不缓存，
   但「本地无任何缓存」不成立——`CachedMediaItem`（主键含 media_id）里一直有该条目的**摘要行**，
   缺的只是读入口。ADR-0053 加了条目级零网络读 `CachedMediaSummarySource`，首屏先画摘要态、
   `details()` 到达后原子替换；并顺带把 `is_favorite` 补进缓存（此前被静默丢弃）。
   走的是本文件 Option 2 的候选 (b)，否决 (a) 的理由见 ADR-0053 §Alternatives 1。
3. **首次进入某个库分区仍必然 MISS + 真联网**（§八之三 的缓存键错配，手段另议）。
4. ~~**收藏 / 聚合收藏 / 聚合历史三页未动**~~ — **已由 ADR-0054 解决**（2026-08-25，用户追加点名）。
   `favorites` 的**媒体路径**转为「缓存 + 永远重新校验」（演员路径仍不缓存，Person 无表可存）；
   聚合历史页本来就有缓存（ADR-0052），缺的只是 `CachedContentRefreshed` 接线与 `CachePolicy` 通道。
   顺带修掉 ADR-0052 引入的两处在架缺陷：缓存丢集归属使继续观看卡说错标题、点进「集型详情页」；
   聚合链路无 `CachePolicy` 通道使手动刷新拿缓存冒充成功。**未做的只剩搜索一线。**
   2026-08-26 另修复聚合收藏/聚合历史分区在 Loading/Degraded 空结果时清空既有 items 的问题；单服务器收藏的隐藏上下文失败仍需独立设计。
5. **搜索页 / 聚合搜索页仍未动**：关键词维度无限，缓存命中率低且需要先定关键词快照的淘汰策略。
   已登记 follow-up。

### 后续增补（2026-08-26，ADR-0055 / 0056 / 0057 / 0058）

本提案 Option 1 只覆盖两个列表页的**首屏**。详情页的**下半页**（季 / 集 rail / 演职人员 / 章节 /
外部链接 / 选轨胶囊 / 媒体信息栏 / 跨服判同）在 ADR-0053 之后仍必等一次完整往返，
已由这一轮四份 ADR 收口。它们不改本提案的 Decision，仅扩大覆盖面，登记于此以免本文件继续滞后：

| ADR | 收的是哪一项 | 手段 |
|---|---|---|
| 0055 | 跨服判同栏进页面即转圈 + 扇出 N 条搜索 | 新增 `CrossServerMatchState.Idle`，改**用户点按钮才查**。该项**结构上不可缓存**（问的是别台服务器的当前状态），故不是缓存问题而是「不该默认发生」 |
| 0056 | 详情页下半页（`details` 独有的字段）等一次往返；剧集等 3 个串行 HTTP | 新表 `CachedMediaDetail` 存整份 `MediaDetail` JSON；季/集子请求改并发（3→2 往返） |
| 0057 | 选轨胶囊三段 + 媒体信息栏等一次 `PlaybackInfo` | 新表 `CachedPlaybackTracks` 只存**文件固有属性**；新增 `CapsulePhase.CachedPreview`，缓存态可看不可点 |
| 0058 | （修在架缺陷）加载轴每次提交都把选轨轴七个字段重建为默认值 | 选轨字段归选轨轴所有、加载轴按 `playbackTargetRef` 继承；`shouldResolveTracks` 改读入参而非 `_state` |

**三条口径不得写歪**（回写其他文档时同样适用）：

1. **「`details` 进缓存」不等于「`details` 变成 cache-first 端点」。** ADR-0056 §4 / ADR-0057 §8 均明确：
   `details()` 与 `resolvePlayback()` **仍每次回源**，不接 `cachedLoad`、不设新鲜窗口、不做 SWR、
   不发 `CachedContentRefreshed`。两张新表的角色只是**首帧填充**，陈旧窗口就是一次往返。
   ⇒ 本文 Decision 2/3 的机制（`CacheRead` 三态、`DataChangeBus` 回传）对这两张表**不适用**。
2. **两张新表都不参与 ADR-0045 §3 的 reference-safe cleanup**（与 `CachedMediaItem` 不同），
   只因**退出服务器 / 清空缓存**而消失，两条路径已接 `SqlCacheLifecycle`。
3. **`Hit` 仍不带 freshness** 这条偏离未变（见上方 Impact 的引用块），两张新表用的是各自的
   `payload_version` 版本闸：版本不等按 `CacheRead.Miss` 处理（**不是** `Corrupt`）。

这一轮遗留（均已登记 `docs/stage-follow-ups.md`）：四份 ADR 的**真机验收**（0055 待人工测试，
0056/0057/0058 未做）、ADR-0057 缺 holder 级与 UI 级测试、「清空选轨轴」收敛成具名函数、
电影/单集在摘要态提前发起选轨、ADR-0055 两条明确不做项（不加「总是自动查找」开关、不做「查过就记住」）。
