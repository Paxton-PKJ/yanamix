# ADR-0041: Stage 8 页面内容刷新触发机制（数据变更总线 + 可见性重读）

## Status

Accepted

Builds on ADR-0006（app-shell 自有导航状态边界）、ADR-0032 / ADR-0033（Nav3 分标签独立回退栈与 holder 生命周期）、ADR-0037（收藏页）。

## Context

Stage 8 的持久化根标签 holder（`libraryHolder` / `favoritesHolder` 等）通过 appScope 按 `activeServer.id` 记忆，只在 `init{}` 读取一次数据；离屏标签在 `AnimatedContent` 下保持组合，holder 不销毁也不再重读。子页面 holder 经 `nav.entryHolder(route)` 懒创建，出栈即销毁，返回时不重载。

现有的缓存仓储 `CachingMediaRepository` 采用 stale-while-revalidate（12h TTL、语义版本缓存键），只在“读取时”触发后台刷新；收藏 / 观看历史 / 详情 / 搜索属于实时端点（每次读取都走网络）。因此，一个页面上的写操作（如详情页切换收藏 / 观看状态、播放结束更新观看进度）不会自动传播到其他已存活但不再重读的页面——这是本设计要填补的缺口。

项目中已有的跨屏反应式范式是 `TrackSelectionRepository.observe(ref)`：写入后 `MutableSharedFlow<MediaRef>.tryEmit(ref)`，订阅方按匹配 ref 重读。本设计复用同一“事件通知 + 重读”思路（而非全量值推送），并保持非挂起的 `tryEmit`。

Confirmed via /grilling design questions:

- 缺口不在“写入”而在“写入成功后发出事件”——详情页 `toggleFavorite` / `toggleWatched` 已经写仓储并做乐观本地更新。
- 采用“事件通知 + 订阅方重读”，不做全量值推送；发送侧非挂起（`tryEmit`），与 `TrackSelectionRepository` 一致。
- 重读时机绑定“可见性边界”（标签变为活动 / 顶层 route 回到本页），而非持续监听；顶层不变的页面（如详情页发起写操作时自身仍在栈顶）当次只置脏、不立即重读，从而保住自身乐观状态，被覆盖后返回时才携脏重读。
- 事件类型清单：收藏变更、观看状态变更两类；每个事件带 `MediaRef`。
- 总线接口放在 domain 层，实现放在 data 层，经 Koin `single` 注入，构造沿用 DataModule 既有约定（各仓储自带 `CoroutineScope(SupervisorJob() + Dispatchers.IO)`）。
- 各 holder 订阅范围收敛：媒体库只关心观看变更，收藏页关心两类，详情页只关心与自身 ref / 当前播放目标 ref 匹配的两类。
- 重读语义：缓存端点走 `Default`（命中缓存 + 后台 SWR），实时端点仅在“已置脏”时重读；重读失败保留旧数据并保留脏标记。
- 手动刷新（触控下拉、指针刷新键、TV 菜单键）走 `ForceRefresh`；错误态重试沿用既有 `retry()`。

## Decision

### 1. domain 层新增数据变更事件与总线接口

```kotlin
sealed interface DataChangeEvent {
    val ref: MediaRef
    data class FavoriteChanged(override val ref: MediaRef, val favorite: Boolean) : DataChangeEvent
    data class WatchedChanged(override val ref: MediaRef, val watched: Boolean) : DataChangeEvent
    data class PlaybackProgressChanged(override val ref: MediaRef) : DataChangeEvent
}

interface DataChangeBus {
    val events: SharedFlow<DataChangeEvent>   // replay = 0, extraBufferCapacity > 0（非挂起 tryEmit）
    fun emit(event: DataChangeEvent)
}
```

> 事件类型三类见「Amendment 2026-07-08」——`WatchedChanged` 仅用于来源已知 watched 真值的写路径（显式标记 / 播放完成）；播放中途停止/关闭因客户端无法判定 watched 真值，改用不带布尔的 `PlaybackProgressChanged`。

- 事件只携带“发生了什么变更 + 目标 ref”，不携带完整数据值；订阅方据此决定是否重读。
- `replay = 0`：新订阅方不回放历史事件；只对订阅后发生的变更响应。可见性重读机制负责补齐订阅前错过的变更（见第 4 点脏标记语义）。
- `extraBufferCapacity > 0` 保证发送侧非挂起 `tryEmit`，与 `TrackSelectionRepository` 一致。

### 2. data 层实现 + DI 注册

- 在 data 层实现 `RealDataChangeBus`，内部 `MutableSharedFlow<DataChangeEvent>(replay = 0, extraBufferCapacity = 64)`。
- Koin `single { RealDataChangeBus() as DataChangeBus }`，供各仓储与各 feature holder 注入。

### 3. 写入成功后发出事件（write-through emit）

在既有写路径的“成功”分支后追加 `bus.emit(...)`，不改变正常成功路径本身：

- `MediaRepository.setFavorite(ref, favorite)`（实现 `CachingMediaRepository`）成功 → `emit(FavoriteChanged(ref, favorite))`。
- 显式观看标记 `MediaUserDataUseCase.markWatched` / `markUnwatched`（实现 `RealMediaUserDataUseCase`）成功 → `emit(WatchedChanged(ref, watched))`（来源已知 watched 真值）。
- 播放结束——实际路径是 `PlaybackSessionManager.reportCompleted` / `reportStopped` / `close`（实现 `DefaultPlaybackSessionManager.stopStartedState`）向服务端上报 stop 成功后 → `emit(PlaybackProgressChanged(ref))`。该层无法区分“看完”与“中途停”（服务端按阈值判定 watched），故不伪造 watched 布尔，只通知“该 ref 的播放进度 / 继续观看条目可能已变”，由订阅方重读。`domain/repository/PlaybackRepository.kt` 的 `stop(...)` 接口目前无实现（Stage 1 预留契约），本机制不接该未实现路径。

### 4. 各 holder 订阅 + 置脏 + 可见性重读

订阅范围收敛：

| Holder | 订阅事件 | 重读目标 |
|---|---|---|
| Library | `WatchedChanged` + `PlaybackProgressChanged` | 继续观看 / 观看历史（实时端点）——继续观看行的更新主要正由播放结束驱动 |
| Favorites | `FavoriteChanged` + `WatchedChanged` | 收藏列表（实时端点） |
| Details | 仅与自身 ref / 当前播放目标 ref 匹配的三类 | 详情（实时端点） |

置脏与重读语义：

1. holder 订阅 `bus.events`，收到相关事件后不立即重读，而是置对应脏标记（`dirtyWatched` / `dirtyFavorite`）。
2. 重读由“可见性边界”触发：标签变为活动、或顶层 route 回到本页时，Route 层调用 `holder.onVisible()`。
3. `onVisible()` 中：缓存端点走 `Default`（命中缓存 + 后台 SWR）；实时端点仅在对应脏标记为真时重读，重读成功后清脏。
4. 顶层不变的页面（详情页发起写操作时自身仍在栈顶）当次只置脏、不重读，保住自身乐观状态；被其他页面覆盖后返回，才在 `onVisible()` 携脏重读。
5. 重读失败：保留旧数据 + 保留脏标记（下次可见时再试），不伪造成功、不静默清脏。

### 5. 手动刷新与错误重试保持独立

- 手动刷新（触控下拉刷新、指针刷新键、TV 菜单键）→ `ForceRefresh`，绕过脏标记，无条件重读。
- 错误态重试沿用既有 `retry()`，不并入本机制。

> **落地补记（2026-07-09）**：本节的三平台手动刷新已由 **ADR-0043**（三平台手动刷新交互 + holder `forceRefresh` 契约）正式落地——统一包装组件 `YanamixRefreshablePage` 按 `LocalInputMode` 分派下拉 / F5 / Menu 键，各内容 holder 新增 `forceRefresh()`，失败沿用本 ADR §4.5「保留旧内容 + 仅清 isRefreshing」。详见 ADR-0043。

## Consequences

- 跨页面写操作（收藏、观看、播放结束）能在目标页面下次可见时正确反映，无需用户手动刷新。
- 发送侧非挂起、订阅侧按 ref 收敛，避免无关页面被唤醒重读。
- 详情页乐观更新不被自身事件覆盖（当次只置脏不重读），交互无闪烁。
- 新增一个 app 级单例 `DataChangeBus`，写路径新增一行 emit；对既有成功 / 失败分支语义无侵入。
- feature 层只依赖 domain 的 `DataChangeBus` 接口，不触及具体 datasource，符合分层约束。
- `replay = 0` + 可见性重读组合下，订阅建立前发生的变更不会被事件直接送达；由脏标记 + 可见性重读的“下次可见必重读实时端点”兜底覆盖此窗口（实时端点每次可见读取即最新）。

## Alternatives Considered

1. **全量值推送（事件携带完整数据）**：发送侧需组装完整领域对象，耦合高且易与订阅方期望的查询参数不一致；放弃，改用“事件通知 + 订阅方重读”。
2. **收到事件立即重读（不置脏、不等可见）**：离屏页面会被频繁唤醒重读实时端点，浪费网络；且详情页自身写操作会立即触发重读覆盖乐观状态导致闪烁；放弃。
3. **轮询 / 定时刷新**：无变更依据的固定间隔轮询违反 AGENTS.md“禁止无依据的时间阈值”，且实时性差；放弃。
4. **在 app-shell 用回调显式刷新（如 `handleServerIconSelectionDone` 那种一次性回调）**：只适合单点、已知目标的场景，无法覆盖任意页面对任意 ref 写操作的传播；作为通用机制不可扩展，放弃。

## Amendment 2026-08-24：新增第四类事件 `CachedContentRefreshed`（缓存刷新回传）

本 ADR §Context 记载「`CachingMediaRepository` 采用 stale-while-revalidate……只在『读取时』触发后台刷新」。
落地调查（`docs/fix-reports/stage-8-page-entry-loading-state-investigation.md` §二）发现该机制**只做了前半句**：
`launchBackgroundRefresh` 的结果只写进 SQLite，**没有任何回传通道**，调用方拿到的仍是那份陈旧数据，
直到下次重新加载才看得到新值。即「先给旧数据、后台再刷新」对用户表现为「显示旧数据且一直不更新」。

据此新增第四类事件（用户 2026-08-24 拍板，见
`docs/stages/changes/stage-8-page-entry-cache-first-first-paint.md` Decision 3）：

```kotlin
data class CachedContentRefreshed(override val serverId: ServerId, val kind: CachedContentKind) : DataChangeEvent
enum class CachedContentKind { Libraries, Latest, Browse, Genres }
```

与前三类的语义差异，须注意：

1. **只带粗粒度 `kind`，不带 cacheKey**。缓存键是 data 层内部概念（含端点语义版本、`CacheScope`
   与仓储接受的全部 query/filter/sort/pagination 参数），泄给 feature 层会让页面依赖仓储的键构造。
   沿用本 ADR「事件通知 + 订阅方重读」模型。
2. **不走「置脏 + 可见性重读」，而是就地重读**。这是对本 ADR §4.2 的**有意例外**：该路径以
   `CachePolicy.CacheOnly` 读本地快照，**零网络**（且经 ADR-0051 已离开主线程），
   而它要解决的正是「陈旧数据显示出来后一直不更新」——推迟到下次可见就完全失去意义。
   §4 那条「不立即重读」的理由是「避免离屏页被频繁唤醒**发网络请求**」，在零网络路径上不成立。
3. **静默**：不进 Loading、不置 `isRefreshing`。这不是用户发起的操作，不该出现进度指示，
   更不能把已显示的内容换回转圈。读失败保留旧内容，沿用 §4.5。
4. **收敛靠 in-flight 守卫**：每个 holder 一个 `cacheReloadJob`，「已在重读中就不再启动」。
   一次 `load()` 会触发 N 条同类查询各自的后台刷新、于是来 N 个事件，靠这个自然收敛。
   不引入时间阈值、次数上限或节流。
5. **订阅方**：媒体库（libraries/latest/browse）、分区浏览（按当前页签的 `cachedContentKind()`）、
   下钻列表（browse）。收藏 / 聚合收藏 / 聚合历史 / 详情**均不订阅**——它们读的是实时端点，
   与 SQL 缓存无关（各自 `when` 里已补显式 false/Unit 分支说明理由）。

   > **Superseded 2026-08-25（ADR-0054）** —— 本条的后半句已作废。三处现在都订阅：
   > **收藏 / 聚合收藏** 因 ADR-0054 让 `favorites` 的媒体路径成为缓存端点（TTL=0）；
   > **聚合历史** 因 ADR-0052 早已让 `watchHistory` 成为缓存端点，当时漏了接线（那三个
   > `false`/`Unit` 分支的注释「是实时端点」自 ADR-0052 起即已过时）。
   > 三者都按「事件所属服务器 + kind 精确匹配」以 `CacheOnly` 静默重读，聚合页只换事件所属的那一个分区；
   > 收藏页与聚合收藏页的**演员页签整条跳过**（Person 路径不进缓存）。
   > **详情页仍不订阅**——`details` 端点确实不缓存（ADR-0053 只加了条目级读，不订阅刷新事件）。

变更类型：中变更范围内的机制扩展（未改顶层目的地 / route / 模块边界；仍在本 ADR 定义的
「数据变更总线 + 订阅方重读」框架内，只是把「重读时机」从可见性边界放宽到零网络路径可即时重读）。

## Amendment 2026-07-08：事件模型三类化 + 修正播放端接线路径

落地时对照代码现状，对本 ADR 初稿做两处修正：

1. **事件类型从两类扩为三类**。初稿 `WatchedChanged(ref, watched)` 打算同时承载“显式标记”与“播放结束”两种来源。但播放结束的真实上报路径 `DefaultPlaybackSessionManager.stopStartedState`（由 `reportCompleted` / `reportStopped` / `close` 汇入）向服务端发 stop 报告，该层**无法判定该次播放是否达到服务端 watched 阈值**（“看完”与“中途停”都走同一路径）。若强行给它塞一个 `watched` 布尔，就是 AGENTS.md 明确禁止的“无依据兜底 / 伪造状态”。因此新增第三类 `PlaybackProgressChanged(ref)`（不带布尔），语义为“该 ref 的播放进度 / 继续观看条目可能已变，watched 真值由服务端决定，订阅方重读”。`WatchedChanged` 收敛为“仅来源已知 watched 真值”（显式 markWatched / markUnwatched）。

2. **修正播放端接线引用**。初稿 §3 引用 `PlaybackRepository.stop(session, progress): WatchedState` 作为播放结束 emit 点。核对代码：`domain/repository/PlaybackRepository.kt` 是 Stage 1 预留契约接口，**无任何实现、未在 DI 绑定**；真实播放会话管理走 `PlaybackSessionManager`（实现 `DefaultPlaybackSessionManager`）。故 emit 接到 `DefaultPlaybackSessionManager.stopStartedState` 的上报成功分支，`DataChangeBus` 以可选构造参数注入（`null` 时退化为纯会话记账，保持既有测试可无参构造）。

3. **Library holder 订阅相应加入 `PlaybackProgressChanged`**：继续观看行的更新主要正由播放结束驱动，仅订阅 `WatchedChanged` 会漏掉“中途停止改变继续观看进度”的场景。

变更类型：中变更范围内的实现细节修正（未改顶层目的地 / route / 模块边界；仍在本 ADR 定义的“数据变更总线 + 可见性重读”机制内）。Stage Plan Revision History 记为 v1.136。
