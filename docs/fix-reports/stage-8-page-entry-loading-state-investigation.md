# Stage 8 调研：进入页面为何在本地已有缓存时仍显示加载态（2026-08-24）

本文件是「页面进入加载态」这一问题类的**唯一入口与现状台账**。它与
`stage-8-page-transition-jank-ledger.md` 是同一主题（页面切换体验）的两个正交面：

| 台账 | 关心什么 | 度量 |
|---|---|---|
| `stage-8-page-transition-jank-ledger.md` | 过渡动画的**帧耗时**（B 动画期掉帧 / C1·C2 启动长帧） | 毫秒 / 掉帧率 |
| **本文件** | 过渡结束后目标页**显示的是加载态还是内容** | 有无转圈 / 首屏可见内容 |

- 分支：`perf/page-transition-jank`
- 用户主诉原文（2026-08-24）：

  > 为什么即使本地已经存在页面资源的缓存内容了进入页面还是需要显示加载态，比如媒体库页面 /
  > 媒体库详情页面 / 媒体详情页面，即使需要回源，也应该是先显示本地已有内容，再在刷新完成后更新页面吧

- 归入本分支的理由（用户明确指定）：**切换到新页面后看到的加载态也是页面切换体验的一部分**。
  另有一条技术接点见 §六——数据层读路径跑在 Compose 主线程，与台账 C1/C2 的时间窗重合。
- 相关 ADR：ADR-0041（数据变更总线 + SWR）、ADR-0043（三平台手动刷新 + holder `forceRefresh` 契约）、
  ADR-0045（缓存身份与快照语义）、ADR-0033（Nav3 与 holder 生命周期）
- 相关 spec：`.trellis/spec/backend/network-retry-cache-governance.md`、
  `.trellis/spec/frontend/request-ownership.md`

---

## 〇、先读这一节：用户要的东西**本来就是既定设计**

ADR-0043 §2 已经写明 holder `forceRefresh()` 的契约：

> 当前为 **Content 态**：置 `isRefreshing = true`，以 `preserveOnError = current` 重读；
> **重读期间保留旧内容不闪 Loading**。

ADR-0041 §4.5 同样规定重读失败「保留旧数据 + 保留脏标记」。`.trellis/spec/backend/network-retry-cache-governance.md`
§4 的错误矩阵里也有「Default stale snapshot → Return stale value and launch one background refresh」。

⇒ **「先显示本地已有内容」不是新需求，是已接受的决策。** 问题在于：

> **这套契约只接到了「刷新」与「可见性重读」两条路径，从未接到「首次进入」路径。**

原因很直接——首次进入时 holder 是新建的，`_state` 是 `Loading`，**手里没有可 `preserve` 的旧内容**。
`ADR-0043` 的第 2 条自己就写了这个退化分支：「当前为**非 Content 态**（Loading / Error）：
退化为整页 `load()`」。

而「刷新完成后更新页面」这后半句**目前根本不存在**（§二）。

---

## 一、根因一 · 类型层：「有缓存内容 + 正在刷新」无处安放

四个受影响页面的 UiState 全是互斥 sealed，`Loading` 都是**不带载荷的 `data object`**：

| 页面 | 路由 | `_state` 初值 | `Loading` 定义 |
|---|---|---|---|
| 媒体库 | `AppRoute.Library` | `LibraryStateHolder.kt:55` | `LibraryUiState.kt:19-29` |
| 分区浏览（用户口中的「媒体库详情」） | `AppRoute.LibraryBrowse` | `LibraryBrowserStateHolder.kt:32` | `LibraryBrowserUiState.kt:36` |
| 媒体详情 | `AppRoute.Details` | `DetailsStateHolder.kt:61` | `DetailsUiState.kt:24-26` |
| 下钻列表 | `AppRoute.MediaList` | `MediaListStateHolder.kt:27` | `LibraryBrowserUiState.kt:41-52` |

`Loading` 态下**没有数据槽位**，缓存内容即使已经拿到也无处可放。唯一的「有内容 + 在加载」通道是
`Content.isRefreshing`（`LibraryUiState.kt:25`），而它只由 `forceRefresh()` 点亮
（`LibraryStateHolder.kt:174-186`、`MediaListStateHolder.kt:56-66`、
`LibraryBrowserStateHolder.kt:61-71`、`DetailsStateHolder.kt:255-263`）。

渲染侧同样是「**标记为真就转圈**」，不是「无数据才转圈」：

- `LibraryScreen.kt:217-246`：对 state 类型的互斥 `when`，`Loading` → 整页 `LoadingState`
- `LibraryBrowserScreen.kt:121`：整页 `LoadingState`
- `LibraryBrowserScreen.kt:254-257`：内容区第二段 `LoadingState`，判据只有
  `content.loadingTab == selectedTab`，**完全不看 `content.allItems` 是否已有值**
- `DetailsScreen.kt:259-261`：整页 `LoadingState`

补充事实：

- 全仓**无骨架屏、无 shimmer**（生产代码 `fun *Shimmer|*Skeleton` 零命中）。
  `LoadingState` = 居中 48dp `CircularProgressIndicator` + 文案（`LoadingState.kt:48-67`）。
- `LoadingState` **有** `visibilityDelay` 抑制短闪（`LoadingState.kt:29-43`），
  但全仓只有 `ServerManagementScreen.kt:181,263` 用了；上述四个页面全是默认 `Duration.ZERO`，
  **第一帧就画转圈**。
- Loading 态下连页头都没有：`LibraryScreen.kt:251-266` 的 `ServerBadge`（含刷新按钮）
  只在 `Content || Empty` 时渲染 ⇒ 媒体库 Loading 期整屏只有一个转圈。

---

## 二、根因二 · 仓库层：SWR 的「revalidate」结果永不回传调用方

`MediaRepository` 全部是 `suspend fun → DomainResult<T>`，**零 `Flow`**
（`MediaRepository.kt:30-117`）。生产实现只绑定 `CachingMediaRepository`（`DataModule.kt:170-179`，`single`）。

编排核心 `cachedLoad`（`CachingMediaRepository.kt:318-351`）：

```
ForceRefresh          → refresh(key)，等网络                    (:328-331)
cached != null        → 立刻 return Success(cached)              (:332-344)
    其中若 isStale    → launchBackgroundRefresh(...)，不 await   (:334-337)
cached == null        → refresh(key)，等网络                     (:345-350)
```

- **物理上不可能两段式发射**：函数体只有 `return`。
- **过期也返回旧值**（`:343`），这是标准 SWR，语义正确。
- **但后台刷新的结果没有任何回传通道**：`launchBackgroundRefresh`（`:397-450`）在独立
  `refreshScope`（`DataModule.kt:175`，`Dispatchers.IO`）里跑，结果只写 SQLite + 记一条 Debug 日志
  （`:414-427`）。

⇒ **「刷新完成后更新页面」这后半句今天不存在。** 页面会一直显示陈旧数据，直到下次重新
`load()` 才看到新值。这是用户主诉的**镜像缺陷**：一边是「有缓存却不显示」，另一边是
「显示了缓存却永不更新」。

### 欠账：ADR-0045 §2 要求过 `Hit(value, freshness)`，从未落地

ADR-0045 §2（`docs/adr/0045-...md:31`）原文要求「内部 read result 区分 `Miss`、`Hit(value, freshness)`、
`Corrupt(reason)`」。代码现状：

- `readCached` 返回**裸 `T?`**（`CachingMediaRepository.kt:324` 签名、`:469-482` 实现），
  `null` 同时表示 miss 与 corrupt，**无法区分**
- 「合法空快照」靠一个补丁区分：行为空但 metadata 存在 → 返回 `emptyList()`（`:505-506`
  `emptyListIfSnapshotExists`）
- freshness 只以私有 `isStale()`（`:454-458`）存在，**不出仓库边界**
- 命中/陈旧/未命中只以日志 extras 暴露（`CACHE_RESULT_HIT_FRESH` / `HIT_STALE` / `MISS`，`:338-342`、`:356-385`）

⇒ 上层**拿不到**「这份数据是缓存的 / 陈旧的 / 正在后台刷新」。
故补齐它**不是新增架构，是既有 ADR 的欠账**。

TTL：`cacheMaxAgeMs = 12 * 60 * 60 * 1000L`（`:72`），DI 未覆盖 ⇒ 生产值即 12h。
metadata 缺失即视为 stale（`:456`）。后台刷新按 cacheKey 用 `Mutex` + `MutableSet` 去重
（`:75-76`、`:409-410`、`:447`；单测 `CachingMediaRepositoryTest.kt:501`）。

---

## 三、根因三 · 生命周期：子页每次进入都是「首次加载」

`entryHolder` 按**路由值**（`AppRoute` 是 data class，结构相等）缓存 holder
（`AppNavigationState.kt:126-139`），命中即复用、不重跑 factory（注释 `:120`）。

| 操作 | 代码 | 对 holder 的影响 |
|---|---|---|
| push 子页 | `:181-186` | 只 `stack.add`，**不动 entryHolders**，被覆盖页 holder 全部存活 |
| **栈内 pop** | `:257` + `:262-265` | `holderScope.launch { delay(400); disposeEntry(popped) }` ⇒ **销毁，延后 400ms** |
| `replaceCurrent` | `:229` | **立即**销毁 |
| `clearToRoot`（换服务器 `:276-278`） | `:313-318` | **立即**销毁 |
| 切标签 | `:162-180` | **不销毁** |
| `navigateToInTab` | `:204-210` | **不销毁** |

⇒ 从分区浏览/详情 pop 回去，400ms 后其 holder 被销毁；**再次进入同一路由值 = 全新 holder =
`_state = Loading` + `init` 重跑 `load()`**（`LibraryBrowserStateHolder.kt:35-37`、
`DetailsStateHolder.kt:89-95`）。

### 团队已经撞过这个坑，只治了症状

`AppNavigationState.kt:260-261` 注释原文：

> 延迟释放该条目的 feature Holder，等待 pop 动画完成（典型动画时长 300ms，预留 400ms）。
> **立即释放会导致正在滑出的页面 Holder 被销毁，状态变回 Loading，用户看到"正在加载详情..."。**

来源 commit `db313377`「fix(app-shell): 延迟释放 Holder 避免返回动画期间页面闪现加载态」（2026-07-27）。
⇒ **治了 pop 方向的症状（滑出页闪 Loading），没治 push 方向的病因（进入页必 Loading）。**

### 根标签页不同：holder 常驻

根标签 holder 在 `AppShell` 函数体内 `remember`（在 `AnimatedContent` 之上），不走 `entryHolder`：
`libraryHolder` 在 `App.kt:901-911`，`remember` key 含 `activeServer?.id` / `activeServer?.loggedIn`。

⇒ **媒体库页普通标签往返不会重载、不闪 Loading。** 它的 Loading 只出现在
**冷启动首次进入**与**切服务器 / 重登之后**。切服那条已单独登记在
`docs/stage-follow-ups.md`（ADR-0044 v1.1 §5.3 Option B：现用 `AnimatedContent` 淡化，
根因仍是 holder 被 keyed-remember 重建回 Loading）。

### 未登记的竞态（推断，未实测）

`AppRoute.Details` 等是 data class，`entryHolders` 以值相等为键。若在 pop 后 400ms 内**再次 push
同一路由值**，`entryHolder`（`:127-130`）会返回那个**正排队等 cancel 的旧 holder**，随后
`delay(400)` 到期把它的 scope 取消 ⇒ 屏上的新条目持着已死作用域。`disposeEntry`（`:142-144`）
没有「该键是否已被重新占用」的校验。

同类问题已在别处被绕过：ADR-0049（`docs/adr/0049-...md:110`）记「`disposeEntry` 为保住 pop 动画
又延迟 400ms 才取消其作用域。期间两个 Holder 各持一份订阅、各自重读 2000 条重建整棵树」。

⚠️ 既有失败测试 `AppNavigationStateTest.entryHolderScopeCancelledOnPopAndRecreatedFresh`
（`AppNavigationStateTest.kt:308-325`，失败点 `:318`）编码的正是 `db313377` **之前**的旧契约
（pop 即刻释放）。`db313377` 只改 main 源、未更新测试。**任何改动 pop 释放时机的工作都会撞到它**，
且不可把它当作当前行为的说明。它是台账 §八登记的既有失败之一。

---

## 四、根因四 · 缓存覆盖面：只有 4 个端点有缓存，且键还错配

`.trellis/spec/backend/network-retry-cache-governance.md` §3 原文：
「only libraries/latest/browse/genres currently use the 12-hour TTL + SWR policy」。核对代码一致：

| 走 `cachedLoad` | 行号 |
|---|---|
| `libraries` | `CachingMediaRepository.kt:78` |
| `latest` | `:105` |
| `browse` | `:140` |
| `genres` | `:151` |

| **每次调用必发网络**（ADR-0041:13 称「实时端点」） | 行号 |
|---|---|
| `collectionCounts` | `:89-95` |
| `lastPlayedDate` | `:97-103` |
| **`watchHistory`** | `:132-138` |
| `tags` | `:163-170`（`:162` 注释自陈「当前不缓存」） |
| `search` / `searchResults` / `searchSuggestions` / `searchFilterOptions` | `:172` / `:194` / `:211` / `:219` |
| `findByExternalIds` | `:182-192` |
| **`favorites`** | `:203-209`（ADR-0037 明确不缓存）——**媒体路径已于 ADR-0054、演员路径已于 ADR-0059 转为「缓存 + TTL=0」，本行已完全过时** |
| **`details`** | `:227-233`——**端点语义仍每次回源（ADR-0056 §4 明文不接 `cachedLoad`），但成功后写入 `CachedMediaDetail`，供下次进入填首帧** |
| `personDetails` | `:236-242`——**同 `details`：语义仍每次回源（ADR-0059 §3），但成功后写入 `CachedPersonDetail`** |

> **补记（2026-08-26，ADR-0056 / ADR-0057）**：本节表格描述的是**端点是否走 `cachedLoad`**，
> 这个口径下 `details` / `resolvePlayback` 至今都是「每次回源」，上表无需改判。但**「有没有本地数据可画首帧」
> 是另一件事**，两者已经分离：`CachedMediaDetail`（整份 `MediaDetail` JSON）与 `CachedPlaybackTracks`
> （`MediaSources[].MediaStreams` 的文件固有属性）在写侧落盘、由 `CachedMediaSummarySource.cachedDetail()`
> 与 `CachedPlaybackTracksSource.cachedPlaybackTracks()` 零网络读出。两表都**不参与** ADR-0045 §3 的
> reference-safe cleanup，只因退出服务器 / 清空缓存而消失。⇒ 读本节时不要把「不走 `cachedLoad`」
> 读成「本地没有东西可画」。

⇒ **媒体详情页压根没有本地缓存可显示。** 这是有意决策（ADR-0041:13、`stage-8-ui-navigation-history.md:2371`
「列表/目录读缓存 12h SWR，单条详情不缓存」），不是漏做。

> **本节结论已部分作废 / Superseded（2026-08-25，ADR-0053）**：`details` 端点确实仍不缓存，这句仍成立；
> 但「没有本地缓存可显示」不成立——`CachedMediaItem` 里就有这个条目的**摘要行**（列表快照写下的），
> 缺的只是读入口。本轮加了条目级读并让首屏先画摘要，见 §八之六。

### 4.1 分区浏览页用不上根页刚预热的数据（缓存键错配）

`browseCacheKey`（`:741-766`）把 `recursive` / `sort.field` / `sort.direction` / `page.offset` /
`page.limit` 全编进键：

| 调用方 | 参数 | 键 |
|---|---|---|
| 根媒体库页 `LibraryStateHolder.kt:256-275` | `sort=CreatedAt/Desc`, `limit=15`, `recursive` 未传 | `browse:v7:{srv}:{usr}:{lib}::Movie,Series::CreatedAt:Descending:0:15:false` |
| 分区浏览页 `LibraryBrowserStateHolder.kt:216-225` | `recursive=true`, `sort=null`, `limit=null` | `browse:v7:{srv}:{usr}:{lib}::Movie,Series:true:::0::false` |

⇒ **两键必然不同，首次进入任何库分区都是 cache MISS + 真联网**，哪怕根页刚把该库前 15 条缓存好。

### 4.2 分区浏览页各页签的缓存能力不同

| 页签 | 方法 | 有缓存？ |
|---|---|---|
| 全部 / 合集 / 文件夹 | `browse()` | ✅ 12h SWR |
| 类型 | `genres()` | ✅ 12h SWR |
| 继续播放 | `watchHistory()` | ✅ **自 ADR-0052 起**：缓存 + TTL=0（永远重新校验）。本表原值 ❌ 已过时，见 §八之五 |
| 收藏 | `favorites()` | ✅ **自 ADR-0054 起**：媒体路径缓存 + TTL=0（演员路径仍不缓存）。本表原值 ❌ 已过时，见 §八之七 |
| 标签 | `tags()` | ❌ |

### 4.3 缓存介质与生命周期（这部分是好的）

- **磁盘 SQLite** `yanamix_cache.db`（`desktopMain/CacheDriverFactory.kt:8-18`、
  `androidMain/CacheDriverFactory.kt:9-17`），**跨进程重启、跨页面销毁都在**
- `CacheScope(serverId, userId)` + 完整 query identity 入键（ADR-0045 §1，已落地）
- 只在删服务器 / 设置页 clear-all 时清（`SqlCacheLifecycle.kt:9-31`），登出不清
- **无 Paging3**（全仓无 `androidx.paging` 依赖）；分页只是 `PageRequest(offset, limit)` 参数入键，
  每个组合是一条独立整页快照，写入 `deleteByCacheKey` + 全量重插（`:603`、`:641-647`）

---

## 五、根因五 · 串行编排：最快能画的东西在等最慢的一环

### 5.1 媒体库页：第一个 await 就是不缓存的端点

`LibraryStateHolder.load()`（`:193-288`）顺序 await：

```
1. watchHistory(...)          ← 不缓存，必联网          :206-219
2. libraries(...)             ← 走缓存                  :221
3. categoryPreferenceRepo.get()                         :237
4. N × browse(...)            ← 走缓存，每库一次、串行   :256-275
5. resolveAttribution(...)    ← 逐条目串行，可能联网     :280 / :513-532
6. _state.value = buildContentState()   ← 唯一一次内容发射  :287
```

⇒ **即使 2 和 4 全部命中缓存，整页也必须等第 1 步一次网络 RTT。**
且 `fail()`（`:201-204`）在首次加载路径下直接整页 `Error`（`:216-218`、`:224-227`、`:269-272`）
⇒ **任一步失败，缓存里明明有的分区数据一条都不显示。**

### 5.2 分区浏览页：整库一次拉完，无分页

`loadAllItems()`（`LibraryBrowserStateHolder.kt:216-225`）不传 `page` ⇒
`PageRequest` 默认 `offset=0, limit=null` ⇒ 无上限。

另有一层 holder 内进程内缓存 `loadTabCached()`（`:180-206`），判据是
`cached(next) != null` 即当前 holder `_state` 里的字段。新建 holder 时全字段默认 `null`
（`LibraryBrowserUiState.kt:22-28`）⇒ **进入时这条捷径 100% 不命中**，它只服务于同一 holder
存活期内的页签来回切。

### 5.3 媒体详情页：路由丢弃摘要 + 剧集串行 6 个 HTTP

**（a）导航参数只带 ref。** `AppRoute.kt:29`：

```kotlin
data class Details(val mediaRef: MediaRef, val playbackTargetRef: MediaRef? = null) : AppRoute
```

15 处调用点无一例外只传 ref（`App.kt:1393,1395,1412,1431,1447,1450,1467,1470,1485,1487,1584,1656,1705,1707,1796`）。

而上一页手里的 `MediaItem`（`MediaItem.kt:8-29`）已含 `title` / `images` / `productionYear` /
`productionEndYear` / `communityRating` / `contentRating` / `genres` / `tags` / `watchedState` /
`episodeCount` / `overview` / `runtime`。对照 hero 区实际需要的字段
（`DetailsScreen.kt:383-424` → `DetailsHeroBackdrop:681` / `DetailsLogoText:809` /
`DetailsMetaLine:887` / `DetailsGenreRow:950`）：**足够立刻把 hero 背景图 + 标题 + 元信息行 +
流派链全部画出来**。`MediaDetail`（`MediaDetail.kt:10-39`）相对 `MediaItem` 只多出
`seriesId / externalIds / externalLinks / credits / seasons / episodes / chapters / dateCreated`，
都是首屏下方或次要区块。

`AppRoute` 刻意不加 `@Serializable`（ADR-0033:28，内存 `SnapshotStateList`、无进程死亡恢复需求）
⇒ 往路由里塞一个可空摘要**没有序列化障碍**。

**（b）磁盘上其实已有按 id 索引的摘要表，但上层读不到。**
`CachedMediaItem.sq:1-23` 的 PK 是 `(server_id, user_id, media_id)`，含 title/type/overview/
runtime_ms/production_year/episode_count/community_rating/genres/content_rating/tags，配套
`CachedMediaImage.sq` 存海报 URL。但 `selectByIds` 的唯一生产调用点是
`CachingMediaRepository.kt:473`（`readCachedItems`），**必须先经某个列表查询快照
`CachedQueryResult.selectByKey` 拿 id 列表**，没有「给我 mediaId=X 那一行」的入口。
且 `deleteUnreferencedByScope`（`CachedMediaItem.sq:32-39`，调用于 `:707`）会删掉不被任何查询
快照引用的行 ⇒ 语义上它是列表快照的附属表，不是独立条目缓存。

> **已落地（2026-08-25，ADR-0053）**：本节指出的「缺一个按 mediaId 直取的入口」就是本轮补的东西——
> 新增窄接口 `CachedMediaSummarySource.cachedSummary(ref)`。**行的生命周期仍由列表快照拥有**
> （ADR-0045 §3 的 reference-safe cleanup 一字未改）：行被清掉时接口返回 `NotFound`，
> 详情页退回自己的加载态。所以「它是列表快照的附属表」这句判断依然正确，只是不妨碍读它。

**（c）已验证缺陷：剧集的 `details()` 被打两遍。**

`DetailsStateHolder.resolveInitialTarget(detail)`（`:697-721`）**手里已经握着 `detail`**
（`:701`、`:716`、`:719` 都在读 `detail.episodes`），却在 `:708` 调
`resolvePlaybackTargetUseCase.resolve(ref)`；后者：

```kotlin
// RealResolvePlaybackTargetUseCase.kt:14-18
override suspend fun resolve(ref: MediaRef): DomainResult<MediaRef> =
    when (val result = mediaRepository.details(ref)) {          // ← 同一 ref，第二次全量拉
        is DomainResult.Success -> DomainResult.Success(result.value.resolveTargetRef(ref))
```

`resolveTargetRef`（同文件 `:20-28`）是**纯函数**，只在 `episodes` 上按
`watchedState.lastPlayedDate` 挑最大者、否则取季/集序最小者。而 `details` 无缓存
⇒ 这是真真切切的第二轮 3 个 HTTP（`EmbyDatasource.loadDetails` 串行发
条目本体 `:1201` / Seasons `:1217` / Episodes `:1233`）。

⇒ **进一部剧集详情页要串行 6 个 HTTP 才出首屏，后 3 个完全冗余，且在首屏关键路径上。**

**（d）首屏 await 链**（`DetailsStateHolder.kt:440-477`）：

| 步 | 行 | 代价 |
|---|---|---|
| ① `mediaRepo.details(ref)` | `:442` | 电影 1 个 HTTP；剧集 3 个串行 |
| ② `detail.withResolvedLibraryId()` | `:452`（实现 `:812-818`） | libraryId 空时 → `resolveItemLibraryId`，本地 `ItemLibraryAttribution` 未命中则走祖先链，0 或 1+ HTTP |
| ③ `resolveInitialTarget(detail)` | `:454` | Series 时 = 又 3 个 HTTP（见 c） |
| ④ `_state.value = Content(...)` | `:462-473` | 首屏在此才出现 |

**（e）分片切在了错的位置。** 次要数据已各自独立 loading 且做得很好——
选轨 `resolveTracksFor` `:475`/`:723-783`（`TrackPreviewState`，独立 Job + `RetrySpec` 退避）、
跨服「同一部」`resolveCrossServerMatches` `:476`/`:488-530`（按服务器分区各自 Loading/降级/重试）、
单集跨服评估 `:622-689`。**而主数据（hero 要的那几个字段）却和「季 + 集 + 库归属解析 +
冗余的续播解析」捆在同一个 await 里** ⇒ 最快能画的东西在等最慢的一环。

**（f）详情页没有「相似推荐」区块**（`DetailsContent` 全文无此段）；章节与演职人员随条目本体返回、
无独立请求。

---

## 六、与台账的技术接点：数据层读路径跑在 Compose 主线程

**代码事实：**

- `shared/data/src` **全树零 `withContext`**（Grep 全量核过，0 命中）。
  `withStorageErrorMapping`（`CachingMediaRepository.kt:777`）只是 try/catch，不换调度器。
- 所有 holder 作用域派生自 `appScope = rememberCoroutineScope()`（`App.kt:456`）
  = **Compose 主线程调度器**：
  - 根标签 holder：`App.kt:467-492` 的 `pageScopeContextElement` 子作用域，直接用
    `appScope.coroutineContext`（`:465-466` 注释明说不新建 Job）
  - 子页 holder：`AppNavigationState(holderScope = appScope)`（`App.kt:493`）→
    `entryHolder` 的 `holderScope.coroutineContext + SupervisorJob(...)`（`AppNavigationState.kt:131-135`）
- `LogTrace` 的 `withNewTrace` 只是 `withContext(asContextElement(...))`，**不换调度器**
  （`desktopMain/LogTrace.desktop.kt:13`、`androidMain/LogTrace.android.kt:13`）
- 唯一的 IO 切换在 `AndroidPlatformModule.kt:104` 的 `readString`，`withContext` 返回后即回主线程

⇒ **SQLDelight `executeAsList()` + DTO→domain 映射跑在 UI 线程**，且分区浏览是**整库无 limit**。
每次 repository 调用还额外走两遍 `readStoredSession`（`cachedLoad` 的 `:326` 与 `:363` 各一次），
每遍 = `settingsStore.readString` + **全部服务器记录 JSON 反序列化** + `tokenStore.read`
（`StoredSessionReader.kt:22-33`）。

### ✅ 主线程存储读是 C1 的一个分项（2026-08-24 已实测，原为推断）

推断依据：holder 的 `load()` 在主调度器上 `launch`，会占用页面推入前后那几帧；而台账的纯色档
（`solidContent=LibraryBrowse`）很可能连 holder 一起替掉、未被创建，故那个 2.3ms 地板
把这项成本一起排除了 ⇒ 它当时藏在「目标页真实内容」那个桶里。

> **✅ 2026-08-24 已实测证实（本节推断成立）**：同一次坐下的单变量 A/B（`StorageDispatcherExperiment`）
> 测出 **C1 mean 39.59 → 30.46、median 39.44 → 28.57、末 6 样本 38.24 → 26.23（−12ms）**；
> **C2 不变**（DB 读不在绘制路径上，与预期一致；两轮 C2 呈双峰、被库构成污染，
> 只比高峰簇为 55.49 vs 57.58 = 噪声）；稳态 p50 无回归。
> ⇒ **主线程存储读约 9–12ms，是 C1 里一个从未单列的分项。** 台账 §一之三 的分摊表已补项。
> 明细见 ADR-0051 Verification；原始证据 `build/probe-run9a-mainthread.log` /
> `build/probe-run9b-io.log`（UTF-16LE，见台账 §七 坑 6）。

这也是全部候选项里**唯一同时改善了「加载态」与「启动长帧」的一项**。

---

## 七、成因 → 页面 对照表

> **本表是 2026-08-24 的原始诊断，逐格状态已被 §八之二～之八 推翻多处。**
> 保留原值以留痕成因判断本身（哪一层在哪一页成立），**不要拿它当今天的欠账清单**——
> 今天还欠什么见 §八之八 末尾的收口段与 `docs/stage-follow-ups.md`。
> 变化最大的是「媒体详情」列：四·端点无缓存那格原判「✅ **全部**」已不成立
> （ADR-0053 摘要 / ADR-0056 详情 / ADR-0057 选轨三级缓存），二·后台刷新那格的「—（无缓存）」
> 同理作废（详情线不走 SWR 而是「每次回源 + 缓存只填首帧」，见 §四 表下的注）。

| 成因 | 媒体库 | 分区浏览 | 媒体详情 |
|---|---|---|---|
| 一 · `Loading` 无载荷、UI 只看标记 | ✅ | ✅（两段 Loading） | ✅ |
| 二 · 后台刷新结果不回传 | ✅ | ✅ | —（无缓存） |
| 三 · pop 后 holder 销毁 ⇒ 每次进入即首次 | ❌（根标签常驻） | ✅ | ✅ |
| 四 · 端点无缓存 | 部分（watchHistory） | 部分（继续播放/收藏/标签） | ✅ **全部** |
| 四.1 · 缓存键与根页错配 | — | ✅ | — |
| 五 · 串行编排 / 冗余请求 | ✅（watchHistory 打头 + 失败整页 Error） | ✅（整库无 limit） | ✅（剧集 6 个 HTTP，后 3 个冗余） |
| 六 · 主线程 DB 读 | ✅ | ✅（最重） | ✅ |

**媒体库页的 Loading 只在冷启动 / 切服务器 / 重登时出现**（根标签 holder 常驻，见 §三）。
若实测普通标签往返也出现，需追查 `activeServer` 的 `id` / `loggedIn` 是否被上游重发导致
`App.kt:901-911` 的 `remember` 重建。

---

## 八、四个可独立落地的项与变更等级

| 项 | 内容 | 等级 | 状态 |
|---|---|---|---|
| ① | 详情页 `resolveInitialTarget` 复用手里的 `detail`，去掉冗余的第二次 `details()` | 小变更 | **✅ 已落地**（见 §八之二） |
| ② | 数据层缓存读路径切 `Dispatchers.IO` | 中变更（跨层线程契约） | **✅ 已落地，ADR-0051**；真机 A/B **已实测确认 C1 −9～−12ms** |
| ③ | ~~媒体库页 `load()` 解串 + 分区页 browse 参数与根页对齐~~ | 中变更 | **⚠️ 范围已更正**：「缓存键对齐」这一半**作废**（见 §八之三）；成立的那一半并入 ④ Phase 2 |
| ④ | **首屏 cache-first**：落地 ADR-0045 §2 欠账的 `Hit(value, freshness)`，让 UiState 表达「有缓存内容 + 后台刷新中」 | **大变更**（跨 4+ feature 模块的 UiState 模型 + 仓库返回契约） | **Option 1 已落地并经用户真机验收通过**（媒体库页 + 分区浏览页 + 下钻列表）。见 §八之四。此后按页逐条推进：**媒体库页冷启动**（ADR-0052，§八之五）→ **详情页首屏摘要**（ADR-0053，§八之六）→ **收藏 / 聚合收藏 / 聚合历史**（ADR-0054，§八之七）→ **详情页下半页与选轨胶囊**（ADR-0055/0056/0057/0058，§八之八）。**Phase 2「部分内容」状态形态仍未开工** |

**④ 是唯一真正解决主诉那句「先显示本地已有内容，刷新完成后更新页面」的一项**；①② 已独立落地。

### 八之二、①② 的落地记录（2026-08-24）

**① 详情页去掉冗余的第二次 `details()`**

- 根因见 §5.3(c)：`resolveInitialTarget(detail)` 已握着 `detail`，却调
  `resolvePlaybackTargetUseCase.resolve(ref)` 重新全量拉一遍，只为在 `episodes` 上跑一个纯函数。
- 修法：`ResolvePlaybackTargetUseCase` 新增**纯函数重载**
  `fun resolve(detail: MediaDetail, seriesRef: MediaRef): MediaRef`；
  `RealResolvePlaybackTargetUseCase.resolve(ref)` 改为「拉一次 + 委派给该重载」。
  **规则 owner 仍是该 use case**（ADR-0023），判定没有复制到 feature 层。
  `DetailsStateHolder.resolveInitialTarget` 因此不再需要 `suspend`。
- 效果：**剧集详情页首屏由串行 6 个 HTTP 降到 3 个**（条目本体 / Seasons / Episodes 各一次）。
- 回归测试：`DetailsStateHolderTest.seriesFirstLoadResolvesResumeTargetFromTheDetailItAlreadyHas`
  ——fake use case 记 `fetchingResolveCount`，断言首屏为 0。
  **已按房规先跑红再转绿**：stash 掉 main 源改动后该例 FAILED（33 例中 1 例失败），
  恢复后 `:shared:feature:details:desktopTest` 63 例全绿。

**② 仓储读写离开主线程** —— 见 **ADR-0051**。`:shared:data:desktopTest` 全绿
（`CachingMediaRepositoryTest` 20/20，含新增 `storageWorkLeavesTheCallerThread`）。
附带确认：此前被多份 fix report 登记为 flaky 的
`staleConsumersShareOneBackgroundRefreshPerCacheKey` 隔离重跑通过、全套上下文下失败
⇒ **它确实是 flaky，与本轮改动无关**。

**真机 A/B 已完成（2026-08-24）**：C1 mean **39.59 → 30.46（−23%）**、median **39.44 → 28.57（−28%）**、
末 6 样本 **38.24 → 26.23（−12ms）**；**C2 不变**（双峰污染，只比高峰簇为 55.49 vs 57.58 = 噪声）；
稳态 p50 无回归。⇒ §六 那条推断**成立**：主线程存储读确实是 C1 里一个从未单列的分项，约 9–12ms。
台账 §一之三 的 C1 分摊表已据此补项。明细见 ADR-0051 Verification。


### 八之三、③ 的范围更正：「缓存键对齐」不成立（2026-08-24）

原拟定 ③ 含「分区页 browse 参数与根页对齐以命中同一缓存键」。核对两处调用点后**作废这一半**：

| 调用方 | 参数 | 产品用途 |
|---|---|---|
| 根媒体库页 `LibraryStateHolder.kt:256-266` | 每库一次，`sort = CreatedAt/Desc`，`page = PageRequest(limit = 15)`，`recursive` 未传 | 首页每库一条 rail，只要**最新 15 条** |
| 分区浏览页 `LibraryBrowserStateHolder.kt:216-225` | `recursive = true`，`sort = null`，`limit = null` | 整库网格，要**全部条目** |

两个查询**在产品语义上就该不同**，把键改成一样必然改变某一页显示的内容。
⇒ §4.1 的**事实认定仍成立**（首次进入任何库分区必然 MISS + 真联网），
但**据此推出的手段是错的**。

真正的选项只有两条，都不便宜，均**不在本轮范围**：

- **(a) 根页加载后预取分区页那条查询**：等于为用户可能永远不打开的页面拉整个媒体库，
  违反 AGENTS.md「禁止无依据的保护/预备逻辑」，且放大网络与 DB 写入；**不建议**。
- **(b) 改成「条目仓库 + 客户端排序/截取」**：整库快照作唯一事实源、首页 rail 从它派生。
  这是根治，但推翻 ADR-0045 §1「完整 query 参数入键」的快照模型，属独立大变更。

③ 中真正成立的那一半——**媒体库页 `load()` 的串行与失败语义**（§5.1：第一个 await 就是不缓存的
`watchHistory`；任一步失败整页 `Error`、丢掉已命中缓存的分区）——**并入 ④ 的 Phase 2**。
理由：让缓存内容在 `watchHistory` 回来之前先画出来，需要「部分内容」这一状态形态，
而那正是 ④ 要引入的；单独做会把同一批 UiState 改两遍。

### 八之四、④ Option 1 落地与验收（2026-08-24）

明细见 `docs/stages/changes/stage-8-page-entry-cache-first-first-paint.md`「落地记录」，
机制说明见 **ADR-0041 Amendment 2026-08-24**。要点：

- **Decision 2**：`CacheRead{Miss|Hit|Corrupt}`（data 层内部），修掉 §二 记的「裸 `T?`、
  `null` 同时表示 miss 与 corrupt」。
- **Decision 3**：新增 `DataChangeEvent.CachedContentRefreshed(serverId, kind)`，
  `launchBackgroundRefresh` 成功后 emit ⇒ **补上 §二 认定的那个缺口：SWR 的后半句原先不存在。**
  三个 holder 收到后以 `CachePolicy.CacheOnly` 静默重读（零网络，且经 ADR-0051 已离开主线程），
  不进 Loading、不置 `isRefreshing`，失败保留旧内容。
- **根因一的缓解**：三处进页面 spinner 加 `visibilityDelay = 150ms`（沿用
  `ServerManagementScreen` 既有约定与同一数值）。注意这**只压掉了「短加载闪指示器」**，
  并没有改变 `Loading` 无载荷这个类型层事实——真正的「有内容 + 刷新中」仍只有
  `Content.isRefreshing` 一条通道。

**✅ 用户真机验收通过（2026-08-24）**：缓存命中进页面不再闪转圈；停留在页面上时陈旧数据
在后台刷新完成后就地更新。⇒ 主诉「先显示本地已有内容，再在刷新完成后更新页面」的两半，
**在媒体库页与分区浏览页上均已成立**。

**仍未覆盖（勿误读为全部完成）**：

| 页面 / 场景 | 状态 |
|---|---|
| 媒体库页 · 冷启动 / 切服务器 / 重登 | **已修**，见 §八之五（ADR-0052） |
| 媒体库页 · 任一步失败 | **范围已收窄**：命中缓存时后台刷新失败走 `launchBackgroundRefresh`、**不触发 `fail()`**；仅「缓存未命中的那一步 + 网络也失败」才整页 `Error` 并丢掉已读到的其它分区 ⇒ 只在首次安装 / 缓存键升级失效 / 新增库等无缓存场景出现。要修需 UiState 表达「部分内容」形态（④ Phase 2） |
| 媒体详情页 | **已修**，见 §八之六（ADR-0053）。剩下两处窄场景：无缓存条目（搜索/收藏点进）仍走 Loading；集型详情页 hero logo 换一次图 |
| 分区浏览页 · 首次进入某个库 | **仍必然 MISS + 真联网**（§八之三 缓存键错配，手段另议） |
| 分区浏览页 · 收藏 / 标签页签 | 仍每次联网（实时端点，§4.2）。**继续播放页签已改**为缓存端点，见 §八之五 |
| 收藏页 / 聚合收藏页 / 聚合历史页 | **已修**，见 §八之七（ADR-0054）。剩演员页签（Person 不可缓存） |
| 搜索页 / 聚合搜索页 | **未动**（关键词维度无限，缓存命中率低），已登记 follow-up |

### 八之五、① 媒体库页冷启动 cache-first 落地（2026-08-25，ADR-0052）

**决策依据**：`docs/adr/0052-watch-history-cache-and-watched-state-columns.md`。
它推翻了 ADR-0041「观看历史属实时端点」中**仅关于观看历史**的那一句（收藏 / 详情 / 搜索不变）。

**为什么不能只挪继续观看行**：`watchHistory` 下游挂着一条链——
`watchHistory → resolveAttribution → buildRecommendationDraft → 推荐轮播/hero → coverSeed → 场景主题种子`。
推荐池的构成**取决于有没有继续观看数据**，先按「无继续观看」算一遍再重算 ⇒ 轮播跳变 ⇒ hero 换图 ⇒
`coverSeed` 变 ⇒ **480ms 全色板动画起跑**，正是本分支耗时最久才结案的缺陷 B-2 一族。
⇒ 放弃「分片渲染」，改为**让整条链的输入同时可得**。

**改动**：

| 层 | 改动 |
|---|---|
| schema | `CachedMediaItem` 补 4 个可空列承载 `WatchedState`；沿用既有手写维护（`PRAGMA table_info` 探列 + `ALTER TABLE ADD COLUMN`），仅补列不删表 |
| mapper | `toDomain` 改为**可空返回**：`watched_status` 非空但无法解析 ⇒ `CacheRead.Corrupt`，**不得默认成 `Unwatched`** |
| 缓存键 | `browse` v7→**v8**、`latest` v10→**v11**（旧行无观看态数据，命中会让筛选继续错判） |
| 仓储 | `watchHistory` 接 `cachedLoad`，`maxAgeMs = **0**`（永远重新校验，不是 12h TTL）；新增 `CachedContentKind.WatchHistory` |
| feature | 媒体库页 / 分区浏览页继续播放页签订阅该 kind，收到即 `CacheOnly` 静默重读 |

**顺带修掉一个现存缺陷**：`CacheMappers` 此前无条件写 `watchedState = null`，导致分区浏览页
「播放状态」筛选**只有首次（走网络）正确**，此后 12h 内命中缓存则所有条目都判为未观看
（筛「已观看」空列表、筛「未观看」全都在），静默错误、不抛异常。

**为什么 TTL 取 0 而不是 12h**：现有 SWR 在**新鲜命中时根本不发起刷新**。给 watchHistory 配 12h TTL
会让「在别的设备上看了十分钟」在这一端最长 12 小时不更正且完全不回源——那正是 ADR-0041 当初把它
列为实时端点所要避免的。**0 不是阈值**，是「不设新鲜窗口」，不引入任何可调时间常数
（AGENTS.md「禁止无依据的时间阈值」）。

**同批补齐的欠账**：`LibraryStateHolder` 此前有 4 个各自 `scope.launch` 的加载入口而**无请求归属**
（`.trellis/spec/frontend/request-ownership.md` §2 要求的 `loadJob` / `loadGeneration` 零命中）。
本轮补上：新意图自增代号并取消上一个主加载 job，`load` 把代号透传到每个提交点；
静默缓存重读与脏观看历史重读**不自增代号但校验代号**，被取代时不提交、且**不清脏**。

**验证**：见 ADR-0052 §Verification（8 项数据/迁移测试 + 筛选回归 2 例 + 请求归属 4 例，
每处 generation 校验均经红检确认被钉住；`verifySqlDelightMigration` 与 Android/Desktop 编译通过）。
**真机验收已通过（2026-08-25，用户人工测试确认）**。

⇒ 媒体库页一线至此收口：「先显示本地已有内容，再在刷新完成后更新页面」在媒体库页 /
分区浏览页 / 下钻列表页三处均已成立。**媒体详情页见下一节 §八之六。**

### 八之六、② 媒体详情页首屏 cache-first 落地（2026-08-25，ADR-0053）

**决策依据**：`docs/adr/0053-details-page-cache-first-summary-and-favorite-column.md`。
`details` 端点**仍是实时端点、仍不进 SQL 缓存**——本轮不缓存 `MediaDetail`，只是让详情页在等它的
同时先画一份**已经躺在磁盘上**的条目摘要。

**关键放行信号（推翻了 §5.3 当初的悲观判断）**：ADR-0052 Context 2 记过「先画一部分、后补齐会让
`coverSeed` 变化并触发 480ms 全色板动画」。这个陷阱**在详情页不成立**，两条独立理由：

1. 详情页的场景种子来自**图片本身**（`DetailsRoute.kt` 的 `onCoverImageLoaded` → `CoverColorExtractor`），
   不是数据；加载期间 `coverSeed` 为 null 时 app-shell **保留**上一场景色作底（ADR-0031 v1.7），
   取色只在图片加载完成时发生一次。
2. 列表映射与详情映射**共用同一个** `toMediaImages`（`EmbyMediaMapper.kt:361`，调用点 `:104` 列表 /
   `:151` 详情），6 种图同条件、同顺序；`fullSizeUrl` 不带尺寸参数。而 hero 与整窗毛玻璃都走
   `detailsPageBackdropUrl` = `Backdrop.fullSizeUrl ?: Thumbnail ?: Primary`（`DetailsScreen.kt:611-615`）。
   ⇒ 同一条目，摘要算出的 URL 与真详情**逐字节相同**，不换图、不重跑整窗 blur、不二次取色。

**为什么走「读缓存」而不是「路由带摘要」**（§5.3(a) 曾并列的两条路，`stage-follow-ups.md:125` 登记的 (a)/(b)）：
① App.kt 里 15 处调用点全是 `onMediaClick = { ref -> … }`，(a) 要改 8 个 feature 模块的公开回调签名；
② 摘要一旦进 `AppRoute.Details` 的 data class 就参与 `equals`/`hashCode`，同一条目从不同入口进入会
裂成两个回退栈条目与两个 holder。而两者换来的信息量相同（都只有摘要字段）。

**改动**：

| 层 | 改动 |
|---|---|
| schema | `CachedMediaItem` 补 `is_favorite INTEGER`；沿用既有手写维护，仅补列不删表 |
| mapper | `is_favorite` 为 NULL ⇒ 判该行损坏。收藏是 Boolean、**没有「无记录」态**，NULL 只能表示「本行早于该列」；且条目级读按 media_id 直取、绕过快照，**递增缓存键管不到那种行**，防线必须落在映射层 |
| 缓存键 | **不递增**。旧行第一次被读到即判损坏 → 回源 → 同主键改写并带上 0/1，一次性自愈 |
| domain | 新增窄接口 `CachedMediaSummarySource.cachedSummary(ref)`：按主键直取、**零网络**、未命中或损坏返回 `NotFound` |
| 仓储 | `CachingMediaRepository` 实现该接口（它已拥有 cache / 作用域解析 / 缓存日志 / `cacheOnlyMiss()`）；Koin 两个 module 各 `binds` 双接口 |
| feature | `load()` 在 `details()` 之前先 `commitCachedSummary()`；`DetailsUiState.Content` 加 `provenance`（`CachedSummary` / `Server`） |
| UI | 两处不得说假话的地方显式建模（见下表）；其余区块本来就「非空才渲染」或自带 Loading 相位，无需改动 |

**两处必须显式建模、否则会说假话**：

| 位置 | 摘要态的事实 | 处理 |
|---|---|---|
| 播放按钮（剧集） | 续播目标要从 `episodes` 里挑，摘要没有集列表 | `PlaybackButtonState.resolving = true`，`PlayButton` 渲染进行中指示。**不得复用 `playbackButtonState(null)`**——它返回「暂无可播放剧集」，对一部有集的剧集是假话 |
| 外部链接栏 | 摘要里没有外部链接 | 摘要态整栏不渲染。该栏 `links.isEmpty()` 时显示「暂无外部链接」（`DetailsScreen.kt:2860`），在摘要态是「已确认没有」的假陈述 |

播放按钮（影片/单集）反而给**真值**：目标就是条目自身，文案与进度只需要 `watchedState`（ADR-0052 已入缓存）
⇒ 摘要态即可点播。收藏与已看两个按钮同理，两位都在缓存里（收藏位本轮补上）。

**顺带修掉一个潜在缺口**：`CachedMediaItem` 此前没有收藏位，`MediaItem.isFavorite` 经缓存后恒为 false。
当前尚无受害消费者（唯一读点 `SearchRoute.kt:1764` 的 `favoriteOnly` 筛选走不缓存的搜索），
但详情页 hero 的收藏按钮直接读它 ⇒ 不补列就会在一个可点击的写控件上显示错值。

**同批补齐的欠账**：`DetailsStateHolder` 此前有 4 个各自裸 `scope.launch { load() }` 的加载入口
（init / retry / forceRefresh / onVisible 携脏重读）而**无请求归属**。本轮统一经 `startLoad()`
自增 `loadGeneration` 并取消上一个 `loadJob`，代号透传到每个提交点——与 ADR-0052 v1.1 给
`LibraryStateHolder` 补的是同一范式。

**验证**：见 ADR-0053 §Verification（数据层 5 例 + 迁移 3 例 + holder 6 例 + 投影 5 例；
`loadGeneration` 校验与「NULL is_favorite 判损坏」两处均经红检确认被钉住；
`verifySqlDelightMigration` 与 Android/Desktop 编译通过）。**真机验收已通过（2026-08-25，用户人工测试确认）。**

**已知未覆盖**：① 无缓存条目（搜索结果 / 收藏页点进，两者都是实时端点）仍走 Loading——真实情况，不伪造；
② 集型详情页 hero logo 会换一次图（详情请求带 `ParentLogoImageTag`、九处列表请求都不带），
不动取色也不动毛玻璃，按用户判断记为已知项；③ 收藏页/搜索页自身的进页面加载态未动；
④ 详情页失败语义只覆盖到「有摘要可保留」的情形。均已登记 `docs/stage-follow-ups.md`。

⇒ **本调研报告的主诉至此全部结案**：用户点名的三个页面（媒体库页 / 媒体库详情页 / 媒体详情页）
都已做到「先显示本地已有内容，再在刷新完成后更新页面」。

### 八之七、③ 收藏页 / 聚合收藏页 / 聚合历史页 cache-first 落地（2026-08-25，ADR-0054）

**决策依据**：`docs/adr/0054-favorites-cache-first-and-episode-attribution-columns.md`。
用户 2026-08-25 追加点名这三页。它推翻 ADR-0037 §2「favorites 直接透传、不缓存」中**关于媒体收藏**
的部分（演员收藏仍不缓存），并推翻 ADR-0041 §5 Amendment 里「收藏 / 聚合收藏 / 聚合历史均不订阅
`CachedContentRefreshed`」一句。

**三页的起点各不相同**（调研先厘清了这一点）：

| 页面 | 首屏「先显示本地已有内容」 | 「刷新完成后更新页面」 |
|---|---|---|
| 收藏页 | ❌ 端点无缓存 | ❌ |
| 聚合收藏页 | ❌ 端点无缓存 | ❌ |
| 聚合历史页 | ✅ **ADR-0052 已间接给到**（`watchHistory` 已是缓存端点） | ❌ 事件分支被显式忽略，注释还写着「实时端点」 |

**⚠️ 调研中发现两处 ADR-0052（`42fa108b`）引入的在架缺陷，本轮一并修掉**——它们都只在
**第二次进入**（缓存已写）才显现，首次进入是 MISS 走网络，所以上一轮真机验收没抓到：

**缺陷 A：缓存丢掉集归属，继续观看卡说错标题、点错页。**
`CachedMediaItem` 没有 `series_id` / `series_title` / `season_number` / `episode_number`，
`toDomain()` 让这四个字段落回 `null`。ADR-0052 之前无害（Episode 从不经缓存往返），之后：

| 消费点 | 依赖 | 缺列后的表现 |
|---|---|---|
| `watchHistoryTitle()`（`WatchHistoryCardDisplay.kt:93`） | `seriesTitle` | 主标题显示**集标题**而非剧名 |
| `watchHistorySubtitle()`（`:97-98`） | `seasonNumber` / `episodeNumber` | 副标题退化成与主标题相同 |
| `toWatchHistoryNavigation()`（`:76-78`） | `seriesRef` | 点击目标指向**集自身**、丢掉续播定位 ⇒ 进的是「集型详情页」，正是用户说「按我的设计本身不存在」的那种页面 |

受影响三处渲染点：`LibraryScreen.kt:2363`（媒体库页）、`LibraryBrowserScreen.kt:702`（分区浏览页）、
`AggregateHistoryRoute.kt:528`（聚合历史页）。

**缺陷 B：聚合链路没有 `CachePolicy` 通道，刷新按钮刷不到东西。**
`AggregateContentUseCase` 的 `continueWatching()` / `continueWatchingPartition(server)` 都不接
`CachePolicy`，内部一律用默认 `Default`。`watchHistory` 变成 TTL=0 缓存端点后，`Default` 命中即
**立刻返回本地快照** ⇒ 聚合历史页的页级手动刷新（ADR-0043）、每分区刷新按钮
（`AggregateHistoryRoute.kt:448`，常态即可见）、脏标记重读三条路径全都拿缓存冒充刷新成功，
且脏位被无真值地清掉。`LibraryStateHolder` 当时**做对了**（显式传 `ForceRefresh` 并写明理由），
只是聚合链路没有传参的地方。

**放行信号：收藏与 browse 的 Fields 逐字相同**（`EmbyDatasource.kt:1455` vs `:1484`）
⇒ 收藏快照写共享行不会把 browse 填好的评分 / 分级 / 集数抹成 null。`isFavorite` 亦安全
（来自 `UserData`，非 Fields 门控）。

**改动**：

| 层 | 改动 |
|---|---|
| schema | `CachedMediaItem` 补集归属四列。与 `is_favorite` **相反**，这里 **NULL 是合法值**（非集条目本就没有），不判损坏；旧行靠 `watchHistory` 键 v1→**v2** 失效后重拉 |
| 仓储 | `favorites` 媒体路径接 `cachedLoad`，`maxAgeMs = **0**`（与 watchHistory 同口径）；新增 `CachedContentKind.Favorites`。**演员路径仍直连**，但**必须尊重 `CacheOnly` 的零网络保证**（返回显式 `NotFound`），否则「零网络」就变成「取决于调用方知不知道这条不缓存」 |
| use case | `AggregateContentUseCase` 四方法透传 `CachePolicy`，**无默认值**——默认值会让「这里该传哪个」变成可以不想的问题，而缺陷 B 正是那个问题没被想过的后果。一路传到 `libraries`（可见分类过滤的输入） |
| feature | 三个 Holder 接**四条路径四种策略**：首屏 `Default` / 手动刷新与分区刷新与自动重试 `ForceRefresh` / 脏标记重读 `ForceRefresh` / `CachedContentRefreshed` 静默重读 `CacheOnly` |
| UI | 三处进页面 spinner 加 `visibilityDelay = 150ms`（沿用 `LibraryBrowserScreen` 同名常量与同一数值，非新造阈值） |

**静默重读的四条收窄**：① 只重读当前可见页签 / 事件所属那一个分区；② 演员页签整条跳过
（不进缓存，读一次纯属噪音）；③ 读失败或分区回来带 `Degraded` 即**不提交**、保留旧内容
（用户什么都没做却看到一行红字是错的，ADR-0041 §4.5）；④ 保留用户当前的筛选选择。
收敛靠每（页签, 服务器）一个在途 job 的「已在重读中就不再启动」，**不引入时间阈值 / 次数上限 / 节流**。

**同批补齐的欠账**：`FavoritesStateHolder` 此前 5 个加载入口各自裸 `scope.launch { load() }`、
**无请求归属**。本轮统一经 `startLoad()` / `startReload()` 自增 `loadGeneration` 并取消上一个 `loadJob`——
与 ADR-0052 给 `LibraryStateHolder`、ADR-0053 给 `DetailsStateHolder` 补的是同一范式。

**验证**：见 ADR-0054 §Verification（数据层 6 例 + 迁移 1 例 + 收藏页 holder 5 例 + 两个聚合页各 5 例；
`seriesRef` 映射、`loadGeneration` 校验、`Degraded` 不提交三处均经红检确认被钉住；
一并修正 `AggregateHistoryStateTest.TestDataChangeBus` 的 `extraBufferCapacity`——原为 0，
`tryEmit` 会静默丢事件使依赖投递的用例假绿）。**真机验收已完成**（2026-08-26 用户确认，见 §十）。

**已知未覆盖**：① 演员页签仍必转圈（`SearchResult.Person` 缓存表无表达，要新建 `CachedPerson` 表）；
② 首次进某台聚合服务器仍 MISS（正常缓存行为）；③ 搜索页 / 聚合搜索页未动；
④ `watchHistory` 的 Fields 比 browse 少，会把共享行的评分 / 分级 / 集数抹成 null（这三项在继续观看卡上
不显示、详情摘要态缺了随后补上，不构成假状态）；⑤ 收藏页 / 聚合页的失败语义未动（仍整页 / 整分区
`Error`）。均已登记 `docs/stage-follow-ups.md`。

⇒ 至此六个内容页（媒体库 / 分区浏览 / 下钻列表 / 媒体详情 / 收藏 / 聚合收藏 / 聚合历史）
都做到了「先显示本地已有内容，再在刷新完成后更新页面」。**未做的只剩搜索一线**。

> **2026-08-26 更正**：「搜索一线」已由用户决定**不做缓存**、主动收口（见 §十一）。
> 此后真正剩下的是**人物路径**（收藏页演员页签 + 人物详情页），它不在本节的六个内容页里，
> 因为当时没有可存人物的表。**该项已于同日完成（ADR-0059，见 §十一之二）。**

### 八之八、④ 详情页首屏四项收口（2026-08-25/26，ADR-0055 / 0056 / 0057 / 0058）

§八之六 只让详情页**上半页**（hero / 元信息 / 简介 / 收藏 / 已看）有了缓存可画。剩下四类内容仍必等网络。
用户逐条讨论后按「能缓存的缓存掉、不能缓存的不要默认发生」分成四项，一轮落完：

| 内容 | 原先为何等网络 | 处置 | ADR |
|---|---|---|---|
| 季 / 集 rail / 演职人员 / 章节 / 外部链接 / 外部 id / 入库时间 | **只有 `details` 端点才有**，而 `details` 从未进过 SQL 缓存（§四原判断） | 新表 `CachedMediaDetail` 存整份 `MediaDetail` JSON；剧集季/集子请求由串行改并发（3 → 2 个往返） | **0056** |
| 选轨胶囊三段 + 媒体信息栏 | 等一次 `POST /Items/{id}/PlaybackInfo` | 新表 `CachedPlaybackTracks` 只存**文件固有属性**；新增 `CapsulePhase.CachedPreview`（有真文案但 `enabled = false`） | **0057** |
| 跨服判同栏「其他服务器上的同一部」 | 聚合开启时初始态就是 `Loading`，进页面即扇出 N 台搜索 | **结构上不可缓存**（问的是别人的实时状态）⇒ 改为**用户点按钮才查**，新增 `CrossServerMatchState.Idle`，进页面**零请求** | **0055** |
| 图片像素 | 需解码 | **不动**（用户已认可） | — |

**两张新表的共同口径（引用时勿写错）**：

- **进的是「写入 + 首帧读」，不是 serve-from-cache。** `details()` / `resolvePlayback()` 的实时语义
  **一字未改**——不接 `cachedLoad`、不设新鲜窗口、不做 SWR、不发 `CachedContentRefreshed`
  （ADR-0056 §4 / ADR-0057 §8）。缓存只负责首帧填充，陈旧窗口就是一次往返。
  故 §四 那张表里 `details` 仍在「每次调用必发网络」列是**正确**的。
- 键都是 `CacheScope(serverId, userId)` + `media_id`，外加一个非键的 `payload_version` 版本闸
  （不等即按 `CacheRead.Miss` 处理，不判损坏）。
- **都不参与 ADR-0045 §3 的 reference-safe cleanup**（与 `CachedMediaItem` 分工不同：它是列表快照的附属表）。
  只因**退出服务器 / 清空缓存**而消失，两条路径都已接进 `SqlCacheLifecycle`。
- ADR-0057 **没有** DeviceProfile 指纹列，且这是结论不是妥协：`delivery` / `SupportsDirectPlay` /
  `TranscodingReasons` 本就不是文件属性，直接不存 ⇒ 键里结构上不需要指纹。
  这**推翻**了 ADR-0056 已知未覆盖 1 当时列的约束 ①。六项 session / 协商字段
  （`uri` / `requiredHttpHeaders` / `PlaySessionId` / `delivery` / 字幕 `url` / `selectedTracks`）
  在**写入侧**就没有对应字段，磁盘上从不存在。

**同轮修出的在架缺陷（ADR-0058）**：用户报「进详情页选轨胶囊有时二次加载，即使内容没有更新」。
根因是 `load()` 在真详情到达后 `_state.value = projectContent(detail, Server)`，而 `projectContent`
**从默认值重建** `Content` ⇒ 选轨轴那七个字段被抹平、`trackPreviewState` 被显式置回 `Loading`，
**与详情内容有没有变化无关**。而 ADR-0056 §6.1 加的那道防重复门 `shouldResolveTracks` 被放在
`projectContent` **之后**调用，读的是「已被抹平后」的 state ⇒ 最后一行判据恒真。
台账判词值得记住：**一道门读的是它自己刚刚被破坏过的状态，这道门就等于不存在。**
修法是把请求归属纪律从「请求」推广到「**状态字段**」：一条异步轴算出来的字段只能由那条轴写，
`projectContent` 新增 `inheritTracksFrom` 按 `playbackTargetRef` 一致性**继承而非重建**。
⇒ **胶囊在同一个播放目标上永不倒退**；「从播放器返回详情页」这条路径请求数 1 → **0**。

**这一项对本文件的意义**：它不新增缓存覆盖面，而是**保住** 0056/0057 已经拿到的首帧收益。
且触发路径不止首次进入——`onVisible()` 携脏重读（从播放器返回）与 `forceRefresh()` 都走同一个
`projectContent`，比首次进入更容易被察觉，因为此时胶囊已经稳定显示了很久。

**已知未覆盖**：① 跨服判同**不提供「总是自动查找」设置项**、也不做「查过就记住下次自动查」（ADR-0055，
两条都是刻意不做，理由见该 ADR）；② ADR-0057 **只有 store 级测试**（8 例），holder 级「缓存命中 ⇒
首帧就有胶囊内容」与 UI 级「缓存态不可点」无测试，是本轮测试缺口；③ 情形 A 的空转窗口未消除
（`commitCachedTracks` 只在 job 启动时跑一次，缓存未命中而协商很慢时胶囊仍长时间停在 `Loading`）；
④ 「清空选轨轴」在 `selectSeason` / `selectEpisode` 仍是手写七字段；⑤ 电影 / 单集在**摘要态**
（详情缓存未命中）仍不提前发起选轨；⑥ 图片像素仍要解码；⑦ 集的父级 logo 换图沿用 §八之六 已知项。
均已登记 `docs/stage-follow-ups.md`。

**真机验收：四份均已完成**（2026-08-26 用户确认——本分支每次提交的修改都做过真机验收）。
各 ADR 正文里「未做（落地于无人值守时段）」「待用户人工测试」的措辞只反映写 ADR 当时的状态。
自动化侧全绿：`:shared:data` 261 例、`:shared:feature:details` 88 例
（`DetailsStateHolderTest` 新增 4 例、三次红检）、`:datasource:emby` 86 例、
`verifySqlDelightMigration` 通过。**仍存在的是测试缺口而非验收缺口**：ADR-0057 只有 store 级测试。


## 九、已排除 / 不适用（勿再回头查）

| 假设 | 排除依据 |
|---|---|
| Paging3 的 `LoadState.Refresh` 清空条目 | 全仓无 `androidx.paging` 依赖，无 `PagingSource` / `RemoteMediator` / `cachedIn` |
| `shareIn` / `stateIn(WhileSubscribed)` 的 `SharingStarted` 参数选错导致缓存被丢 | 全仓仅 **1 个** `stateIn`（`AppearanceStateHolder.kt:83-98`，`Eagerly`，纯设置项投影），**0 个** `shareIn`、0 个 `WhileSubscribed`。媒体数据完全不走热流 ⇒ 这不是可用杠杆 |
| 靠 `rememberSaveable` 保住列表数据 | 全仓 `rememberSaveable` 仅 3 处，全是 `Int`/`String?` 界面位置量（`LibraryScreen.kt:379,397,398`）；`listSaver`/`mapSaver`/`Saver<`/`@Parcelize` 零命中；domain model 无 `@Serializable`。要做会是本仓第一例，且桌面端 `StateRestorationTester.emulateSaveAndRestore()` 在 CMP 1.11.1 skiko 是 `TODO()`（`stage-8-library-recommendation-page-restore.md:52-54`） |
| 缓存是内存 Map、页面销毁即丢 | 磁盘 SQLite，跨进程重启都在（§4.3） |
| repository 每次新建导致缓存失效 | 全仓 Koin 定义 `factory {` / `scoped {` / `scope<>` 命中数 = 0，全部 `single` |
| 共享元素过渡（shared element）延续了海报所以问题只是错觉 | 全仓 `sharedElement|sharedBounds|LookaheadScope|SharedTransitionLayout` 只命中 `ServerManagementScreen.kt`（9/491/589/697）。页面过渡是纯整页横滑（`App.kt:2219-2230`）。视觉连续性只做在**背景层**（场景种子色 `DetailsRoute.kt:103-105` 与毛玻璃底图 `DetailsScreen.kt:247-249` 都「忽略 null、保留上一成功值」），**前景内容层完全断裂** |

## 十、未做的验证

- ~~§六 的「主线程 DB 读构成 C1/C2 一部分」尚未实测~~ — **已于 2026-08-24 实测证实**（ADR-0051
  单变量 A/B，C1 mean 39.59 → 30.46；见 §六 内联标注）。本条曾与 §六 自相矛盾，2026-08-26 更正。
- 用户主诉里「媒体库页面」具体出现在哪种场景（冷启动 / 切服务器 / 普通往返）未与用户确认；
  §三 推断普通往返不会 Loading。
- §三 的 400ms 竞态未实测复现。
- ~~ADR-0054 / 0055 / 0056 / 0057 / 0058 的真机验收~~ — **已全部完成（2026-08-26，用户确认）**。
  用户说明：本分支每次提交的修改都做过真机验收。各 ADR 正文里「未做（落地于无人值守时段）」
  「待用户人工测试」的措辞只反映写 ADR 当时的状态，**不代表最终未验**。
- **ADR-0057 缺 holder 级与 UI 级测试**：「缓存命中 ⇒ 首帧就有胶囊内容」与「缓存态不可点」
  只有 store 级 8 例覆盖，其余靠编译期类型与人工核对（该 ADR 已知未覆盖 1）。这是测试缺口，
  与真机验收是两件事。

---

## 十一、搜索一线的收口（2026-08-26，用户决策）

**搜索页与聚合搜索页不做缓存**，本调查报告在这一线**主动收口**，不再列为欠账。

理由：`searchResults` 的查询身份含任意关键词 ⇒ 缓存命中率天然低；用户对搜索结果的新鲜度预期
强于列表页；且要缓存它必须先另建一套「按关键词的快照淘汰策略」——现有
`deleteUnreferencedByScope` 只按引用清理，关键词快照会无限增长。代价与收益不成比例。

⇒ 「先显示本地已有内容，再在刷新完成后更新页面」这个主诉的覆盖边界至此确定：
**所有列表页与详情页覆盖，搜索不覆盖。** 剩下的两类欠账都不是「哪个页面还没接缓存」：
① 三处同源的**失败语义**（媒体库 / 详情 / 收藏与聚合，需要「部分内容」状态形态，见 ④ Phase 2）；
② **人物路径**尚无缓存表（收藏页演员页签 + 人物详情页），已按用户 2026-08-26 指示开工。

> **2026-08-26 更新**：②**已完成**（ADR-0059，见 §八之九）。至此欠账只剩**一类**：
> 四处同源的失败语义（媒体库 / 详情 / 收藏与聚合 / 人物详情），全部需要「部分内容」状态形态。
> **不要再把它们当四件事排期**——分开做会把同一批 UiState 改四遍。

### 十一之二、人物路径入缓存（2026-08-26，ADR-0059）

§十一 收口时剩下的最后一项。两个入口都因为「缓存表只能表达 `MediaItem`、没有人物表」而一直转圈：
收藏页 / 聚合收藏页的**演员页签**（ADR-0054 已知未覆盖 1），以及**人物详情页**——后者更明显，
它的 `LoadingState` 连 `visibilityDelay` 都没传，是全仓少数几个**必然闪一次转圈**的页面。

**为什么能直接照搬**：`PersonDetail` 是 `PersonSearchItem` 的**严格超集**（前四个字段逐字段同名同型），
与 `MediaDetail` ⊃ `MediaItem` 完全同构 ⇒ 媒体侧「摘要 + 详情」的两级分工可逐字映射，不需要新机制。

| 表 | 键 | 存什么 | 服务谁 |
|---|---|---|---|
| `CachedPersonDetail` | `(server_id, user_id, person_id)` | 整份 `PersonDetail`，**含参演电影 / 剧集** | 人物详情页首帧 |
| `CachedPersonList` | `(server_id, user_id, cache_key)` | 整份 `List<PersonSearchItem>` | 收藏 / 聚合收藏的演员页签 |

**三条口径**（与 §八之八 的两张 blob 表一致，勿写歪）：
① `personDetails()` 仍**每次回源**，缓存只填首帧，陈旧窗口就是一次往返——这正是「加载后更新」；
② 两张表都**不参与** ADR-0045 §3 的 reference-safe cleanup，只因退出服务器 / 清空缓存而消失；
③ `payload_version` 不等按 `CacheRead.Miss` 处理（不是 `Corrupt`）。

**演员收藏改走 `cachedLoad(maxAgeMs = 0)`**，并**删掉**那句
`if (cachePolicy == CacheOnly) return cacheOnlyMiss()`——它当初的理由是「不缓存的端点唯一诚实的答复
就是 NotFound」，现在这条路有缓存了，留着它等于把「零网络保证」变成「零结果」。
新增 `CachedContentKind.FavoritePeople`，**刻意不复用 `Favorites`**：两者键不同、表不同，
共用一个 kind 会让一次媒体收藏刷新去触发演员页签读另一张表，白读一次。

**同批补的两笔账**：① `PersonDetailsStateHolder` 此前三个入口都是裸 `scope.launch { load() }`、
**无请求归属**，本轮加了缓存读使提交点从一个变两个，不补 `loadJob` / `loadGeneration` 就会重演
ADR-0058 那类「两条轴互相覆盖」；② 人物详情的两个 HTTP 此前串行，而参演作品的参数只用入参
`ref.personId`、**完全不依赖**人物详情的响应 ⇒ 改并发，冷路径由 2 个往返压到 1 个。

**顺手补的既有缺口**：`CacheLifecycleTest` 的表清单此前**漏了 ADR-0056/0057 的两张表**，
那两张表「退出服务器要清」这条从未被测试钉住。本轮四张表一并补进去。

**已知未覆盖**：人物详情页的**失败语义**（缓存未命中 + 网络失败仍整页 `Error`，与另三处同源）、
图片像素仍要解码、搜索结果里的人物不缓存（搜索一线整体不做）、
`PersonSearchItem.name` 与 `ref.name` 的冗余未收敛。均已登记 `docs/stage-follow-ups.md`。

**验证**：见 ADR-0059 §Verification（数据层 267 例 / 人物页 13 例 / 收藏 34 例 / 详情 88 例全绿；
`verifySqlDelightMigration` 通过；Android 与 desktop 双端编译通过；
**红检**：把 `commitCachedDetail` 改成无条件返回 null，人物页由 13/0 变 13/2，
失败的正是两条 cache-first 用例）。**真机验收已通过**（2026-08-26，用户确认）。
