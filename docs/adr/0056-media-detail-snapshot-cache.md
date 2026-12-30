# ADR-0056: 媒体详情整份入缓存 + 剧集子请求并发

## Status

Accepted（用户 2026-08-26 逐条讨论后批准，与 [ADR-0055](0055-cross-server-lookup-manual-trigger.md) 同轮）

- 兑现 [ADR-0053](0053-details-page-cache-first-summary-and-favorite-column.md) 「已知未覆盖」里
  「详情页下半页仍必等一次网络往返」这一项。
- 沿用 [ADR-0045](0045-cache-and-image-loading-identity-lifecycle.md) 的 `CacheScope(serverId, userId)`
  与「快照不自洽即整份作废」纪律；**不改** §3 的 reference-safe cleanup。
- 沿用 [ADR-0051](0051-repository-storage-off-main-thread.md)：本表读写同样在 `storageContext` 上。
- 关联变更提案 [`stage-8-page-entry-cache-first-first-paint.md`](../stages/changes/stage-8-page-entry-cache-first-first-paint.md)。

## Context

用户 2026-08-26 追问：详情页首屏还有哪些东西在等加载。逐项核对后，页面上仍在等的分四类，
其中**两类**是本 ADR 处理的：

| 还在等什么 | 为什么 | 本 ADR |
|---|---|---|
| 季 / 集 rail / 演职人员 / 章节 / 外部链接 / 外部 id / 入库时间 | 这些**只有 `details` 端点才有**，而 `details` 从未进过 SQL 缓存 | ✅ §1–§2 |
| 剧集的下半页要等 **3 个串行 HTTP** | `loadDetails` 依次发 本体 → Seasons → Episodes | ✅ §3 |
| 选轨胶囊 / 媒体信息栏 | 等 `POST /Items/{id}/PlaybackInfo` | ❌ 另议（见「已知未覆盖」1） |
| 图片像素 | 缓存里存的是 URL 不是位图，冷启动要读磁盘 + 解码 | ❌ 不在本轮范围 |

### 一处必须更正的既往判断

ADR-0053 的 Alternatives 2 曾以「**帮不到首次进入**」为由否决缓存 `MediaDetail`。
**这个理由站不住**，用户明确指出：

> details 端点所谓帮不到首次进入没有问题，缓存帮助的就是后续进入，所以加缓存逻辑没问题

cache-first 这条线做的**就是**后续进入——媒体库页（ADR-0052）、收藏页（ADR-0054）、聚合历史页
全是同一个道理。拿「帮不到首次进入」单独否决 `details` 属于双标。故本 ADR 推翻该项否决。

ADR-0053 当时列的另一条理由是「`shared/domain` 全树零 `@Serializable`，blob 路要新引一套序列化契约」。
这条**部分成立但被夸大**了：不需要给领域类型加注解，在 data 层写一套镜像 DTO 即可，而
`shared/data` 已经挂了 `yanamix.serialization` 插件、已经依赖 `kotlinx-serialization-json`。

## Decision

### 1. 新表 `CachedMediaDetail`，一行一个条目，payload 为 JSON blob

```
CachedMediaDetail(server_id, user_id, media_id, payload, payload_version, cached_at_epoch_ms)
PRIMARY KEY (server_id, user_id, media_id)
```

与 `CachedMediaItem` 的分工：后者存**列表摘要**（列与卡片字段一一对应），生命周期由列表查询快照
（`CachedQueryResult`）拥有；本表存**整份 `MediaDetail`**，由 `details()` 自己写入。

**不参与** ADR-0045 §3 的 reference-safe cleanup：本表的行不被任何查询快照引用，
只在「这个条目被打开过」时存在。它只因**退出服务器 / 清空缓存**而消失
（两条路径都已接线，见 `SqlCacheLifecycle`）——这一点必须接，否则退出账号后本地仍留着
该用户的观看进度与收藏态。

### 2. blob 而非关系化，理由是「没有按内部字段查询的需求」

关系化要建四五张表（season / episode / credit / chapter，且集自带 watchedState / chapters /
externalLinks 三层嵌套）+ 各自的外键与清理规则。而本表的**唯一消费者**是详情页首屏，
它每次都是「按 media_id 整份取出、整份交给 UI」，**从不**按季/集/演员做 SQL 查询或聚合。
既然没有任何按内部字段查询的需求，关系化只换来 schema 复杂度、不换来任何查询能力。

blob 的两条真实代价，摆明在此：
- **对 SQL 不透明**：没法按 media_id join 做部分清理，也没法在 `setFavorite` 写回后就地改一个字段。
- 因此收藏 / 已看写回后 blob 会陈旧。

代价可接受，因为 `details` **仍是每次进入都回源的实时端点**（见 §4）：blob 的角色只是**首帧填充**，
同一次页面访问内就会被网络真值整份替换，陈旧窗口是一次往返。与 ADR-0052 / ADR-0054
已接受的权衡同构。

### 3. payload 结构演进走版本号，不走 ALTER TABLE

`CachedMediaDetailPayload.VERSION`（data 层常量）。读取时与行上的 `payload_version` 比较，
**不等即按未命中处理**（`CacheRead.Miss`）而非损坏：旧版本写下的行**本身没错**，只是结构已经不认了。
判损坏会在日志里把一次正常的结构演进说成数据损坏。真正的 `Corrupt` 只留给两种情况——
**版本对得上却解不出来**，以及 **payload 里有这个 build 不认识的枚举名**（删过 / 改过名的成员）。

后者一律整份作废回源，**不猜默认值**：把不认识的 `MediaType` 当成 `Unknown` 会让季/集栏不渲染，
把不认识的 `WatchStatus` 当成 `Unwatched` 会让「已看」按钮显示一个错值。见
`.trellis/spec/backend/network-retry-cache-governance.md` §3。

### 4. `details()` 语义不变：仍然每次进入都回源

本轮**只加**「成功后把整份详情写进缓存」这一步。`details` **不接** `cachedLoad`、不设新鲜窗口、
不做 SWR、不发 `CachedContentRefreshed`——它的实时语义（ADR-0041）保持原样。

写缓存失败**不改变**本次返回（详情已经拿到了），但记一条 Warning：静默吞掉会让
「缓存从来没生效」无从排查。

### 5. 读接口挂在 `CachedMediaSummarySource` 上，不动 `MediaRepository`

新增 `cachedDetail(ref): DomainResult<MediaDetail>`，与既有 `cachedSummary` 并列。

**不加进 `MediaRepository.details`**：那个方法有 **19 处 override**（3 个生产实现 + 16 个测试替身），
而 `CachedMediaSummarySource` 只有 2 个实现 + 1 个测试 stub。ADR-0053 建这个窄接口时的理由
（「只有带 SQL 缓存的实现才有可返回的东西」）此处逐字适用。

`FakeMediaRepository` 恒返回 `NotFound`（fake 背后确实没有 SQL 缓存，这是真实答复而非降级）。

### 6. 首屏两级缓存，详情那一级优先

`DetailsStateHolder.load()`：

1. **整份详情缓存**（本 ADR）——命中则**整页**（含季 / 集 rail / 演职人员 / 章节 / 外部链接）
   首帧即可见。这是「第二次及以后进入」的正常路径。
2. **条目摘要缓存**（ADR-0053）——只有上半页。详情缓存未命中时的退路：摘要行来自列表快照，
   所以「刚从列表点进来、但从没打开过这一条」也能垫出 hero + 元信息。
3. 两级都未命中 ⇒ 停在 `Loading`，不伪造内容（与本轮改动前一致）。

**顺序不能反**：详情是摘要的严格超集，先画摘要再画详情等于白渲染一帧、且让下半页多闪一次。
钉住这一点的是 `cachedDetailWinsOverTheSummaryBecauseItIsAStrictSuperset`（断言摘要那一级
**根本没被读**）。

新增 `DetailProvenance.CachedDetail`。它与 `Server` 的**字段完整度一致**（就是上一次 `details`
响应的原样存档），故空字段就是真的空、UI 可照 `Server` 一样渲染空态；差别只在**时效**。
两个派生属性把这两层含义分开，避免调用点各自 `when` 一遍再漏掉新成员：
- `isFromCache`（= CachedSummary ∪ CachedDetail）：用于「回源失败时保留已画出的内容」（ADR-0041 §4.5）。
- `hasFullDetailFields`（= 非 CachedSummary）：用于外部链接栏门控——只有摘要态缺那一栏的数据。

### 6.1 详情缓存命中时**立即发起选轨**

摘要态刻意不发起选轨（ADR-0053），因为摘要没有集列表、剧集的续播目标无从得知。
**详情缓存没有这个限制**：集列表在手，播放目标此刻就能定下来 ⇒ 选轨比 `details()` 早整整一个往返
（剧集是并发后的两个往返）。选轨胶囊与媒体信息栏随之提前就位。

随之需要一道门 `shouldResolveTracks`：真详情到达后**不得**无条件重启选轨——那会 cancel 掉
缓存路径已经发出的在途请求，把这份收益自己抹掉。目标变了（缓存陈旧、续播集已不同）则照常重来。

> **⚠️ 本节的门当时装错了位置，已由 [ADR-0058](0058-track-fields-owned-by-the-track-axis.md) 更正。**
> `shouldResolveTracks` 被放在 `projectContent` **之后**调用，而后者会把 `tracks` 抹成 null，
> 于是它最后一行的判据恒真、整道门只剩「job 还活着」一条实际有效。用户报告的
> 「进详情页选轨胶囊有时二次加载」正是这个缺陷：`resolvePlayback` 先于 `details()` 返回时白发第二次请求。
> 上面这段的**意图**不变，实现改为「选轨字段由选轨轴所有、加载轴继承」，见 ADR-0058。

### 7. 剧集的季 / 集请求改并发

`EmbyDatasource.loadDetails` 原为 3 个串行 HTTP。Seasons 与 Episodes 只依赖 `mediaId` + `userId`、
互不依赖 ⇒ 用 `coroutineScope { async … }` 并发，**3 个往返压到 2 个**。

**本体请求仍必须先返回**：`isSeries` 只有它能回答。为了「更早并发」而在不知类型时就发那两个请求，
会给每部电影白发两次——`movieDetailsDoesNotRequestSeasonsOrEpisodes` 钉住这一点。

失败语义不变：任一子请求失败即整份失败（缺季或缺集的详情页会把「还没到」显示成「没有」）。

`kotlinx-coroutines` 无需新增依赖：`shared:domain` 以 `api(...)` 暴露，emby 模块经它已在编译期可得。

## Consequences

- **第二次及以后进入详情页，整页首帧可见**：hero / 元信息 / 简介 / 收藏 / 已看 / 季 / 集 rail /
  演职人员 / 章节 / 外部链接全部由本地画出，随后被一次回源整份替换。
- **剧集冷路径少一个往返**（3 → 2）。
- **选轨提前一个往返**（详情缓存命中时）。
- 缓存态可能短暂显示**陈旧的观看进度 / 收藏态 / 集列表**，随后被更正。与 ADR-0052 / 0054 同一权衡。
- 每个打开过的条目多一行 blob。剧集的 payload 含全部集，是本表最大的一类行。
- 退出服务器 / 清空缓存会一并清掉本表（已接线）。

### 已知未覆盖

1. ~~**选轨胶囊 / 媒体信息栏仍等一次 `PlaybackInfo`**~~ ——**已由 [ADR-0057](0057-playback-tracks-intrinsic-cache.md)
   处理（同日）**。下述两个约束里，① 的 profile 指纹方案**被推翻**：ADR-0057 选择只缓存与 profile
   无关的文件固有部分、delivery 留「未知」，故本表结构上不需要指纹。② 照原样落地。原文保留如下。

   用户已指出我先前「过期即废」的说法**过宽**：
   该响应里 `PlaySessionId` / `TranscodingUrl` / `DirectStreamUrl` / `RequiredHttpHeaders` 确实是
   会话性的，但**详情页消费的不是它们**——页面只读 `media.tracks` 与 `state.sources` 里的
   codec / language / channels / 分辨率 / 容器 / 文件大小等，全部来自 `MediaSources[].MediaStreams`，
   是**文件固有属性**（已 grep 确认 details 模块零处引用 `source.uri` / `requiredHttpHeaders`）。
   故这块**可缓存**，作为独立一项推进。落地时的两个约束已经明确：
   ① 缓存键必须带 DeviceProfile 指纹——`SupportsDirectPlay` / `TranscodingReasons` /
   delivery(直连还是转码) 取决于请求里带的 profile，而 profile 随播放器构建变化；
   ② 只缓存文件固有部分，**session 字段不入库**（让误用在结构上不可能，而不是靠注释约定）。
2. **图片像素仍要解码**：缓存存 URL 不存位图。
3. **`setFavorite` / 标记已看不就地更新 blob**：blob 对 SQL 不透明。因 §4 的实时回源，陈旧窗口是
   一次往返，不单独处理。
4. **集（`MediaType.Episode`）的父级 logo 换图**：沿用 ADR-0053 已知未覆盖 2，未变。

## Alternatives Considered

1. **关系化成四五张表**。见 §2：本表没有任何按内部字段查询的需求，关系化只换来复杂度。
2. **给 domain 类型加 `@Serializable`**。会把序列化契约焊进领域层，且 `shared/domain` 全树至今零注解
   是一条明确的边界。镜像 DTO 把这份耦合关在 data 层，代价是多一层映射——而那层映射正好是
   「不认识的枚举名 ⇒ 整份作废」这条纪律的落点。
3. **`details` 接 `cachedLoad` + `maxAgeMs = 0`**（与 watchHistory / favorites 同构）。放弃：
   那条编排的 `kind` 参数会让本端点出现在 `CachedContentRefreshed` 的 kind 枚举里，而详情页
   **不需要**「刷新完成后再重读一次」——它自己那次 `details()` 就是刷新。接进去只会让
   「这里有一条后台刷新路径」这个错误印象留在代码里（与 ADR-0053 拒绝复用 `cachedLoad` 同一理由）。
4. **为了更早并发，不等本体就发 Seasons / Episodes**。每部电影白发两个请求。放弃（见 §7）。

## Verification

- **数据层**（`CachingMediaRepositoryTest`，`:shared:data` 253 tests）：
  - `detailRoundTripsThroughTheCacheWithEveryDetailOnlyBlockIntact`——季 / 集 / 演职人员 / 章节 /
    外部链接 / 外部 id / 入库时间 / 收藏 / 观看态 / `fullSizeUrl` 逐项还原，含**集自带的嵌套块**
    （每集各自的 watchedState / chapters / isFavorite）；且第二次读**零网络**。
  - `detailCacheMissIsAnExplicitNotFoundWithZeroNetwork`、
    `detailPayloadThatFailsToDecodeIsNotFoundInsteadOfPartialFields`（不返回半份详情）。
  - `detailPayloadVersionMismatchIsTreatedAsMissRatherThanCorruption`。**红检**：删掉版本闸后本例转红。
    注意本例**第一版是假绿**——当时用 `payload = "{}"` 配错版本号，两条路径都因解码失败到达
    `NotFound`，断言分不出 Miss 与 Corrupt；改为「**合法 payload** + 只把版本号改掉」后才真正钉住。
  - `detailsStillHitsTheNetworkEveryTimeBecauseItIsNotAServeFromCacheEndpoint`（§4 的实时语义）。
  - `detailCacheIsScopedPerServerAndClearedWithThatServer`。
- **状态持有者**（`DetailsStateHolderTest`，33 tests）：
  - `cachedDetailPaintsTheWholePageIncludingSeasonsAndEpisodesBeforeTheNetworkReturns`——
    `details()` 被闸住期间页面已是 `Content(CachedDetail)` 且季/集在位、播放按钮**不是** resolving；
    放闸后整份替换为 `Server`。
  - `cachedDetailWinsOverTheSummaryBecauseItIsAStrictSuperset`。**红检**：把两级顺序倒过来后
    **只有**本例转红。
  - `detailCacheMissFallsBackToTheSummaryLevel`、`bothCacheLevelsMissingLeavesTheLoadingStateExactlyAsBefore`。
  - `cachedDetailSurvivesADetailsFailureInsteadOfBeingReplacedByAFullPageError`（§6 的 `isFromCache`）。
  - `supersededCachedDetailDoesNotOverwriteANewerLoadIntent`（request-ownership：新提交点同样校验代号；
    装置刻意让第二次详情读未命中，使代号校验成为唯一防线，否则「state 不是 Loading 就不提交」会假绿）。
- **datasource**（`EmbyDatasourceDetailsTest`，7 tests）：
  - `seriesSeasonsAndEpisodesAreRequestedConcurrently`——两个 handler 互相等对方报到，
    **并发才能双双完成、串行必然挂死**，故不依赖任何计时阈值。**红检**：改回串行后本例转红。
    本例第一版也曾假红：`runTest` 的 `withTimeout` 用虚拟时钟，测试调度器一空闲就把时间推到超时点，
    连并发实现都被判超时 ⇒ 必须 `withContext(Dispatchers.Default)` 走真实时间与真实并行。
  - `movieDetailsDoesNotRequestSeasonsOrEpisodes`（§7 的「必须先等本体」）。
- **`:shared:data:verifySqlDelightMigration`**：BUILD SUCCESSFUL。
- 编译：`:shared:data`、`:shared:feature:details`、`:datasource:emby`、`:shared:app-shell` 全绿。

真机验收：**未做**（本 ADR 落地于无人值守时段）。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-26 | v1.0 | 初始决策：新表 `CachedMediaDetail`（blob + 版本号，不参与 reference-safe cleanup）；`details()` 成功后写缓存但保持实时回源语义；读接口挂 `CachedMediaSummarySource`；详情页首屏两级缓存（详情优先于摘要）+ `DetailProvenance.CachedDetail`；详情缓存命中时提前发起选轨并加 `shouldResolveTracks` 门；`EmbyDatasource.loadDetails` 的季/集改并发 | 用户指出 ADR-0053 以「帮不到首次进入」否决详情缓存属于双标——cache-first 这条线做的就是后续进入。同轮核实「blob 要给 domain 加 @Serializable」不成立（data 层镜像 DTO 即可），故原否决的两条理由均不再有效 |
| 2026-08-26 | v1.1 | §6.1 的 `shouldResolveTracks` 门标记为**当轮实现不成立**，改由 [ADR-0058](0058-track-fields-owned-by-the-track-axis.md) 补全：该门被放在「加载轴已把选轨字段抹平」之后调用，唯一实质判据 `tracks == null` 恒真，只剩「job 还活着」一条有效 | 用户报告进详情页时选轨胶囊有时二次加载。核查确认这道门在 `resolvePlayback` 先于 `details()` 返回的时序下完全失效，且加载轴每次提交都会抹平选轨轴的字段 |
