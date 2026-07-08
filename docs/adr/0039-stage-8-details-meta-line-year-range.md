# ADR-0039: Stage 8 媒体详情页元信息行年份区间

## Status

Accepted

## Context

用户反馈：随机点开多个不同的剧集与电影，媒体卡片都能显示年份，但进入媒体详情页后元信息行没有年份。

详情页元信息行（`DetailsScreen.DetailsMetaLine`）此前只使用 `MediaDetail.productionYear`，且 `MediaDetail` 领域模型没有结束年份字段。根因有两处：

1. 详情请求 `detailQueryParameters` 的 `Fields` 未包含 `PremiereDate` 与 `EndDate`，因此 `ProductionYear` 缺失时无法像卡片那样从 `PremiereDate` 回退到开始年份。
2. `toMediaDetail` mapper 直接透传 `ProductionYear`，无 `PremiereDate` 回退，也未映射 `EndDate`，与 `toMediaItem`（[ADR-0029](0029-stage-8-library-media-subtitle-year-range.md) 已建立的卡片口径）不一致。

Emby `BaseItemDto` 中 `ProductionYear` 与 `RunTimeTicks` 是基础字段（不请求也返回），而 `PremiereDate`、`EndDate` 是 `Fields` 门控字段（不显式请求即不返回）。卡片路径（ADR-0029）已请求这两个字段并建立年份区间口径；详情路径此前没有对齐。

该变更 additive 增加 `MediaDetail` 领域模型字段，属于 Stage 8 范围内的中变更。不新增 route，不改变顶层目的地，不改变媒体点击导航契约。

## Decision

- `MediaDetail` additive 增加 `productionEndYear: Int?`，用于详情页展示整部剧集的年份区间；电影/未完结剧集为 null。
- `detailQueryParameters` 的 `Fields` 补充 `PremiereDate,EndDate`，让详情页可补齐缺失开始年份并显示年份跨度。
- `toMediaDetail` mapper 对齐 `toMediaItem`（ADR-0029）口径：开始年份映射为 `ProductionYear ?: PremiereDate.year`，结束年份映射为 `EndDate.year`。
- 详情页元信息行（`DetailsMetaLine`）年份改为与卡片（`LibraryScreen.productionYearRangeLabel`）同一口径：有开始与结束且不同则 `开始-结束`；Series 有开始年份但缺少结束年份时显示 `开始-至今`；非 Series 只有一个年份则显示该年份；无年份则该项不渲染。`至今/Present` 通过 `AppDisplayLanguage` 分支提供。
- 剧集详情页元信息行显示整部剧的年份区间，**不随所选季变化**（meta 行位于 hero 区，独立于 `selectedSeasonNumber`）。

## Consequences

- 详情页元信息行可展示 `★ 8.5 · 2008-2013 · 45分 · TV-MA` 形式；`ProductionYear` 缺失但 `PremiereDate` 存在的条目仍能展示开始年份，与卡片一致。
- `productionEndYear` 为 additive 可空字段，默认 null，不影响播放链路与既有调用方。
- 本次不涉及缓存表结构：`MediaDetail` 不写入 `CachedMediaItem` 列表缓存（详情按需拉取），因此无需 SQLDelight schema 维护。
- 本次没有新增固定超时、重试上限、文本截断、条数上限或隐藏降级逻辑。字段缺失下真实展示为空，不伪造。

## Revision History

| Date | Version | Change | Reason |
|---|---|---|---|
| 2026-07-07 | v1.0 | 新增媒体详情页元信息行年份区间决策：`MediaDetail` 增 `productionEndYear`，详情请求补 `PremiereDate,EndDate`，mapper 对齐卡片 `PremiereDate` 回退，元信息行沿用卡片年份区间口径 | 用户反馈卡片有年份但详情页无年份；根因为详情路径未请求日期字段且 mapper 无 `PremiereDate` 回退 |
