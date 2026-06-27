# ADR-0029: Stage 8 媒体库分类内容行媒体卡片副标题年份范围

## Status

Accepted

## Context

用户要求媒体库 `Library` 页面中，除推荐轮播、媒体库分类卡片、继续观看卡片之外，剩余每个媒体库分类内容行内列出的媒体卡片副标题统一改为 `类型 · 年份`，并且跨年份内容按跨年份展示。

现有 `feature:library` 的 `MediaRow` 已是这些“分类内容行”媒体卡片的唯一展示路径，推荐轮播、`CategoryRail` 和 `WatchHistoryRow` 分别走独立组件。当前 `MediaRow` 副标题只使用 `MediaItem.productionYear`，无法表达剧集等跨年份内容。Emby `BaseItemDto` 同时提供 `ProductionYear`、`PremiereDate` 与 `EndDate` 字段：`ProductionYear` 缺失时可从 `PremiereDate` 取得开始年份，`EndDate` 可作为结束年份的客观来源。

该变更影响 domain `MediaItem` 字段、Emby datasource 映射、列表缓存和 `feature:library` 展示规则，属于 Stage 8 范围内的中变更。不新增 route，不改变顶层目的地，不改变媒体点击导航契约。

## Decision

- `MediaItem` additive 增加 `productionEndYear: Int?`，用于列表卡片展示年份范围；不改变 `MediaDetail` 与播放链路。
- Emby `EmbyBaseItemDto` 增加 `PremiereDate` 与 `EndDate` 字段；mapper 将开始年份映射为 `ProductionYear ?: PremiereDate.year`，结束年份映射为 `EndDate.year`。
- Emby browse / Items 请求的 `Fields` 补充 `PremiereDate,EndDate`，让媒体库分类内容行可补齐缺失开始年份并显示年份跨度。
- Emby Latest 推荐轮播和 Resume 继续观看不使用本次 `类型 · 年份` 副标题规则，因此不为该规则请求 `PremiereDate` 或 `EndDate`。
- Series 缺少 `EndDate` 时，Library 分类内容行副标题按 `开始年份-至今` 展示。
- `CachingMediaRepository` 将 `productionEndYear` 写入媒体列表缓存，缓存读取后仍能展示跨年份范围。
- 对已有本地缓存数据库，启动后通过 schema maintenance 检查 `CachedMediaItem.production_end_year` 是否存在；缺失时执行 `ALTER TABLE ... ADD COLUMN`。该维护只针对可丢弃媒体列表缓存，目的是避免旧缓存文件在新增列写入时失败。
- `feature:library` 只调整 `MediaRow` 使用的副标题格式：类型名遵守 `AppLanguageSettings.lockedDisplayLanguage`，年份显示规则为：有开始与结束且不同则 `开始-结束`；Series 有开始年份但缺少结束年份时显示 `开始-至今`；非 Series 只有一个年份则显示该年份；无年份则只显示类型。`至今` 通过 `AppDisplayLanguage` 分支提供。
- 推荐轮播、媒体库分类卡片和继续观看卡片保持现有展示规则，不复用本次格式化逻辑。

## Consequences

- 媒体库分类内容行内的剧集等跨年份条目可以展示为 `剧集 · 2008-2013`；`ProductionYear` 缺失但 `PremiereDate` 存在的条目仍能展示开始年份。
- 旧缓存缺少 `production_end_year` 时读取为空，Series UI 展示为 `开始年份-至今` 或仅类型；非 Series 仍展示单年份或仅类型。这不是静默吞错，而是字段缺失下的真实数据状态。
- SQLDelight 缓存表需要增加可空列；该列只影响媒体列表缓存，不影响用户账号、服务器、播放历史或图标缓存。
- 旧缓存 schema 维护触发条件：本地 `CachedMediaItem` 表缺少 `production_end_year` 列。影响范围仅为缓存数据库结构补列，不迁移业务数据；失败时仍按真实数据库错误暴露，不伪造成功。
- 本次没有新增固定超时、重试上限、文本截断、条数上限或隐藏降级逻辑。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-06-27 | v1.2 | 修订字段获取策略：媒体库分类内容行 browse 请求 `PremiereDate,EndDate`，开始年份按 `ProductionYear ?: PremiereDate.year` 映射，Latest / Resume 不为本规则请求日期字段 | 用户反馈部分卡片缺年份且推荐轮播、继续观看不需要请求年份/日期信息；年份缺失根因是只依赖 `ProductionYear` |
| 2026-06-27 | v1.1 | 修订 Series 缺少 `EndDate` 时的显示规则为 `开始年份-至今`，并要求 `至今` 走 `AppDisplayLanguage` 分支 | 用户确认 Series 结束年份仍使用 `EndDate`，但 `EndDate` 不存在时应填充“至今” |
| 2026-06-26 | v1.0 | 新增媒体库分类内容行媒体卡片副标题年份范围决策 | 用户要求 Library 页面分类内容行媒体卡片副标题显示 `类型 · 年份`，跨年份按跨年份显示 |
