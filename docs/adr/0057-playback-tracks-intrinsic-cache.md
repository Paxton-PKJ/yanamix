# ADR-0057: 播放信息「文件固有部分」入缓存，让选轨胶囊与媒体信息栏首帧就位

## Status

Accepted（用户 2026-08-26 在 ADR-0055 / ADR-0056 同轮之后追加批准；设计分歧点由用户选定「选项 1」）

- 兑现 [ADR-0056](0056-media-detail-snapshot-cache.md)「已知未覆盖」第 1 项。
- 沿用 [ADR-0045](0045-cache-and-image-loading-identity-lifecycle.md) 的 `CacheScope(serverId, userId)`；
  与 [ADR-0056](0056-media-detail-snapshot-cache.md) 的表同类：**不参与** §3 的 reference-safe cleanup。
- 沿用 [ADR-0051](0051-repository-storage-off-main-thread.md)：本表读写同在 `storageContext`。
- **不改** `resolvePlayback` 的实时定位，见本文第 8 节。原引文件 `0041-realtime-endpoints-and-cache-boundary.md` 在公开基线中不可得，同号刷新机制 ADR 不能代替原文。

## Context

ADR-0056 落地后，详情页首屏只剩两项还在等：图片像素（不在缓存范围）与**选轨胶囊 / 媒体信息栏**。
后者等的是 `POST /Items/{id}/PlaybackInfo`。

### 我先前的判断错在哪

我最初把这块整体判为「过期即废、不可缓存」。用户当场纠正，逐字段核对后**这个说法过宽**：

`PlaybackInfo` 的响应把两类东西混在一条 JSON 里。

| 类别 | 字段 | 谁在消费 | 可缓存 |
|---|---|---|---|
| 会话产物 | `PlaySessionId`、`TranscodingUrl`、`DirectStreamUrl`、`RequiredHttpHeaders`、字幕 `DeliveryUrl` | **播放器**经 `prepare()` 消费 | ❌ 过期即废，且含凭据 |
| 协商结论 | `SupportsDirectPlay`、`TranscodingReasons`、delivery(直放/转码) | 播放前置判断 / 跨服画质比较 | ❌ 取决于本机 DeviceProfile |
| **文件固有属性** | 容器 / 路径 / 文件大小 / 逐轨 codec、语言、声道、采样率、分辨率、HDR、帧率、色彩 | **详情页** | ✅ 与谁在什么设备上播无关 |

详情页消费的只有第三类（`media.tracks` 与 `state.sources` 里的展示字段），已 grep 确认
details 模块**零处**引用 `source.uri` / `requiredHttpHeaders`。所以这块可缓存，先前的整体否决作废。

### 分歧点：delivery 怎么办

第二类里的 delivery 是唯一麻烦的：它既不是文件属性、也确实**出现在详情页可见处**
（版本标签上的「直放 / 转码」标记，以及 `EvaluateCrossServerEpisodeCopiesUseCase` 的画质比较）。
两条路摆给用户：

- **选项 1**：只缓存文件固有部分；delivery 留空（= 未知），等本次真协商回来补上。
- 选项 2：把 DeviceProfile 指纹编进缓存键，连 delivery 一起缓存。

用户选 **1**。

## Decision

### 1. 只缓存文件固有部分；delivery 保持「未知」直到真协商到达

**不引入 DeviceProfile 指纹列**。理由是选项 2 的成本与收益都算过：
指纹要覆盖 profile 里每个影响协商结果的字段，而 profile 随播放器构建与平台能力变化 ⇒
每次播放器改造都可能静默让全表失效，且「指纹算漏一个字段」的后果是**显示错的 delivery**
（把转码显示成直放），比显示「未知」严重得多。

于是本表**没有** profile 指纹列——因为存进去的东西全部与 profile 无关。这就是选项 1 的全部意义：
不是「暂时不做指纹」，而是**结构上不需要**。

delivery 读回为 `null` 是**诚实值**：本地确实不知道。不是待填空位，也不猜默认值——
猜 `Direct` 会让用户以为能直放，猜 `Transcoded` 会让跨服比较把一份好拷贝判次。

### 2. 新表 `CachedPlaybackTracks`，与 `CachedMediaDetail` 同形

```
CachedPlaybackTracks(server_id, user_id, media_id, payload, payload_version, cached_at_epoch_ms)
PRIMARY KEY (server_id, user_id, media_id)
```

blob + `payload_version`，版本不等即**按未命中处理**（不是损坏）——与 ADR-0056 §3 同一条纪律，
理由逐字适用：旧版本写下的行本身没错，只是结构已经不认了。

同为「不被任何查询快照引用」的表，故不参与 reference-safe cleanup，只因**退出服务器 / 清空缓存**
而消失（`SqlCacheLifecycle` 两条路径都已接线）。

### 3. session 字段在**写**的那一侧就被丢掉，不是靠注释约定

`PlayerMediaSource.toCachedPlaybackSourcePayload(sourceKey)` 的映射目标 `SourcePayload` / `SubtitleTrackPayload`
**根本没有** `uri` / `requiredHttpHeaders` / `delivery` / `url` 这些字段。于是「误存凭据」在类型上
不可能发生，而不是「记得别存」。

被刻意省掉的六项：`uri`、`requiredHttpHeaders`、`PlaySessionId`、`delivery`、
字幕 `url`、`selectedTracks`。前三项含凭据，落盘本身就是问题；后三项是协商 / 本地推导结论。

钉住这条的是 `neverPersistsSessionBoundFieldsBecauseTheyExpireWithTheSession`——它断言的是
**磁盘上那串 JSON 里没有这些键**，所以哪天有人给 `CachedPlaybackSource` 加回一个 `uri` 字段，
这个测试照样会红。断言对象是「落盘内容」而不是「还原后的对象」，是刻意的。

### 4. 新接口 `MediaSourceInfo`：可播的源与只可展示的源共用一套渲染

`PlayerMediaSource.uri` 是**非空**的。要把缓存内容塞回那个类型，就必须为 uri 编一个空串 ⇒
造出「看着能播、一播就错」的对象，正是 AGENTS.md 禁止的埋雷式默认值。

所以抽出展示契约：

```kotlin
interface MediaSourceInfo {
    val id: String
    val container: String?
    val mimeType: String?
    val path: String?
    val sizeBytes: Long?
    val tracks: PlayerTracks
}
```

- `PlayerMediaSource : MediaSourceInfo`——**可播**，带非空 uri、会话 headers、真 delivery。
- `CachedPlaybackSource : MediaSourceInfo`——**只可展示**，没有 uri，缺席即「本地不知道」。

展示侧（`versionTitle()` / `versionTags()` / 媒体信息栏 / 三段胶囊）一律面向接口，
所以两种来源共用同一条渲染路径，**不产生第二套 UI 代码**。

### 5. `sources` 与 `cachedSources` 是两个字段，不合并

```kotlin
val sources: List<PlayerMediaSource> = emptyList(),      // 真协商结果
val cachedSources: List<CachedPlaybackSource> = emptyList(), // 缓存还原
val displaySources: List<MediaSourceInfo>
    get() = if (sources.isNotEmpty()) sources else cachedSources
```

`sources` **不能**放宽成 `List<MediaSourceInfo>`：`EvaluateCrossServerEpisodeCopiesUseCase`
要读真 delivery 做画质比较（`DetailsStateHolder.kt:843`）。放宽了它就拿不到，
而缓存源里那一项本就不存在（§1）。合并成一个字段等于把「知道」与「不知道」混进同一容器，
下游再也分不出来。

真协商到达时 `applyResolvedTracks` 把 `cachedSources` 清空——同一时刻只有一个真相来源。

### 6. 缓存态的标签**可看不可点**

新增相位 `CapsulePhase.CachedPreview`（与 `Loading` 的区别是「有真内容可看」而非「什么都没有」），
三段全部 `enabled = false`（`trackSelectionEnabled = sources.isNotEmpty()`）。

不可点是必须的：一次选择会写 `preferredSourceId` 并影响真实播放，而缓存里的 source id
可能已经不在服务器上（换过文件 / 转码档变了）。可点就等于允许用户对陈旧数据下一个会生效的决定。
显示真文案 + 不可点，是「先让你看清有什么」与「别拿旧数据做决定」之间唯一诚实的组合。

媒体信息栏的门控从 `trackPreviewState == Ready` 放宽为「`displaySources` 非空」——
它是纯展示、无交互，没有上面那层顾虑。

### 7. 读接口落在 data 层，不是 domain

`CachedPlaybackTracksSource.cachedPlaybackTracks(ref): DomainResult<List<CachedPlaybackSource>>`
放在 `shared/data`，**不能**照 ADR-0056 的样子挂进 `shared/domain`：
返回类型是 player 类型，而 domain 看不见 `video-player-api`。

装配上 `RealPlaybackUseCase` 与 `FakePlaybackUseCase` 各自 `binds arrayOf(PlaybackUseCase::class,
CachedPlaybackTracksSource::class)`，详情页注入的是后者这个窄接口。
fake 分支恒返回 `NotFound`——fake 背后确实没有 SQL 缓存，这是**真实答复**而非降级。

### 8. `resolvePlayback()` 语义不变：仍然每次都真协商

本轮只加「成功后把文件固有部分写进缓存」这一步。不接 `cachedLoad`、不设新鲜窗口、不做 SWR。
写缓存失败**不改变**本次播放解析结果，但记一条 Warning——静默吞掉会让「缓存从来没生效」无从排查。

## Consequences

- **第二次及以后进入详情页，选轨胶囊三段与媒体信息栏首帧即有真文案**：版本名、音轨（codec /
  声道 / 语言）、字幕、容器、文件大小、分辨率、HDR、帧率全部由本地画出。
- 缓存态三段**不可点**，真协商到达后转为可交互（同一 Row 就地换相位，不整块淡入）。
- 版本标签上的「直放 / 转码」在缓存态**不显示**（未知），真协商到达后出现。
- 跨服画质比较仍等真协商——它读的就是 delivery。
- 每个播放解析过的文件 source 多一行 blob；同文件 direct/transcoded 变体共享一行。
- 退出服务器 / 清空缓存会一并清掉本表（已接线）。

### 已知未覆盖

1. **本轮只有 store 级测试**（`PlaybackTracksCacheStoreTest` 8 例）。holder 级「缓存命中 ⇒
   首帧就有胶囊内容」与 UI 级「缓存态不可点」**没有测试**，靠的是编译期类型与人工核对。
   ADR-0055 / 0056 两项都有 holder 级测试，本项是缺口，已登记 follow-up。
2. **图片像素仍要解码**：缓存存 URL 不存位图（沿用 ADR-0056 已知未覆盖 2）。
3. **首次进入无收益**：本地没有任何一行。cache-first 这条线一贯如此。
4. **真机验收未做**。

## Alternatives Considered

1. **把 DeviceProfile 指纹编进缓存键，连 delivery 一起缓存**（选项 2）。用户选了 1。
   核心风险是「指纹算漏一个字段 ⇒ 显示错的 delivery」，比显示未知严重；且 profile 随播放器构建
   变化，指纹会成为一个需要长期同步维护的隐性契约。
2. **缓存内容塞回 `PlayerMediaSource`**。它的 `uri` 非空 ⇒ 必须编空串。见 §4。
3. **`sources` 放宽为 `List<MediaSourceInfo>`，只留一个字段**。跨服画质比较拿不到真 delivery。见 §5。
4. **缓存态三段可点**。允许用户对可能已不存在的 source id 下一个会生效的决定。见 §6。
5. **也把 delivery 存下来但标注「可能过期」**。UI 无法表达「这个标记也许是错的」，
   用户看到「直放」就会当真。宁可不显示。

## Verification

- **`PlaybackTracksCacheStoreTest`**（`:shared:data` desktopTest，8 例全绿）：
  - `roundTripsEveryFieldTheTrackCapsuleAndMediaInfoRowsActuallyRender`——胶囊与媒体信息栏
    渲染用到的字段逐项还原。
  - `neverPersistsSessionBoundFieldsBecauseTheyExpireWithTheSession`——断言**磁盘 JSON**
    里不存在那六项的键（见 §3，故对未来加字段也有效）。
  - `payloadVersionMismatchReadsAsMissRatherThanCorruption`。**红检**：删掉
    `read()` 里的 `if (row.payload_version != VERSION) return null` 后**只有本例**转红
    （8 例 1 失败）；闸已恢复并确认仅存一处、无遗留标记。
  - `readMissIsNullSoTheCallerFallsBackToARealNegotiation`、
    `undecodablePayloadReadsAsMissInsteadOfHalfASource`（不返回半份源）。
  - `cacheIsScopedPerUserSoASecondAccountNeverSeesTheFirstOnesTracks`、
    `sameFileDirectAndTranscodedVariantsShareOneCacheOwner`、
    `differentFilesCoexistAndACompleteRefreshRemovesMissingFiles`、`emptySourceListIsNotWrittenAtAll`。
- **`:shared:data:verifySqlDelightMigration`**：通过。
- 全量：`:shared:data` 261 例、`:shared:feature:details` 84 例、`:datasource:emby` 86 例、
  `:shared:playback:playback-resolver` 8 例，failures 0 / errors 0。
- 编译：`:shared:data`、`:shared:feature:details`、`:shared:ui:mediaselect`、
  `:shared:video-player:video-player-api`、`:shared:app-shell` 的 desktop 与 `compileAndroidMain` 全绿。

真机验收：**未做**（本 ADR 落地于无人值守时段）。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-27 | v1.2 | 同一 `source_key` 的多个播放变体归并时显式优先 `PlaybackDelivery.Direct`，仅无 direct 时使用首个变体；schema maintenance 同时校验生成查询所需全部列 | 独立复核发现按 PlaybackInfo 返回顺序选变体可能把转码输出的容器/轨道当作文件固有属性；仅校验主键和两列也可能放过无法满足 generated query 的损坏表 |
| 2026-08-27 | v1.1 | 将 `CachedPlaybackTracks` 从 media 级整份 blob 改为 `(server,user,media,source_key)` 文件 owner 集合；`source_key` 使用 datasource 已证明的 `MediaSource.Id`，同文件 direct/transcoded 变体合并；完整响应在单事务内替换 source set；`resolvePlayback()` 按 `(server,user,media)` single-flight，并在提交前复核 session fingerprint；旧三元主键表定向失效 | 原实现把 `PlayerMediaSource.id` 的 `:direct/:transcoded` 协商变体当作文件身份，并允许并发 PlaybackInfo 按完成顺序覆盖整份 blob。旧 payload 无法可靠反推出文件 identity，故不解析后缀、不伪造迁移值 |
| 2026-08-26 | v1.0 | 初始决策：新表 `CachedPlaybackTracks`（blob + 版本号，无 profile 指纹）；只存文件固有属性，六项 session / 协商字段在写侧即被丢弃；新增 `MediaSourceInfo` 展示契约让可播源与只可展示源共用渲染；`sources` / `cachedSources` 分立；缓存态选轨三段可看不可点；`resolvePlayback()` 保持实时语义 | 我先前把选轨胶囊整体判为「不可缓存」被用户纠正——页面消费的全是文件固有属性。delivery 的处置由用户在两个选项中选定「不做 profile 指纹、留未知」 |
