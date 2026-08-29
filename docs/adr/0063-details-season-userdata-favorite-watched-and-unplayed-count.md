# ADR-0063: 详情页 Season UserData 收藏、观看与剩余未观看数

## Status

Accepted / Implemented（2026-08-29）

Builds on ADR-0047（详情页 Episode 卡片角标交互）、ADR-0041（数据变更与重读）、ADR-0056（`CachedMediaDetail` 整体详情快照）、ADR-0061（季集关系继续由详情快照拥有）。

## Context

详情页 `SeasonCard` 当前只有右上总集数圆形角标与左下评分，没有 Season 自身的收藏和观看操作。`EmbyUserItemDataDto` 已接收 `IsFavorite` / `Played`，Season/Episode 子请求也已有 `EnableUserData=true`，但 `toSeasonSummary` 丢弃 Season UserData，领域模型和详情缓存镜像也没有对应字段。

用户最终要求以 Emby Season item 为完整权威：`Season.UserData.Played` 决定 watched 图标，`Season.UserData.UnplayedItemCount` 决定剩余未观看数；点击 Season 只对 Season ID 调一次 PlayedItems POST/DELETE，由 Emby Server 级联 Episodes，成功后重读 Seasons/Episodes。此前讨论的客户端逐集派生、逐集写入和部分成功语义全部废弃。

官方公开 REST 文档只描述“mark an item played/unplayed”，没有写明 Season 子项级联保证；用户明确将 Emby Server 级联作为本产品契约。调查事实与产品决策均保留在 Trellis research，不能把后者伪装成官方文档结论。

## Decision

### 1. Season 用户数据贯穿现有边界

- `SeasonSummary` 追加 `watchedState`、`isFavorite`、`unplayedItemCount` 默认字段。
- Season watched 复用 `WatchedState` 类型，但使用 Season 专属 mapper，只消费 `UserData.Played`；显式 true/false 分别映射 Watched/Unwatched，字段缺失保持 null。禁止复用还会读取 `PlayCount` / resume 的 Episode 通用 mapper。
- `UnplayedItemCount` 保持 nullable；UI 只在 `> 0` 时显示，不估算、不显示 0。
- `CachedMediaDetailPayload.SeasonPayload` 同步字段并递增 payload version；旧详情 payload 按 miss 回源，不猜测迁移。

### 2. Season favorite 与 watched 写入

- favorite：`MediaRepository.setFavorite(MediaRef(seriesServerId, seasonId), target)`；成功后只更新 Season summary，失败沿用 `favoriteError`。
- watched：`MediaUserDataUseCase.markWatched/markUnwatched(Season MediaRef)`；底层继续使用 `POST/DELETE /Users/{UserId}/PlayedItems/{seasonId}`。
- 客户端不得遍历 Episodes 或逐集写 watched。
- watched 不做乐观 Season/Episode override；服务端重读结果是唯一最终真值。

### 3. 写后重读与状态保持

- 写成功后复用 `MediaRepository.details(seriesRef)` 获取完整详情；该路径已经并发读取 Seasons/Episodes，并更新 `CachedMediaDetail` 整体快照。
- 不新增 children-only datasource/repository 契约。
- 刷新提交时读取最新 Content：当前 Season 先从旧详情解析为 Season ID、再在新详情定位；Episode/播放目标按 MediaRef 保留。原目标消失时才回退现有默认/续播规则。
- 播放目标未变时保留选轨轴；不重启无关 PlaybackInfo 或跨服查找。
- 详情请求开始时记录 Season favorite 快照；提交时只合并请求期间实际变化的 Season favorite，避免允许的并发收藏操作被较早开始的详情读取覆盖。
- Season ref 的 `WatchedChanged` 不足以让当前 Series 页面即时刷新，因此 mutation holder 主动发起重读。

### 4. 请求所有权与错误

- 同一详情页一次只允许一个 Season watched mutation + detail refresh。期间全部 Season watched 按钮 disabled，目标 Season 显示 spinner；Season 主点击和 favorite 可用。
- POST/DELETE 不自动重试，不新增 timeout 或队列。
- 保持既有 `watchedError` 写失败语义；另设 Season 写成功后重读失败的局部错误字段，并复用同一可见错误区域展示不同本地化文案。重读失败保留旧 Content，不翻转图标、不估算数量，清 spinner 并置 dirty；后续恢复只重试读取，不重复写入。
- 当前任务不实现本地数据库优先 + 待同步队列；该全应用方向登记到 `docs/stage-follow-ups.md`。

### 5. SeasonCard

- SeasonCard 复用 EpisodeCard 的整卡缩放、嵌套角标缩放和 highlight claim。
- 左上 favorite，右上 watched/loading。
- favorite/watched 点击后的焦点生命周期复用 ADR-0047 v1.1：点击事件完成后的下一 Compose 帧把焦点归还 SeasonCard，不等待网络写入；即时 loading 与后续异步状态重组保持父焦点，避免 disabled 角标或图标切换后的角标持续认领 nested highlight。
- 原总集数角标废弃；右下显示 Season 私有圆角矩形剩余未观看数，仅显式 `Played == false && count > 0` 可见；Played 缺失时不显示。
- 左下评分保持现状。公共 `MediaPosterBadges` 不扩展新语义，避免改变搜索/收藏等其它消费者。

## Consequences

- Season 和 Episode watched 能在一次服务端重读后共同收敛，不存在客户端双重真值。
- Season 写入增加一次完整详情读取，但复用现有缓存和映射边界，不新增跨层接口。
- 详情缓存 payload version 升级会使旧快照 miss 并回源，属于可丢弃缓存兼容路径。
- 全 rail 串行 Season watched 操作牺牲并行修改速度，换取整份详情快照不乱序覆盖。
- 未来本地优先同步队列仍可替换当前“服务端写 + 重读”策略，但本 ADR 不预埋一次性兼容层。

## Alternatives Considered

1. 根据 Episode watched 派生 Season：与用户指定的 `Season.UserData` 权威冲突，否决。
2. 客户端逐 Episode POST/DELETE：与用户指定的 Emby Season 级联冲突，否决。
3. 写成功后乐观更新 Season：无法可信更新 `UnplayedItemCount` 和级联后的 Episode 状态，否决。
4. 直接调用页面 `forceRefresh()`：会额外重协商 PlaybackInfo，并重置选择/重启跨服状态，否决。
5. 新增 children-only 跨层接口：请求更窄，但会增加接口、局部合并和缓存写入复杂度，不符合最小修改，否决。
6. 当前任务实现本地优先同步队列：应作为全应用用户操作一致性架构单独立项，否决。

## Verification

- Mapper/fixture 覆盖 Played true/false/null、favorite、UnplayedItemCount null/0/positive，含 Played null + positive count 不显示。
- Cache round-trip 覆盖 Season 三类用户数据和 payload version miss。
- Holder 覆盖 Season ID 单请求、零 Episode 写入、spinner/全 rail guard、服务端重读、选择保持、写失败、重读失败与迟到请求隔离。
- SeasonCard 真实生产组合覆盖角标位置、0 隐藏、watched 优先、点击隔离、i18n 语义与非单色截图。
- Android/Desktop 编译及受影响模块 allTests 通过。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-08-28 | v1.0 | 初版：Season UserData 映射、Season ID watched 写入、写后详情真值重读、选择保持、串行交互、右下剩余未观看数 | 用户重定义季观看状态和原总集数角标，并明确由 Emby Server 级联 Episodes |
| 2026-08-28 | v1.1 | 收紧 Played null 语义；按提交时最新 Content/Season ID 保持选择；合并重读期间 Season favorite；错误模型收窄为 Season refresh 局部字段 | 独立规划审查发现 false/null 混淆、交错提交覆盖和全局错误类型改造面过宽 |
| 2026-08-29 | v1.2 | 完成 DTO/domain/cache/holder/UI 实现；补齐主加载接管、提交时交错合并、空季选择保持、真实页面截图与双平台验证 | 实施中主线程审查发现缓存首屏回源与 mutation 可能竞争，且既有异步收藏/观看回写需基于最新 Content 防止覆盖 |
| 2026-08-29 | v1.3 | 集/季共享角标点击后于下一 Compose 帧归还所属卡片焦点，并覆盖 Season watched disabled/loading 重组 | 修复按钮 focused interaction 持续认领父卡片 highlight，导致动作后必须点击其他组件才能恢复卡片聚焦 |

## Implementation Record

- `EmbyUserItemDataDto`、`SeasonSummary`、`SeasonPayload` 已贯通 Played/IsFavorite/UnplayedItemCount；详情 payload version 升至 2。
- Season watched 只对 Season ref 调用现有 `MediaUserDataUseCase`，成功后通过 `MediaRepository.details(seriesRef)` 重读完整 Seasons/Episodes；未新增 Episode fan-out。
- Season mutation 接管当前详情主加载 generation，避免缓存详情首屏与网络回源同 mutation refresh 竞争；手动刷新期间 Season watched 禁用。
- 提交按最新 Content 保留 Season ID / Episode ref 选择，并合并请求期间完成的 detail/Season/Episode favorite 与 watched override，避免旧快照覆盖用户新操作。
- SeasonCard 已复用集卡片高亮/嵌套角标交互，左上收藏、右上 watched/loading、右下剩余未观看圆角矩形；左下评分保持。
- 共享角标控件在点击后的下一 Compose 帧归还所属卡片焦点；生产 Desktop 鼠标测试覆盖集/季 favorite、watched 四个调用点，以及异步成功重组和 Season loading 时序。

验证：

- `:datasource:emby:allTests`
- `:shared:data:allTests`
- `:shared:feature:details:allTests`
- `:datasource:emby:compileAndroidMain`
- `:shared:data:compileAndroidMain`
- `:shared:feature:details:compileAndroidMain`
- 真实生产 `DetailsScreen` Desktop 截图：`shared/feature/details/build/reports/season-card-user-state.png`，已人工核验评分/未观看数分居左右下角、watched/null/0 隐藏规则与三卡无重叠。
